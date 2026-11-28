package com.ns125la.carwith.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Full-screen pastel morning-ride scenic backdrop behind the floating map screen:
 * soft sky gradient, sun glow, drifting clouds, layered mint hills, gently moving road,
 * and an anime-style NS125LA ("小拉") cruising above the bottom action bar.
 */
class RidingSceneBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var phase = 0f
    private var ridingFast = false
    private var showScooterScene = false

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 6400L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    private val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B8FFFFFF")
        style = Paint.Style.FILL
    }
    private val farHillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D5EFEA")
        style = Paint.Style.FILL
    }
    private val nearHillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C2E8DF")
        style = Paint.Style.FILL
    }
    private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DCE9F5")
        style = Paint.Style.FILL
    }
    private val roadEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C6DCEF")
        style = Paint.Style.STROKE
    }
    private val roadLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8AC1E6")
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
        color = Color.parseColor("#661CA3EC")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val farHillPath = Path()
    private val nearHillPath = Path()
    private val bodyPath = Path()
    private val panelPath = Path()
    private val seatPath = Path()
    private val fenderPath = Path()

    fun setRidingActive(active: Boolean) {
        if (ridingFast == active) return
        ridingFast = active
        animator.duration = if (active) 3000L else 6400L
    }

    fun setShowScooterScene(show: Boolean) {
        if (showScooterScene == show) return
        showScooterScene = show
        invalidate()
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
        if (w <= 0 || h <= 0) return

        skyPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                Color.parseColor("#D6EEFF"),
                Color.parseColor("#ECF7FF"),
                Color.parseColor("#F5FBFF"),
                Color.parseColor("#E6F5F0")
            ),
            floatArrayOf(0f, 0.32f, 0.68f, 1f),
            Shader.TileMode.CLAMP
        )

        sunPaint.shader = RadialGradient(
            w * 0.84f, h * 0.14f, w * 0.45f,
            Color.parseColor("#66FFF3D1"),
            Color.parseColor("#00FFF3D1"),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. Sky + warm morning sun glow
        canvas.drawRect(0f, 0f, w, h, skyPaint)
        canvas.drawRect(0f, 0f, w, h * 0.45f, sunPaint)

        // 2. Soft drifting clouds in upper & mid sky
        drawCloud(canvas, wrapX(w * 0.20f - phase * w, w + dp(120f)) - dp(60f), h * 0.13f, dp(16f))
        drawCloud(canvas, wrapX(w * 0.78f - phase * w, w + dp(120f)) - dp(60f), h * 0.19f, dp(13f))
        drawCloud(canvas, wrapX(w * 0.48f - phase * w, w + dp(120f)) - dp(60f), h * 0.62f, dp(14f))

        // 3. Layered pastel hills near lower area
        val roadTop = if (showScooterScene) h * 0.80f else h * 0.90f
        farHillPath.reset()
        farHillPath.moveTo(0f, roadTop)
        farHillPath.quadTo(w * 0.22f, roadTop - h * 0.12f, w * 0.55f, roadTop - h * 0.05f)
        farHillPath.quadTo(w * 0.82f, roadTop - h * 0.09f, w, roadTop - h * 0.03f)
        farHillPath.lineTo(w, h)
        farHillPath.lineTo(0f, h)
        farHillPath.close()
        canvas.drawPath(farHillPath, farHillPaint)

        nearHillPath.reset()
        nearHillPath.moveTo(0f, roadTop - h * 0.02f)
        nearHillPath.quadTo(w * 0.30f, roadTop - h * 0.07f, w * 0.62f, roadTop)
        nearHillPath.quadTo(w * 0.84f, roadTop - h * 0.06f, w, roadTop - h * 0.01f)
        nearHillPath.lineTo(w, h)
        nearHillPath.lineTo(0f, h)
        nearHillPath.close()
        canvas.drawPath(nearHillPath, nearHillPaint)

        // Only draw road + cruising scooter in landscape mode where the lower stage is open
        if (!showScooterScene) return

        // 4. Scenic road strip spanning bottom area
        canvas.drawRect(0f, roadTop, w, h, roadPaint)
        roadEdgePaint.strokeWidth = dp(1.4f)
        canvas.drawLine(0f, roadTop, w, roadTop, roadEdgePaint)

        val dashLen = dp(22f)
        val gapLen = dp(18f)
        val dashCycle = dashLen + gapLen
        val dashOffset = (phase * dashCycle * 6f) % dashCycle
        roadLinePaint.strokeWidth = dp(2.4f)
        roadLinePaint.pathEffect = DashPathEffect(floatArrayOf(dashLen, gapLen), dashOffset)
        val roadLineY = roadTop + dp(16f)
        canvas.drawLine(0f, roadLineY, w, roadLineY, roadLinePaint)

        // 5. Little LA ("小拉") cruising smoothly along the scenic road
        val bobY = (sin(phase * 2.0 * PI * 4.0) * dp(1.3f)).toFloat()
        val scooterX = w * 0.50f
        val wheelY = roadTop + dp(4f)
        drawScooter(canvas, scooterX, wheelY, bobY)

        // 6. Gentle breeze trails behind scooter
        val windShift = (phase * dp(20f)) % dp(20f)
        windPaint.strokeWidth = dp(1.8f)
        val windBaseX = scooterX - dp(38f) - windShift * 0.35f
        canvas.drawLine(windBaseX - dp(18f), wheelY - dp(23f) + bobY, windBaseX, wheelY - dp(23f) + bobY, windPaint)
        canvas.drawLine(windBaseX - dp(11f), wheelY - dp(15f) + bobY, windBaseX + dp(4f), wheelY - dp(15f) + bobY, windPaint)
    }

    private fun drawCloud(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        canvas.drawCircle(cx, cy, r, cloudPaint)
        canvas.drawCircle(cx - r * 0.92f, cy + r * 0.26f, r * 0.72f, cloudPaint)
        canvas.drawCircle(cx + r * 0.95f, cy + r * 0.22f, r * 0.78f, cloudPaint)
    }

    private fun drawScooter(canvas: Canvas, cx: Float, wheelY: Float, bobY: Float) {
        val s = dp(1.05f)
        strokePaint.strokeWidth = 2.0f * s

        fillPaint.color = Color.parseColor("#221E3A5F")
        canvas.drawRoundRect(cx - 26 * s, wheelY + 5.5f * s, cx + 26 * s, wheelY + 9 * s, 4 * s, 4 * s, fillPaint)

        val rearX = cx - 17 * s
        val frontX = cx + 17 * s
        drawWheel(canvas, rearX, wheelY, 7.6f * s)
        drawWheel(canvas, frontX, wheelY, 7.6f * s)

        canvas.save()
        canvas.translate(0f, bobY)

        canvas.drawLine(cx - 27 * s, wheelY - 19 * s, cx - 21 * s, wheelY - 19 * s, strokePaint)

        canvas.drawLine(cx + 11 * s, wheelY - 29 * s, cx + 8.5f * s, wheelY - 35 * s, strokePaint)
        fillPaint.color = Color.parseColor("#E0F4FF")
        canvas.drawCircle(cx + 7.5f * s, wheelY - 36.5f * s, 3f * s, fillPaint)
        canvas.drawCircle(cx + 7.5f * s, wheelY - 36.5f * s, 3f * s, strokePaint)

        canvas.drawLine(cx + 13.5f * s, wheelY - 10 * s, frontX, wheelY, strokePaint)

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
        val s = dp(1.05f)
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
