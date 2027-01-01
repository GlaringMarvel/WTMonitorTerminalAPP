package com.fishfy.wtmonitorterminal.ui

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import androidx.compose.ui.geometry.Offset
import com.fishfy.wtmonitorterminal.domain.*
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Shared drawing resources. Nothing here owns a snapshot or advances the game's state. */
internal class WarningPainter {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var scale = 0f
    private var dashed: DashPathEffect? = null
    private var dotted: DashPathEffect? = null

    fun line(canvas: Canvas, clip: Rect, source: Offset, target: Offset, outerRadius: Float,
             pixels: Float, marker: MapMarker, scene: ThreatScene) {
        val threat = marker.missile
        if (threat != null && !scene.missile.lines) return
        if (maxOf(source.x, target.x) < clip.left || minOf(source.x, target.x) > clip.right ||
            maxOf(source.y, target.y) < clip.top || minOf(source.y, target.y) > clip.bottom) return
        val delta = target - source
        val length = hypot(delta.x, delta.y)
        val startGap = outerRadius + 5 * pixels
        val endGap = 17 * pixels // 11 dp self triangle, including shadow, and 6 dp clearance.
        val arrow = 8 * pixels
        if (!length.isFinite() || length <= startGap + endGap + arrow) return
        val dir = delta / length
        val a = source + dir * startGap
        val b = target - dir * endGap
        if (scale != pixels) {
            scale = pixels
            dashed = DashPathEffect(floatArrayOf(7f * pixels, 5f * pixels), 0f)
            dotted = DashPathEffect(floatArrayOf(.1f * pixels, 4f * pixels), 0f)
        }
        stroke.color = if (threat != null) requireNotNull(threat.color) or -0x1000000
            else (marker.aimAlpha * 255).roundToInt().shl(24) or 0xFF4040
        stroke.strokeWidth = pixels * (if (threat == null) scene.aim.width else scene.missile.width).toFloat()
        stroke.pathEffect = when (threat?.stroke) {
            ThreatStroke.DASHED -> dashed
            ThreatStroke.DOTTED -> dotted
            else -> null
        }
        val base = b - dir * arrow
        canvas.drawLine(a.x, a.y, base.x, base.y, stroke)
        stroke.pathEffect = null
        if (target.x < clip.left || target.x > clip.right || target.y < clip.top || target.y > clip.bottom) return
        val wing = Offset(-dir.y, dir.x) * maxOf(3f * pixels, stroke.strokeWidth * .6f)
        path.rewind()
        path.moveTo(b.x, b.y)
        path.lineTo(base.x - wing.x, base.y - wing.y)
        path.lineTo(base.x + wing.x, base.y + wing.y)
        path.close()
        fill.color = stroke.color
        canvas.drawPath(path, fill)
    }

    fun ring(canvas: Canvas, center: Offset, radius: Float, pixels: Float, alpha: Float, time: Long, hz: Double) {
        val pulse = .65 + .35 * cos(time * .002 * Math.PI * hz)
        stroke.color = (255 * alpha * pulse).roundToInt().shl(24) or 0xFF4040
        stroke.strokeWidth = pixels * 2f
        canvas.drawCircle(center.x, center.y, radius, stroke)
    }

    fun reticle(canvas: Canvas, center: Offset, extent: Float, color: Int, pixels: Float) {
        stroke.color = color
        stroke.strokeWidth = 1.7f * pixels
        val r = extent + 4 * pixels
        canvas.drawCircle(center.x, center.y, r, stroke)
        path.rewind()
        path.moveTo(center.x - r - 4 * pixels, center.y); path.lineTo(center.x - r + 3 * pixels, center.y)
        path.moveTo(center.x + r - 3 * pixels, center.y); path.lineTo(center.x + r + 4 * pixels, center.y)
        path.moveTo(center.x, center.y - r - 4 * pixels); path.lineTo(center.x, center.y - r + 3 * pixels)
        path.moveTo(center.x, center.y + r - 3 * pixels); path.lineTo(center.x, center.y + r + 4 * pixels)
        canvas.drawPath(path, stroke)
    }
}
