package com.fishfy.wtmonitorterminal.ui

import android.graphics.Rect
import androidx.compose.ui.geometry.Offset
import com.fishfy.wtmonitorterminal.domain.EdgeArrow
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Screen-space reservations for the current draw only. The fixed search budget avoids
 * comparing every label with every other one when many missiles are present.
 */
internal class WarningLayout {
    private var cells = BooleanArray(0)
    private var columns = 0
    private var rows = 0
    private var step = 0f
    private val bounds = Rect()

    fun begin(clip: Rect, pixels: Float) {
        bounds.set(clip)
        step = maxOf(2f, 4f * pixels)
        columns = ceil(clip.width() / step).toInt()
        rows = ceil(clip.height() / step).toInt()
        val size = columns * rows
        if (cells.size < size) cells = BooleanArray(size) else cells.fill(false, 0, size)
    }

    fun reserve(center: Offset, radius: Float) {
        region(center.x - radius, center.y - radius, center.x + radius, center.y + radius, true)
    }

    private fun region(l: Float, t: Float, r: Float, b: Float, write: Boolean): Boolean {
        if (!write && (l < bounds.left || r > bounds.right || t < bounds.top || b > bounds.bottom)) return false
        val start = ((l - bounds.left) / step).toInt().coerceAtLeast(0)
        val end = ceil((r - bounds.left) / step).toInt().coerceAtMost(columns)
        val top = ((t - bounds.top) / step).toInt().coerceAtLeast(0)
        val bottom = ceil((b - bounds.top) / step).toInt().coerceAtMost(rows)
        if (start >= end || top >= bottom) return false
        for (y in top until bottom) {
            val base = y * columns
            if (write) cells.fill(true, base + start, base + end)
            else for (x in start until end) if (cells[base + x]) return false
        }
        return true
    }

    fun edge(arrow: EdgeArrow, pixels: Float, controls: Boolean, canvasWidth: Float): EdgeArrow {
        val r = 10 * pixels
        val x = arrow.x.toFloat()
        val y = arrow.y.toFloat()
        val vertical = minOf(abs(x - bounds.left), abs(x - bounds.right)) <= 13 * pixels
        for (i in 0..8) {
            val shift = ((i + 1) / 2) * (if (i % 2 == 0) 1 else -1) * 14f * pixels
            val ax = if (vertical) x else x + shift
            val ay = if (vertical) y + shift else y
            if (controls && ax > canvasWidth - 132 * pixels && ay < 84 * pixels) continue
            if (region(ax - r, ay - r, ax + r, ay + r, false)) {
                reserve(Offset(ax, ay), r)
                return if (i == 0) arrow else EdgeArrow(ax.toDouble(), ay.toDouble(), arrow.angle)
            }
        }
        return arrow
    }

    fun labelTop(center: Offset, width: Float, height: Float, above: Float, below: Float, fallback: Float): Float {
        val left = (center.x - width * .5f).coerceIn(bounds.left.toFloat(), maxOf(bounds.left.toFloat(), bounds.right - width))
        var top = fallback
        // Prefer the closest clear position above or below the icon. Never discard a selected field.
        for (i in 0..5) {
            val offset = (i / 2) * (height + step * 2)
            val y = if (i % 2 == 0) above - offset else below + offset
            if (region(left, y, left + width, y + height, false)) {
                top = y
                break
            }
        }
        region(left, top, left + width, top + height, true)
        return top
    }
}
