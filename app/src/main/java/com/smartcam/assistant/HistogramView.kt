package com.smartcam.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

/** A tiny brightness graph: left = shadows, right = highlights. */
class HistogramView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private var bins = FloatArray(32)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(220, 255, 255, 255) }
    private val bgPaint = Paint().apply { color = Color.argb(150, 0, 0, 0) }

    fun setBins(newBins: FloatArray) {
        bins = newBins
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        var peak = 0.0001f
        for (b in bins) peak = max(peak, b)
        val bw = w / bins.size
        for (i in bins.indices) {
            val bh = (bins[i] / peak) * (h - 6f)
            canvas.drawRect(i * bw + 1f, h - 3f - bh, (i + 1) * bw - 1f, h - 3f, barPaint)
        }
    }
}
