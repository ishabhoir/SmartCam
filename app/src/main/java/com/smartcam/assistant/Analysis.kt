package com.smartcam.assistant

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------
// This file has NO Android code in it, so it can be tested on a normal computer.
// ---------------------------------------------------------------------------

/** Simple measurements taken from one camera frame (brightness values are 0..255). */
data class FrameStats(
    val mean: Float,            // average brightness of the whole picture
    val darkFraction: Float,    // share of very dark pixels (0..1)
    val brightFraction: Float,  // share of very bright pixels (0..1)
    val centerMean: Float,      // average brightness of the middle of the picture
    val edgeMean: Float,        // average brightness of the outer part of the picture
    val hist: FloatArray = FloatArray(32)   // brightness histogram (share of pixels per band)
)

/** What we know about the biggest face in view. All positions are 0..1 across the upright picture. */
data class FaceInfo(
    val count: Int,
    val centerX: Float,
    val centerY: Float,
    val top: Float,
    val heightFraction: Float,
    val luma: Float,            // brightness of the face area (0..255)
    val uprightW: Int,
    val uprightH: Int
)

object LumaAnalyzer {

    /** Measures brightness from the Y ("luma") plane of a camera frame. Looks at every 4th pixel to stay fast. */
    fun compute(buf: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): FrameStats {
        val step = 4
        var sum = 0L; var n = 0
        var dark = 0; var bright = 0
        var cSum = 0L; var cN = 0
        var eSum = 0L; var eN = 0
        val bins = IntArray(32)
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val v = buf.get(y * rowStride + x * pixelStride).toInt() and 0xFF
                sum += v; n++
                bins[v shr 3]++
                if (v < 25) dark++
                if (v > 235) bright++
                val inCenter = x >= width / 4 && x < width * 3 / 4 && y >= height / 4 && y < height * 3 / 4
                if (inCenter) { cSum += v; cN++ } else { eSum += v; eN++ }
                x += step
            }
            y += step
        }
        if (n == 0) return FrameStats(0f, 0f, 0f, 0f, 0f)
        val mean = sum.toFloat() / n
        return FrameStats(
            mean = mean,
            darkFraction = dark.toFloat() / n,
            brightFraction = bright.toFloat() / n,
            centerMean = if (cN > 0) cSum.toFloat() / cN else mean,
            edgeMean = if (eN > 0) eSum.toFloat() / eN else mean,
            hist = FloatArray(32) { bins[it].toFloat() / n }
        )
    }

    /**
     * Average brightness inside a box given in UPRIGHT picture coordinates
     * (the way a person sees the photo). [rotation] is how much the camera frame
     * must be turned clockwise (0, 90, 180 or 270) to look upright.
     */
    fun regionMean(
        buf: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int,
        rotation: Int, left: Int, top: Int, right: Int, bottom: Int
    ): Float {
        val sideways = rotation == 90 || rotation == 270
        val uw = if (sideways) height else width
        val uh = if (sideways) width else height
        // use the inner 60% of the box so hair and background don't count much
        val shrinkX = (right - left) / 5
        val shrinkY = (bottom - top) / 5
        val l = (left + shrinkX).coerceIn(0, uw - 1)
        val r = (right - shrinkX).coerceIn(l + 1, uw)
        val t = (top + shrinkY).coerceIn(0, uh - 1)
        val b = (bottom - shrinkY).coerceIn(t + 1, uh)
        val step = max(1, min(r - l, b - t) / 12)
        var sum = 0L; var n = 0
        var v = t
        while (v < b) {
            var u = l
            while (u < r) {
                val bx: Int
                val by: Int
                when (rotation) {
                    90 -> { bx = v; by = height - 1 - u }
                    180 -> { bx = width - 1 - u; by = height - 1 - v }
                    270 -> { bx = width - 1 - v; by = u }
                    else -> { bx = u; by = v }
                }
                sum += buf.get(by * rowStride + bx * pixelStride).toInt() and 0xFF
                n++
                u += step
            }
            v += step
        }
        return if (n == 0) 0f else sum.toFloat() / n
    }
}

/**
 * Decides small exposure-compensation steps so the picture ends up neither too dark nor too bright.
 * It moves one step at a time and waits between steps so the picture does not flicker.
 */
class ExposureController {
    private var lastChangeMs = -100000L

