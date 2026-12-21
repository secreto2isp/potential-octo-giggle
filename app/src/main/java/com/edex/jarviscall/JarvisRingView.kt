package com.edex.jarviscall

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class JarvisRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode {
        IDLE,
        LISTENING,
        THINKING,
        RINGING,
        SPEAKING
    }

    private var mode: Mode = Mode.IDLE

    private val rectOuter = RectF()
    private val rectMid = RectF()
    private val rectInner = RectF()

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun setMode(newMode: Mode) {
        if (mode != newMode) {
            mode = newMode
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val maxR = min(w, h) * 0.45f
        val t = SystemClock.uptimeMillis() / 1000f

        val primaryColor = when (mode) {
            Mode.IDLE -> Color.parseColor("#4400E5FF")
            Mode.LISTENING -> Color.parseColor("#00E5FF")
            Mode.THINKING -> Color.parseColor("#00F0FF")
            Mode.RINGING -> Color.parseColor("#FBBF24")
            Mode.SPEAKING -> Color.parseColor("#36E28A")
        }

        val speedFactor = when (mode) {
            Mode.IDLE -> 12f
            Mode.LISTENING -> 28f
            Mode.THINKING -> 95f
            Mode.RINGING -> 75f
            Mode.SPEAKING -> 55f
        }

        val pulse = 0.5f + 0.5f * sin(t * if (mode == Mode.RINGING) 8f else 3f)

        // Core radial glow
        glowPaint.color = primaryColor
        glowPaint.alpha = (35 + (pulse * 55).toInt()).coerceIn(20, 110)
        canvas.drawCircle(cx, cy, maxR * (0.28f + 0.05f * pulse), glowPaint)

        // Outer tick marks
        tickPaint.color = primaryColor
        val tickCount = 36
        for (i in 0 until tickCount) {
            val angleDeg = i * (360f / tickCount) + (t * speedFactor * 0.35f)
            val rad = Math.toRadians(angleDeg.toDouble())
            val r1 = maxR * 0.92f
            val r2 = if (i % 3 == 0) maxR else maxR * 0.96f
            tickPaint.alpha = if (i % 3 == 0) 210 else 95
            canvas.drawLine(
                cx + (r1 * cos(rad)).toFloat(),
                cy + (r1 * sin(rad)).toFloat(),
                cx + (r2 * cos(rad)).toFloat(),
                cy + (r2 * sin(rad)).toFloat(),
                tickPaint
            )
        }

        // Outer rotating arcs
        val rOuter = maxR * 0.82f
        rectOuter.set(cx - rOuter, cy - rOuter, cx + rOuter, cy + rOuter)
        ringPaint.color = primaryColor
        ringPaint.strokeWidth = 6f
        ringPaint.alpha = 225
        val a1 = (t * speedFactor) % 360f
        canvas.drawArc(rectOuter, a1, 110f, false, ringPaint)
        canvas.drawArc(rectOuter, a1 + 180f, 110f, false, ringPaint)

        // Middle counter-rotating segmented arcs
        val rMid = maxR * 0.64f
        rectMid.set(cx - rMid, cy - rMid, cx + rMid, cy + rMid)
        ringPaint.strokeWidth = 4.5f
        ringPaint.alpha = 180
        val a2 = -(t * speedFactor * 1.4f) % 360f
        canvas.drawArc(rectMid, a2, 75f, false, ringPaint)
        canvas.drawArc(rectMid, a2 + 120f, 75f, false, ringPaint)
        canvas.drawArc(rectMid, a2 + 240f, 75f, false, ringPaint)

        // Inner core ring
        val rInner = maxR * 0.42f
        rectInner.set(cx - rInner, cy - rInner, cx + rInner, cy + rInner)
        ringPaint.strokeWidth = 3f
        ringPaint.alpha = (140 + (pulse * 110).toInt()).coerceIn(100, 255)
        canvas.drawArc(rectInner, a1 * 1.8f, 260f, false, ringPaint)

        postInvalidateOnAnimation()
    }
}
