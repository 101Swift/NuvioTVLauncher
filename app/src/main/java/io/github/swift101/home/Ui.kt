package io.github.swift101.home

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable

/** Colours of the home screen. */
object Theme {
    const val BACKGROUND = 0xFF0D0F14.toInt()
    const val TILE = 0xFF171B24.toInt()
    const val TILE_DIM = 0xFF12151C.toInt()
    const val BORDER = 0xFF262C39.toInt()
    const val BORDER_DIM = 0xFF3A4254.toInt()
    const val ACCENT = 0xFFF5B83D.toInt()
    const val TEXT = 0xFFF4F5F7.toInt()
    const val MUTED = 0xFFA7AFBD.toInt()
    const val PILL = 0xFF2B2412.toInt()

    /** A tile's box: a thin grey edge at rest, a thick accent edge when the remote is on it. */
    fun tileBackground(density: Float, focused: Boolean, dim: Boolean, radiusDp: Float = 10f): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = radiusDp * density
            setColor(if (dim) TILE_DIM else TILE)
            when {
                focused -> setStroke((3 * density).toInt(), ACCENT)
                dim -> setStroke((1.5f * density).toInt().coerceAtLeast(1), BORDER_DIM, 6 * density, 4 * density)
                else -> setStroke(density.toInt().coerceAtLeast(1), BORDER)
            }
        }

    fun pill(density: Float, color: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = 100 * density
            setColor(color)
        }

    fun outline(density: Float): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = 6 * density
            setColor(0)
            setStroke((1.5f * density).toInt().coerceAtLeast(1), BORDER_DIM)
        }
}

/** The two drawn symbols: four squares for "All apps", a plus for an empty place. */
class Glyph(private val plus: Boolean, private val color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    override fun draw(canvas: Canvas) {
        val size = minOf(bounds.width(), bounds.height()) * 0.5f
        if (size <= 0f) return
        val left = bounds.exactCenterX() - size / 2
        val top = bounds.exactCenterY() - size / 2
        paint.color = color
        if (plus) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = size * 0.1f
            paint.strokeCap = Paint.Cap.ROUND
            canvas.drawLine(left + size / 2, top + size * 0.15f, left + size / 2, top + size * 0.85f, paint)
            canvas.drawLine(left + size * 0.15f, top + size / 2, left + size * 0.85f, top + size / 2, paint)
        } else {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = size * 0.07f
            val cell = size * 0.4f
            val gap = size * 0.2f
            for (row in 0..1) {
                for (column in 0..1) {
                    val x = left + column * (cell + gap)
                    val y = top + row * (cell + gap)
                    box.set(x, y, x + cell, y + cell)
                    canvas.drawRoundRect(box, cell * 0.2f, cell * 0.2f, paint)
                }
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
