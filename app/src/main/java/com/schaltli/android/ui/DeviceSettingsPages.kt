package com.schaltli.android.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.schaltli.android.mqtt.BrokerConfig
import com.schaltli.android.settings.DeviceName
import com.schaltli.android.settings.DeviceStatus
import com.schaltli.android.settings.DeviceStatus.Line
import com.schaltli.android.settings.DeviceStatus.Network
import com.schaltli.android.settings.DeviceStatus.Tone
import com.schaltli.android.settings.SettingsUi
import com.schaltli.android.test.lanAddress
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * The device settings in the app (the designer's
 * docs/2026-11-18-device-settings.md decisions 2 and 14; tasks/device-
 * settings-todo.md A1): the boards' main page, MQTT and Display pages and
 * test pattern, in the boards' words and colours, drawn with Compose.
 *
 * In place of the import screen and the old settings form: a phone with no
 * project shows the main page, and the setup hold opens it over a project.
 */

/** The boards' palettes (firmware src/settings/PanelPainter.h), light and dark. */
data class SettingsPalette(
    val background: Color,
    val text: Color,
    val muted: Color,
    val good: Color,
    val alarm: Color,
    val line: Color,
    val buttonFill: Color,
    val accent: Color,
    val onAccent: Color,
    val alarmFill: Color,
) {
    fun of(tone: Tone): Color = when (tone) {
        Tone.Muted -> muted
        Tone.Good -> good
        Tone.Alarm -> alarm
        Tone.Normal -> text
    }

    companion object {
        val light = SettingsPalette(
            Color(0xFFFFFFFF), Color(0xFF212021), Color(0xFF6B696B), Color(0xFF00B200), Color(0xFFCE0000),
            Color(0xFFD6D3D6), Color(0xFFE7E7E7), Color(0xFF3165FF), Color(0xFFFFFFFF), Color(0xFFFFCFCE),
        )
        val dark = SettingsPalette(
            Color(0xFF080808), Color(0xFFE7EBE7), Color(0xFF9C9E9C), Color(0xFF42FF42), Color(0xFFFF5152),
            Color(0xFF313031), Color(0xFF292829), Color(0xFF5AA2FF), Color(0xFF000000), Color(0xFF420000),
        )
    }
}

// The colour frame round all four edges (decision 2), as the boards draw it.
private val frameBars = listOf(
    Color(0xFFFF0000), Color(0xFF00FF00), Color(0xFF0000FF), Color(0xFFFFFF00),
    Color(0xFF00FFFF), Color(0xFFFF00FF), Color(0xFFFFFFFF), Color(0xFF000000),
)

private fun frameBand(w: Float, h: Float): Float = maxOf(4f, minOf(w, h) / 60f)

private fun Modifier.colourFrame(): Modifier = drawBehind {
    val band = frameBand(size.width, size.height)
    val seg = band * 6
    var i = 0
    var x = 0f
    while (x < size.width) {
        val sw = minOf(seg, size.width - x)
        drawRect(frameBars[i % 8], Offset(x, 0f), Size(sw, band))
        drawRect(frameBars[(i + 4) % 8], Offset(size.width - x - sw, size.height - band), Size(sw, band))
        x += seg
        i++
    }
    i = 0
    var y = 0f
    while (y < size.height) {
        val sh = minOf(seg, size.height - y)
        drawRect(frameBars[(i + 2) % 8], Offset(0f, y), Size(band, sh))
        drawRect(frameBars[(i + 6) % 8], Offset(size.width - band, size.height - y - sh), Size(band, sh))
        y += seg
        i++
    }
}

/**
 * Puts an item where HIL finds it by name (SettingsUi), and takes it away
 * again when it leaves the page.
 */
