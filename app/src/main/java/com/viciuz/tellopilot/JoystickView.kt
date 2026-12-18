package com.viciuz.tellopilot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/** Virtual stick. Reports x and y in -1..1 (y is positive when pushed up). */
class JoystickView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onMove: ((x: Float, y: Float) -> Unit)? = null

    private var knobX = 0f
    private var knobY = 0f

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55FFFFFF
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAAFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC1E88E5.toInt()
    }

    private val radius get() = min(width, height) / 2f
    private val knobRadius get() = radius * 0.3f

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        canvas.drawCircle(cx, cy, radius - 2f, basePaint)
        canvas.drawCircle(cx, cy, radius - 2f, ringPaint)
        canvas.drawCircle(cx + knobX, cy + knobY, knobRadius, knobPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                var dx = event.x - width / 2f
                var dy = event.y - height / 2f
                val maxTravel = radius - knobRadius
                val dist = hypot(dx, dy)
                if (dist > maxTravel) {
                    dx = dx / dist * maxTravel
                    dy = dy / dist * maxTravel
                }
                knobX = dx
                knobY = dy
                onMove?.invoke(dx / maxTravel, -dy / maxTravel)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                knobX = 0f
                knobY = 0f
                onMove?.invoke(0f, 0f)
            }
        }
        invalidate()
        return true
    }
}
