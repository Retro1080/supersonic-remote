package com.supersonic.remote.ui.ha

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * Lightweight rounded-rectangle tile background with a clipped left-to-right percentage fill.
 *
 * Uses [Canvas.clipPath] + [Canvas.drawRoundRect] so rounded corners stay crisp on API 19
 * (KitKat) where View.setClipToOutline() is unavailable.
 */
class TileProgressDrawable(
    private val cornerRadiusPx: Float,
    private val strokeWidthPx: Float,
) : Drawable() {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
    }

    private val outerRect = RectF()
    private val strokeRect = RectF()
    private val clipPath = Path()

    private var fillFraction: Float = 0f
    private var showEdgeHighlight: Boolean = false
    private var alphaByte: Int = 255

    fun configure(
        baseColor: Int,
        fillColor: Int,
        strokeColor: Int,
        percent: Int,
        dragging: Boolean = false,
    ) {
        val nextFraction = (percent.coerceIn(0, 100) / 100f)
        val changed =
            bgPaint.color != baseColor ||
                fillPaint.color != fillColor ||
                strokePaint.color != strokeColor ||
                fillFraction != nextFraction ||
                showEdgeHighlight != dragging

        if (!changed) return

        bgPaint.color = baseColor
        fillPaint.color = fillColor
        strokePaint.color = strokeColor
        edgePaint.color = withAlpha(strokeColor, if (dragging) 210 else 0)
        fillFraction = nextFraction
        showEdgeHighlight = dragging
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        outerRect.set(bounds)
        val inset = strokeWidthPx * 0.5f
        strokeRect.set(
            bounds.left + inset,
            bounds.top + inset,
            bounds.right - inset,
            bounds.bottom - inset,
        )
        clipPath.reset()
        clipPath.addRoundRect(outerRect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)
    }

    override fun draw(canvas: Canvas) {
        if (outerRect.isEmpty) return

        val baseAlpha = bgPaint.alpha
        val fillAlpha = fillPaint.alpha
        val strokeAlpha = strokePaint.alpha
        val edgeAlpha = edgePaint.alpha

        if (alphaByte < 255) {
            bgPaint.alpha = (baseAlpha * alphaByte) / 255
            fillPaint.alpha = (fillAlpha * alphaByte) / 255
            strokePaint.alpha = (strokeAlpha * alphaByte) / 255
            edgePaint.alpha = (edgeAlpha * alphaByte) / 255
        }

        canvas.drawRoundRect(outerRect, cornerRadiusPx, cornerRadiusPx, bgPaint)

        if (fillFraction > 0f) {
            val fillRight = outerRect.left + outerRect.width() * fillFraction
            val saveCount = canvas.save()
            canvas.clipPath(clipPath)
            canvas.clipRect(outerRect.left, outerRect.top, fillRight, outerRect.bottom)
            canvas.drawRect(outerRect, fillPaint)
            if (showEdgeHighlight && fillFraction < 1f) {
                val edgeW = (strokeWidthPx * 2f).coerceAtLeast(2f)
                canvas.drawRect(fillRight - edgeW, outerRect.top, fillRight, outerRect.bottom, edgePaint)
            }
            canvas.restoreToCount(saveCount)
        }

        canvas.drawRoundRect(strokeRect, cornerRadiusPx, cornerRadiusPx, strokePaint)

        if (alphaByte < 255) {
            bgPaint.alpha = baseAlpha
            fillPaint.alpha = fillAlpha
            strokePaint.alpha = strokeAlpha
            edgePaint.alpha = edgeAlpha
        }
    }

    override fun setAlpha(alpha: Int) {
        val clamped = alpha.coerceIn(0, 255)
        if (alphaByte != clamped) {
            alphaByte = clamped
            invalidateSelf()
        }
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bgPaint.colorFilter = colorFilter
        fillPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
        edgePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        fun withAlpha(color: Int, alpha: Int): Int =
            Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}
