package com.viciuz.tellopilot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/** Small artificial horizon driven by the drone's pitch and roll telemetry. */
class HudView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var pitch = 0
    private var roll = 0

    private val sky = Paint().apply { color = 0xCC1E88E5.toInt() }
    private val ground = Paint().apply { color = 0xCC795548.toInt() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFEB3B.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    fun update(pitch: Int, roll: Int) {
        this.pitch = pitch
        this.roll = roll
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val r = min(width, height) / 2f
        val cx = width / 2f
        val cy = height / 2f
        val clip = Path().apply { addCircle(cx, cy, r - 2f, Path.Direction.CW) }

        canvas.save()
        canvas.clipPath(clip)
        canvas.rotate(-roll.toFloat(), cx, cy)
        val offset = pitch.coerceIn(-45, 45) * r / 60f
        canvas.drawRect(cx - 2 * r, cy - 2 * r + offset, cx + 2 * r, cy + offset, sky)
        canvas.drawRect(cx - 2 * r, cy + offset, cx + 2 * r, cy + 2 * r + offset, ground)
        canvas.restore()

        canvas.drawCircle(cx, cy, r - 2f, ring)
        canvas.drawLine(cx - r * 0.5f, cy, cx - r * 0.15f, cy, marker)
        canvas.drawLine(cx + r * 0.15f, cy, cx + r * 0.5f, cy, marker)
        canvas.drawCircle(cx, cy, 4f, marker)
    }
}
