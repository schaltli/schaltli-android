package com.schaltli.android.settings

/**
 * The PIN pad's rule (the designer's docs/2026-11-18-device-settings.md
 * decision 8; firmware src/settings/DeviceUi.cpp pressPin): up to six
 * digits, three wrong lock it for a minute, while locked nothing is taken,
 * a right one clears the count. Kept for as long as the app runs, so closing
 * the pad does not give three more tries.
 */
class PinPad {
    enum class Outcome { None, Accepted, Wrong, Locked }

    var entered = ""
        private set
    var wrong = 0
        private set
    /** Clock millis the lock ends at; 0 when not locked. */
    var lockedUntil = 0L
        private set

    fun locked(now: Long) = lockedUntil != 0L && now < lockedUntil

    fun digit(d: Int, now: Long): Outcome {
        if (gate(now)) return Outcome.Locked
        if (d in 0..9 && entered.length < 6) entered += ('0' + d)
        return Outcome.None
    }

    fun backspace(now: Long): Outcome {
        if (gate(now)) return Outcome.Locked
        entered = entered.dropLast(1)
        return Outcome.None
    }

    fun ok(pin: String, now: Long): Outcome {
        if (gate(now)) return Outcome.Locked
        if (entered.isEmpty()) return Outcome.None
        val right = entered == pin
        entered = ""
        if (right) {
            wrong = 0
            return Outcome.Accepted
        }
        if (++wrong >= TRIES) {
            wrong = 0
            lockedUntil = now + LOCK_MS
            return Outcome.Locked
        }
        return Outcome.Wrong
    }

    /** What the line over the keys says, and in which tone. */
    fun line(now: Long): DeviceStatus.Line = when {
        locked(now) -> DeviceStatus.Line("Locked - try again in ${(lockedUntil - now + 999) / 1000} s", DeviceStatus.Tone.Alarm)
        entered.isEmpty() && wrong > 0 -> DeviceStatus.Line("Wrong PIN", DeviceStatus.Tone.Alarm)
        entered.isEmpty() -> DeviceStatus.Line("Enter the PIN", DeviceStatus.Tone.Muted)
        else -> DeviceStatus.Line("*".repeat(entered.length), DeviceStatus.Tone.Normal)
    }

    // Locked: true. A lock run out is cleared on the way.
    private fun gate(now: Long): Boolean {
        if (locked(now)) return true
        lockedUntil = 0L
        return false
    }

    companion object {
        const val TRIES = 3
        const val LOCK_MS = 60_000L
    }
}