@Composable
private fun Modifier.tracked(page: String, label: String, detail: String = "", tone: Tone = Tone.Normal): Modifier {
    DisposableEffect(page, label) {
        onDispose { SettingsUi.remove(page, label) }
    }
    // Placed again when it moves and when what it says changes: a state line
    // turning green moves nothing, so its place alone would keep the old words.
    val bounds = remember { arrayOfNulls<androidx.compose.ui.geometry.Rect>(1) }
    fun put() {
        val b = bounds[0] ?: return
        SettingsUi.place(
            page,
            SettingsUi.Item(label, detail, tone.name.lowercase(), b.left.toInt(), b.top.toInt(), b.width.toInt(), b.height.toInt()),
        )
    }
    androidx.compose.runtime.SideEffect { put() }
    return onGloballyPositioned { coordinates ->
        bounds[0] = coordinates.boundsInWindow()
        put()
    }
}

/** A page of the settings: their background, the colour frame, scrolling where the phone is short. */
@Composable
private fun SettingsPage(page: String, p: SettingsPalette, content: @Composable ColumnScope.() -> Unit) {
    DisposableEffect(page) {
        SettingsUi.enter(page)
        onDispose { SettingsUi.leave(page) }
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(p.background).colourFrame()) {
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.toPx() }
        val hPx = with(density) { maxHeight.toPx() }
        val margin = with(density) { (frameBand(wPx, hPx) + maxOf(6f, minOf(wPx, hPx) / 40f)).toDp() }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = maxHeight)
                .verticalScroll(rememberScrollState())
                .padding(margin),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

/**
 * A row drawn as a button (a rounded face, «›» at the end; every tappable row
 * so, decision 2), or as a plain face where it only tells something.
 */
@Composable
private fun Entry(
    page: String,
    p: SettingsPalette,
    label: String,
    detail: Line? = null,
    sub: String? = null,
    bars: Int? = null,
    alarm: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val face = Modifier
        .fillMaxWidth()
        .tracked(page, label, detail?.text ?: "", detail?.tone ?: Tone.Normal)
        .clip(RoundedCornerShape(12.dp))
        .background(if (alarm) p.alarmFill else p.buttonFill)
    // The state under the name, not beside it: a phone held upright is too
    // narrow for «192.168.1.120:1883 - connected» beside «MQTT» (2026-11-28).
    Row(
        modifier = (if (onClick != null) face.clickable(onClick = onClick) else face).padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, color = if (alarm) p.alarm else p.text, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            if (!detail?.text.isNullOrEmpty()) {
                Text(
                    detail!!.text,
                    color = p.of(detail.tone),
                    fontSize = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (sub != null) Text(sub, color = p.muted, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
        }
        if (bars != null) SignalBars(bars, p)
        if (onClick != null) Text("  ›", color = if (alarm) p.alarm else p.muted, fontSize = 22.sp)
    }
}

@Composable
private fun SignalBars(bars: Int, p: SettingsPalette) {
    Spacer(Modifier.width(8.dp))
    Box(
        modifier = Modifier.width(22.dp).height(16.dp).drawBehind {
            val bw = size.width / 5f
            for (b in 0 until 4) {
                val bh = size.height * (b + 1) / 4f
                drawRect(if (b < bars) p.text else p.line, Offset(b * bw * 1.3f, size.height - bh), Size(bw, bh))
            }
        },
    )
}

/** A button of the bottom row («Restart», «Close», «Save», «Back»). */
@Composable
private fun RowScope.PageButton(page: String, p: SettingsPalette, label: String, accent: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .weight(1f)
            .tracked(page, label)
            .clip(RoundedCornerShape(12.dp))
            .background(if (accent) p.accent else p.buttonFill)
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (accent) p.onAccent else p.text, fontSize = 18.sp, fontWeight = FontWeight.Medium)
    }
}

/** The network the phone is on, looked at again every two seconds while a page shows it. */
@Composable
fun rememberPhoneNetwork(): Network {
    val context = LocalContext.current
    val network by produceState<Network>(initialValue = phoneNetwork(context)) {
        while (true) {
            value = phoneNetwork(context)
            delay(2000)
        }
    }
    return network
}

