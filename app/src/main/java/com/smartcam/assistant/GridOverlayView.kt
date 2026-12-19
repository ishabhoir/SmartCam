package com.smartcam.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/** Draws the rule-of-thirds grid on top of the (4:3) camera picture. */
class GridOverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 255, 255, 255)
        strokeWidth = 1.5f * context.resources.displayMetrics.density
        style = Paint.Style.STROKE
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        var rw = w
        var rh = w * 4f / 3f
        if (rh > h) { rh = h; rw = h * 3f / 4f }
        val left = (w - rw) / 2f
        val top = (h - rh) / 2f
        for (k in 1..2) {
            val x = left + rw * k / 3f
            val y = top + rh * k / 3f
            canvas.drawLine(x, top, x, top + rh, paint)
            canvas.drawLine(left, y, left + rw, y, paint)
        }
    }
}
