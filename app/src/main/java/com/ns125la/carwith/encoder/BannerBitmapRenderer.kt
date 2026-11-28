package com.ns125la.carwith.encoder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils

/**
 * Renders a crisp, high-contrast heads-up notification banner bitmap (WeChat / incoming call)
 * that GlSurfaceScaler composites onto the top of the 800x480 dashboard video stream.
 */
object BannerBitmapRenderer {

    private const val BANNER_WIDTH = 640
    private const val BANNER_HEIGHT = 112

    fun render(
        appName: String,
        title: String,
        content: String,
        timeText: String,
        isCall: Boolean,
        iconPngBytes: ByteArray?
    ): Bitmap {
        val bmp = Bitmap.createBitmap(BANNER_WIDTH, BANNER_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.TRANSPARENT)

        val pad = 4f
        val rect = RectF(pad, pad, BANNER_WIDTH - pad, BANNER_HEIGHT - pad)
        val cornerRadius = 24f

        // Background pill
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isCall) Color.argb(240, 28, 20, 26) else Color.argb(236, 18, 22, 30)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, bgPaint)

        // Accent border
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isCall) Color.parseColor("#22C55E") else Color.parseColor("#07C160")
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
        }
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, borderPaint)

        // Left accent bar
        val accentBar = RectF(16f, 24f, 23f, BANNER_HEIGHT - 24f)
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isCall) Color.parseColor("#22C55E") else Color.parseColor("#07C160")
        }
        canvas.drawRoundRect(accentBar, 4f, 4f, barPaint)

        // Icon circle / PNG
        val iconLeft = 36f
        val iconSize = 60f
        val iconTop = (BANNER_HEIGHT - iconSize) / 2f
        val iconRect = RectF(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize)
        val decodedIcon = iconPngBytes?.let {
            runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull()
        }
        if (decodedIcon != null) {
            val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(decodedIcon, null, iconRect, iconPaint)
            decodedIcon.recycle()
        } else {
            val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isCall) Color.parseColor("#22C55E") else Color.parseColor("#07C160")
            }
            canvas.drawOval(iconRect, badgeBg)
            val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 28f
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            val symbol = if (isCall) "电" else "微"
            val fm = badgeText.fontMetrics
            val cy = iconRect.centerY() - (fm.ascent + fm.descent) / 2f
            canvas.drawText(symbol, iconRect.centerX(), cy, badgeText)
        }

        val textLeft = iconLeft + iconSize + 18f
        val rightEdge = BANNER_WIDTH - 24f

        // Top-right time / app tag
        val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#94A3B8")
            textSize = 22f
            textAlign = Paint.Align.RIGHT
        }
        val metaText = if (timeText.isNotBlank()) "$appName · $timeText" else appName
        val metaWidth = metaPaint.measureText(metaText)
        canvas.drawText(metaText, rightEdge, 44f, metaPaint)

        // Title (sender / caller)
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
        }
        val maxTitleWidth = (rightEdge - textLeft - metaWidth - 16f).coerceAtLeast(120f)
        val ellipsizedTitle = TextUtils.ellipsize(title, titlePaint, maxTitleWidth, TextUtils.TruncateAt.END).toString()
        canvas.drawText(ellipsizedTitle, textLeft, 48f, titlePaint)

        // Content line
        val contentPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isCall) Color.parseColor("#86EFAC") else Color.parseColor("#E2E8F0")
            textSize = 25f
        }
        val maxContentWidth = (rightEdge - textLeft).coerceAtLeast(160f)
        val ellipsizedContent = TextUtils.ellipsize(
            content.replace('\n', ' '),
            contentPaint,
            maxContentWidth,
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(ellipsizedContent, textLeft, 88f, contentPaint)

        return bmp
    }
}
