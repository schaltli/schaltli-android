package com.schaltli.android.mqtt

import android.util.Log
import com.schaltli.android.data.LocalTopics
import com.schaltli.android.data.splitTopicPath
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.datatypes.MqttQos
import com.hivemq.client.mqtt.mqtt3.Mqtt3RxClient
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish
import io.reactivex.Flowable
import io.reactivex.disposables.Disposable
import io.reactivex.plugins.RxJavaPlugins
import com.schaltli.android.SYSTEM_GENERATION
import com.schaltli.android.settings.DeviceName
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ConnectionState { DISCONNECTED, CONNECTING, CONNECTED }

/** The prefix every Schaltli topic sits under (the designer's lib/topic-prefix.ts). */
private const val TOPIC_PREFIX = "schaltli"

data class BrokerConfig(
    val host: String,
    val port: Int = 1883,
    val username: String = "",
    val password: String = "",
)

/**
 * Broker connection + topic subscriptions, mirroring the firmware's
 * `MqttClient` wrapper (`MqttClient.h/.cpp`) closely enough that the same
 * exported project behaves the same way here: QoS 0 throughout (matches
 * `PubSubClient`, which has no other mode), non-retained publishes, and -
 * critically - automatic reconnect that re-subscribes to every topic on
 * every successful (re)connection, not just the first one
 * (`MqttClient.cpp:59-64`).
 */
