package com.schaltli.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import com.schaltli.android.settings.DeviceStatus
import com.schaltli.android.settings.SettingsUi
import kotlinx.coroutines.delay

/**
 * The test pattern (the designer's docs/2026-11-18-device-settings.md
 * decision 11): the boards' picture (firmware src/settings/TestPattern.h,
 * its places from DeviceUi.cpp layoutTestPattern) over the whole window, a
 * circle round every finger Android reports with its number and where it
 * lies, and back with one finger held still for two seconds.
 */
@Composable
fun TestPatternPage(onBack: () -> Unit) {
    // Every finger down, by pointer id, in window pixels, in the order they came.
    var fingers by remember { mutableStateOf<List<Pair<Long, Offset>>>(emptyList()) }
    val back by rememberUpdatedState(onBack)

    DisposableEffect(Unit) {
        SettingsUi.enter("test-pattern")
        onDispose { SettingsUi.leave("test-pattern") }
    }

    // The long press, sampled on a clock: a finger that lies still sends no
    // events on some phones. Several fingers at any moment of a press, or one
    // that drifted, never go back (as on the boards).
    LaunchedEffect(Unit) {
        var since = 0L
        var start: Offset? = null
        var spent = false
        while (true) {
            val now = System.currentTimeMillis()
            val down = fingers
            when {
                down.isEmpty() -> {
                    start = null
                    spent = false
                }
                start == null -> {
                    start = down.first().second
                    since = now
                    spent = down.size > 1
                }
                !spent && (down.size > 1 || (down.first().second - start).getDistance() > DeviceStatus.LONG_PRESS_DRIFT) -> spent = true
                !spent && now - since >= DeviceStatus.LONG_PRESS_MS -> {
                    spent = true
                    back()
                }
            }
            delay(50)
        }
    }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        val kept = fingers.filter { (id, _) -> pressed.any { it.id.value == id } }
                            .map { (id, _) -> id to pressed.first { it.id.value == id }.position }
                        val added = pressed.filter { c -> kept.none { it.first == c.id.value } }.map { it.id.value to it.position }
                        fingers = kept + added
                        SettingsUi.fingers = fingers.map { it.second.x.toInt() to it.second.y.toInt() }
                        event.changes.forEach { it.consume() }
                    }
                }
            },
    ) {
        drawPattern()
        fingers.forEachIndexed { i, (_, at) -> drawFinger(i, at) }
    }
}

private fun grey(v: Int) = Color(v, v, v)