    fun reset() { lastChangeMs = -100000L }

    /** Returns the exposure-compensation index we want (it may be the same as [current]). */
    fun decide(
        stats: FrameStats, faceLuma: Float?, current: Int,
        minIndex: Int, maxIndex: Int, stepEv: Float, nowMs: Long
    ): Int {
        if (stepEv <= 0f) return current
        if (nowMs - lastChangeMs < 900) return current

        val measured = faceLuma ?: stats.mean
        val target = if (faceLuma != null) 118f else 112f
        var delta = 0
        if (measured < target - 20f) delta = 1
        else if (measured > target + 20f) delta = -1

        // Don't brighten if that would wash out large bright areas
        if (delta > 0 && faceLuma == null && stats.brightFraction > 0.10f) delta = 0
        if (delta > 0 && faceLuma != null && stats.brightFraction > 0.35f) delta = 0
        // Protect highlights when much of the picture is nearly white
        if (delta == 0 && faceLuma == null && stats.brightFraction > 0.18f) delta = -1

        // Never move more than about 2 stops away from the camera's own choice
        val maxDeviation = max(1, (2.0f / stepEv).roundToInt())
        val lo = max(minIndex, -maxDeviation)
        val hi = min(maxIndex, maxDeviation)
        val wanted = (current + delta).coerceIn(lo, hi)
        if (wanted != current) lastChangeMs = nowMs
        return wanted
    }
}

enum class Tip { STEADY, VERY_DARK, FACE_DARK, TOO_BRIGHT, DIM, TILT, HEADROOM, CLOSER, GOOD }

data class CoachInput(
    val stats: FrameStats,
    val face: FaceInfo?,
    val shake: Float,
    val tiltDeg: Float,
    val phoneUpright: Boolean,
    val hasFlash: Boolean,
    val flashIsOff: Boolean,
    val autoOn: Boolean,
    val evStops: Float          // how far we have moved exposure (in stops)
)

data class CoachResult(val tip: Tip, val message: String, val scene: String)

/** Picks the ONE most important piece of advice and says it in plain words. */
object CoachEngine {
    const val SHAKE_LIMIT = 0.25f

    fun decide(i: CoachInput): CoachResult {
        val s = i.stats
        val f = i.face
        val scene = when {
            f != null && f.count >= 3 -> "Possible group photo"
            f != null -> "Possible portrait"
            s.mean < 40f -> "Possible night or very dim scene"
            else -> "General scene (basic guess)"
        }

        val brightening = if (i.autoOn && i.evStops >= 0.3f) " We're making it a little brighter." else ""
        val darkening = if (i.autoOn && i.evStops <= -0.3f) " We're lowering the brightness a little." else ""
        val measured = f?.luma ?: s.mean

        val (tip, msg) = when {
            i.shake > SHAKE_LIMIT ->
                Tip.STEADY to "Hold your phone steady."
            s.mean < 40f -> Tip.VERY_DARK to when {
                i.hasFlash && i.flashIsOff -> "It's very dark. Hold still, or turn the flash on."
                i.hasFlash -> "It's very dark. Hold still. The flash will help."
                else -> "It's very dark. Hold very still or move somewhere brighter."
            }
            f != null && f.luma < 85f && s.edgeMean - f.luma > 45f ->
                Tip.FACE_DARK to ("The person is darker than the background. Turn so the light falls on their face." + brightening)
            s.brightFraction > 0.15f ->
                Tip.TOO_BRIGHT to (if (i.autoOn) "Part of the scene is very bright and may lose detail.$darkening" else "Part of the scene is very bright. Try pointing away from the light.")
            measured < 75f ->
                Tip.DIM to ("It's a little dark here." + brightening)
            i.phoneUpright && abs(i.tiltDeg) in 3f..25f ->
                Tip.TILT to "Your phone is tilted. Level it with the green line."
            f != null && f.top < 0.04f ->
                Tip.HEADROOM to "The head is too close to the top. Tilt your phone up a little."
            f != null && f.count == 1 && f.heightFraction < 0.12f ->
                Tip.CLOSER to "Move a little closer to the person."
            else ->
                Tip.GOOD to (if (f != null) "Nice framing. Tap the shutter." else "Looks good. Tap the shutter.")
        }
        return CoachResult(tip, msg, scene)
    }
}
