package com.schaltli.android.render

/**
 * A flip card (device contract §2.17, «transition»): a clock text drawn on
 * its card, at rest and in the eight frames of a change. The port of the
 * designer's lib/flip-raster.ts, integer for integer. The card without text
 * is the baked face's, already in the target.
 */
object FlipRaster {
    const val FRAMES = 8
    const val MS = 300L

    data class Card(val x: Int, val y: Int, val w: Int, val h: Int, val top: Int, val bottom: Int, val line: Int)

    private fun drawRows(t: NeedleRaster.Target, r: Readout.Description, strip: Readout.Strip, text: String, y0: Int, y1: Int, src: (Int) -> Int) {
        val col = Rgb565(r.color)
        var pen = Readout.start(text, r.chars, r.cells, r.x, r.align)
        for (ch in text) {
            val i = r.chars.indexOf(ch)
            if (i < 0) continue
            val cell = r.cells[i]
            val sx = cell[0]
            val w = cell[1]
            val ox = pen - r.pad
            for (ty in maxOf(0, y0) until minOf(t.height, y1)) {
                val sy = src(ty) - r.y
                if (sy < 0 || sy >= r.height) continue
                for (x in 0 until w) {
                    val tx = ox + x
                    if (tx < 0 || tx >= t.width) continue
                    val idx = sy * strip.width + sx + x
                    if (idx >= strip.alpha.size) continue
                    val al = strip.alpha[idx]
                    val a = al + (al shr 7)
                    if (a <= 0) continue
                    t.set(tx, ty, blend565(Rgb565(t.get(tx, ty)), col, a).packed)
                }
            }
            pen += cell[2]
        }
    }

    private fun fill(t: NeedleRaster.Target, x0: Int, y0: Int, x1: Int, y1: Int, c: Int) {
        for (y in maxOf(0, y0) until minOf(t.height, y1)) for (x in maxOf(0, x0) until minOf(t.width, x1)) t.set(x, y, c)
    }

    /** [frame] 0-6 of a change from [oldText] to [newText]; FRAMES-1 or more at rest. */
    fun draw(t: NeedleRaster.Target, r: Readout.Description, strip: Readout.Strip, card: Card, oldText: String, newText: String, frame: Int) {
        val top = card.y
        val bottom = card.y + card.h
        val hinge = card.y + (card.h shr 1)
        val same = { y: Int -> y }
        if (frame >= FRAMES - 1 || oldText == newText) {
            drawRows(t, r, strip, newText, top, bottom, same)
        } else {
            drawRows(t, r, strip, newText, top, hinge, same)
            drawRows(t, r, strip, oldText, hinge, bottom, same)
            if (frame < 4) {
                // The old upper half, squashed toward the hinge.
                val h1 = hinge - top
                val fh = (h1 * (3 - frame)) shr 2
                if (fh > 0) {
                    fill(t, card.x, hinge - fh, card.x + card.w, hinge, card.top)
                    drawRows(t, r, strip, oldText, hinge - fh, hinge) { y -> hinge - 1 - ((hinge - 1 - y) * h1) / fh }
                }
            } else {
                // The new lower half, grown from the hinge.
                val h2 = bottom - hinge
                val fh = (h2 * (frame - 3)) shr 2
                if (fh > 0) {
                    fill(t, card.x, hinge, card.x + card.w, hinge + fh, card.bottom)
                    drawRows(t, r, strip, newText, hinge, hinge + fh) { y -> hinge + ((y - hinge) * h2) / fh }
                }
            }
        }
        fill(t, card.x + 2, hinge, card.x + card.w - 2, hinge + 1, card.line)
    }
}
