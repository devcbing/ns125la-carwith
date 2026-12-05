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
import kotlin.math.PI
import kotlin.math.sin

/**
 * Renders a pure-black OLED luxury dashboard standby screen (Plan 4: CarPlay / OLED Info Cards)
 * tailored for 800x480 (NS125LA) and 1024x600 (NWG150) motorcycle TFT displays.
 *
 * Layout:
 * - Pure #000000 OLED background blending seamlessly into the physical display bezel.
 * - Left 54%: Oversized soft-white clock (HH:mm), date/weekday, and understated vehicle badge.
 * - Right 46%: Three borderless ultra-dark charcoal (#141416) OLED rounded cards:
 *   1) Live status card with calm breathing indicator dot.
 *   2) BLE / Wi-Fi link readiness card.
 *   3) Phone battery card with live percentage and low-battery amber alert (<20%).
 */
object StandbyBitmapRenderer {

    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFormat = SimpleDateFormat("M月d日 · E", Locale.CHINA)

    fun render(
        width: Int,
        height: Int,
        nowMs: Long = System.currentTimeMillis(),
        statusText: String = "待机 · 可开始投屏",
        linkText: String = "BLE 已就绪 · Wi-Fi 已连接",
        vehicleLabel: String = "NS125LA",
        phoneBatteryPct: Int = -1,
        isPausedMode: Boolean = false
    ): Bitmap {
        val w = width.coerceAtLeast(320)
        val h = height.coerceAtLeast(240)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val scale = minOf(w / 800f, h / 480f)

        // Pure OLED pitch-black background
        canvas.drawColor(Color.BLACK)

        // Calm 8-second breathing phase for the status indicator dot
        val cycle = (nowMs % 8000L) / 8000f
        val pulse = (sin(cycle * 2.0 * PI).toFloat() + 1f) * 0.5f // 0..1

        val padX = 44f * scale
        val padY = 44f * scale
        val leftX = padX
        val rightColLeft = w * 0.525f
        val rightColRight = w - padX

        // ================= LEFT 52%: Clock + Date + Vehicle Emblem =================
        val nowDate = Date(nowMs)
        val timeText = timeFormat.format(nowDate)
        val dateText = dateFormat.format(nowDate)

        val clockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#ECECF0") // Soft OLED white, high contrast without glare
            textSize = 128f * scale
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            textAlign = Paint.Align.LEFT
            letterSpacing = -0.02f
        }
        // Fallback to clean sans-serif if font fits tightly
        val maxClockW = rightColLeft - leftX - 24f * scale
        val measuredClockW = clockPaint.measureText(timeText)
        if (measuredClockW > maxClockW && measuredClockW > 0f) {
            clockPaint.textSize *= (maxClockW / measuredClockW)
        }
        val clockBaselineY = h * 0.45f
        canvas.drawText(timeText, leftX, clockBaselineY, clockPaint)

