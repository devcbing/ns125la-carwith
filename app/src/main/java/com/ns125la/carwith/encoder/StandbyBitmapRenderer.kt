package com.ns125la.carwith.encoder

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface

/**
 * Renders a clean, dark-mode standby screen for the motorcycle dashboard while the phone
 * is auto-connected via BLE + Wi-Fi Direct and the rider has not yet tapped "Start Cast"
 * to switch the stream over to Amap navigation.
 */
object StandbyBitmapRenderer {

    fun render(
        width: Int,
        height: Int,
        title: String = "已自动连接手机",
        subtitle: String = "在手机点击「开始投屏」即可切换高德导航",
        footer: String = "NS125LA CarWith · 手机端可安心竖屏选点"
    ): Bitmap {
        val w = width.coerceAtLeast(320)
        val h = height.coerceAtLeast(240)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        // Deep midnight slate gradient background (high contrast in daylight, low glare at night)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                intArrayOf(
                    Color.parseColor("#0B1324"),
                    Color.parseColor("#111D35"),
                    Color.parseColor("#09101E")
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

        // Subtle outer frame border
        val inset = minOf(w, h) * 0.045f
        val frameRect = RectF(inset, inset, w - inset, h - inset)
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(65, 56, 189, 248)
            style = Paint.Style.STROKE
            strokeWidth = (minOf(w, h) * 0.005f).coerceAtLeast(2f)
        }
        canvas.drawRoundRect(frameRect, 24f, 24f, framePaint)

        val scale = minOf(w / 800f, h / 480f)
        val cx = w / 2f

        // Top status pill ("● 仪表通道已就绪")
        val pillText = "仪表通道已就绪"
        val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#34D399")
            textSize = 22f * scale
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.LEFT
        }
        val pillTextW = pillTextPaint.measureText(pillText)
        val dotR = 6f * scale
        val pillPadH = 22f * scale
        val pillGap = 12f * scale
        val pillW = pillPadH * 2f + dotR * 2f + pillGap + pillTextW
        val pillH = 44f * scale
        val pillTop = h * 0.20f
        val pillRect = RectF(cx - pillW / 2f, pillTop, cx + pillW / 2f, pillTop + pillH)

        val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(46, 52, 211, 153)
        }
        val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 52, 211, 153)
            style = Paint.Style.STROKE
            strokeWidth = 2f * scale
        }
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillBgPaint)
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillBorderPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#34D399")
        }
        val dotCx = pillRect.left + pillPadH + dotR
        val pillCy = pillRect.centerY()
        canvas.drawCircle(dotCx, pillCy, dotR, dotPaint)

        val pillFm = pillTextPaint.fontMetrics
        val pillTextY = pillCy - (pillFm.ascent + pillFm.descent) / 2f
        canvas.drawText(pillText, dotCx + dotR + pillGap, pillTextY, pillTextPaint)

        // Main title
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F8FAFC")
            textSize = 46f * scale
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(title, cx, h * 0.50f, titlePaint)

        // Subtitle
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#94A3B8")
            textSize = 24f * scale
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(subtitle, cx, h * 0.62f, subPaint)

        // Accent divider line
        val divHalfW = w * 0.16f
        val divY = h * 0.72f
        val divPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 56, 189, 248)
            strokeWidth = 2.5f * scale
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(cx - divHalfW, divY, cx + divHalfW, divY, divPaint)

        // Footer hint
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 19f * scale
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(footer, cx, h * 0.83f, footerPaint)

        return bmp
    }
}
