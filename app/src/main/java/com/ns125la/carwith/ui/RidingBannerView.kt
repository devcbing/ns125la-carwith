package com.ns125la.carwith.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Lightweight, fresh pastel riding animation featuring an anime-style NS125LA ("小拉")
 * cruising along a gentle sky-and-road strip when the preview is in compact landscape mode.
 */
class RidingBannerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var phase = 0f
    private var ridingFast = false

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 3200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    private val bgRect = RectF()
    private val clipPath = Path()
    private val hillPath = Path()
    private val bodyPath = Path()
    private val panelPath = Path()
    private val seatPath = Path()
    private val fenderPath = Path()

    private val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CCFFFFFF")
        style = Paint.Style.FILL
    }
    private val hillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DDF2EC")
        style = Paint.Style.FILL
    }
    private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E3EDF7")
        style = Paint.Style.FILL
    }
    private val roadLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9CC9E8")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1E3A5F")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val windPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#771CA3EC")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E1EAF3")
        style = Paint.Style.STROKE
    }

    fun setRidingActive(active: Boolean) {
        if (ridingFast == active) return
        ridingFast = active
        animator.duration = if (active) 1600L else 3600L
    }

    private fun updateAnimationState() {
        val shouldRun = isAttachedToWindow && isShown
        if (shouldRun) {
            when {
                animator.isPaused -> animator.resume()
                !animator.isRunning -> animator.start()
            }
        } else if (animator.isRunning && !animator.isPaused) {
            animator.pause()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimationState()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateAnimationState()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateAnimationState()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        bgRect.set(0f, 0f, w.toFloat(), h.toFloat())
        val r = dp(18f)
        clipPath.reset()
        clipPath.addRoundRect(bgRect, r, r, Path.Direction.CW)
        skyPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            Color.parseColor("#DCF2FF"),
            Color.parseColor("#F7FBFF"),
            Shader.TileMode.CLAMP
        )
        borderPaint.strokeWidth = dp(1f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val save = canvas.save()
        canvas.clipPath(clipPath)

        // 1. Sky backdrop
        canvas.drawRect(bgRect, skyPaint)

        // 2. Drifting soft clouds
        drawCloud(canvas, wrapX(w * 0.22f - phase * w, w + dp(80f)) - dp(40f), h * 0.26f, dp(11f))
        drawCloud(canvas, wrapX(w * 0.72f - phase * w, w + dp(80f)) - dp(40f), h * 0.20f, dp(9f))
        drawCloud(canvas, wrapX(w * 1.05f - phase * w, w + dp(80f)) - dp(40f), h * 0.34f, dp(8f))

        // 3. Soft distant rolling hills
        val roadTop = h * 0.74f
        hillPath.reset()
        hillPath.moveTo(0f, roadTop)
        hillPath.quadTo(w * 0.25f, h * 0.50f, w * 0.52f, roadTop)
        hillPath.quadTo(w * 0.78f, h * 0.56f, w, roadTop)
        hillPath.lineTo(w, h)
        hillPath.lineTo(0f, h)
        hillPath.close()
        canvas.drawPath(hillPath, hillPaint)

        // 4. Road surface & animated dashed center line
        canvas.drawRect(0f, roadTop, w, h, roadPaint)
        val dashLen = dp(18f)
        val gapLen = dp(16f)
        val dashCycle = dashLen + gapLen
        val dashOffset = (phase * dashCycle * 4f) % dashCycle
        roadLinePaint.strokeWidth = dp(2.2f)
        roadLinePaint.pathEffect = DashPathEffect(floatArrayOf(dashLen, gapLen), dashOffset)
        val roadMidY = roadTop + (h - roadTop) * 0.52f
        canvas.drawLine(0f, roadMidY, w, roadMidY, roadLinePaint)

        // 5. Anime NS125LA ("小拉") cruising smoothly in center
        val bobY = (sin(phase * 2.0 * PI * 2.0) * dp(1.4f)).toFloat()
        val scooterCenterX = w * 0.5f
        val wheelY = roadTop + dp(4f)
        drawScooter(canvas, scooterCenterX, wheelY, bobY)

        // 6. Breeze lines trailing behind scooter
        val windShift = (phase * dp(16f)) % dp(16f)
        windPaint.strokeWidth = dp(1.8f)
        val windBaseX = scooterCenterX - dp(36f) - windShift * 0.4f
        canvas.drawLine(windBaseX - dp(16f), wheelY - dp(22f) + bobY, windBaseX, wheelY - dp(22f) + bobY, windPaint)
        canvas.drawLine(windBaseX - dp(10f), wheelY - dp(15f) + bobY, windBaseX + dp(4f), wheelY - dp(15f) + bobY, windPaint)

        canvas.restoreToCount(save)

        // Subtle rounded border
        val r = dp(18f)
        canvas.drawRoundRect(
            dp(0.5f), dp(0.5f), w - dp(0.5f), h - dp(0.5f),
            r, r, borderPaint
        )
    }

    private fun drawCloud(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        canvas.drawCircle(cx, cy, r, cloudPaint)
        canvas.drawCircle(cx - r * 0.9f, cy + r * 0.25f, r * 0.72f, cloudPaint)
        canvas.drawCircle(cx + r * 0.95f, cy + r * 0.22f, r * 0.78f, cloudPaint)
    }

    private fun drawScooter(canvas: Canvas, cx: Float, wheelY: Float, bobY: Float) {
        val s = dp(1f)
        strokePaint.strokeWidth = 2.0f * s

        // Soft shadow on road
        fillPaint.color = Color.parseColor("#241E3A5F")
        canvas.drawRoundRect(cx - 26 * s, wheelY + 5.5f * s, cx + 26 * s, wheelY + 9 * s, 4 * s, 4 * s, fillPaint)

        // Wheels (fixed to road with tiny vertical suspension feel)
        val rearX = cx - 17 * s
        val frontX = cx + 17 * s
        drawWheel(canvas, rearX, wheelY, 7.6f * s)
        drawWheel(canvas, frontX, wheelY, 7.6f * s)

        // Apply subtle suspension bounce to body
        canvas.save()
        canvas.translate(0f, bobY)

        // Rear grab rail
        canvas.drawLine(cx - 27 * s, wheelY - 19 * s, cx - 21 * s, wheelY - 19 * s, strokePaint)

        // Mirror
        canvas.drawLine(cx + 11 * s, wheelY - 29 * s, cx + 8.5f * s, wheelY - 35 * s, strokePaint)
        fillPaint.color = Color.parseColor("#E0F4FF")
        canvas.drawCircle(cx + 7.5f * s, wheelY - 36.5f * s, 3f * s, fillPaint)
        canvas.drawCircle(cx + 7.5f * s, wheelY - 36.5f * s, 3f * s, strokePaint)

        // Front fork
        canvas.drawLine(cx + 13.5f * s, wheelY - 10 * s, frontX, wheelY, strokePaint)

        // Cream-White Retro Body
        bodyPath.reset()
        bodyPath.moveTo(cx - 24 * s, wheelY - 16 * s)
        bodyPath.cubicTo(cx - 25.5f * s, wheelY - 11 * s, cx - 24 * s, wheelY - 5 * s, cx - 20 * s, wheelY - 3.5f * s)
        bodyPath.lineTo(cx - 9 * s, wheelY - 3.5f * s)
        bodyPath.lineTo(cx - 5 * s, wheelY - 1.2f * s)
        bodyPath.lineTo(cx + 7.5f * s, wheelY - 1.2f * s)
        bodyPath.quadTo(cx + 11 * s, wheelY - 1.5f * s, cx + 12.5f * s, wheelY - 6 * s)
        bodyPath.lineTo(cx + 17 * s, wheelY - 21.5f * s)
        bodyPath.quadTo(cx + 17.5f * s, wheelY - 25.5f * s, cx + 13 * s, wheelY - 26 * s)
        bodyPath.lineTo(cx + 10 * s, wheelY - 26 * s)
        bodyPath.lineTo(cx + 8 * s, wheelY - 10 * s)
        bodyPath.quadTo(cx + 7 * s, wheelY - 6.5f * s, cx + 2.5f * s, wheelY - 6.5f * s)
        bodyPath.lineTo(cx - 3 * s, wheelY - 6.5f * s)
        bodyPath.quadTo(cx - 4.5f * s, wheelY - 14.5f * s, cx - 9 * s, wheelY - 16.5f * s)
        bodyPath.close()

        fillPaint.color = Color.parseColor("#FFFDF9")
        canvas.drawPath(bodyPath, fillPaint)
        canvas.drawPath(bodyPath, strokePaint)

        // Coral-Red Side Panel
        panelPath.reset()
        panelPath.addRoundRect(
            cx - 22.5f * s, wheelY - 13.5f * s,
            cx - 8.5f * s, wheelY - 6.2f * s,
            3.5f * s, 3.5f * s, Path.Direction.CW
        )
        fillPaint.color = Color.parseColor("#F26B6B")
        canvas.drawPath(panelPath, fillPaint)
        strokePaint.strokeWidth = 1.5f * s
        canvas.drawPath(panelPath, strokePaint)

        // Caramel Retro Seat
        seatPath.reset()
        seatPath.addRoundRect(
            cx - 23 * s, wheelY - 21 * s,
            cx - 3.5f * s, wheelY - 16 * s,
            3.5f * s, 3.5f * s, Path.Direction.CW
        )
        fillPaint.color = Color.parseColor("#D98A5F")
        strokePaint.strokeWidth = 1.9f * s
        canvas.drawPath(seatPath, fillPaint)
        canvas.drawPath(seatPath, strokePaint)

        // Headlight cowling + iconic round headlight
        fillPaint.color = Color.parseColor("#FFFDF9")
        canvas.drawRoundRect(
            cx + 8.5f * s, wheelY - 31.5f * s,
            cx + 18.5f * s, wheelY - 25.5f * s,
            3 * s, 3 * s, fillPaint
        )
        canvas.drawRoundRect(
            cx + 8.5f * s, wheelY - 31.5f * s,
            cx + 18.5f * s, wheelY - 25.5f * s,
            3 * s, 3 * s, strokePaint
        )

        fillPaint.color = Color.parseColor("#FFF0A8")
        canvas.drawCircle(cx + 19f * s, wheelY - 27.5f * s, 3.4f * s, fillPaint)
        canvas.drawCircle(cx + 19f * s, wheelY - 27.5f * s, 3.4f * s, strokePaint)

        // Front Coral-Red Fender
        fenderPath.reset()
        fenderPath.moveTo(cx + 10.5f * s, wheelY - 6.2f * s)
        fenderPath.quadTo(cx + 18f * s, wheelY - 12.2f * s, cx + 24.5f * s, wheelY - 7f * s)
        fenderPath.quadTo(cx + 18f * s, wheelY - 5.5f * s, cx + 10.5f * s, wheelY - 6.2f * s)
        fenderPath.close()
        fillPaint.color = Color.parseColor("#F26B6B")
        canvas.drawPath(fenderPath, fillPaint)
        canvas.drawPath(fenderPath, strokePaint)

        canvas.restore()
    }

    private fun drawWheel(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        val s = dp(1f)
        fillPaint.color = Color.parseColor("#2A3E59")
        canvas.drawCircle(cx, cy, radius, fillPaint)
        strokePaint.strokeWidth = 1.8f * s
        canvas.drawCircle(cx, cy, radius, strokePaint)

        fillPaint.color = Color.WHITE
        canvas.drawCircle(cx, cy, radius * 0.52f, fillPaint)
        strokePaint.strokeWidth = 1.2f * s
        canvas.drawCircle(cx, cy, radius * 0.52f, strokePaint)

        fillPaint.color = Color.parseColor("#1E3A5F")
        canvas.drawCircle(cx, cy, radius * 0.18f, fillPaint)
    }

    private fun wrapX(x: Float, span: Float): Float {
        var v = x % span
        if (v < 0f) v += span
        return v
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
