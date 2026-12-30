package com.schaltli.android

import com.schaltli.android.data.NavigatorLayout
import com.schaltli.android.ui.NavigatorMarker
import com.schaltli.android.ui.NavigatorStripView
import com.schaltli.android.ui.navigatorMarkerFor
import com.schaltli.android.ui.navigatorOf
import android.content.pm.ActivityInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import com.schaltli.android.mqtt.ConnectionState
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.background
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.app.Activity
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.schaltli.android.data.BrokerConfigStore
import com.schaltli.android.data.DeviceBattery
import com.schaltli.android.data.LocalTopics
import com.schaltli.android.data.THEME_TOPIC
import com.schaltli.android.data.collectTopicNames
import com.schaltli.android.data.isDarkTheme
import com.schaltli.android.mqtt.BrokerConfig
import com.schaltli.android.mqtt.ButtonActionDispatcher
import com.schaltli.android.ddf.DdfBuilder
import com.schaltli.android.ddf.DeviceIdentity
import com.schaltli.android.test.AppTestInterface
import com.schaltli.android.test.lanAddress
import com.schaltli.android.ddf.NativeScreen
import com.schaltli.android.ui.SetupHold
import com.schaltli.android.ui.objects.parseHexColor
import com.schaltli.android.mqtt.DeployReceiver
import com.schaltli.android.mqtt.MqttRepository
import com.schaltli.android.ui.LocalBundleInstallation
import com.schaltli.android.ui.objects.CameraStats
import com.schaltli.android.ui.objects.LocalPanelAsleep
import com.schaltli.android.ui.ScreenRenderer
import com.schaltli.android.ui.DisplayPage
import com.schaltli.android.ui.MainPage
import com.schaltli.android.ui.MqttPage
import com.schaltli.android.ui.NamePage
import com.schaltli.android.ui.SettingsPalette
import com.schaltli.android.ui.TestPatternPage
import com.schaltli.android.ui.PinPage
import com.schaltli.android.settings.PinPad
import com.schaltli.android.settings.DeviceName
import com.schaltli.android.settings.DeviceStatus
import com.schaltli.android.settings.SettingsUi
import com.schaltli.android.mqtt.probeBroker
import com.schaltli.android.mqtt.readableReason
import com.schaltli.android.ui.FollowingScreens
import com.schaltli.android.ui.PopupOverlay
import com.schaltli.android.data.Screen
import com.schaltli.android.data.ScreenGraph
import com.schaltli.android.data.ScreenGraphProject
import com.schaltli.android.data.ScreenObject
import com.schaltli.android.mqtt.actionOf
import androidx.compose.ui.geometry.Rect
import com.schaltli.android.ui.theme.SchaltliTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

/**
 * Kiosk mode: this is meant to run as an always-on wall display, not a
 * general-purpose app the user navigates away from - so it pins itself to
 * the foreground (Screen Pinning / Lock Task Mode, the standard non-device-
 * owner API - startLockTask() - rather than full Device Owner provisioning,
 * which would change much more about how the phone itself is managed and
 * isn't something to switch on for someone's everyday device without an
 * explicit, separate decision), keeps the screen on, and hides the system
 * bars. Screen Pinning still requires a one-time toggle in
 * Settings > Security > "Screen pinning" on stock Android (or the device
 * simply shows its own "pin this app?" confirmation the first time) - that
 * can't be flipped from app code without Device Owner privileges either.
 */
class MainActivity : ComponentActivity() {
    private lateinit var screenSleep: ScreenSleep

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screenSleep = ScreenSleep(this)
        (application as SchaltliApp).screenSleep = screenSleep
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        HomeApp.skipSwipeLock(this)