@Suppress("DEPRECATION")
private fun phoneNetwork(context: Context): Network {
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return Network.None
    val active = connectivity.activeNetwork ?: return Network.None
    val caps = connectivity.getNetworkCapabilities(active) ?: return Network.None
    val ip = lanAddress(context)
    return when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
            // The name only where Android hands it to an app: without the
            // location permission it says «<unknown ssid>», and a panel app
            // does not ask for the phone's location for one word.
            val info = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.connectionInfo
            val ssid = info?.ssid?.trim('"')?.takeIf { it.isNotEmpty() && it != "<unknown ssid>" }
            Network.Wifi(ssid, info?.rssi?.takeIf { it < 0 }, ip)
        }
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Network.Wired(ip)
        else -> if (ip != null) Network.Wired(ip) else Network.None
    }
}

/**
 * The main page (decision 2): «Schaltli is running», what to do with no
 * project, the phone's name and address, the four entries, the red line
 * while the test interface is on, «Restart» and «Close».
 */
@Composable
fun MainPage(
    p: SettingsPalette,
    hasProject: Boolean,
    deviceName: String,
    nameTaken: () -> Boolean,
    onName: () -> Unit,
    version: String,
    mqtt: Line,
    testInterfaceOn: Boolean,
    importError: String?,
    onMqtt: () -> Unit,
    onDisplay: () -> Unit,
    onTestPattern: () -> Unit,
    onTestInterfaceOff: () -> Unit,
    onBundleSelected: (android.net.Uri) -> Unit,
    onRestart: () -> Unit,
    onClose: () -> Unit,
) {
    val page = "main"
    val network = rememberPhoneNetwork()
    val ip = when (network) {
        is Network.Wifi -> network.ip
        is Network.Wired -> network.ip
        Network.None -> null
    }
    val pickBundle = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(onBundleSelected)
    }
    SettingsPage(page, p) {
        Text(
            DeviceStatus.HEADLINE,
            color = p.text,
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.tracked(page, DeviceStatus.HEADLINE),
        )
        if (!hasProject) {
            Text(DeviceStatus.NO_PROJECT_LINE, color = p.text, fontSize = 17.sp, modifier = Modifier.tracked(page, DeviceStatus.NO_PROJECT_LINE))
        }
        ip?.let { Text(it, color = p.muted, fontSize = 15.sp) }
        Spacer(Modifier.height(4.dp))
        // The phone's own name (the designer's docs/2026-12-02-device-name-
        // and-commands.md): the address of its commands. Asked again every
        // two seconds whether another device online carries it too.
        var taken by remember(deviceName) { mutableStateOf(nameTaken()) }
        LaunchedEffect(deviceName) {
            while (true) {
                taken = nameTaken()
                kotlinx.coroutines.delay(2000)
            }
        }
        Entry(
            page, p, NAME_TITLE,
            if (taken) Line("$deviceName - ${DeviceName.Problem.Taken.reason}", Tone.Alarm) else Line(deviceName, Tone.Muted),
            onClick = onName,
        )
        if (testInterfaceOn) {
            Entry(page, p, "Test interface on", Line("tap to switch it off", Tone.Alarm), alarm = true, onClick = onTestInterfaceOff)
        }
        // WiFi belongs to Android on a phone (decision 14): said, not set.
        Entry(
            page, p, "WiFi", DeviceStatus.networkLine(network), sub = DeviceStatus.WIFI_HINT,
            bars = (network as? Network.Wifi)?.let { DeviceStatus.signalBars(it.rssi) },
        )
        Entry(page, p, "MQTT", mqtt, onClick = onMqtt)
        Entry(page, p, "Display", onClick = onDisplay)
        Entry(page, p, "Test pattern", onClick = onTestPattern)
        // A project from a file, the phone's own way beside a deploy.
        Entry(page, p, "Load project from file…", onClick = {
            pickBundle.launch(arrayOf("application/zip", "application/octet-stream"))
        })
        importError?.let { Text(it, color = p.alarm, fontSize = 15.sp) }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Version: $version", color = p.muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
            PageButton(page, p, "Restart", onClick = onRestart)
            // «Close» only where there is a project to go back to.
            if (hasProject) PageButton(page, p, "Close", onClick = onClose) else Spacer(Modifier.weight(1f))
        }
    }
}

const val NAME_TITLE = "Device name"

