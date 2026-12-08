package com.ns125la.carwith.encoder

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * High-contrast millisecond clock frame rendered for end-to-end glass-to-glass latency testing.
 * Displayed simultaneously on the phone and cast to the motorcycle dashboard so photographing
 * both screens side by side yields the exact latency in milliseconds.
 */
object LatencyClockBitmapRenderer {

    private val clockFormat = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

    fun formatTimestamp(nowMs: Long = System.currentTimeMillis()): String {
        return clockFormat.get()!!.format(Date(nowMs))
    }

    fun render(
        width: Int,
        height: Int,
        nowMs: Long = System.currentTimeMillis(),
        frameSeq: Long = 0L,
        targetFps: Int = 24,
        pendingQueue: Int = 0
    ): Bitmap {
        val w = width.coerceAtLeast(320)
        val h = height.coerceAtLeast(240)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val scale = minOf(w / 800f, h / 480f)

        // Pure black background for crisp photography on TFT displays
        canvas.drawColor(Color.BLACK)

        val timeText = formatTimestamp(nowMs)
        val msPart = (nowMs % 1000L).toFloat() / 1000f

        // Header line
        val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#38BDF8")
            textSize = 26f * scale
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(
            "MOTO HI 延迟测试  |  #${frameSeq.toString().padStart(5, '0')}  |  ${targetFps}fps  Q=$pendingQueue",
            w * 0.5f,
            64f * scale,
            headerPaint
        )

        // Huge monospace HH:mm:ss.SSS clock
        val clockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 112f * scale
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val maxClockW = w * 0.90f
        val measuredW = clockPaint.measureText(timeText)
        if (measuredW > maxClockW && measuredW > 0f) {
            clockPaint.textSize *= (maxClockW / measuredW)
        }
        canvas.drawText(timeText, w * 0.5f, h * 0.52f, clockPaint)

        // 1-second sweep bar with 100ms tick marks for visual frame-step inspection
        val barLeft = w * 0.08f
        val barRight = w * 0.92f
        val barTop = h * 0.65f
        val barBottom = barTop + 26f * scale
        val barRadius = 13f * scale

        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E293B")
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(barLeft, barTop, barRight, barBottom), barRadius, barRadius, trackPaint)

        val fillRight = barLeft + (barRight - barLeft) * msPart
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if ((nowMs / 1000L) % 2L == 0L) Color.parseColor("#22C55E") else Color.parseColor("#38BDF8")
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(barLeft, barTop, fillRight.coerceAtLeast(barLeft + 6f * scale), barBottom), barRadius, barRadius, fillPaint)

        val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            strokeWidth = 2f * scale
        }
        for (i in 1..9) {
            val tx = barLeft + (barRight - barLeft) * (i / 10f)
            canvas.drawLine(tx, barTop, tx, barBottom, tickPaint)
        }

        // Bottom instructions
        val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#94A3B8")
            textSize = 22f * scale
            typeface = Typeface.DEFAULT
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(
            "手机与仪表同框拍照，两处时间相减即为端到端延迟",
            w * 0.5f,
            h - 46f * scale,
            hintPaint
        )

        return bmp
    }
}
