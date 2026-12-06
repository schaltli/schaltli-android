package com.schaltli.android.settings

import com.schaltli.android.mqtt.ConnectionState

/**
 * What the device settings' main page says, worked out apart from how it is
 * drawn (the designer's docs/2026-11-18-device-settings.md decisions 2 and
 * 14; the boards' firmware src/settings/DeviceUi.cpp, whose words these are).
 *
 * The one difference from a board: WiFi on a phone belongs to Android, so the
 * entry only says which network the phone is on and points to Android's own
 * settings for changing it.
 */
object DeviceStatus {
    const val HEADLINE = "Schaltli is running"
    const val NO_PROJECT_LINE = "No project yet - build a screen in the designer and deploy it."
    const val WIFI_HINT = "Change the WiFi connection in Android settings"
    const val TEST_PATTERN_HINT = "Long press to go back"

    /** The long press that leaves the test pattern, as on the boards. */
    const val LONG_PRESS_MS = 2000L
    const val LONG_PRESS_DRIFT = 40f

    enum class Tone { Normal, Muted, Good, Alarm }

    data class Line(val text: String, val tone: Tone)

    /** The network the phone is on, as far as an app may know it. */
    sealed class Network {
        object None : Network()

        /** ssid null where Android keeps it to itself (no location permission). */
        data class Wifi(val ssid: String?, val rssi: Int?, val ip: String?) : Network()

        data class Wired(val ip: String?) : Network()
    }

    fun networkLine(network: Network): Line = when (network) {
        Network.None -> Line("No network", Tone.Alarm)
        is Network.Wifi -> Line(listOfNotNull(network.ssid ?: "WiFi", network.ip).joinToString(" - "), Tone.Good)
        is Network.Wired -> Line(listOfNotNull("Ethernet", network.ip).joinToString(" - "), Tone.Good)
    }

    /** 0 to 4 bars, the boards' thresholds; 0 for an unknown signal. */
    fun signalBars(rssi: Int?): Int = when {
        rssi == null || rssi >= 0 -> 0
        rssi >= -55 -> 4
        rssi >= -67 -> 3
        rssi >= -78 -> 2
        rssi >= -89 -> 1
        else -> 0
    }

    fun mqttLine(host: String, port: Int, state: ConnectionState): Line {
        if (host.isBlank()) return Line("Not set up", Tone.Alarm)
        val where = "$host:$port"
        return when (state) {
            ConnectionState.CONNECTED -> Line("$where - connected", Tone.Good)
            ConnectionState.CONNECTING -> Line("Connecting to $where", Tone.Muted)
            ConnectionState.DISCONNECTED -> Line("$where - not reachable", Tone.Alarm)
        }
    }

    /** «Idle after», in the order a tap goes through them; 0 is never. */
    val displayOffChoices = listOf(15, 30, 60, 300, 900, 3600, 0)

    fun displayOffLabel(seconds: Int): String = when {
        seconds <= 0 -> "Never"
        seconds < 60 -> "$seconds s"
        seconds < 3600 -> "${seconds / 60} min"
        else -> "${seconds / 3600} h"
    }

    /** The next choice after [seconds]; one not in the list starts it over. */
    fun nextDisplayOff(seconds: Int): Int {
        val i = displayOffChoices.indexOf(seconds)
        return if (i < 0 || i + 1 == displayOffChoices.size) displayOffChoices.first() else displayOffChoices[i + 1]
    }

    /** «Idle brightness» (designer docs/2026-12-06-night-screen.md, decision 4). */
    val idleBrightnessChoices = listOf(10, 25, 50, 100)
    const val DEFAULT_IDLE_BRIGHTNESS = 25

    fun nextIdleBrightness(percent: Int): Int {
        val i = idleBrightnessChoices.indexOf(percent)
        return if (i < 0 || i + 1 == idleBrightnessChoices.size) idleBrightnessChoices.first() else idleBrightnessChoices[i + 1]
    }

    /**
     * «Then» and «On wake»: the screen's name, or [none] («Display off»,
     * «Last screen») for none and for a screen the project no longer has
     * (decision 13).
     */
    fun screenLabel(screens: List<Pair<String, String>>, id: String, none: String): String =
        screens.firstOrNull { it.first == id }?.second ?: none

    /** «Then» and «On wake»: none, then each screen in turn, then none again. */
    fun nextStartScreen(screenIds: List<String>, current: String): String {
        val i = screenIds.indexOf(current)
        return when {
            current.isEmpty() || i < 0 -> screenIds.firstOrNull() ?: ""
            i + 1 == screenIds.size -> ""
            else -> screenIds[i + 1]
        }
    }
}
