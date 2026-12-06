package com.schaltli.android.mqtt

import android.os.SystemClock
import com.schaltli.android.data.ClockTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The app's clock (schaltli-designer docs/2026-12-06-clock.md), as the
 * boards' ClockSync.h: it follows `schaltli/clock` (an RFC 3339 string with
 * the offset to local time, not retained) and runs on from the last message
 * on the monotonic clock; the repository asks on `schaltli/clock/get` after
 * every connect. Never the phone's own clock (decision 8).
 *
 * For the HIL, GET /api/clock?set=... as the boards' /api/debug?set=clock...:
 * clock=pin:<payload> sets it and ignores the broker until clock=unpin,
 * clock=none pins «no time», clock=ask asks again.
 */
class ClockSync(private val mono: () -> Long = { SystemClock.elapsedRealtime() }) {
    companion object {
        /** The app's one clock, for the Clocks on screen (ClockView): set by the repository that follows the broker. */
        @Volatile var current: ClockSync? = null
    }

    val clock = ClockTime.Clock()

    /** Counts every time the time was set from outside, so a Clock on screen redraws. */
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    /** Set by the repository: publishes the ask, true when it went out. */
    @Volatile var ask: () -> Boolean = { false }

    @Volatile private var pinned = false
    @Volatile private var received = 0
    @Volatile private var dropped = 0
    @Volatile private var asked = 0

    fun now(): Long? = clock.now(mono())

    fun onMessage(payload: String) {
        received++
        if (pinned) return
        val p = ClockTime.parse(payload)
        if (p == null) {
            dropped++
            return
        }
        clock.set(p, mono())
        _changes.value++
    }

    /** After a connect: asks once. */
    fun askNow() {
        if (ask()) asked++
    }

    /** The test interface's ?set=...; null when it is not the clock's. */
    fun debug(set: String?): Map<String, Any?>? {
        when {
            set == null || set == "clock" -> {}
            set == "clock=unpin" -> pinned = false
            set == "clock=none" -> {
                pinned = true
                clock.clear()
                _changes.value++
            }
            set.startsWith("clock=pin:") -> {
                val p = ClockTime.parse(set.removePrefix("clock=pin:")) ?: return mapOf("error" to "not a clock payload")
                pinned = true
                clock.set(p, mono())
                _changes.value++
            }
            set == "clock=ask" -> askNow()
            else -> return null
        }
        return describe()
    }

    fun describe(): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>("has" to clock.has)
        now()?.let { local ->
            val f = ClockTime.fields(local)
            out["local"] = "%04d-%02d-%02dT%02d:%02d:%02d".format(f.year, f.month, f.day, f.hour, f.minute, f.second)
        }
        out["pinned"] = pinned
        out["received"] = received
        out["dropped"] = dropped
        out["asked"] = asked
        return out
    }
}
