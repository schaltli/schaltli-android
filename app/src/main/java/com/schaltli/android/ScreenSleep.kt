package com.schaltli.android

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.WindowManager
import androidx.compose.runtime.mutableStateOf

/**
 * The panel going dark after a while without a touch, the way every Schaltli
 * board does ("Turn the display off after" in its setup page).
 *
 * The screen is never really switched off. A phone whose screen is off does not
 * see touches at all - its touch controller sleeps with it - so the only way
 * back would be the power key. Instead the app draws black and turns its own
 * window down to the lowest brightness: on an OLED phone that is dark, on an
 * LCD phone nearly so, and a touch still arrives.
 *
 * The touch that wakes the panel does nothing else. Someone reaching for a dark
 * panel at night must not switch the light by doing it - the same rule the
 * boards follow. The whole gesture that woke it is swallowed, down to the
 * finger lifting.
 *
 * Values arriving over MQTT do not count as activity: a panel showing live
 * readings would otherwise never go dark.
 */
class ScreenSleep(private val activity: Activity) {
    /** Read by the UI, which draws black over everything while it is true. */
    val asleep = mutableStateOf(false)

    private val handler = Handler(Looper.getMainLooper())
    private var seconds = DEFAULT_SECONDS
    private var swallowing = false
    private val fallAsleep = Runnable { sleep() }

    /**
     * The level a `dim` command set (the designer's
     * docs/2026-12-02-device-name-and-commands.md), 100 until one did: a
     * wake lights at it. Held while the app runs, not stored.
     */
    var level = 100
        private set

    /** Told whenever the panel goes dark or lights, and when the level changes. */
    var onStateChanged: ((lit: Boolean, level: Int) -> Unit)? = null

    /** `display-off`: what the timeout does. A touch wakes it as always. */
    fun sleepNow() = handler.post { sleep() }

    /** `display-on`: as a touch wakes it, the timeout running again. */
    fun wakeNow() = handler.post { wake() }

    /** `dim n`, 1 to 100: lights at it now if lit, else on the next wake. */
    fun dim(percent: Int) = handler.post {
        level = percent.coerceIn(1, 100)
        if (!asleep.value) setBrightness(litBrightness())
        onStateChanged?.invoke(!asleep.value, level)
    }

    /** 0 keeps the screen on for good. */
    fun setTimeout(seconds: Int) {
        this.seconds = seconds.coerceAtLeast(0)
        if (this.seconds == 0) wake() else restart()
    }

    /**
     * Every touch passes through here first. Returns true when it was spent
     * waking the panel, in which case nothing else may see it.
     */
    fun onTouch(event: MotionEvent): Boolean {
        if (asleep.value || swallowing) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    swallowing = true
                    wake()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> swallowing = false
            }
            return true
        }
        restart()
        return false
    }

    fun onResume() = wake()

    fun onPause() = handler.removeCallbacks(fallAsleep)

    private fun restart() {
        handler.removeCallbacks(fallAsleep)
        if (seconds > 0) handler.postDelayed(fallAsleep, seconds * 1000L)
    }

    private fun sleep() {
        val was = asleep.value
        asleep.value = true
        setBrightness(DARKEST)
        if (!was) onStateChanged?.invoke(false, level)
    }

    private fun wake() {
        val was = asleep.value
        asleep.value = false
        setBrightness(litBrightness())
        restart()
        if (was) onStateChanged?.invoke(true, level)
    }

    // Full is the system's own brightness, as before; a dim level is the
    // window's share of the backlight.
    private fun litBrightness(): Float =
        if (level >= 100) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else level / 100f

    private fun setBrightness(value: Float) {
        val attributes = activity.window.attributes
        attributes.screenBrightness = value
        activity.window.attributes = attributes
    }

    companion object {
        const val DEFAULT_SECONDS = 60

        // The backlight off (BRIGHTNESS_OVERRIDE_OFF). Until 2026-10-10 this
        // was 0.01, the lowest brightness short of "off": dark on an OLED
        // phone, but an LCD tablet glowed grey in the dark (tester Arno, a Sony
        // tablet; schaltli-android#5). The window stays on and keeps its
        // touches - only the light goes - so a touch still wakes it.
        private const val DARKEST = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF
    }
}
