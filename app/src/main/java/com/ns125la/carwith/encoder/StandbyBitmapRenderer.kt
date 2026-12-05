package com.ns125la.carwith.encoder

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Renders a dark-mode animated standby screen with a live clock and subtle motion
 * for the motorcycle dashboard while connected in standby or paused during phone-side
 * portrait operation, so the rider can tell at a glance that the link is alive.
 */
object StandbyBitmapRenderer {

    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val secFormat = SimpleDateFormat("ss", Locale.getDefault())
    private val dateFormat = SimpleDateFormat("MM月dd日 EEEE", Locale.CHINA)

    fun render(
        width: Int,
        height: Int,
        nowMs: Long = System.currentTimeMillis(),
        statusText: String = "车机已连接 · 待机屏保",
        subtitle: String = "在手机点击「开始投屏」即可切换高德导航",
        footer: String = "NS125LA CarWith · 链路实时保活中",
        isPausedMode: Boolean = false
    ): Bitmap {
        val w = width.coerceAtLeast(320)
        val h = height.coerceAtLeast(240)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val scale = minOf(w / 800f, h / 480f)
        val cx = w / 2f

        // Smooth 4-second cycle phase [0, 2π) for breathing/orbital animations
        val cycleSec = (nowMs % 4000L) / 4000f
        val phase = (cycleSec * 2f * PI).toFloat()
        val pulse = (sin(phase.toDouble()).toFloat() + 1f) * 0.5f // 0..1

        // Deep midnight slate gradient background
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                intArrayOf(
                    Color.parseColor("#08101E"),
                    Color.parseColor("#0F1B33"),
                    Color.parseColor("#070D19")
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

        // Subtle drifting ambient glow behind the clock so motion is unmistakable
        val glowCx = cx + cos(phase.toDouble()).toFloat() * (w * 0.08f)
        val glowCy = h * 0.44f + sin(phase.toDouble()).toFloat() * (h * 0.03f)
        val glowRadius = minOf(w, h) * (0.42f + 0.05f * pulse)
        val glowColor = if (isPausedMode) {
            Color.argb((38 + 24 * pulse).toInt(), 56, 189, 248) // sky cyan
        } else {
            Color.argb((36 + 24 * pulse).toInt(), 52, 211, 153) // emerald
        }
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                glowCx, glowCy, glowRadius,
                intArrayOf(glowColor, Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(glowCx, glowCy, glowRadius, glowPaint)

        // Outer frame border
        val inset = minOf(w, h) * 0.042f
        val frameRect = RectF(inset, inset, w - inset, h - inset)
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((45 + 35 * pulse).toInt(), 56, 189, 248)
            style = Paint.Style.STROKE
            strokeWidth = (minOf(w, h) * 0.005f).coerceAtLeast(2f)
        }
        canvas.drawRoundRect(frameRect, 24f * scale, 24f * scale, framePaint)

        // Top status pill with breathing live dot
        val accentColor = if (isPausedMode) {
            Color.parseColor("#38BDF8")
        } else {
            Color.parseColor("#34D399")
        }
        val accentRgb = if (isPausedMode) intArrayOf(56, 189, 248) else intArrayOf(52, 211, 153)

        val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            textSize = 21f * scale
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.LEFT
        }
        val pillTextW = pillTextPaint.measureText(statusText)
        val dotR = 6f * scale
        val pillPadH = 22f * scale
        val pillGap = 12f * scale
        val pillW = pillPadH * 2f + dotR * 2f + pillGap + pillTextW
        val pillH = 42f * scale
        val pillTop = h * 0.13f
        val pillRect = RectF(cx - pillW / 2f, pillTop, cx + pillW / 2f, pillTop + pillH)

        val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(42, accentRgb[0], accentRgb[1], accentRgb[2])
        }
        val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, accentRgb[0], accentRgb[1], accentRgb[2])
            style = Paint.Style.STROKE
            strokeWidth = 2f * scale
        }
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillBgPaint)
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillBorderPaint)

        val dotCx = pillRect.left + pillPadH + dotR
        val pillCy = pillRect.centerY()
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((70 + 110 * pulse).toInt(), accentRgb[0], accentRgb[1], accentRgb[2])
        }
        canvas.drawCircle(dotCx, pillCy, dotR * (1.2f + 0.7f * pulse), haloPaint)
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
        }
        canvas.drawCircle(dotCx, pillCy, dotR, dotPaint)

        val pillFm = pillTextPaint.fontMetrics
        val pillTextY = pillCy - (pillFm.ascent + pillFm.descent) / 2f
        canvas.drawText(statusText, dotCx + dotR + pillGap, pillTextY, pillTextPaint)

        // Live digital clock: HH:mm + smaller :ss
        val nowDate = Date(nowMs)
        val hmText = timeFormat.format(nowDate)
        val secText = secFormat.format(nowDate)
        val dateText = dateFormat.format(nowDate)

        val hmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F8FAFC")
            textSize = 104f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }
        val secPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            textSize = 42f * scale
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }

        val hmW = hmPaint.measureText(hmText)
        val secW = secPaint.measureText(":$secText")
        val clockGap = 8f * scale
        val totalClockW = hmW + clockGap + secW
        val clockStartX = cx - totalClockW / 2f
        val clockBaselineY = h * 0.50f

        canvas.drawText(hmText, clockStartX, clockBaselineY, hmPaint)
        canvas.drawText(":$secText", clockStartX + hmW + clockGap, clockBaselineY - 8f * scale, secPaint)

        // Date line under clock
        val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CBD5E1")
            textSize = 23f * scale
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(dateText, cx, h * 0.60f, datePaint)

        // Subtitle
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#94A3B8")
            textSize = 22f * scale
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(subtitle, cx, h * 0.70f, subPaint)

        // Subtle animated progress / heartbeat bar
        val barW = w * 0.34f
        val barH = (4f * scale).coerceAtLeast(3f)
        val barLeft = cx - barW / 2f
        val barY = h * 0.77f
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(45, 148, 163, 184)
        }
        canvas.drawRoundRect(
            RectF(barLeft, barY, barLeft + barW, barY + barH),
            barH / 2f, barH / 2f, trackPaint
        )

        val sweepW = barW * 0.28f
        val sweepOffset = ((cycleSec * 2f) % 1f) * (barW - sweepW)
        val runnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, accentRgb[0], accentRgb[1], accentRgb[2])
        }
        canvas.drawRoundRect(
            RectF(barLeft + sweepOffset, barY, barLeft + sweepOffset + sweepW, barY + barH),
            barH / 2f, barH / 2f, runnerPaint
        )

        // Footer hint
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 18f * scale
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(footer, cx, h * 0.87f, footerPaint)

        return bmp
    }
}
