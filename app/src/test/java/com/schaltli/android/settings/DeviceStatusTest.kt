package com.schaltli.android.settings

import com.schaltli.android.mqtt.ConnectionState
import com.schaltli.android.settings.DeviceStatus.Line
import com.schaltli.android.settings.DeviceStatus.Network
import com.schaltli.android.settings.DeviceStatus.Tone
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceStatusTest {
    @Test
    fun mqttLineSaysWhatTheBoardsSay() {
        assertEquals(Line("Not set up", Tone.Alarm), DeviceStatus.mqttLine("", 1883, ConnectionState.DISCONNECTED))
        assertEquals(Line("Not set up", Tone.Alarm), DeviceStatus.mqttLine("  ", 1883, ConnectionState.CONNECTED))
        assertEquals(Line("192.168.1.120:1883 - connected", Tone.Good), DeviceStatus.mqttLine("192.168.1.120", 1883, ConnectionState.CONNECTED))
        assertEquals(Line("Connecting to pi:1884", Tone.Muted), DeviceStatus.mqttLine("pi", 1884, ConnectionState.CONNECTING))
        assertEquals(Line("pi:1883 - not reachable", Tone.Alarm), DeviceStatus.mqttLine("pi", 1883, ConnectionState.DISCONNECTED))
    }

    @Test
    fun networkLineNamesTheNetworkWhereAndroidSaysIt() {
        assertEquals(Line("No network", Tone.Alarm), DeviceStatus.networkLine(Network.None))
        assertEquals(Line("datentrampolin - 192.168.1.170", Tone.Good), DeviceStatus.networkLine(Network.Wifi("datentrampolin", -60, "192.168.1.170")))
        assertEquals(Line("WiFi - 192.168.1.170", Tone.Good), DeviceStatus.networkLine(Network.Wifi(null, -60, "192.168.1.170")))
        assertEquals(Line("Ethernet - 10.0.0.5", Tone.Good), DeviceStatus.networkLine(Network.Wired("10.0.0.5")))
        assertEquals(Line("Ethernet", Tone.Good), DeviceStatus.networkLine(Network.Wired(null)))
    }

    @Test
    fun signalBarsAsOnTheBoards() {
        assertEquals(0, DeviceStatus.signalBars(null))
        assertEquals(0, DeviceStatus.signalBars(0))
        assertEquals(4, DeviceStatus.signalBars(-50))
        assertEquals(3, DeviceStatus.signalBars(-67))
        assertEquals(2, DeviceStatus.signalBars(-74))
        assertEquals(1, DeviceStatus.signalBars(-89))
        assertEquals(0, DeviceStatus.signalBars(-95))
    }

    @Test
    fun displayOffGoesRoundItsChoices() {
        assertEquals("15 s", DeviceStatus.displayOffLabel(15))
        assertEquals("5 min", DeviceStatus.displayOffLabel(300))
        assertEquals("1 h", DeviceStatus.displayOffLabel(3600))
        assertEquals("Never", DeviceStatus.displayOffLabel(0))
        assertEquals(30, DeviceStatus.nextDisplayOff(15))
        assertEquals(0, DeviceStatus.nextDisplayOff(3600))
        assertEquals(15, DeviceStatus.nextDisplayOff(0))
        // One typed into the old settings, not in the list: from the start.
        assertEquals(15, DeviceStatus.nextDisplayOff(45))
    }

    @Test
    fun startScreenGoesNoneThenEachThenNone() {
        val ids = listOf("a", "b")
        assertEquals("a", DeviceStatus.nextStartScreen(ids, ""))
        assertEquals("b", DeviceStatus.nextStartScreen(ids, "a"))
        assertEquals("", DeviceStatus.nextStartScreen(ids, "b"))
        assertEquals("a", DeviceStatus.nextStartScreen(ids, "gone"))
        assertEquals("", DeviceStatus.nextStartScreen(emptyList(), ""))
    }

    // «Idle brightness»: 10, 25, 50, 100 and round; one not in the list starts at 10.
    @Test
    fun idleBrightnessCycles() {
        assertEquals(25, DeviceStatus.nextIdleBrightness(10))
        assertEquals(50, DeviceStatus.nextIdleBrightness(25))
        assertEquals(100, DeviceStatus.nextIdleBrightness(50))
        assertEquals(10, DeviceStatus.nextIdleBrightness(100))
        assertEquals(10, DeviceStatus.nextIdleBrightness(33))
    }

    // «Then» and «On wake» name a screen, or their fallback for none or a missing one.
    @Test
    fun screenChoiceLabels() {
        val screens = listOf("a" to "Clock", "b" to "Lights")
        assertEquals("Clock", DeviceStatus.screenLabel(screens, "a", "Display off"))
        assertEquals("Display off", DeviceStatus.screenLabel(screens, "", "Display off"))
        assertEquals("Last screen", DeviceStatus.screenLabel(screens, "gone", "Last screen"))
    }
}
