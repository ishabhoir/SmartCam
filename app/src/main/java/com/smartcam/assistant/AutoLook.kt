package com.smartcam.assistant

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

// No Android code in this file, so it can be tested on a normal computer.

/**
 * "Auto Look": gently adjusts colour balance, contrast, brightness and colour strength
 * to suit each picture. The changes are small on purpose so photos still look natural.
 */
object AutoLook {

    class Params(val lutR: IntArray, val lutG: IntArray, val lutB: IntArray, val saturation: Float)

    /** [sample] holds ARGB pixels taken from all over the picture. */
    fun analyze(sample: IntArray, count: Int): Params {
        val n = max(1, count)
        var sr = 0L; var sg = 0L; var sb = 0L
        var satSum = 0.0
        val hist = IntArray(256)
        for (i in 0 until count) {
            val c = sample[i]
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val b = c and 255
            sr += r; sg += g; sb += b
            val y = (r * 299 + g * 587 + b * 114) / 1000
            hist[y]++
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            if (mx > 0) satSum += (mx - mn).toDouble() / mx
        }
        val mr = sr.toFloat() / n
        val mg = sg.toFloat() / n
        val mb = sb.toFloat() / n
        val gray = (mr + mg + mb) / 3f
        // Colour balance: move halfway towards neutral, but never by more than 8%
        fun gain(m: Float): Float = if (m < 1f) 1f else (1f + (gray / m - 1f) * 0.5f).coerceIn(0.92f, 1.08f)
        val gr = gain(mr); val gg = gain(mg); val gb = gain(mb)

        // Contrast: stretch from the 0.5% darkest to the 0.5% brightest pixels (kept gentle)
        fun percentile(p: Float): Int {
            val target = (n * p).toInt()
            var acc = 0
            for (v in 0..255) { acc += hist[v]; if (acc >= target) return v }
            return 255
        }
        val black = min(percentile(0.005f), 30)
        var white = max(percentile(0.995f), 150)
        if (white - black < 120) white = min(255, black + 120)

        // Brightness: nudge the average towards a pleasant middle (only slightly)
        val meanY = (0.299f * mr + 0.587f * mg + 0.114f * mb)
        val m = ((meanY - black) / (white - black)).coerceIn(0.05f, 0.95f)
        val gamma = (ln(0.45f) / ln(m)).coerceIn(0.85f, 1.12f)

        fun lut(gainC: Float) = IntArray(256) { v ->
            val x = ((v * gainC - black) / (white - black)).coerceIn(0f, 1f)
            (x.pow(gamma) * 255f + 0.5f).toInt().coerceIn(0, 255)
        }
        val meanSat = (satSum / n).toFloat()
        val sat = when {
            meanSat < 0.22f -> 1.22f
            meanSat < 0.35f -> 1.12f
            else -> 1.05f
        }
        return Params(lut(gr), lut(gg), lut(gb), sat)
    }

    /** Changes [count] pixels in place. */
    fun apply(px: IntArray, count: Int, p: Params) {
        for (i in 0 until count) {
            val c = px[i]
            val r = p.lutR[(c shr 16) and 255]
            val g = p.lutG[(c shr 8) and 255]
            val b = p.lutB[c and 255]
            val y = 0.299f * r + 0.587f * g + 0.114f * b
            val nr = (y + (r - y) * p.saturation).roundToInt().coerceIn(0, 255)
            val ng = (y + (g - y) * p.saturation).roundToInt().coerceIn(0, 255)
            val nb = (y + (b - y) * p.saturation).roundToInt().coerceIn(0, 255)
            px[i] = (c and -16777216) or (nr shl 16) or (ng shl 8) or nb
        }
    }
}