        val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#B4B4BC")
            textSize = 30f * scale
            typeface = Typeface.DEFAULT
            textAlign = Paint.Align.LEFT
        }
        canvas.drawText(dateText, leftX + 4f * scale, clockBaselineY + 54f * scale, datePaint)

        // Minimal understated vehicle emblem at bottom-left (three tapered bars + model name)
        val badgeY = h - padY - 18f * scale
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#9A9AA2")
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 3.5f * scale
        }
        val barStartX = leftX + 4f * scale
        canvas.drawLine(barStartX, badgeY - 11f * scale, barStartX + 26f * scale, badgeY - 11f * scale, barPaint)
        canvas.drawLine(barStartX + 3f * scale, badgeY - 3f * scale, barStartX + 23f * scale, badgeY - 3f * scale, barPaint)
        canvas.drawLine(barStartX + 7f * scale, badgeY + 5f * scale, barStartX + 19f * scale, badgeY + 5f * scale, barPaint)

        val vehiclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#8E8E93")
            textSize = 24f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.06f
            textAlign = Paint.Align.LEFT
        }
        canvas.drawText(
            vehicleLabel.ifBlank { "MOTO HI" },
            barStartX + 38f * scale,
            badgeY + 4f * scale,
            vehiclePaint
        )

        // ================= RIGHT 47%: 3 Borderless Ultra-Dark OLED Cards =================
        val cardGap = 18f * scale
        val totalCardsH = h - padY * 2f
        val cardH = (totalCardsH - cardGap * 2f) / 3f
        val cardRadius = 22f * scale

        val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#141416")
            style = Paint.Style.FILL
        }
        val cardSubtleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(26, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = 1f * scale
        }

        val cardTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F2F2F7")
            textSize = 22f * scale
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.LEFT
        }
        val cardBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D1D1D6")
            textSize = 21f * scale
            typeface = Typeface.DEFAULT
            textAlign = Paint.Align.LEFT
        }

        // Card 1: Primary Status Card with calm breathing indicator dot
        val c1Rect = RectF(rightColLeft, padY, rightColRight, padY + cardH)
        canvas.drawRoundRect(c1Rect, cardRadius, cardRadius, cardBgPaint)
        canvas.drawRoundRect(c1Rect, cardRadius, cardRadius, cardSubtleStroke)

        val dotColor = if (isPausedMode) Color.parseColor("#FF9F0A") else Color.parseColor("#0A84FF")
        val dotRgb = if (isPausedMode) intArrayOf(255, 159, 10) else intArrayOf(10, 132, 255)
        val dotCx = c1Rect.left + 32f * scale
        val dotCy = c1Rect.centerY()
        val dotR = 8f * scale

        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((45 + 65 * pulse).toInt(), dotRgb[0], dotRgb[1], dotRgb[2])
        }
        canvas.drawCircle(dotCx, dotCy, dotR * (1.45f + 0.45f * pulse), haloPaint)
        val solidDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = dotColor
        }
        canvas.drawCircle(dotCx, dotCy, dotR, solidDotPaint)

        drawEllipsizedCenteredText(
            canvas = canvas,
            text = statusText,
            paint = cardTitlePaint,
            x = dotCx + 22f * scale,
            cy = dotCy,
            maxWidth = c1Rect.right - (dotCx + 22f * scale) - 18f * scale
        )

        // Card 2: Link Status Card (BLE + Wi-Fi)
        val c2Top = c1Rect.bottom + cardGap
        val c2Rect = RectF(rightColLeft, c2Top, rightColRight, c2Top + cardH)
        canvas.drawRoundRect(c2Rect, cardRadius, cardRadius, cardBgPaint)
        canvas.drawRoundRect(c2Rect, cardRadius, cardRadius, cardSubtleStroke)

        val linkDotCx = c2Rect.left + 32f * scale
        val linkDotCy = c2Rect.centerY()
        val linkDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#30D158")
        }
        canvas.drawCircle(linkDotCx, linkDotCy, 5.5f * scale, linkDotPaint)

        drawEllipsizedCenteredText(
            canvas = canvas,
            text = linkText,
            paint = cardBodyPaint,
            x = linkDotCx + 20f * scale,
            cy = linkDotCy,
            maxWidth = c2Rect.right - (linkDotCx + 20f * scale) - 18f * scale
        )

        // Card 3: Phone Battery Card
        val c3Top = c2Rect.bottom + cardGap
        val c3Rect = RectF(rightColLeft, c3Top, rightColRight, c3Top + cardH)
        canvas.drawRoundRect(c3Rect, cardRadius, cardRadius, cardBgPaint)
        canvas.drawRoundRect(c3Rect, cardRadius, cardRadius, cardSubtleStroke)

        val isLowBattery = phoneBatteryPct in 0..19
        val battColor = if (isLowBattery) Color.parseColor("#FF9F0A") else Color.parseColor("#D1D1D6")
        val iconLeft = c3Rect.left + 22f * scale
        val iconCy = c3Rect.centerY()
        drawBatteryIcon(
            canvas = canvas,
            left = iconLeft,
            cy = iconCy,
            scale = scale,
            pct = phoneBatteryPct,
            color = battColor
        )

        val battLabel = if (phoneBatteryPct in 0..100) {
            "手机电量 $phoneBatteryPct%"
        } else {
            "手机供电正常"
        }
        val battTextPaint = Paint(cardBodyPaint).apply {
            color = if (isLowBattery) Color.parseColor("#FF9F0A") else Color.parseColor("#E5E5EA")
            typeface = if (isLowBattery) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        drawEllipsizedCenteredText(
            canvas = canvas,
            text = battLabel,
            paint = battTextPaint,
            x = iconLeft + 44f * scale,
            cy = iconCy,
            maxWidth = c3Rect.right - (iconLeft + 44f * scale) - 18f * scale
        )

        return bmp
    }

    private fun drawBatteryIcon(
        canvas: Canvas,
        left: Float,
        cy: Float,
        scale: Float,
        pct: Int,
        color: Int
    ) {
        val bodyW = 28f * scale
        val bodyH = 16f * scale
        val top = cy - bodyH / 2f
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 2f * scale
        }
        val bodyRect = RectF(left, top, left + bodyW, top + bodyH)
        canvas.drawRoundRect(bodyRect, 3.5f * scale, 3.5f * scale, strokePaint)

        // Positive cap
        val capPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        }
        val capH = 7f * scale
        val capRect = RectF(
            bodyRect.right + 1.5f * scale,
            cy - capH / 2f,
            bodyRect.right + 4.5f * scale,
            cy + capH / 2f
        )
        canvas.drawRoundRect(capRect, 1.5f * scale, 1.5f * scale, capPaint)

        // Fill level
        val clamped = if (pct in 0..100) pct else 80
        val pad = 3f * scale
        val maxFillW = (bodyW - pad * 2f).coerceAtLeast(1f)
        val fillW = (maxFillW * (clamped / 100f)).coerceAtLeast(2f * scale)
        val fillRect = RectF(left + pad, top + pad, left + pad + fillW, top + bodyH - pad)
        canvas.drawRoundRect(fillRect, 1.5f * scale, 1.5f * scale, capPaint)
    }

    private fun drawEllipsizedCenteredText(
        canvas: Canvas,
        text: String,
        paint: Paint,
        x: Float,
        cy: Float,
        maxWidth: Float
    ) {
        var display = text
        if (maxWidth > 20f && paint.measureText(display) > maxWidth) {
            while (display.length > 1 && paint.measureText("$display…") > maxWidth) {
                display = display.dropLast(1)
            }
            display = "$display…"
        }
        val fm = paint.fontMetrics
        val baselineY = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(display, x, baselineY, paint)
    }
}
