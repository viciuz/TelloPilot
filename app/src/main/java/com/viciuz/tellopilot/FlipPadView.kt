package com.viciuz.tellopilot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Swipe in the centre of the screen to flip. The swipe direction picks one of 8 flips
 * (up = forward, down = back, left, right and the four diagonals).
 */
class FlipPadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onFlip: ((code: String, label: String) -> Unit)? = null

    private val codes = arrayOf("r", "fr", "f", "fl", "l", "bl", "b", "rb")
    private val labels = arrayOf(
        "Right", "Forward-right", "Forward", "Forward-left",
        "Left", "Back-left", "Back", "Back-right"
    )

    private val density = resources.displayMetrics.density
    private val minSwipe = 110 * density

    private var tracking = false
    private var startX = 0f
    private var startY = 0f
    private var curX = 0f
    private var curY = 0f

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDD42A5F5.toInt()
        strokeWidth = 6 * density
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 20 * density
        textAlign = Paint.Align.CENTER
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        textSize = 12 * density
        textAlign = Paint.Align.CENTER
    }

    private fun inCentre(x: Float, y: Float) =
        x in width * 0.3f..width * 0.7f && y in height * 0.15f..height * 0.95f

    private fun sector(dx: Float, dy: Float): Int {
        val angle = Math.toDegrees(atan2((-dy).toDouble(), dx.toDouble()))
        return ((angle / 45.0).roundToInt() + 8) % 8
    }

    override fun onDraw(canvas: Canvas) {
        if (!tracking) {
            canvas.drawText("Swipe here to flip", width / 2f, height - 108 * density, hintPaint)
            return
        }
        canvas.drawLine(startX, startY, curX, curY, linePaint)
        val dx = curX - startX
        val dy = curY - startY
        if (hypot(dx, dy) >= minSwipe) {
            canvas.drawText(labels[sector(dx, dy)] + " flip", width / 2f, height * 0.2f, textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!inCentre(event.x, event.y)) return false
                tracking = true
                startX = event.x
                startY = event.y
                curX = startX
                curY = startY
            }
            MotionEvent.ACTION_MOVE -> {
                curX = event.x
                curY = event.y
            }
            MotionEvent.ACTION_UP -> {
                val dx = event.x - startX
                val dy = event.y - startY
                if (tracking && hypot(dx, dy) >= minSwipe) {
                    val i = sector(dx, dy)
                    onFlip?.invoke(codes[i], labels[i])
                }
                tracking = false
            }
            MotionEvent.ACTION_CANCEL -> tracking = false
        }
        invalidate()
        return true
    }
}
