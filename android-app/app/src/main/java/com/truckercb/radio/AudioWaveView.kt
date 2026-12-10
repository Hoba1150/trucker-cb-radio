package com.truckercb.radio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * Lightweight circular sound-wave ring rendered behind the floating PTT button.
 * Driven by live TX/RX RMS audio levels without per-frame allocations.
 */
class AudioWaveView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private var targetLevel = 0f
    private var smoothLevel = 0f
    private var phase = 0f
    private var waveColor = Color.parseColor("#FF9800")

    fun setWaveState(level: Float, color: Int) {
        val clean = if (level < 0.035f) 0f else level.coerceIn(0f, 1f)
        targetLevel = clean
        waveColor = color
        if (targetLevel > 0.035f || smoothLevel > 0.025f) {
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        smoothLevel += (targetLevel - smoothLevel) * 0.35f
        if (smoothLevel < 0.025f && targetLevel < 0.035f) {
            smoothLevel = 0f
            return
        }

        val cx = width / 2f
        val cy = height / 2f
        val maxR = (minOf(width, height) / 2f) - 2f
        val baseR = maxR * 0.72f
        val span = maxR - baseR

        phase = (phase + 0.14f) % 1f

        for (i in 0..1) {
            val p = (phase + i * 0.5f) % 1f
            val r = baseR + span * (0.25f + 0.75f * p) * smoothLevel
            val alpha = ((1f - p) * smoothLevel * 210f).toInt().coerceIn(0, 210)
            ringPaint.color = Color.argb(
                alpha,
                Color.red(waveColor),
                Color.green(waveColor),
                Color.blue(waveColor)
            )
            ringPaint.strokeWidth = (2.5f + 2f * smoothLevel) * resources.displayMetrics.density
            canvas.drawCircle(cx, cy, r, ringPaint)
        }

        if (smoothLevel > 0.015f || targetLevel > 0.015f) {
            postInvalidateOnAnimation()
        }
    }
}