/**
 * The device name's page: one field, «Save» and «Back». [onSave] answers
 * why a name was refused, or null when it was taken; empty is the default.
 * The rules are DeviceName.kt's, the boards' words.
 */
@Composable
fun NamePage(
    p: SettingsPalette,
    initial: String,
    onSave: suspend (String) -> String?,
    onBack: () -> Unit,
) {
    val page = "name"
    var name by remember(initial) { mutableStateOf(initial) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    SettingsPage(page, p) {
        Text(NAME_TITLE, color = p.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = name,
            onValueChange = { name = it; message = null },
            label = { Text("Name") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = p.text, unfocusedTextColor = p.text,
                focusedLabelColor = p.accent, unfocusedLabelColor = p.muted,
                focusedBorderColor = p.accent, unfocusedBorderColor = p.line, cursorColor = p.accent,
            ),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            modifier = Modifier.fillMaxWidth().tracked(page, "Name", name),
        )
        message?.let { Text(it, color = p.alarm, fontSize = 16.sp, modifier = Modifier.tracked(page, "message", it, Tone.Alarm)) }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PageButton(page, p, "Back", onClick = onBack)
            PageButton(page, p, "Save", accent = true) {
                scope.launch { message = onSave(name.trim()) }
            }
        }
    }
}

/**
 * The MQTT page: host and port, under «More» user and password. «Save»
 * connects first and keeps the old broker if that fails (decision 3).
 * [onSave] answers what went wrong, or null when it was taken.
 */
@Composable
fun MqttPage(
    p: SettingsPalette,
    initial: BrokerConfig,
    status: Line,
    onSave: suspend (BrokerConfig) -> String?,
    onBack: () -> Unit,
) {
    val page = "mqtt"
    var host by remember(initial) { mutableStateOf(initial.host) }
    var port by remember(initial) { mutableStateOf(initial.port.toString()) }
    var username by remember(initial) { mutableStateOf(initial.username) }
    var password by remember(initial) { mutableStateOf(initial.password) }
    var more by remember(initial) { mutableStateOf(initial.username.isNotEmpty()) }
    var message by remember { mutableStateOf<Line?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = p.text, unfocusedTextColor = p.text,
        focusedLabelColor = p.accent, unfocusedLabelColor = p.muted,
        focusedBorderColor = p.accent, unfocusedBorderColor = p.line, cursorColor = p.accent,
    )
    @Composable
    fun Field(label: String, value: String, keyboard: KeyboardType, secret: Boolean = false, onChange: (String) -> Unit) {
        OutlinedTextField(
            value = value,
            onValueChange = { onChange(it); message = null },
            label = { Text(label) },
            singleLine = true,
            colors = fieldColors,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            modifier = Modifier.fillMaxWidth().tracked(page, label),
        )
    }
    SettingsPage(page, p) {
        Text("MQTT", color = p.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text(status.text, color = p.of(status.tone), fontSize = 16.sp, modifier = Modifier.tracked(page, "status", status.text, status.tone))
        Field("Host", host, KeyboardType.Uri) { host = it }
        Field("Port", port, KeyboardType.Number) { port = it.filter(Char::isDigit).take(5) }
        Entry(page, p, "More", Line(if (more) "hide" else "user and password", Tone.Muted), onClick = { more = !more })
        if (more) {
            Field("User", username, KeyboardType.Text) { username = it }
            Field("Password", password, KeyboardType.Password, secret = true) { password = it }
        }
        message?.let { Text(it.text, color = p.of(it.tone), fontSize = 16.sp, modifier = Modifier.tracked(page, "message", it.text, it.tone)) }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PageButton(page, p, "Back", onClick = onBack)
            PageButton(page, p, if (saving) "Connecting…" else "Save", accent = true) {
                if (saving) return@PageButton
                val config = BrokerConfig(
                    host = host.trim(),
                    port = port.toIntOrNull() ?: 1883,
                    username = if (more) username else "",
                    password = if (more) password else "",
                )
                saving = true
                message = Line("Connecting to ${config.host}:${config.port}", Tone.Muted)
                scope.launch {
                    val failed = onSave(config)
                    saving = false
                    message = failed?.let { Line(it, Tone.Alarm) }
                }
            }
        }
    }
}

