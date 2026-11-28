package com.schaltli.android.settings

import com.schaltli.android.settings.PinPad.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinPadTest {
    private fun PinPad.type(digits: String, now: Long) = digits.forEach { digit(it - '0', now) }

    @Test
    fun theRightPinIsAcceptedAndClearsTheCount() {
        val pad = PinPad()
        pad.type("1111", 0)
        assertEquals(Outcome.Wrong, pad.ok("4711", 0))
        assertEquals("Wrong PIN", pad.line(0).text)
        pad.type("4711", 0)
        assertEquals("****", pad.line(0).text)
        assertEquals(Outcome.Accepted, pad.ok("4711", 0))
        assertEquals(0, pad.wrong)
    }

    @Test
    fun threeWrongLockForAMinuteAndNothingIsTakenMeanwhile() {
        val pad = PinPad()
        repeat(2) {
            pad.type("0000", 0)
            assertEquals(Outcome.Wrong, pad.ok("4711", 0))
        }
        pad.type("0000", 0)
        assertEquals(Outcome.Locked, pad.ok("4711", 0))
        assertTrue(pad.locked(59_999))
        assertEquals("Locked - try again in 60 s", pad.line(0).text)
        assertEquals(Outcome.Locked, pad.digit(4, 30_000))
        assertEquals("", pad.entered)
        // The minute over: the right one goes through.
        assertFalse(pad.locked(60_000))
        pad.type("4711", 60_000)
        assertEquals(Outcome.Accepted, pad.ok("4711", 60_000))
    }

    @Test
    fun sixDigitsAtMostBackspaceAndAnEmptyOkDoNothing() {
        val pad = PinPad()
        assertEquals(Outcome.None, pad.ok("4711", 0))
        pad.type("12345678", 0)
        assertEquals("123456", pad.entered)
        pad.backspace(0)
        assertEquals("12345", pad.entered)
    }
}
