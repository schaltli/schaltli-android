package com.schaltli.android.ui.objects

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import com.schaltli.android.data.ClockTime
import com.schaltli.android.data.Project
import com.schaltli.android.data.ScreenObject
import com.schaltli.android.mqtt.ClockSync
import com.schaltli.android.render.NeedleRaster
import com.schaltli.android.render.FlipRaster
import com.schaltli.android.render.Readout
import com.schaltli.android.render.toRgb565
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt

/**
 * A Clock (the designer's device contract §2.17, docs/2026-12-06-clock.md
 * there): its baked face from the bundle, the texts written with their strip,
 * the hands drawn into it by [NeedleRaster] at the app's time - the time from
 * schaltli/clock ([ClockSync]), never the phone's own. Without one there are
 * no hands and each text shows its `none`. Drawn again each second with
 * seconds, each minute without, at once when the time arrives.
 */

private class ClockPictures(val width: Int, val height: Int, val argb: IntArray, val strips: List<Readout.Strip?>)

private val NO_CHANGES = MutableStateFlow(0)

@Composable
fun ClockView(obj: ScreenObject, project: Project, assetFileOf: (String) -> java.io.File, screenBackgroundColor: String?) {
    val clock = obj.clock ?: return
    if (clock.style == "text") return ClockTextView(obj, project, assetFileOf)
    val pictures = remember(clock.face, clock.texts) {
        val bitmap = runCatching { BitmapFactory.decodeFile(assetFileOf(clock.face).path) }.getOrNull() ?: return@remember null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        ClockPictures(bitmap.width, bitmap.height, pixels, clock.texts.map { t -> runCatching { readStrip(assetFileOf(t.glyphs)) }.getOrNull() })
    } ?: return

    val sync = ClockSync.current
    val changes by (sync?.changes ?: NO_CHANGES).collectAsState()
    var now by remember(obj.id) { mutableStateOf(sync?.now()) }
    // The beat: the time read four times a second (once without seconds);
    // the picture below is keyed by the second or the minute shown, so it is
    // drawn again only when that turns. A time that arrives or goes starts it
    // again at once.
    LaunchedEffect(obj.id, changes, clock.seconds) {
        while (true) {
            now = sync?.now()
            delay(if (clock.seconds) 250L else 1000L)
        }
    }

    val names = remember(project.dateNames) { project.dateNames?.names() }
    val ground = toRgb565(screenBackgroundColor ?: "#ffffff").packed
    val shown = now?.let { if (clock.seconds) it else it - Math.floorMod(it, 60L) }
    val fields0 = shown?.let { ClockTime.fields(it) }
    val texts = clock.texts.map { t -> if (fields0 != null) ClockTime.format(t.pattern, fields0, names ?: EMPTY_NAMES) else t.none }
    // A flip card's change: the texts before it and when it began; the
    // frame follows from the time since (lib/flip-raster.ts), a beat of a
    // frame's length redrawing until it is at rest. FRAMES at rest.
    val flips = clock.texts.any { it.card != null && it.transition == "flip" }
    val memo = remember(obj.id) { FlipMemo() }
    if (memo.shown == null) {
        memo.shown = texts
        memo.prev = texts
    } else if (memo.shown != texts) {
        memo.prev = memo.shown
        memo.shown = texts
        memo.start = android.os.SystemClock.uptimeMillis()
    }
    var beat by remember(obj.id) { mutableStateOf(0) }
    LaunchedEffect(memo.start) {
        if (!flips || memo.start == 0L) return@LaunchedEffect
        while (android.os.SystemClock.uptimeMillis() - memo.start <= FlipRaster.MS) {
            delay(FlipRaster.MS / FlipRaster.FRAMES)
            beat++
        }
        beat++
    }
    val elapsed = android.os.SystemClock.uptimeMillis() - memo.start
    val atFrame = if (!flips || memo.start == 0L || beat < 0) FlipRaster.FRAMES else minOf(FlipRaster.FRAMES.toLong(), elapsed / (FlipRaster.MS / FlipRaster.FRAMES)).toInt()
    val before = memo.prev
    val bitmap = remember(pictures, texts, atFrame, ground, names) {
        val px = pictures.argb.copyOf()
        val target = object : NeedleRaster.Target {
            override val width = pictures.width
            override val height = pictures.height
            override fun get(x: Int, y: Int): Int {
                val c = px[y * pictures.width + x]
                if ((c ushr 24) == 0) return ground
                return (((c shr 16) and 0xFF) shr 3 shl 11) or (((c shr 8) and 0xFF) shr 2 shl 5) or ((c and 0xFF) shr 3)
            }
            override fun set(x: Int, y: Int, c: Int) {
                val r = (c shr 11) and 31
                val g = (c shr 5) and 63
                val b = c and 31
                px[y * pictures.width + x] = (0xFF shl 24) or (((r shl 3) or (r shr 2)) shl 16) or (((g shl 2) or (g shr 4)) shl 8) or ((b shl 3) or (b shr 2))
            }
        }
        val fields = shown?.let { ClockTime.fields(it) }
        // The texts first, the hands over them (§2.17, «Drawing»).
        clock.texts.forEachIndexed { i, t ->
            val strip = pictures.strips.getOrNull(i) ?: return@forEachIndexed
            val text = texts[i]
            val card = t.card
            if (card == null) {
                if (text.isNotEmpty()) Readout.draw(target, t.readout(), strip, text)
            } else {
                val flipping = t.transition == "flip" && atFrame < FlipRaster.FRAMES
                val old = if (flipping) before?.getOrNull(i) ?: text else text
                FlipRaster.draw(target, t.readout(), strip, card.card(), old, text, if (flipping) atFrame else FlipRaster.FRAMES)
            }
        }
        if (fields != null) {
            val a = ClockTime.angles(fields, clock.seconds)
            for (hand in clock.hands) {
                val deg = when (hand.source) {
                    "second" -> a.second
                    "minute" -> a.minute
                    else -> a.hour
                }
                NeedleRaster.draw(target, hand.needle, NeedleRaster.Pose(angle64 = NeedleRaster.angle64Of(deg)))
            }
        }
        Bitmap.createBitmap(px, pictures.width, pictures.height, Bitmap.Config.ARGB_8888)
    }

    Canvas(
        modifier = Modifier
            .offset(x = obj.x.roundToInt().dp, y = obj.y.roundToInt().dp)
            .size(width = pictures.width.dp, height = pictures.height.dp),
    ) {
        drawIntoCanvas { canvas ->
            val scale = density
            val blit = android.graphics.Paint().apply {
                isAntiAlias = false
                isFilterBitmap = false
            }
            val dst = android.graphics.Rect(0, 0, (bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt())
            canvas.nativeCanvas.drawBitmap(bitmap, null, dst, blit)
        }
    }
}

/**
 * A Clock in style Text: each line a [TextBoxView] in the object's font, the
 * second a font's height below the first - as the designer's
 * renderClockText draws it with the Live Text's code.
 */
@Composable
private fun ClockTextView(obj: ScreenObject, project: Project, assetFileOf: (String) -> java.io.File) {
    val clock = obj.clock ?: return
    val sync = ClockSync.current
    val changes by (sync?.changes ?: NO_CHANGES).collectAsState()
    var now by remember(obj.id) { mutableStateOf(sync?.now()) }
    LaunchedEffect(obj.id, changes, clock.seconds) {
        while (true) {
            now = sync?.now()
            delay(if (clock.seconds) 250L else 1000L)
        }
    }
    val names = remember(project.dateNames) { project.dateNames?.names() ?: EMPTY_NAMES }
    val shown = now?.let { if (clock.seconds) it else it - Math.floorMod(it, 60L) }
    val fields = shown?.let { ClockTime.fields(it) }
    val fontId = obj.properties["fontId"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
    // A line is the font's height; without a font, the box shared among the lines (render-clock.ts).
    val lineHeight = project.fonts.find { it.id == fontId }?.size?.toDouble() ?: maxOf(1.0, Math.floor(obj.height / maxOf(1, clock.lines.size)))
    clock.lines.forEachIndexed { i, line ->
        val text = if (fields != null) ClockTime.format(line.pattern, fields, names) else line.none
        TextBoxView(obj.copy(y = obj.y + i * lineHeight, height = lineHeight), project, text, assetFileOf)
    }
}

/** What a clock's flip cards showed before their change. */
private class FlipMemo {
    var shown: List<String>? = null
    var prev: List<String>? = null
    var start = 0L
}

private val EMPTY_NAMES = ClockTime.Names(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), "", "", "")