/**
 * The PIN pad (decision 8): asked before the settings open over a project
 * that has a PIN, however they are opened. Three wrong lock it for a minute.
 * «Cancel» goes back to the project.
 */
@Composable
fun PinPage(
    p: SettingsPalette,
    pad: com.schaltli.android.settings.PinPad,
    pin: String,
    onAccepted: () -> Unit,
    onCancel: () -> Unit,
) {
    val page = "pin"
    // Redrawn on every key and twice a second, so the lock counts down.
    var tick by remember { mutableStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            tick++
        }
    }
    val now = remember(tick) { System.currentTimeMillis() }
    val line = pad.line(now)
    SettingsPage(page, p) {
        Text("PIN", color = p.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text(line.text, color = p.of(line.tone), fontSize = 20.sp, modifier = Modifier.tracked(page, "line", line.text, line.tone))
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "Del", "0", "OK")
        for (row in keys.chunked(3)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (key in row) {
                    PageButton(page, p, key, accent = key == "OK" && pad.entered.isNotEmpty()) {
                        val at = System.currentTimeMillis()
                        when (key) {
                            "Del" -> pad.backspace(at)
                            "OK" -> if (pad.ok(pin, at) == com.schaltli.android.settings.PinPad.Outcome.Accepted) onAccepted()
                            else -> pad.digit(key.toInt(), at)
                        }
                        tick++
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row { PageButton(page, p, "Cancel", onClick = onCancel) }
    }
}

/**
 * The Display page: «Idle after», «Then», «Idle brightness» and «On wake»
 * (the designer's docs/2026-12-06-night-screen.md), each saved at the tap
 * as on the boards; the keyboard is Android's own, so no layout here.
 * The home app is the phone's way to start Schaltli by itself.
 */
@Composable
fun DisplayPage(
    p: SettingsPalette,
    displayOffSeconds: Int,
    // Null with no project: no screens to start on.
    screens: List<Pair<String, String>>?,
    startScreenId: String,
    nightScreenId: String,
    idleBrightness: Int,
    isHomeApp: Boolean,
    onDisplayOff: (Int) -> Unit,
    onStartScreen: (String) -> Unit,
    onNightScreen: (String) -> Unit,
    onIdleBrightness: (Int) -> Unit,
    onChooseHomeApp: () -> Unit,
    onBack: () -> Unit,
) {
    val page = "display"
    SettingsPage(page, p) {
        Text("Display", color = p.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Entry(page, p, "Idle after", Line(DeviceStatus.displayOffLabel(displayOffSeconds), Tone.Normal), onClick = {
            onDisplayOff(DeviceStatus.nextDisplayOff(displayOffSeconds))
        })
        val list = screens ?: emptyList()
        // «Never» idles never: nothing to show then.
        if (displayOffSeconds > 0) {
            Entry(page, p, "Then", Line(DeviceStatus.screenLabel(list, nightScreenId, "Display off"), Tone.Normal), onClick = {
                onNightScreen(DeviceStatus.nextStartScreen(list.map { it.first }, nightScreenId))
            })
            // A screen the project has, not «Display off» or a missing one.
            if (list.any { it.first == nightScreenId }) {
                Entry(page, p, "Idle brightness", Line("$idleBrightness %", Tone.Normal), onClick = {
                    onIdleBrightness(DeviceStatus.nextIdleBrightness(idleBrightness))
                })
            }
        }
        Entry(page, p, "On wake", Line(DeviceStatus.screenLabel(list, startScreenId, "Last screen"), Tone.Normal), onClick = {
            onStartScreen(DeviceStatus.nextStartScreen(list.map { it.first }, startScreenId))
        })
        Entry(
            page, p, "Home app", Line(if (isHomeApp) "Schaltli" else "another app", Tone.Normal),
            sub = "As the home app, Schaltli starts by itself after every restart.",
            onClick = onChooseHomeApp,
        )
        Spacer(Modifier.height(8.dp))
        Row { PageButton(page, p, "Back", onClick = onBack) }
    }
}
