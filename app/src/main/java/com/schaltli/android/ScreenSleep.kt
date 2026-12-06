package com.schaltli.android

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.WindowManager
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf

/** The night screen shown (ScreenSleep.idle): the UI shows «Then» while true. */
val LocalPanelIdle = compositionLocalOf { false }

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
 *
 * Or a night screen instead of dark (designer docs/2026-12-06-night-screen.md):
 * with «Then» a screen of the project, the panel stays lit at «Idle
 * brightness» and [idle] is true; the UI shows that screen. It stays until
 * touched, and that touch only wakes, as from dark.
 */
class ScreenSleep(private val activity: Activity) {
    /** Read by the UI, which draws black over everything while it is true. */
    val asleep = mutableStateOf(false)

    /** The night screen shown, lit at [idleLevel]: the UI switches to it while true. */
    val idle = mutableStateOf(false)

    /** Whether «Then» is a screen this project has; asked each time it idles. */
    var hasNightScreen: () -> Boolean = { false }

    /** «Idle brightness», 10 to 100. */
    var idleLevel = 25

    private val handler = Handler(Looper.getMainLooper())
    private var seconds = DEFAULT_SECONDS
    private var swallowing = false
    private val fallAsleep = Runnable { goIdle() }

    /**
     * The level a `dim` command set (the designer's
     * docs/2026-12-02-device-name-and-commands.md), 100 until one did: a
     * wake lights at it. Held while the app runs, not stored.
     */
    var level = 100
        private set

    /** Told whenever the panel goes dark, lights, idles, and when the level changes. */
    var onStateChanged: ((lit: Boolean, level: Int, idle: Boolean) -> Unit)? = null

    /** `display-off`: dark, from the night screen too. A touch wakes it as always. */
    fun sleepNow() = handler.post { sleep() }

    /** `idle`: what the timeout does - the night screen, or dark. */
    fun idleNow() = handler.post { goIdle() }

    /** `display-on`: as a touch wakes it, the timeout running again. */
    fun wakeNow() = handler.post { wake() }

    /** `dim n`, 1 to 100: lights at it now if lit, else on the next wake. */
    fun dim(percent: Int) = handler.post {
        // On the night screen only until it wakes; the level stays as it was.
        if (idle.value) {
            setBrightness(percent.coerceIn(1, 100) / 100f)
            return@post
        }
        level = percent.coerceIn(1, 100)
        if (!asleep.value) setBrightness(litBrightness())
        notifyState()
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
        if (asleep.value || idle.value || swallowing) {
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

    // The timeout and `idle`: «Then». From dark only to a night screen.
    private fun goIdle() {
        if (idle.value) return
        if (!hasNightScreen()) {
            if (!asleep.value) sleep()
            return
        }
        handler.removeCallbacks(fallAsleep)
        asleep.value = false
        idle.value = true
        setBrightness(idleLevel.coerceIn(1, 100) / 100f)
        notifyState()
    }

    private fun sleep() {
        if (asleep.value) return
        handler.removeCallbacks(fallAsleep)
        asleep.value = true
        idle.value = false
        setBrightness(DARKEST)
        notifyState()
    }

    private fun wake() {
        val was = asleep.value || idle.value
        asleep.value = false
        idle.value = false
        setBrightness(litBrightness())
        restart()
        if (was) notifyState()
    }

    private fun notifyState() = onStateChanged?.invoke(!asleep.value, level, idle.value)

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
