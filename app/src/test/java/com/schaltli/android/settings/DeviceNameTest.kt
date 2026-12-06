package com.schaltli.android.settings

import com.schaltli.android.settings.DeviceName.Command
import com.schaltli.android.settings.DeviceName.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The device name's rules and the commands (DeviceName.kt). The table of
 * cases is the boards' test/test_device_name and the designer's
 * lib/device-name.ts: change one, change all three.
 */
class DeviceNameTest {
    private val cases = listOf(
        "" to Problem.None,
        "kueche" to Problem.None,
        "bad-oben-2" to Problem.None,
        "a" to Problem.None,
        "0" to Problem.None,
        "schaltli-e4b0c2a8f1d0" to Problem.None,
        "waveshare-touch-lcd-4v3b-e4b0c2a8f1d0" to Problem.TooLong,
        "Kueche" to Problem.BadCharacter,
        "küche" to Problem.BadCharacter,
        "bad oben" to Problem.BadCharacter,
        "bad_oben" to Problem.BadCharacter,
        "bad.oben" to Problem.BadCharacter,
        "-kueche" to Problem.Hyphen,
        "kueche-" to Problem.Hyphen,
        "-" to Problem.Hyphen,
        "all" to Problem.Reserved,
        "all-lights" to Problem.None,
        "a".repeat(31) to Problem.None,
        "a".repeat(32) to Problem.TooLong,
    )

    @Test
    fun theTableOfCases() {
        for ((name, problem) in cases) assertEquals(name, problem, DeviceName.check(name))
    }

    @Test
    fun theReasonsAreTheBoards() {
        assertEquals("Only a-z, 0-9 and -", Problem.BadCharacter.reason)
        assertEquals("At most 31 characters", Problem.TooLong.reason)
        assertEquals("Not at the start or end: -", Problem.Hyphen.reason)
        assertEquals("\"all\" is reserved", Problem.Reserved.reason)
        assertEquals("Another device is named the same", Problem.Taken.reason)
    }

    @Test
    fun theDefaultIsTheClientIdInLowerCase() {
        assertEquals("android-1a2b3c4d", DeviceName.defaultFor("android-1a2b3c4d"))
        assertEquals("schaltli-e4b0c2a8f1d0", DeviceName.defaultFor("waveshare-touch-lcd-4v3b-E4B0C2A8F1D0"))
        assertEquals("schaltli-a45ef775d", DeviceName.defaultFor("waveshare-touch-lcd-4-A45EF775D"))
        assertEquals("schaltli-e4b0c2a8f1d0", DeviceName.defaultFor("Board_X:E4B0C2A8F1D0"))
        assertEquals("schaltli", DeviceName.defaultFor(""))
        assertEquals("kueche", DeviceName.effective("kueche", "android-1"))
        assertEquals("android-1", DeviceName.effective("", "android-1"))
    }

    @Test
    fun commands() {
        assertEquals(Command.Restart, DeviceName.parse("restart"))
        assertEquals(Command.DisplayOn, DeviceName.parse("display-on"))
        assertEquals(Command.DisplayOff, DeviceName.parse(" display-off\n"))
        assertEquals(Command.Empty, DeviceName.parse(""))
        assertEquals(Command.Dim(30), DeviceName.parse("dim 30"))
        assertEquals(Command.Dim(0), DeviceName.parse("dim 0"))
        assertEquals(Command.Dim(100), DeviceName.parse("dim 100"))
        for (bad in listOf("Restart", "reboot", "display on", "dim", "dim 101", "dim -1", "dim 3.5", "dim 30%", "dim 0030", "on")) {
            assertEquals(bad, Command.Unknown, DeviceName.parse(bad))
        }
    }

    @Test
    fun displayState() {
        assertEquals("off", DeviceName.displayState(false, 30, true))
        assertEquals("on", DeviceName.displayState(true, 100, true))
        assertEquals("dim 30", DeviceName.displayState(true, 30, true))
        assertEquals("on", DeviceName.displayState(true, 30, false))
    }

    // The night screen (designer docs/2026-12-06-night-screen.md, decisions 10, 11).
    @Test
    fun idleStateAndCommand() {
        assertEquals(Command.Idle, DeviceName.parse("idle"))
        assertEquals("idle", DeviceName.displayState(true, 30, true, idle = true))
        assertEquals("idle", DeviceName.displayState(true, 100, true, idle = true))
        assertEquals("off", DeviceName.displayState(false, 100, true, idle = true))
    }

    @Test
    fun peers() {
        val peers = DeviceName.PeerNames("android-own")
        peers.hello("waveshare-touch-lcd-4-BBB", "kueche")
        assertFalse(peers.taken("kueche"))
        peers.status("waveshare-touch-lcd-4-BBB", true)
        assertTrue(peers.taken("kueche"))
        peers.status("waveshare-touch-lcd-4-BBB", false)
        assertFalse("offline: its name may be taken over", peers.taken("kueche"))
        peers.status("waveshare-touch-lcd-4-BBB", true)
        peers.hello("waveshare-touch-lcd-4-BBB", "", cleared = true)
        assertFalse(peers.taken("kueche"))
        // An older app's model in `name` is no name: the default counts.
        peers.status("android-old", true)
        peers.hello("android-old", "HUAWEI P20 Pro")
        assertTrue(peers.taken("android-old"))
        peers.hello("android-own", "mine")
        peers.status("android-own", true)
        assertFalse(peers.taken("mine"))
    }
}
