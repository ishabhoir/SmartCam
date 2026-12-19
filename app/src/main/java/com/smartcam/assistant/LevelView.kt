package com.smartcam.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

/** A small "spirit level" line. It turns green when the phone is level. */
class LevelView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private var roll = 0f
    private var active = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 3f * context.resources.displayMetrics.density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    fun update(rollDegrees: Float, phoneUpright: Boolean) {
        roll = rollDegrees
        active = phoneUpright
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!active || abs(roll) > 25f) return
        val cx = width / 2f
        val cy = height / 2f
        val half = width * 0.18f
        val level = abs(roll) < 1.5f
        paint.color = if (level) Color.rgb(76, 217, 100) else Color.argb(200, 255, 255, 255)
        // fixed marks on both sides
        canvas.drawLine(cx - half - width * 0.08f, cy, cx - half - width * 0.03f, cy, paint)
        canvas.drawLine(cx + half + width * 0.03f, cy, cx + half + width * 0.08f, cy, paint)
        // the line that follows the real horizon
        canvas.save()
        canvas.rotate(roll, cx, cy)
        canvas.drawLine(cx - half, cy, cx + half, cy, paint)
        canvas.restore()
    }
}