        val app = application as SchaltliApp
        setContent {
            SchaltliTheme {
                // Which installation of the bundle everything below is
                // drawing from. Provided here rather than passed down
                // because the composables that need it are leaves - a
                // typeface cache inside a button inside a tab-control - and
                // nothing in between has any business carrying it.
                val installation by app.projectRepository.installation
                    .collectAsStateWithLifecycle()
                CompositionLocalProvider(
                    LocalBundleInstallation provides installation,
                    // A dark panel asks no camera for pictures (CameraView).
                    LocalPanelAsleep provides screenSleep.asleep.value,
                    LocalPanelIdle provides screenSleep.idle.value,
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        SchaltliRoot(app)
                        if (screenSleep.asleep.value) {
                            Box(modifier = Modifier.fillMaxSize().background(Color.Black))
                        }
                    }
                }
            }
        }

        // Not in a debug build. Without Device Owner provisioning Android puts
        // its own "Screen pinned" confirmation on top of the app, and that
        // dialog takes the focus: it swallows every gesture sent to the app,
        // and with the app no longer in front the screen stops being held
        // awake and the phone locks itself. On a wall display that is one tap
        // by the person who installed it; on a development phone it stands
        // between every build and every automated gesture - it blocked the
        // Android HIL suite after each install on 2026-09-21.
        //
        // The kiosk behaviour is a property of the deployed panel, so it
        // belongs in the build that gets deployed.
        //
        // Nor on a phone where Schaltli is the home app: there the Home key
        // already leads back here, and pinning would put Android's confirmation
        // in front of the panel after every restart (HomeApp.kt).
        if (!BuildConfig.DEBUG && !HomeApp.isDefault(this)) startLockTask()

        lifecycleScope.launch {
            BrokerConfigStore(this@MainActivity).displayOffSeconds.collect { screenSleep.setTimeout(it) }
        }
        lifecycleScope.launch {
            BrokerConfigStore(this@MainActivity).idleBrightness.collect { screenSleep.idleLevel = it }
        }
    }

    // Every touch, before any screen sees it: the one that wakes a dark panel
    // is spent on waking it (ScreenSleep.kt).
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (screenSleep.onTouch(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    override fun onPause() {
        super.onPause()
        screenSleep.onPause()
    }

    // The screen coming back on (power key, a charger plugged in) brings the
    // lock screen back with it; put it away again.
    override fun onResume() {
        super.onResume()
        HomeApp.skipSwipeLock(this)
        screenSleep.onResume()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // A system surface (e.g. a permission prompt, or the one-time
        // Screen Pinning confirmation itself) taking focus un-hides the
        // bars - re-hide once this window has it back, the standard
        // pattern for sticky immersive mode.
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}

/**
 * Root screen: import a bundle if none is loaded yet, otherwise render the
 * current screen live over MQTT. A single [currentScreenId] is the one
 * source of truth for navigation (mirrors the firmware's
 * `currentScreenIndex_`), updated by [ButtonActionDispatcher] before
 * anything re-renders on top of it.
 */
@Composable
fun SchaltliRoot(app: SchaltliApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val project by app.projectRepository.project.collectAsStateWithLifecycle()
    val darkProject by app.projectRepository.darkProject.collectAsStateWithLifecycle()
    val brokerConfigStore = remember { BrokerConfigStore(context) }
    val brokerConfig by brokerConfigStore.config.collectAsStateWithLifecycle(initialValue = BrokerConfig(host = ""))
    val displayOffSeconds by brokerConfigStore.displayOffSeconds.collectAsStateWithLifecycle(initialValue = ScreenSleep.DEFAULT_SECONDS)
    val mqttRepository = remember { MqttRepository() }
    // The phone's own name (the designer's docs/2026-12-02-device-name-and-
    // commands.md): null until the store has answered, then the stored one or
    // the default.
    val storedDeviceName by brokerConfigStore.deviceName.collectAsStateWithLifecycle(initialValue = null)
    val deviceName = storedDeviceName?.let { DeviceName.effective(it, DeviceIdentity.deviceId(context)) }
    val currentDeviceName by rememberUpdatedState(deviceName)
    // Whether the name could be saved now: the rules, then the others online.
    fun checkDeviceName(requested: String): DeviceName.Problem {
        val rules = DeviceName.check(requested)
        if (rules != DeviceName.Problem.None) return rules
        val next = DeviceName.effective(requested, DeviceIdentity.deviceId(context))
        if (next != currentDeviceName && mqttRepository.peers?.taken(next) == true) return DeviceName.Problem.Taken
        return DeviceName.Problem.None
    }
    suspend fun saveDeviceName(requested: String) {
        val next = DeviceName.effective(requested, DeviceIdentity.deviceId(context))
        brokerConfigStore.saveDeviceName(if (next == DeviceName.defaultFor(DeviceIdentity.deviceId(context))) "" else next)
    }
    val topicValues by mqttRepository.topicValues.collectAsStateWithLifecycle()
    // The phone's own battery (the designer's docs/2026-12-29-device-battery.md),
    // null until the system has said, or what a test made up in its place.
    var measuredBattery by remember { mutableStateOf<DeviceBattery?>(null) }
    var madeUpBattery by remember { mutableStateOf<DeviceBattery?>(null) }
    DisposableEffect(context) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, intent: android.content.Intent) {
                measuredBattery = batteryOf(intent)
            }
        }
        // Sticky: the state now comes back at once, each change after it.
        val now = context.registerReceiver(receiver, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        measuredBattery = now?.let { batteryOf(it) } ?: DeviceBattery.NONE
        onDispose { context.unregisterReceiver(receiver) }
    }
    LaunchedEffect(measuredBattery, madeUpBattery) {
        mqttRepository.setDeviceValues((madeUpBattery ?: measuredBattery ?: DeviceBattery.NONE).values)
    }
    // What a finger asked of a value: a settable level draws it as its marker
    // until the installation answers (the designer's
    // docs/2026-09-17-settable-level.md, decision 6c).
    val askedValues by mqttRepository.askedValues.collectAsStateWithLifecycle()
    // When a dragged level last went out (onSetLevel below), for the 100 ms.
    val levelPublishedAt = remember { longArrayOf(0L) }

    // Light or dark, for the whole installation (the designer's
    // docs/2026-09-26-device-switch.md). Always subscribed, beside whatever
    // the project reads - see wantedTopics - and read from the same values
    // every other topic lands in.
    val themeDark = isDarkTheme(topicValues[THEME_TOPIC])

    // The topics this phone subscribes to: the project's, and always the
    // theme. In the set rather than subscribed on its own, so that a project
    // which reads the theme itself (a Theme switch on a screen) shares the
    // one subscription, and a project that stops reading it cannot take the
    // subscription away with it.
    // Never a local topic (device contract §2.9): this display keeps those.
    fun wantedTopics(): Set<String> {
        val local = LocalTopics(project?.topics.orEmpty())
        return (project?.collectTopicNames() ?: emptySet()).filterNot { local.isLocal(it) }.toSet() + THEME_TOPIC
    }

    // Which way up this is, decided by the project and not by the way the
    // phone happens to be lying. Without this the activity follows the
    // sensor: a project drawn for 360x679 was turned on its side the moment
    // the phone was tipped over, and drawn into a screen of the other shape.
    //
    // A panel is mounted, not held, so there is nothing to follow. Every
    // device works this way - the project carries a rotation, the DDF's
    // `allowedRotations` says which ones this device may be mounted in, and a
    // board applies it to its own panel. This is that, for a device whose
    // panel is turned by the operating system instead.
    //
    // Read from the project's rotation rather than from whether it is wider
    // than it is tall, because a half turn leaves those numbers alone.
    val activity = context as? android.app.Activity
    //
    // Without a project there is nothing to say which way up the panel hangs,
    // so the welcome screen (and the settings reached from it) follows the
    // phone instead of forcing portrait on a phone that lies on its side.
    //
    // The turn is from the device's own native position, which is portrait
    // on a phone and landscape on most tablets (NativeScreen).
    val orientationConfig = LocalConfiguration.current
    val naturalLandscape = NativeScreen.isNaturalLandscape(
        orientationConfig.screenWidthDp,
        orientationConfig.screenHeightDp,
        (context.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.rotation,
    )
    LaunchedEffect(activity, project == null, project?.rotation, naturalLandscape) {
        activity?.requestedOrientation = if (project == null) ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        else NativeScreen.requestedOrientation(project?.rotation ?: 0, naturalLandscape)
    }

    var currentScreenId by remember { mutableStateOf<String?>(null) }
    // The device settings' page open over the project (the designer's
    // docs/2026-11-18-device-settings.md): "main", "mqtt", "display",
    // "test-pattern", or null for none. With no project the main page shows
    // whatever this says.
    var settingsPage by remember { mutableStateOf<String?>(null) }
    // «On wake» (kept as the start screen was), «Then» and «Idle brightness»
    // (the designer's docs/2026-12-06-night-screen.md).
    val startScreenId by brokerConfigStore.startScreenId.collectAsStateWithLifecycle(initialValue = "")
    val nightScreenId by brokerConfigStore.nightScreenId.collectAsStateWithLifecycle(initialValue = "")
    val idleBrightness by brokerConfigStore.idleBrightness.collectAsStateWithLifecycle(initialValue = DeviceStatus.DEFAULT_IDLE_BRIGHTNESS)
    // The popup open over the current screen (the designer's
    // docs/device-contract.md §2.5), by id; the app's own state, never on MQTT.
    var openPopupId by remember { mutableStateOf<String?>(null) }
    // How far the navigator is scrolled; -1: as far as shows the open entry.
    var navigatorScroll by remember { mutableStateOf(-1) }
    // The pull tabs' nudge (§2.10): towards the middle and back once every
    // 5 s. Declared here, run below once the test interface is known: while
    // it runs the tabs stand still at rest, so a snapshot never catches one
    // half way.
    var pullTabNudge by remember { mutableStateOf(0) }
    // The last swipe a screen named and what it was bound to, for the debug route.
    var lastSwipe by remember { mutableStateOf("") }
    // The navigator's marker gliding with a swipe (the designer's #59), and
    // the frames it settled in after the last lift, for the debug route.
    var navigatorMarker by remember { mutableStateOf<NavigatorMarker?>(null) }
    var markerFrames by remember { mutableStateOf(0) }
    val markerScope = rememberCoroutineScope()
    var importError by remember { mutableStateOf<String?>(null) }

    // A freshly-loaded (or just-installed) project always starts on its first
    // screen.
    //
    // Keyed on the installation as well as the project, because the project
    // alone cannot say that one happened: a StateFlow drops a value equal to
    // the one it holds, so installing a bundle whose project.json is
    // unchanged emits nothing and this never ran. Installing the same
    // project again then left whatever screen had been swiped to on the
    // glass, which is not what "install this project" means - found by the
    // HIL suite on 2026-09-21, which installs the fixture to get back to a
    // known screen and was measured against the wrong one for its trouble.
    LaunchedEffect(project, LocalBundleInstallation.current) {
        // The first screen of the main row (§2.10; before it, the first
        // screen that is not hidden, which is what an older export's row is).
        // «On wake» if this project has it (decision 3), read from the store
        // rather than the state above, which may not have arrived yet.
        val wake = brokerConfigStore.startScreenId.first()
        currentScreenId = project?.let { p ->
            if (wake.isNotEmpty() && p.screens.any { it.id == wake }) wake else ScreenGraphProject.startScreenId(p)
        }
        openPopupId = null
        navigatorScroll = -1
    }

    // This phone's own Device Description File: built from the screen it
    // actually has, named by its hash in the retained MQTT hello and handed
    // over the broker when the designer asks (ddf/get, device contract §4;
    // until 2026-10-14 served over HTTP on port 8080). Rebuilt whenever the
    // room changes - a rotation, a fold opening - so the announced hash and
    // the bytes handed over cannot disagree.
    val configuration = LocalConfiguration.current
    LaunchedEffect(mqttRepository) {
        mqttRepository.recoveryCopy = { app.projectRepository.recoveryBundle() }
    }

    // The display's own position, which is not the same question as the
    // configuration's size: the size says what there is room for right now,
    // this says whether "right now" is the way up the device was built.
    val displayRotation = (
        context.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
        ).defaultDisplay.rotation

    // The network the phone is on, counted: every change of it - another
    // WiFi, a new address - announces the phone again with the address it
    // has now. Until 2026-10-10 the address was taken once, at start: a phone
    // that moved from the home WiFi to the van's kept announcing the home
    // one, and the designer could not fetch its description
    // (schaltli-android#6).
    var networkChanges by remember { mutableStateOf(0) }
    DisposableEffect(context) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val main = Handler(Looper.getMainLooper())
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { android.util.Log.i("SchaltliRoot", "network available"); main.post { networkChanges++ } }
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) { main.post { networkChanges++ } }
            override fun onLost(network: Network) { main.post { networkChanges++ } }
        }
        // Any network, not just WiFi: an Android head unit or a tablet in
        // the van sits on a cable or a USB adapter, and until 2026-10-14 it
        // never heard its network come (schaltli-designer#70). Without the
        // internet capability too - the van's own network has no internet.
        val request = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        connectivity?.registerNetworkCallback(request, callback)
        onDispose { connectivity?.unregisterNetworkCallback(callback) }
    }
    var ddfHash by remember { mutableStateOf<String?>(null) }

    // Whether there is a battery, not how full it is: that is no new description.
    val hasBattery = measuredBattery?.let { it.percent != null }
    LaunchedEffect(configuration.screenWidthDp, configuration.screenHeightDp, displayRotation, hasBattery) {
        if (hasBattery == null) return@LaunchedEffect
        val roboto = context.assets.open("Roboto.ttf").use { it.readBytes() }
        // Announced in the device's native orientation, always. A project's
        // rotation is applied on top of this by whoever reads it, so
        // announcing a screen already turned would have it turned twice.
        val native = NativeScreen.resolve(
            context = context,
            widthDp = configuration.screenWidthDp,
            heightDp = configuration.screenHeightDp,
            rotation = displayRotation,
        )
        val ddf = DdfBuilder.build(
            deviceId = DeviceIdentity.deviceId(context),
            deviceName = DeviceIdentity.deviceName(context),
            widthDp = native.widthDp,
            heightDp = native.heightDp,
            robotoTtf = roboto,
            hasBattery = hasBattery,
        )
        mqttRepository.description = { ddf.bytes }
        ddfHash = ddf.hash
    }
    // Announced with the address the phone has right now: again on every
    // network change, as well as for a new description.
    LaunchedEffect(ddfHash, networkChanges, deviceName, project?.name, project?.exportedAt) {
        val hash = ddfHash ?: return@LaunchedEffect
        val name = deviceName ?: return@LaunchedEffect
        android.util.Log.i("SchaltliRoot", "announcing $hash (network change $networkChanges)")
        mqttRepository.setAnnouncement(
            MqttRepository.Announcement(
                deviceId = DeviceIdentity.deviceId(context),
                model = DeviceIdentity.deviceName(context),
                name = name,
                appVersion = BuildConfig.VERSION_NAME,
                ddfHash = hash,
                projectName = project?.name,
                projectExportedAt = project?.exportedAt,
            ),
        )
        // The display's state under the (new) name, retained.
        app.screenSleep?.let { sleep ->
            mqttRepository.publishDisplayState(name, DeviceName.displayState(!sleep.asleep.value, sleep.level, true, sleep.idle.value))
        }
    }

    // name/set, the commands, and the display state on every change.
    DisposableEffect(Unit) {
        mqttRepository.onNameSet = { requestId, requested ->
            scope.launch {
                val problem = checkDeviceName(requested)
                if (problem != DeviceName.Problem.None) {
                    mqttRepository.publishNameResult(requestId, false, "", problem.reason)
                } else {
                    mqttRepository.publishNameResult(requestId, true, DeviceName.effective(requested, DeviceIdentity.deviceId(context)), "")
                    saveDeviceName(requested)
                }
            }
        }
        mqttRepository.onCommand = { command, toAll ->
            val sleep = app.screenSleep
            when (command) {
                DeviceName.Command.Restart ->
                    if (toAll) android.util.Log.i("SchaltliRoot", "restart to all ignored")
                    else (context as? Activity)?.let { activity -> activity.runOnUiThread { restartApp(activity) { mqttRepository.disconnect() } } }
                DeviceName.Command.DisplayOn -> sleep?.wakeNow()
                DeviceName.Command.DisplayOff -> sleep?.sleepNow()
                is DeviceName.Command.Dim -> if (command.level == 0) sleep?.sleepNow() else sleep?.dim(command.level)
                DeviceName.Command.Idle -> sleep?.idleNow()
                else -> {}
            }
        }
        app.screenSleep?.onStateChanged = { lit, level, idle ->
            currentDeviceName?.let { mqttRepository.publishDisplayState(it, DeviceName.displayState(lit, level, true, idle)) }
        }
        onDispose {
            mqttRepository.onNameSet = null
            mqttRepository.onCommand = null
            app.screenSleep?.onStateChanged = null
        }
    }

    // The test interface (test/AppTestInterface.kt): open only while it is
    // switched on, with its password, and said on the broker where it
    // answers - again on every network change, since that is its address.
    val testPassword by brokerConfigStore.testInterfacePassword.collectAsStateWithLifecycle(initialValue = null)
    var testInterfaceRunning by remember { mutableStateOf(false) }
    DisposableEffect(testPassword) {
        val password = testPassword
        val server = password?.let {
            AppTestInterface(
                activity = context as Activity,
                password = it,
                clock = { set -> mqttRepository.clockSync.debug(set) },
                setBattery = { madeUpBattery = it },
                debug = {
                    val view = (context as Activity).window.decorView
                    mapOf(
                        "deviceId" to DeviceIdentity.deviceId(context),
                        "appVersion" to BuildConfig.VERSION_NAME,
                        "width" to view.width,
                        "height" to view.height,
                        "density" to context.resources.displayMetrics.density,
                        "broker" to mapOf("host" to brokerConfig.host, "port" to brokerConfig.port),
                        "displayOffSeconds" to displayOffSeconds,
                        "connected" to (mqttRepository.connectionState.value == ConnectionState.CONNECTED),
                        // What the window asks of the backlight: -1 the
                        // system's own, 0 off - ScreenSleep's dark.
                        "screenBrightness" to (context as Activity).window.attributes.screenBrightness,
                        // Where the app is, and what the last swipe named did -
                        // for a test that walks the screen graph (§2.10).
                        "screen" to currentScreenId,
                        "lastSwipe" to lastSwipe,
                        "markerFrames" to markerFrames,
                        // A Camera's requests and pictures, never its URL or password.
                        "camera" to CameraStats.report(),
                        // The device settings: the page open and its items,
                        // where they lie - what a board's hil-ui says.
                        "settings" to SettingsUi.report(),
                        "startScreenId" to startScreenId,
                        // hil/android/battery.js in the designer.
                        "battery" to mapOf(
                            "percent" to measuredBattery?.percent,
                            "charging" to measuredBattery?.charging,
                            "madeUp" to (madeUpBattery != null),
                            "topics" to mqttRepository.deviceTopicValues(),
                        ),
                        // The night screen (hil/android/night-screen.js).
                        "nightScreenId" to nightScreenId,
                        "idleBrightness" to idleBrightness,
                        "idleState" to when {
                            app.screenSleep?.idle?.value == true -> "night"
                            app.screenSleep?.asleep?.value == true -> "dark"
                            else -> "awake"
                        },
                    )
                },
                forget = {
                    scope.launch {
                        brokerConfigStore.forgetBroker()
                        app.projectRepository.forget()
                        settingsPage = null
                    }
                },
                saveDisplayOff = { seconds -> scope.launch { brokerConfigStore.saveDisplayOffSeconds(seconds) } },
                saveDisplay = { key, value ->
                    scope.launch {
                        when (key) {
                            "idleScreenId" -> brokerConfigStore.saveStartScreenId(value)
                            "nightScreenId" -> brokerConfigStore.saveNightScreenId(value)
                            "idleBrightness" -> value.toIntOrNull()?.let { brokerConfigStore.saveIdleBrightness(it) }
                        }
                    }
                },
                saveBroker = { host, port, username, pw ->
                    scope.launch { brokerConfigStore.save(BrokerConfig(host = host, port = port, username = username, password = pw)) }
                },
                beforeRestart = { mqttRepository.disconnect() },
            )
        }
        testInterfaceRunning = server?.start() == true
        onDispose {
            server?.stop()
            testInterfaceRunning = false
        }
    }
    LaunchedEffect(testInterfaceRunning) {
        pullTabNudge = 0
        if (testInterfaceRunning) return@LaunchedEffect
        val start = System.currentTimeMillis()
        while (true) {
            pullTabNudge = ScreenGraph.nudgeAt(System.currentTimeMillis() - start)
            delay(33)
        }
    }
    LaunchedEffect(testInterfaceRunning, networkChanges, ddfHash) {
        mqttRepository.setTestInterfaceUrl(
            if (testInterfaceRunning) lanAddress(context)?.let { "http://$it:${AppTestInterface.PORT}" } else null,
        )
    }

    // A project pushed from the designer, rather than picked as a file: it
    // lands in the repository the same way, so the screen simply becomes the
    // new one (docs/2026-09-21-android-self-announce.md).
    val deployReceiver = remember(mqttRepository) {
        DeployReceiver(
            install = { bytes -> app.projectRepository.importBytes(bytes) },
            publishStatus = { mqttRepository.publishDeployStatus(it) },
            clearTrigger = { mqttRepository.clearDeployTrigger() },
            scope = scope,
        )
    }
    LaunchedEffect(deployReceiver) {
        mqttRepository.onDeploy = { payload -> deployReceiver.onDeploy(payload) }
    }

    // Connect when the broker changes, and only then.
    //
    // A broker alone is enough: with no project there is nothing to
    // subscribe to, but the announcement still has to go out - a phone the
    // designer has never seen is exactly the one that has no project yet.
    //
    // The project used to be a key here too, so every install reconnected.
    // That is how a deploy came to stall at whatever percentage it had
    // reached: each reconnection left the one before it retrying under this
    // phone's own client identifier, the two took the connection from each
    // other about once a second, and the progress the app was publishing went
    // out on whichever one was dying. What a new project actually needs is a
    // different set of subscriptions, which is the effect below.
    LaunchedEffect(brokerConfig) {
        android.util.Log.i("SchaltliRoot", "broker changed: host=${brokerConfig.host}")
        if (brokerConfig.host.isNotBlank()) {
            mqttRepository.connect(brokerConfig, wantedTopics())
        } else {
            mqttRepository.disconnect()
        }
    }

    LaunchedEffect(project) {
        mqttRepository.setTopics(wantedTopics())
    }

    // Every local topic at its initial value again, at start and after every
    // install - keyed on the installation too, since installing an unchanged
    // project.json changes no project (see the first-screen effect below).
    LaunchedEffect(project, LocalBundleInstallation.current) {
        mqttRepository.setLocalTopics(LocalTopics(project?.topics.orEmpty()))
    }

    // A project made for another phone loads, and says so (ProjectRepository,
    // schaltli-android#3).
    LaunchedEffect(app.projectRepository) {
        app.projectRepository.notices.collect { notice ->
            Toast.makeText(context, notice, Toast.LENGTH_LONG).show()
        }
    }
    val connection by mqttRepository.connectionState.collectAsStateWithLifecycle()

    // «Then» a screen this project has: the night screen is possible.
    // Read here, in the composition, so a new choice composes again and
    // reaches the lambda; read inside SideEffect it would not.
    val nightPossible = nightScreenId.isNotEmpty() && project?.screens?.any { it.id == nightScreenId } == true
    SideEffect { app.screenSleep?.hasNightScreen = { nightPossible } }

    // Going idle - dark or the night screen - and waking (the designer's
    // docs/2026-12-06-night-screen.md): the settings close without saving
    // what is not saved yet (the spec's edge cases); the night screen shows
    // «Then»; a wake goes to «On wake», or from the night screen back to the
    // screen shown before («Last screen»). Dark leaves the screen as it is.
    val asleep = LocalPanelAsleep.current
    val idle = LocalPanelIdle.current
    var beforeIdle by remember { mutableStateOf<String?>(null) }
    var wasAwake by remember { mutableStateOf(true) }
    LaunchedEffect(asleep, idle) {
        val awake = !asleep && !idle
        val has = { id: String? -> id != null && id.isNotEmpty() && project?.screens?.any { it.id == id } == true }
        if (!awake) {
            settingsPage = null
            if (wasAwake) beforeIdle = currentScreenId
            if (idle && has(nightScreenId)) {
                currentScreenId = nightScreenId
                openPopupId = null
            }
        } else if (!wasAwake) {
            // «Last screen»: back to the screen before only from the night
            // screen; dark leaves the screen as it is, a switch meanwhile included.
            val onNight = nightScreenId.isNotEmpty() && currentScreenId == nightScreenId
            val target = if (has(startScreenId)) startScreenId else if (onNight) beforeIdle else currentScreenId
            if (has(target) && target != currentScreenId) {
                currentScreenId = target
                openPopupId = null
            }
        }
        wasAwake = awake
    }

    // A command tapped while the broker is away is dropped, not saved for
    // later (MqttRepository.publish), and a tap that silently does nothing
    // reads as a broken button. One toast at a time: a second tap replaces
    // the first rather than queueing behind it.
    LaunchedEffect(mqttRepository) {
        var shown: Toast? = null
        mqttRepository.droppedCommands.collect {
            shown?.cancel()
            shown = Toast.makeText(context, "Not connected - nothing was sent", Toast.LENGTH_SHORT).also { it.show() }
        }
    }

    // A set level publishes its command and remembers what was asked, so the
    // marker shows it at once instead of waiting for the installation's
    // answer. While the finger moves, at most every 100 ms - as the boards
    // publish - and always on the lift; what it asks is held until the answer
    // to the lift's value. The same for a screen and a popup. What goes out
    // is the payload its write format made of the value (null: nothing).
    val setLevel: (String, String, String, String?, Boolean) -> Unit = { markerTopic, writeTopic, value, payload, final ->
        mqttRepository.noteAsked(markerTopic, value, awaitAnswer = final, stillHolding = !final)
        val now = android.os.SystemClock.uptimeMillis()
        if (final || now - levelPublishedAt[0] >= 100) {
            levelPublishedAt[0] = now
            if (payload != null) mqttRepository.publish(writeTopic, payload)
        }
    }
    // A Switch publishes through the action dispatcher like a button does, so
    // only the remembering is left for it here.
    val asked: (String, String) -> Unit = { readTopic, readValue -> mqttRepository.noteAsked(readTopic, readValue) }

    // Into the settings, by the project's button or the hold: through the
    // PIN pad where the project has a PIN (decision 8). The pad is kept while
    // the app runs, so closing it gives no three more tries.
    val pinPad = remember { PinPad() }
    fun openSettings() {
        settingsPage = if (project?.settingsPin.isNullOrEmpty()) "main" else "pin"
    }

    val dispatcher = remember(mqttRepository) {
        ButtonActionDispatcher(
            mqttRepository = mqttRepository,
            onNavigate = { screenId ->
                currentScreenId = screenId
                // Another screen closes an open popup, wherever the change came from.
                openPopupId = null
            },
            // This platform declares no device action since its screen menu
            // went with the screen graph (§2.10): an older project's
            // "showScreenMenu", like any unknown id, is ignored.
            onDeviceAction = { },
            onOpenPopup = { popupId -> openPopupId = popupId },
            onClosePopup = { openPopupId = null },
            onOpenDeviceSettings = { openSettings() },
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // The dark project while the installation says dark. The effects above
        // stay keyed on the light [project] on purpose: a theme flip must not
        // send the panel back to its first screen, resubscribe or turn it.
        // The screen shown is kept by id, which both variants share.
        val activeProject = if (themeDark) darkProject ?: project else project
        // The device settings in the installation's light or dark, as the
        // boards draw theirs.
        val palette = if (themeDark) SettingsPalette.dark else SettingsPalette.light
        val mqttLine = DeviceStatus.mqttLine(brokerConfig.host, brokerConfig.port, connection)
        // With no project the main page is what there is (decision 5): the
        // settings are the way in, and a fresh install shows them.
        val page = settingsPage ?: if (activeProject == null) "main" else null
        when (page) {
            "main" -> MainPage(
                p = palette,
                hasProject = activeProject != null,
                deviceName = deviceName ?: DeviceName.defaultFor(DeviceIdentity.deviceId(context)),
                nameTaken = { deviceName?.let { mqttRepository.peers?.taken(it) } == true },
                onName = { settingsPage = "name" },
                version = BuildConfig.VERSION_NAME,
                mqtt = mqttLine,
                testInterfaceOn = testPassword != null,
                importError = importError,
                onMqtt = { settingsPage = "mqtt" },
                onDisplay = { settingsPage = "display" },
                onTestPattern = { settingsPage = "test-pattern" },
                // Off is harmless, so it asks nothing (decision 15); on again
                // only over the cable.
                onTestInterfaceOff = { scope.launch { brokerConfigStore.saveTestInterface(false, "") } },
                onBundleSelected = { uri ->
                    scope.launch {
                        app.projectRepository.importBundle(uri)
                            .onSuccess { importError = null; settingsPage = null }
                            .onFailure { importError = it.message ?: "Import failed" }
                    }
                },
                onRestart = { restartApp(context as Activity) { mqttRepository.disconnect() } },
                onClose = { settingsPage = null },
            )
            "mqtt" -> MqttPage(
                p = palette,
                initial = brokerConfig,
                status = mqttLine,
                // Connected first, saved only then: a broker that does not
                // answer leaves the old one (decision 3). No broker at all is
                // taken as it is.
                onSave = { config ->
                    if (config.host.isBlank()) {
                        brokerConfigStore.save(config)
                        settingsPage = "main"
                        null
                    } else {
                        probeBroker(config).fold(
                            onSuccess = {
                                brokerConfigStore.save(config)
                                settingsPage = "main"
                                null
                            },
                            onFailure = { "Could not connect to ${config.host}:${config.port}: ${it.readableReason()}. The old broker is kept." },
                        )
                    }
                },
                onBack = { settingsPage = "main" },
            )
            "display" -> DisplayPage(
                p = palette,
                displayOffSeconds = displayOffSeconds,
                screens = project?.screens?.map { it.id to it.name },
                startScreenId = startScreenId,
                nightScreenId = nightScreenId,
                idleBrightness = idleBrightness,
                isHomeApp = HomeApp.isDefault(context),
                onDisplayOff = { seconds -> scope.launch { brokerConfigStore.saveDisplayOffSeconds(seconds) } },
                onStartScreen = { id -> scope.launch { brokerConfigStore.saveStartScreenId(id) } },
                onNightScreen = { id -> scope.launch { brokerConfigStore.saveNightScreenId(id) } },
                onIdleBrightness = { percent -> scope.launch { brokerConfigStore.saveIdleBrightness(percent) } },
                onChooseHomeApp = { HomeApp.openChooser(context as Activity) },
                onBack = { settingsPage = "main" },
            )
            "test-pattern" -> TestPatternPage(onBack = { settingsPage = "main" })
            "name" -> NamePage(
                p = palette,
                initial = deviceName ?: "",
                onSave = { requested ->
                    val problem = checkDeviceName(requested)
                    if (problem == DeviceName.Problem.None) {
                        saveDeviceName(requested)
                        settingsPage = "main"
                        null
                    } else {
                        problem.reason
                    }
                },
                onBack = { settingsPage = "main" },
            )
            "pin" -> PinPage(
                p = palette,
                pad = pinPad,
                pin = project?.settingsPin.orEmpty(),
                onAccepted = { settingsPage = "main" },
                onCancel = { settingsPage = null },
            )
            else -> if (activeProject != null) {
                val screen = activeProject.screens.find { it.id == currentScreenId } ?: activeProject.screens.first()
                // After a screen change the navigator scrolls as far as shows
                // the new entry - once a finger has scrolled it (§2.7).
                LaunchedEffect(screen.id) {
                    if (navigatorScroll >= 0) {
                        navigatorOf(activeProject, screen)?.let { (nav, layout) ->
                            val active = nav.entries.indexOfFirst { it.screenId == screen.id }
                            if (active >= 0) navigatorScroll = NavigatorLayout.scrollToShow(layout, active, navigatorScroll)
                        }
                    }
                }
                // The window under everything takes the screen's own colour.
                //
                // A phone is taller than the area it gives an app: the
                // hidden status bar and the gesture bar leave 43 and 25
                // units of window that no project covers, and they were
                // showing the app's own light theme - two white stripes
                // around a dark design (measured on the P20, 2026-09-22).
                // Nothing about the drawn screen changes, so the DDF still
                // announces the same size and no project moves; only what
                // surrounds it does.
                val activity = LocalContext.current as? Activity
                val surround = screen.backgroundColor?.let(::parseHexColor) ?: Color.White
                LaunchedEffect(activity, surround) {
                    activity?.window?.setBackgroundDrawable(ColorDrawable(surround.toArgb()))
                }
                // A swipe is looked up in this screen's own buttonActions and
                // then dispatched like any other bound button - the app has
                // no built-in idea that swiping left means "next". Which
                // gestures do anything, and what, is the project's decision,
                // made in the designer's Swipe Navigation panel.
                //
                // Where the binding does lead to another screen, the picture
                // travels under the finger while the gesture is being made,
                // and the same dispatch happens when it is let go.
                // The hold only in a project with no button for the settings
                // (decision 7): one that has one is the way in, and holding
                // a slider long stays just that.
                val holdOpens = remember(activeProject) { !ButtonActionDispatcher.opensDeviceSettings(activeProject) }
                SetupHold(enabled = holdOpens, onEnterSetup = { openSettings() }) {
                FollowingScreens(
                    screen = screen,
                    // Only where the swipe leads to the neighbour it pulls in -
                    // where the pull tab stands (§2.10); anything else, a wrap
                    // from the row's last page among it, is the release's.
                    followTargetFor = { buttonId ->
                        val side = ScreenGraph.sideOfSwipe(buttonId)
                        if (side == null || !ScreenGraphProject.swipeLeadsToNeighbour(activeProject, screen, buttonId)) null
                        else ScreenGraphProject.neighbourId(activeProject, screen, side)
                            ?.let { targetId -> activeProject.screens.find { it.id == targetId } }
                    },
                    onSwipe = { buttonId ->
                        val action = screen.buttonActions[buttonId]
                        lastSwipe = "$buttonId on ${screen.id}: ${action?.type ?: "unbound"}"
                        action?.let { dispatcher.dispatch(it, activeProject, screen.id) }
                    },
                    modifier = Modifier.fillMaxSize(),
                    onFollow = { target, travel, span ->
                        navigatorMarker = navigatorMarkerFor(activeProject, screen, target, navigatorScroll, travel, span)
                    },
                    // Once the finger lifts the marker settles on the entry
                    // arrived at, or back on its own, a little past it and
                    // back (NavigatorLayout.markerSettle), on its own clock.
                    onFollowEnd = { committed ->
                        val start = navigatorMarker
                        val layout = navigatorOf(activeProject, screen)?.second
                        if (start != null && layout != null) {
                            val end = if (committed) (start.to - start.from) * layout.entryLength else 0
                            markerScope.launch {
                                val begin = System.currentTimeMillis()
                                var frames = 0
                                while (true) {
                                    val elapsed = System.currentTimeMillis() - begin
                                    if (navigatorMarker?.from != start.from) break
                                    navigatorMarker = start.copy(offset = NavigatorLayout.markerSettle(start.offset, end, elapsed))
                                    frames++
                                    if (elapsed >= NavigatorLayout.MARKER_SETTLE_MS) break
                                    withFrameMillis { }
                                }
                                markerFrames = frames
                                navigatorMarker = null
                            }
                        }
                    },
                    overlay = {
                        NavigatorStripView(
                            project = activeProject,
                            screen = screen,
                            scroll = navigatorScroll,
                            topicValues = topicValues,
                            assetFileOf = { path -> app.projectRepository.assetFile(path) },
                            onScroll = { navigatorScroll = it },
                            onNavigate = { id -> currentScreenId = id; openPopupId = null },
                            // The bridge answers on THEME_TOPIC, which redraws.
                            onThemeSwitch = {
                                mqttRepository.publish("schaltli/cmnd/theme", if (isDarkTheme(topicValues[THEME_TOPIC])) "light" else "dark")
                            },
                            marker = navigatorMarker,
                        )
                    },
                ) { drawn ->
                    ScreenRenderer(
                        screen = drawn,
                        project = activeProject,
                        topicValues = topicValues,
                        askedValues = askedValues,
                        assetFileOf = { path -> app.projectRepository.assetFile(path) },
                        onAction = { action -> dispatcher.dispatch(action, activeProject, drawn.id) },
                        onSetLevel = setLevel,
                        onAsked = asked,
                        pullTabNudge = pullTabNudge,
                    )
                }
                }
                // A popup over the screen. Taking every touch while it is
                // open, it also keeps the swipes above from paging.
                val popup = openPopupId?.let { id -> activeProject.popups.find { it.id == id } }
                val fence = activeProject.popupFence
                if (popup != null && fence != null) {
                    PopupOverlay(
                        popup = popup,
                        project = activeProject,
                        fence = fence,
                        origin = popupOriginOn(screen, popup.id),
                        onClose = { openPopupId = null },
                    ) { clip ->
                        ScreenRenderer(
                            screen = popup,
                            project = activeProject,
                            topicValues = topicValues,
                            askedValues = askedValues,
                            assetFileOf = { path -> app.projectRepository.assetFile(path) },
                            onAction = { action -> dispatcher.dispatch(action, activeProject, popup.id) },
                            onSetLevel = setLevel,
                            onAsked = asked,
                            backgroundClip = clip,
                        )
                    }
                }
            }
        }

    }
}

/**
 * Where the button opening [popupId] is on [screen], in project units - the
 * popup zooms out of it. The first such button, at any depth; null when none
 * is there (a swipe, or a button inside a panel not showing).
 */
private fun popupOriginOn(screen: Screen, popupId: String): Rect? {
    fun walk(objects: List<ScreenObject>, dx: Double, dy: Double): Rect? {
        for (obj in objects) {
            val action = obj.actionOf()
            if (obj.type == "button" && action?.type == "open-popup" && action.targetScreenId == popupId) {
                return Rect((dx + obj.x).toFloat(), (dy + obj.y).toFloat(), (dx + obj.x + obj.width).toFloat(), (dy + obj.y + obj.height).toFloat())
            }
            if (obj.children.isNotEmpty()) walk(obj.children, dx + obj.x, dy + obj.y)?.let { return it }
        }
        return null
    }
    return walk(screen.objects, 0.0, 0.0)
}

private fun batteryOf(intent: android.content.Intent) = DeviceBattery.of(
    present = intent.getBooleanExtra(android.os.BatteryManager.EXTRA_PRESENT, false),
    level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1),
    scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1),
    status = intent.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1),
)
