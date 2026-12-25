package com.hxlh50k.zuxosmultitaskenhance

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * Matches ZUXOS's 40x40 viewport toggle button style (`bg_toggle_overview_mode_1/2`):
 * translucent white circular plate with a crisp overlapping 3-card stack icon.
 */
internal class StackedIconDrawable(private val sizePx: Int) : Drawable() {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(77, 255, 255, 255) // 0.30 alpha white
        style = Paint.Style.FILL
    }

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFAFAFA.toInt()
        style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFAFAFA.toInt()
        style = Paint.Style.STROKE
    }

    private val rect = RectF()
    private var alphaVal = 255

    override fun getIntrinsicWidth(): Int = sizePx

    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat().takeIf { it > 0f } ?: sizePx.toFloat()
        val h = b.height().toFloat().takeIf { it > 0f } ?: sizePx.toFloat()
        val scale = minOf(w, h) / 40f
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()

        canvas.save()
        canvas.translate(cx - 20f * scale, cy - 20f * scale)
        canvas.scale(scale, scale)

        bgPaint.alpha = (77 * alphaVal) / 255
        canvas.drawCircle(20f, 20f, 20f, bgPaint)

        // Left-most back card (subtle peek)
        cardPaint.alpha = (115 * alphaVal) / 255
        rect.set(9.5f, 15.2f, 16.5f, 24.8f)
        canvas.drawRoundRect(rect, 1.4f, 1.4f, cardPaint)

        // Middle card
        cardPaint.alpha = (180 * alphaVal) / 255
        rect.set(13.5f, 14.0f, 22.5f, 26.0f)
        canvas.drawRoundRect(rect, 1.6f, 1.6f, cardPaint)

        // Front-most card (crisp full brightness, slightly taller)
        cardPaint.alpha = alphaVal
        rect.set(18.0f, 12.6f, 29.8f, 27.4f)
        canvas.drawRoundRect(rect, 1.8f, 1.8f, cardPaint)

        // Subtle inner highlight stroke on front card for separation
        strokePaint.strokeWidth = 0.8f
        strokePaint.alpha = (220 * alphaVal) / 255
        canvas.drawRoundRect(rect, 1.8f, 1.8f, strokePaint)

        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        alphaVal = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bgPaint.colorFilter = colorFilter
        cardPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