private fun DrawScope.drawPattern() {
    val w = size.width
    val h = size.height
    drawRect(grey(96))
    // The grid over the whole window, its first and last lines on the edges.
    val g = maxOf(8f, minOf(w, h) / 10f).toInt()
    var gx = 0f
    while (gx < w) { drawLine(Color.White, Offset(gx + 0.5f, 0f), Offset(gx + 0.5f, h)); gx += g }
    var gy = 0f
    while (gy < h) { drawLine(Color.White, Offset(0f, gy + 0.5f), Offset(w, gy + 0.5f)); gy += g }
    drawLine(Color.White, Offset(w - 0.5f, 0f), Offset(w - 0.5f, h))
    drawLine(Color.White, Offset(0f, h - 0.5f), Offset(w, h - 0.5f))

    val x = w / 10f
    val bw = w * 8f / 10f
    // Colour bars.
    val bars = listOf(Color.White, Color.Yellow, Color.Cyan, Color.Green, Color.Magenta, Color.Red, Color.Blue, Color.Black)
    val barsY = h * 0.40f
    bars.forEachIndexed { i, c -> drawRect(c, Offset(x + bw * i / 8f, barsY), Size(bw / 8f + 0.5f, h * 0.14f)) }
    // R/G/B ramps.
    val rampH = maxOf(4f, h * 0.04f)
    val rampStep = maxOf(5f, h * 0.045f)
    listOf(Color.Red, Color.Green, Color.Blue).forEachIndexed { k, c ->
        val y = h * 0.55f + k * rampStep
        drawRect(Brush.horizontalGradient(listOf(Color.Black, c), startX = x, endX = x + bw), Offset(x, y), Size(bw, rampH))
    }
    // Grey steps.
    val stepH = maxOf(4f, h * 0.05f)
    for (i in 0 until 11) drawRect(grey(i * 255 / 10), Offset(x + bw * i / 11f, h * 0.69f), Size(bw / 11f + 0.5f, stepH))
    // Sharpness: stripes 1, 2, 3 and 4 pixels wide, black on white.
    val sy = h * 0.75f
    drawRect(Color.White, Offset(x, sy), Size(bw, stepH))
    for (grp in 0 until 4) {
        val x0 = (x + bw * grp / 4f).toInt()
        val x1 = (x + bw * (grp + 1) / 4f).toInt()
        val sw = grp + 1
        var sx = x0
        while (sx + sw <= x1) { drawRect(Color.Black, Offset(sx.toFloat(), sy), Size(sw.toFloat(), stepH)); sx += 2 * sw }
    }
    // The circle over all of it.
    val r = minOf(w, h) * 0.46f
    val c = Offset(w / 2f, h / 2f)
    drawCircle(Color.White, r - 1.5f, c, style = Stroke(3f))
    drawLine(Color.White, Offset(c.x - r, c.y), Offset(c.x + r, c.y))
    drawLine(Color.White, Offset(c.x, c.y - r), Offset(c.x, c.y + r))
    // «Long press to go back».
    val hy = h * 0.84f
    val hh = maxOf(12f, h * 0.08f)
    drawRoundRect(Color.Black, Offset(x, hy), Size(bw, hh), CornerRadius(hh / 4f))
    drawText(DeviceStatus.TEST_PATTERN_HINT, Offset(x + bw / 2f, hy + hh / 2f), hh * 0.45f, android.graphics.Color.WHITE)
}

private val fingerColors = listOf(Color.Red, Color.Green, Color.Blue, Color.Yellow, Color.Magenta)

// A circle round the finger, and «number: x,y» beside it on a black plate
// ringed in its colour.
private fun DrawScope.drawFinger(i: Int, at: Offset) {
    val w = size.width
    val h = size.height
    val r = maxOf(10f, minOf(w, h) / 14f)
    val color = fingerColors[i % fingerColors.size]
    drawCircle(color, r - 1.5f, at, style = Stroke(3f))
    drawLine(color, Offset(at.x - r / 3f, at.y), Offset(at.x + r / 3f, at.y), strokeWidth = 2f)
    drawLine(color, Offset(at.x, at.y - r / 3f), Offset(at.x, at.y + r / 3f), strokeWidth = 2f)
    val label = "${i + 1}: ${at.x.toInt()},${at.y.toInt()}"
    val lw = r * 5f
    val lh = r
    var lx = at.x + r + 4f
    if (lx + lw > w) lx = at.x - r - 4f - lw
    val ly = (at.y - lh / 2f).coerceIn(0f, maxOf(0f, h - lh))
    drawRect(color, Offset(lx, ly), Size(lw, lh))
    drawRect(Color.Black, Offset(lx + 2f, ly + 2f), Size(lw - 4f, lh - 4f))
    drawText(label, Offset(lx + lw / 2f, ly + lh / 2f), lh * 0.5f, android.graphics.Color.WHITE)
}

private fun DrawScope.drawText(text: String, centre: Offset, px: Float, color: Int) {
    drawIntoCanvas { canvas ->
        val paint = android.graphics.Paint().apply {
            isAntiAlias = true
            this.color = color
            textSize = px
            textAlign = android.graphics.Paint.Align.CENTER
        }
        val baseline = centre.y - (paint.descent() + paint.ascent()) / 2f
        canvas.nativeCanvas.drawText(text, centre.x, baseline, paint)
    }
}