class MqttRepository(
    // Runs a block after a delay, on the main thread: what ends a request
    // nothing answered. A parameter so a JVM test can run it at once.
    private val later: (delayMs: Long, block: () -> Unit) -> Unit = { delayMs, block ->
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(block, delayMs)
    },
) {
    // The Rx client rather than the async one: every call of the async one
    // answers with a CompletableFuture, which Android has only from 7.0 on,
    // and desugaring does not bring it to Android 6 (schaltli-android#2).
    private var client: Mqtt3RxClient? = null

    /** The app's clock, from schaltli/clock (ClockSync). */
    val clockSync = ClockSync().also { sync ->
        ClockSync.current = sync
        sync.ask = {
            val active = client
            if (active != null && active.state.isConnected) {
                active.send("$TOPIC_PREFIX/clock/get", "")
                true
            } else {
                false
            }
        }
    }
    private var subscribedTopics: Set<String> = emptySet()

    /**
     * Every topic filter that has a callback on the current client.
     *
     * A subscribe registers one more callback each time it is sent, and the
     * client restores its own subscriptions after a reconnect
     * (resubscribeIfSessionExpired, on by default) - so subscribing again on
     * every connection, or on every announcement, stacks callbacks and each
     * message arrives once per stack. For a value that is only wasted work;
     * for the retained deploy it is the phone reporting itself busy with its
     * own install (android HIL, 2026-09-28). Emptied with each new client.
     */
    private val listening: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    // What delivers each topic's messages, so a topic dropped by [setTopics]
    // stops arriving here even if the broker keeps sending it.
    private val deliveries = java.util.concurrent.ConcurrentHashMap<String, Disposable>()

    init {
        // An Rx error with nobody left to hear it - a publish failing on a
        // connection that just dropped - would otherwise end the app.
        if (RxJavaPlugins.getErrorHandler() == null) {
            RxJavaPlugins.setErrorHandler { Log.w("MqttRepository", "unheard MQTT error", it) }
        }
    }

    /**
     * Which connection is the current one.
     *
     * A client built with `automaticReconnect()` keeps trying on its own, and
     * `disconnect()` only stops one that is connected at that moment - a
     * client caught mid-retry carries on regardless. Its listeners then go on
     * firing: it resubscribes, it republishes the retained announcement, and
     * because the identifier is this phone's own and stable, it takes the
     * connection away from the live client, which reconnects and takes it
     * back. Both sides then see the retained deploy again on every round.
     *
     * Every listener checks this number against the one its own client was
     * built with, so a connection nobody asked for any more can no longer
     * touch anything.
     */
    @Volatile private var generation = 0

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _topicValues = MutableStateFlow<Map<String, String>>(emptyMap())
    val topicValues: StateFlow<Map<String, String>> = _topicValues.asStateFlow()

    // The project's local topics (device contract §2.9). Their values sit in
    // [topicValues] beside the broker's, are written by [publish] and kept
    // over a reconnect; only [setLocalTopics] - a project loaded - resets them.
    @Volatile private var localTopics = LocalTopics.NONE
    private val _localValues = MutableStateFlow<Map<String, String>>(emptyMap())

    /**
     * The local topics of the project just loaded, each at its initial value
     * again: called at start and after every install.
     */
    fun setLocalTopics(topics: LocalTopics) {
        val before = localTopics.names
        localTopics = topics
        val values = topics.initialValues + deviceValues.filterKeys { it in topics.deviceNames }
        _localValues.value = values
        _topicValues.update { (it - before - topics.names) + values }
        _askedValues.update { it - before - topics.names }
    }

    // What this device supplies itself (§2.18), whether or not the project
    // reads it: a project loaded later has it at once.
    @Volatile private var deviceValues: Map<String, String> = emptyMap()

    /** The device's own values, all of them: one missing has no value (any more). */
    fun setDeviceValues(values: Map<String, String>) {
        deviceValues = values
        val names = localTopics.deviceNames
        val read = values.filterKeys { it in names }
        _localValues.update { (it - names) + read }
        _topicValues.update { (it - names) + read }
    }

    /** The project's device topics as it reads them now, for the test interface. */
    fun deviceTopicValues(): Map<String, String?> = localTopics.deviceNames.associateWith { _topicValues.value[it] }

    /**
     * What a finger asked of a value, keyed by the topic the request is about
     * (the designer's docs/2026-09-17-settable-level.md, decision 6c): a
     * settable level draws it as its setpoint marker, while its fill keeps
     * showing what the installation reports - and the two coincide once the
     * command has landed.
     *
     * Keyed by topic rather than by object, because two bars on one dimmer
     * are one value and both show the request. A Switch's request is dropped
     * the moment a message arrives on that topic: from then on the
     * installation's word stands, whether it confirms the request or
     * contradicts it. A level's ([awaitAnswer]) since 2026-09-27 only by the
     * answer to the value it asked for, or [LEVEL_AWAIT_MS] without one - as
     * on the 4.3B and the knob, where answers to the values a drag passed
     * through arrived after the finger had lifted and moved the handle back.
     * A Switch's request also goes after [SWITCH_AWAIT_MS] without any answer,
     * as on the 4.3B and the 4" (PENDING_TIMEOUT_MS): a bridge publishes only
     * changes, so a command the installation did not take is never answered,
     * and the asked segment pulsed for good (2026-11-15).
     */
    private val _askedValues = MutableStateFlow<Map<String, String>>(emptyMap())
    val askedValues: StateFlow<Map<String, String>> = _askedValues.asStateFlow()
    // Until when a level's request waits for the answer to its own value.
    private val awaitUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    // Which tap a Switch's pending timer belongs to; a newer tap on the same
    // topic replaces it, so an older timer ends nothing. A count, not a time:
    // two taps can fall in one millisecond.
    private val giveUpAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val taps = java.util.concurrent.atomic.AtomicLong()

    // Levels a finger is still on: no answer ends what it asks.
    private val holding = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun noteAsked(topic: String, value: String, awaitAnswer: Boolean = false, stillHolding: Boolean = false) {
        if (topic.isEmpty()) return
        // A local topic has its value the moment it is written: nothing to ask.
        if (localTopics.isLocal(topic)) return
        if (stillHolding) holding.add(topic) else holding.remove(topic)
        // Nothing was sent without a connection (see [publish]), so there is
        // no request for a marker to show.
        if (client?.state?.isConnected != true) return
        if (awaitAnswer) {
            // Already reported: a bridge publishes only changes, so no second
            // answer comes - there is nothing to wait for.
            if (sameLevel(_topicValues.value[topic], value)) {
                _askedValues.update { it - topic }
                awaitUntil.remove(topic)
                return
            }
            val until = System.currentTimeMillis() + LEVEL_AWAIT_MS
            awaitUntil[topic] = until
            // No answer to it in time: the installation's last word is shown
            // after all (decision 6c) - just later.
            giveUpAt.remove(topic)
            later(LEVEL_AWAIT_MS) {
                if (awaitUntil[topic] == until) {
                    awaitUntil.remove(topic)
                    _askedValues.update { it - topic }
                }
            }
        } else {
            awaitUntil.remove(topic)
            if (stillHolding) {
                giveUpAt.remove(topic)
            } else {
                val tap = taps.incrementAndGet()
                giveUpAt[topic] = tap
                later(SWITCH_AWAIT_MS) {
                    if (giveUpAt[topic] == tap) {
                        giveUpAt.remove(topic)
                        _askedValues.update { it - topic }
                    }
                }
            }
        }
        _askedValues.update { it + (topic to value) }
    }

    // Whether a message on a topic ends what was asked of it.
    private fun answers(topic: String, payload: String): Boolean {
        val asked = _askedValues.value[topic] ?: return false
        if (topic in holding) return false
        val until = awaitUntil[topic] ?: return true
        return sameLevel(payload, asked) || System.currentTimeMillis() >= until
    }

    /**
     * What this phone announces to the designer while it is connected: its
     * own id, the DDF it serves and where (docs/2026-09-21-android-self-
     * announce.md in the designer repo). Null means "say nothing", which is
     * what a phone with no address to be reached at can honestly claim.
     */
    data class Announcement(
        val deviceId: String,
        /** The phone's model («HUAWEI P20 Pro»), in `model` since 2026-12-02. */
        val model: String,
        /** The device name (DeviceName.kt): the address of its commands. */
        val name: String,
        val appVersion: String,
        val ddfHash: String,
        /** The installed project's name and when it was exported; null without one. */
        val projectName: String? = null,
        val projectExportedAt: String? = null,
    )

    // --- The device name and the commands to it (the designer's
    // docs/2026-12-02-device-name-and-commands.md, contract §4)

    /** A name/set from the designer: its requestId and the name asked for. */
    var onNameSet: ((requestId: String, name: String) -> Unit)? = null

    /** A command on schaltli/cmnd/device/<name> (toAll false) or .../all. Retained ones never arrive. */
    var onCommand: ((command: DeviceName.Command, toAll: Boolean) -> Unit)? = null

    /** The other devices' names, from every hello and status. */
    @Volatile
    var peers: DeviceName.PeerNames? = null
        private set

    // The command topic listened to now, and its subscription, left on a rename.
    private var commandTopic: String? = null
    private var commandDelivery: Disposable? = null

    fun publishNameResult(requestId: String, ok: Boolean, name: String, error: String) {
        val base = deviceBase() ?: return
        val payload = buildString {
            append("{\"requestId\":\"${escapeJson(requestId)}\",\"ok\":$ok")
            if (ok) append(",\"name\":\"${escapeJson(name)}\"") else append(",\"error\":\"${escapeJson(error)}\"")
            append("}")
        }
        client?.send("$base/name/result", payload)
    }

    /** `on`, `off` or `dim <n>`, retained; empty removes it (the old name's). */
    fun publishDisplayState(name: String, state: String) {
        client?.send("$TOPIC_PREFIX/state/device/$name/display", state, retain = true)
    }

    private fun subscribeToNaming(activeClient: Mqtt3RxClient) {
        val hello = announcement ?: return
        val base = deviceBase() ?: return
        if (peers == null) peers = DeviceName.PeerNames(hello.deviceId)
        if (listening.add("$base/name/set")) {
            activeClient.subscribePublishesWith().topicFilter("$base/name/set").qos(MqttQos.AT_MOST_ONCE).applySubscribe()
                .subscribe({ publish ->
                    if (publish.isRetain) return@subscribe
                    val payload = String(publish.payloadAsBytes, StandardCharsets.UTF_8)
                    if (payload.isBlank()) return@subscribe
                    try {
                        val json = org.json.JSONObject(payload)
                        onNameSet?.invoke(json.optString("requestId"), json.optString("name"))
                    } catch (e: org.json.JSONException) {
                        publishNameResult("", false, "", "Not a name/set message")
                    }
                }, { Log.w("MqttRepository", "name/set subscription ended", it) })
        }
        val all = "$TOPIC_PREFIX/cmnd/device/all"
        if (listening.add(all)) {
            activeClient.subscribePublishesWith().topicFilter(all).qos(MqttQos.AT_MOST_ONCE).applySubscribe()
                .subscribe({ publish -> deliverCommand(publish, true) }, { Log.w("MqttRepository", "$all subscription ended", it) })
        }
        for (leaf in listOf("hello", "status")) {
            val filter = "$TOPIC_PREFIX/+/$leaf"
            if (!listening.add(filter)) continue
            activeClient.subscribePublishesWith().topicFilter(filter).qos(MqttQos.AT_MOST_ONCE).applySubscribe()
                .subscribe({ publish ->
                    val parts = publish.topic.toString().split("/")
                    if (parts.size != 3) return@subscribe
                    val payload = String(publish.payloadAsBytes, StandardCharsets.UTF_8)
                    val table = peers ?: return@subscribe
                    if (leaf == "status") {
                        table.status(parts[1], payload == "online")
                    } else if (payload.isEmpty()) {
                        table.hello(parts[1], null, cleared = true)
                    } else {
                        val name = try { org.json.JSONObject(payload).optString("name") } catch (e: org.json.JSONException) { "" }
                        table.hello(parts[1], name)
                    }
                }, { Log.w("MqttRepository", "$filter subscription ended", it) })
        }
        subscribeToCommands(activeClient, hello.name)
    }

    private fun subscribeToCommands(activeClient: Mqtt3RxClient, name: String) {
        val topic = "$TOPIC_PREFIX/cmnd/device/$name"
        if (commandTopic == topic && commandDelivery?.isDisposed == false) return
        commandDelivery?.dispose()
        commandTopic?.let { old -> if (old != topic) activeClient.unsubscribeWith().topicFilter(old).applyUnsubscribe().subscribe({}, {}) }
        commandTopic = topic
        commandDelivery = activeClient.subscribePublishesWith().topicFilter(topic).qos(MqttQos.AT_MOST_ONCE).applySubscribe()
            .subscribe({ publish -> deliverCommand(publish, false) }, { Log.w("MqttRepository", "$topic subscription ended", it) })
    }

    private fun deliverCommand(publish: Mqtt3Publish, toAll: Boolean) {
        // A retained command must never run (contract §4): the app reads the
        // flag the boards cannot.
        if (publish.isRetain) return
        val payload = String(publish.payloadAsBytes, StandardCharsets.UTF_8)
        val command = DeviceName.parse(payload)
        if (command == DeviceName.Command.Empty) return
        if (command == DeviceName.Command.Unknown) {
            Log.i("MqttRepository", "unknown command \"$payload\" ignored")
            return
        }
        onCommand?.invoke(command, toAll)
    }

    /**
     * What the designer asks this phone for over the broker (device contract
     * §4, 2026-10-14, schaltli-designer#70): its description on `ddf/get`,
     * answered on `ddf` and retained, and the bundle installed last on
     * `recovery/get`, answered on `recovery` (empty when there is none).
     * Until then the phone served its description from a server of its own
     * on port 8080 (DdfServer), which a designer behind NAT could not reach.
     */
    @Volatile var description: (() -> ByteArray?)? = null
    @Volatile var recoveryCopy: (() -> ByteArray?)? = null

    /**
     * Where the test interface answers (test/AppTestInterface.kt), retained
     * on `test-interface` while it is on and emptied while it is off - the
     * boards' rule (device contract §6). HIL finds the phone by it.
     */
    fun setTestInterfaceUrl(url: String?) {
        testInterfaceUrl = url
        publishTestInterface()
    }

    @Volatile private var testInterfaceUrl: String? = null

    private fun publishTestInterface() {
        val base = deviceBase() ?: return
        val active = client?.takeIf { it.state.isConnected } ?: return
        active.send("$base/test-interface", testInterfaceUrl?.let { "{\"url\":\"${escapeJson(it)}\"}" } ?: "", retain = true)
    }

    private var announcement: Announcement? = null

    /**
     * Handed each retained `deploy` payload as it arrives, for the phone to
     * fetch and install (DeployReceiver). Set alongside the announcement:
     * without an id there is no topic to listen on.
     */
    var onDeploy: ((String) -> Unit)? = null

    /**
     * Sets what to announce on this and every later (re)connection.
     *
     * Retained, so the designer finds the phone whenever a browser tab is
     * opened on the startup gate rather than only while it happens to be
     * watching - the same reason every board retains its own hello. Under a
     * stable client id (DeviceIdentity), or each launch would leave another
     * retained message behind.
     */
    fun setAnnouncement(value: Announcement?) {
        val oldName = announcement?.name
        announcement = value
        // A rename: the old name's retained display state goes with it.
        if (oldName != null && value != null && oldName != value.name) publishDisplayState(oldName, "")
        publishAnnouncement()
        // The id often arrives after the connection: then resubscribeAll()
        // had no deploy topic to listen on, and nothing listened later - the
        // phone announced itself and never heard a deploy, whether it did
        // depended on which came first (2026-09-27, in the van: the designer
        // sat at "Downloading" while the app logged nothing at all).
        client?.takeIf { it.state.isConnected }?.let {
            subscribeToDeploy(it)
            subscribeToRequests(it)
            subscribeToNaming(it)
        }
    }

    // ddf/get and recovery/get, this phone's own topics like the deploy one.
    private fun subscribeToRequests(activeClient: Mqtt3RxClient) {
        val base = deviceBase() ?: return
        for ((leaf, answer) in listOf("ddf" to { description?.invoke() }, "recovery" to { recoveryCopy?.invoke() })) {
            val request = "$base/$leaf/get"
            if (!listening.add(request)) continue
            activeClient.subscribePublishesWith()
                .topicFilter(request)
                .qos(MqttQos.AT_MOST_ONCE)
                .applySubscribe()
                .subscribe({
                    // Off the client's thread: a recovery copy is read from disk.
                    Thread {
                        val bytes = answer()
                        if (leaf == "ddf" && bytes == null) return@Thread
                        activeClient.sendBytes("$base/$leaf", bytes ?: ByteArray(0), retain = leaf == "ddf")
                        Log.i("MqttRepository", "answered $request with ${bytes?.size ?: 0} bytes")
                    }.start()
                }, { Log.w("MqttRepository", "$request subscription ended", it) })
        }
    }

    private fun Mqtt3RxClient.sendBytes(topic: String, payload: ByteArray, retain: Boolean) {
        val message = Mqtt3Publish.builder()
            .topic(topic)
            .qos(MqttQos.AT_MOST_ONCE)
            .retain(retain)
            .payload(payload)
            .build()
        publish(Flowable.just(message)).subscribe(
            { result -> result.error.ifPresent { Log.w("MqttRepository", "publish to $topic failed", it) } },
            { Log.w("MqttRepository", "publish to $topic failed", it) },
        )
    }

    // The deploy topic is this device's own, not one of the project's - and it
    // is retained, so a deploy published while the phone was off arrives the
    // moment it comes back. Once per client ([listening]): a second subscribe
    // is not harmless, it hands every deploy over twice.
    private fun subscribeToDeploy(activeClient: Mqtt3RxClient) {
        val base = deviceBase() ?: return
        if (!listening.add("$base/deploy")) return
        activeClient.subscribePublishesWith()
            .topicFilter("$base/deploy")
            .qos(MqttQos.AT_MOST_ONCE)
            .applySubscribe()
            .subscribe({ publish ->
                val payload = String(publish.payloadAsBytes, StandardCharsets.UTF_8)
                if (payload.isNotBlank()) onDeploy?.invoke(payload)
            }, { Log.w("MqttRepository", "deploy subscription ended", it) })
    }

    /** Sends one QoS 0 message, then runs [then] whether it went out or not. */
    private fun Mqtt3RxClient.send(topic: String, payload: String, retain: Boolean = false, then: (() -> Unit)? = null) {
        val message = Mqtt3Publish.builder()
            .topic(topic)
            .qos(MqttQos.AT_MOST_ONCE)
            .retain(retain)
            .payload(payload.toByteArray(StandardCharsets.UTF_8))
            .build()
        publish(Flowable.just(message)).subscribe(
            { result -> result.error.ifPresent { Log.w("MqttRepository", "publish to $topic failed", it) } },
            { Log.w("MqttRepository", "publish to $topic failed", it); then?.invoke() },
            { then?.invoke() },
        )
    }

    private fun publishAnnouncement() {
        val hello = announcement ?: return
        val active = client ?: return
        val payload = buildString {
            append("{")
            append("\"deviceId\":\"${escapeJson(hello.deviceId)}\"")
            append(",\"name\":\"${escapeJson(hello.name)}\"")
            append(",\"model\":\"${escapeJson(hello.model)}\"")
            hello.projectName?.let { name ->
                append(",\"project\":{\"name\":\"${escapeJson(name)}\"")
                hello.projectExportedAt?.let { append(",\"exportedAt\":\"${escapeJson(it)}\"") }
                append("}")
            }
            append(",\"firmwareVersion\":\"${escapeJson(hello.appVersion)}\"")
            append(",\"systemGeneration\":\"$SYSTEM_GENERATION\"")
            // What kind of thing this is, said where the designer can act on
            // it before fetching anything. Its DDF says the same, but the
            // deploy dialog has to know one from a board while it is still
            // only listening - a phone has no firmware to offer, and an
            // update button for one is an offer nobody can take. A board
            // omits this field, and an absent one means "firmware", exactly
            // as the DDF reads it.
            append(",\"platform\":\"android\"")
            // No `url` since 2026-10-14: the description goes over the
            // broker (ddf/get), the way every board hands its own over.
            append(",\"ddfHash\":\"${escapeJson(hello.ddfHash)}\"")
            append("}")
        }
        val base = "$TOPIC_PREFIX/${hello.deviceId}"
        active.send("$base/hello", payload, retain = true)
        active.send("$base/status", "online", retain = true)
        publishTestInterface()
        Log.i("MqttRepository", "announced $base (${hello.ddfHash})")
    }

    /**
     * Where this device's own topics live - the same `schaltli/<clientId>`
     * every board publishes under, with the stable id from DeviceIdentity.
     */
    private fun deviceBase(): String? = announcement?.let { "$TOPIC_PREFIX/${it.deviceId}" }

    /** Empties this phone's retained `deploy`, as a device taking it does (contract §4). */
    fun clearDeployTrigger() {
        val base = deviceBase() ?: return
        client?.send("$base/deploy", "", retain = true)
    }

    /** Reports where a deploy has got to, non-retained, as the contract's §4 says. */
    fun publishDeployStatus(payload: String) {
        val base = deviceBase() ?: return
        client?.send("$base/deploy-status", payload)
    }

    private fun escapeJson(text: String): String =
        text.replace("\\", "\\\\").replace("\"", "\\\"")

    /**
     * (Re)connects to [config] and subscribes to every topic in [topics].
     *
     * Called when the broker changes, and not when the project does - a new
     * project is a different set of topics, which [setTopics] handles on the
     * connection already open. Reconnecting for it cost a deploy: every
     * install changed the project, every project change reconnected, and each
     * reconnection left the one before it retrying in the background under
     * the same client identifier.
     */
    fun connect(config: BrokerConfig, topics: Set<String>) {
        Log.i("MqttRepository", "connect() called: host=${config.host} port=${config.port} topics=$topics")
        disconnect()
        val myGeneration = ++generation
        subscribedTopics = topics
        listening.clear()
        deliveries.values.forEach { it.dispose() }
        deliveries.clear()
        // The broker's values go with the connection; this display's own stay.
        _topicValues.value = _localValues.value
        _askedValues.value = emptyMap()

        val builder = MqttClient.builder()
            .useMqttVersion3()
            // Stable, because the announcement below is retained under it:
            // a fresh id per launch would leave one more retained hello on
            // the broker every time the app started.
            .identifier(announcement?.deviceId ?: "schaltli-android")
            .serverHost(config.host)
            .serverPort(config.port)
            .automaticReconnect()
            .initialDelay(1, TimeUnit.SECONDS)
            .maxDelay(30, TimeUnit.SECONDS)
            .applyAutomaticReconnect()
            .addConnectedListener {
                if (generation != myGeneration) return@addConnectedListener
                resubscribeAll()
                // The clock asks on every connection: a source that answers
                // sets it at once, others within the minute.
                clockSync.askNow()
                // Every reconnection, not just the first: a broker restart
                // loses retained messages, and a phone that announced once
                // an hour ago would then be invisible.
                publishAnnouncement()
            }
            .addDisconnectedListener {
                if (generation != myGeneration) return@addDisconnectedListener
                _connectionState.value = ConnectionState.DISCONNECTED
            }

        val rxClient = builder.buildRx()
        client = rxClient

        _connectionState.value = ConnectionState.CONNECTING
        var connectBuilder = rxClient.connectWith()
        // The other half of the retained status: the broker says "offline"
        // for us when this connection drops, whether or not the app had a
        // chance to say anything itself.
        announcement?.let { hello ->
            connectBuilder = connectBuilder
                .willPublish()
                .topic("$TOPIC_PREFIX/${hello.deviceId}/status")
                .qos(MqttQos.AT_MOST_ONCE)
                .retain(true)
                .payload("offline".toByteArray(StandardCharsets.UTF_8))
                .applyWillPublish()
        }
        if (config.username.isNotBlank()) {
            connectBuilder = connectBuilder
                .simpleAuth()
                .username(config.username)
                .password(config.password.toByteArray(StandardCharsets.UTF_8))
                .applySimpleAuth()
        }
        Log.i("MqttRepository", "connecting")
        connectBuilder.applyConnect().subscribe(
            { Log.i("MqttRepository", "connect ack received") },
            { Log.e("MqttRepository", "connect failed", it) },
        )
    }

    fun disconnect() {
        // Ahead of the disconnect itself, because a client that is retrying
        // rather than connected will not take one, and has to be silenced
        // some other way (see [generation]).
        generation++
        val leaving = client
        val hello = announcement
        if (leaving != null && hello != null && leaving.state.isConnected) {
            // A clean disconnect is not a dropped connection: the broker
            // throws the will away and keeps the retained "online". So the app
            // says "offline" itself before it goes - found on 2026-09-28, when
            // the phone moved to the van's broker and the one at home still
            // showed it online, and a test run waited for it there.
            leaving.send("$TOPIC_PREFIX/${hello.deviceId}/status", "offline", retain = true) {
                leaving.disconnectQuietly()
            }
        } else {
            leaving?.disconnectQuietly()
        }
        client = null
        subscribedTopics = emptySet()
        _connectionState.value = ConnectionState.DISCONNECTED
    }

    /**
     * The topics this project cares about, on the connection already open.
     *
     * What changes between two projects is which values are wanted, not where
     * they come from. Only the difference is sent: subscribing to a filter
     * that is already subscribed registers a second callback for it, and the
     * message then arrives twice - or, after a few projects, a few hundred
     * times, which is what a retained deploy re-delivered on every stacked
     * subscription looks like from the broker.
     */
    fun setTopics(topics: Set<String>) {
        if (topics == subscribedTopics) return
        val added = topics - subscribedTopics
        val removed = subscribedTopics - topics
        subscribedTopics = topics

        // A value nobody asks about any more is not a value this phone knows.
        if (removed.isNotEmpty()) {
            _topicValues.update { it - removed }
            _askedValues.update { it - removed }
        }

        val activeClient = client ?: return
        for (topic in removed) {
            listening.remove(topic)
            deliveries.remove(topic)?.dispose()
            activeClient.unsubscribeWith().topicFilter(topic).applyUnsubscribe()
                .subscribe({}, { Log.w("MqttRepository", "unsubscribe $topic failed", it) })
        }
        for (topic in added) {
            subscribeToValue(activeClient, topic)
        }
    }

    /**
     * Publishes [message] to [topic] verbatim - QoS 0, non-retained, same as
     * the firmware's send-mqtt - but only while connected right now. Returns
     * whether it went out.
     *
     * Not connected, it is dropped and reported on [droppedCommands], the way
     * the firmware's `MqttClient::publish` drops it. Handed to the client
     * instead, a command made while automatic reconnect is retrying does not
     * even return: `send()` waits inside the library until the broker is back
     * - on the UI thread, freezing the app for the whole outage - and then
     * sends it, a pump switched on in the morning arriving in the evening
     * (measured 2026-09-24, see CommandDropTest).
     * That queue was the only place a command could wait (checked
     * 2026-09-24): the van's broker runs beside its Node-RED on the same Pi,
     * with clean sessions and no QoS 0 queueing. A broker elsewhere, or a
     * receiver with a persistent session, would need a look again.
     *
     * The one window left is a connection that drops between this check and
     * the send, a few milliseconds wide.
     */
    /** Whether the project just loaded declares this topic local (§2.9). */
    fun isLocalTopic(topic: String): Boolean = localTopics.isLocal(topic)

    fun publish(topic: String, message: String): Boolean {
        // The device's own value is only read: nothing to do, and nothing dropped.
        if (localTopics.isDevice(topic)) return true
        // A local topic is written here and goes nowhere, connected or not.
        if (localTopics.isLocal(topic)) {
            val name = splitTopicPath(topic).topic
            _localValues.update { it + (name to message) }
            _topicValues.update { it + (name to message) }
            return true
        }
        val activeClient = client
        if (activeClient == null || !activeClient.state.isConnected) {
            _droppedCommands.tryEmit(topic)
            return false
        }
        activeClient.send(topic, message)
        return true
    }

    private val _droppedCommands = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The topic of each command [publish] dropped for want of a connection, for the screen to say so. */
    val droppedCommands: SharedFlow<String> = _droppedCommands.asSharedFlow()

    private fun resubscribeAll() {
        val activeClient = client ?: return
        _connectionState.value = ConnectionState.CONNECTED

        subscribeToDeploy(activeClient)
        subscribeToRequests(activeClient)
        commandDelivery?.dispose()
        commandTopic = null
        subscribeToNaming(activeClient)
        subscribeToClock(activeClient)

        for (topic in subscribedTopics) {
            subscribeToValue(activeClient, topic)
        }
    }

    // schaltli/clock: not retained, every minute and on request (ClockSync).
    private fun subscribeToClock(activeClient: Mqtt3RxClient) {
        val topic = "$TOPIC_PREFIX/clock"
        if (!listening.add(topic)) return
        activeClient.subscribePublishesWith()
            .topicFilter(topic)
            .qos(MqttQos.AT_MOST_ONCE)
            .applySubscribe()
            .subscribe({ publish ->
                clockSync.onMessage(String(publish.payloadAsBytes, StandardCharsets.UTF_8))
            }, { Log.w("MqttRepository", "$topic subscription ended", it) })
    }

    private fun subscribeToValue(activeClient: Mqtt3RxClient, topic: String) {
        if (!listening.add(topic)) return
        deliveries[topic] = activeClient.subscribePublishesWith()
            .topicFilter(topic)
            .qos(MqttQos.AT_MOST_ONCE)
            .applySubscribe()
            .subscribe({ publish ->
                val payload = String(publish.payloadAsBytes, StandardCharsets.UTF_8)
                // Whether this answers what a finger asked, decided before the
                // value is stored.
                // A topic of this display's own is not the broker's to set.
                if (localTopics.isLocal(topic)) return@subscribe
                val answered = answers(topic, payload)
                _topicValues.update { it + (topic to payload) }
                // The installation has spoken about this value: whatever a
                // finger asked of it is answered, and its marker goes.
                if (answered) {
                    awaitUntil.remove(topic)
                    giveUpAt.remove(topic)
                    _askedValues.update { if (it.containsKey(topic)) it - topic else it }
                }
            }, { Log.w("MqttRepository", "subscription to $topic ended", it) })
    }

    // A client still retrying refuses a disconnect; that refusal is no news.
    private fun Mqtt3RxClient.disconnectQuietly() {
        disconnect().subscribe({}, { Log.i("MqttRepository", "disconnect: ${it.message}") })
    }
}

/** How long a level's request waits for the answer to its own value (the designer's lib/asked-value.ts). */
const val LEVEL_AWAIT_MS = 2500L

/** How long a Switch's request waits for any answer (the designer's SWITCH_AWAIT_MS, the firmware's PENDING_TIMEOUT_MS). */
const val SWITCH_AWAIT_MS = 4000L

/** Two level payloads that mean the same number ("40" and "40.0"). */
fun sameLevel(a: String?, b: String?): Boolean {
    if (a == null || b == null) return false
    val x = a.trim().toDoubleOrNull()
    val y = b.trim().toDoubleOrNull()
    if (x == null || y == null) return a.trim() == b.trim()
    return kotlin.math.abs(x - y) <= 0.001
}
