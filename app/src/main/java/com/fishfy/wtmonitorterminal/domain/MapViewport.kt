package com.fishfy.wtmonitorterminal.domain

import com.fishfy.wtmonitorterminal.data.link.Vec3
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/** Full-image UV. Zoom is relative to the fitted full image or, when enabled, the grid crop. */
internal data class Camera(val cu: Double = .5, val cv: Double = .5, val zoom: Double = 1.0)

internal data class VisibleMap(val left: Double, val top: Double, val right: Double, val bottom: Double)

internal data class EdgeArrow(val x: Double, val y: Double, val angle: Float)

internal val NORMAL_MAP_ZOOM = 1.0..16.0

internal class MapViewport(
    private val width: Int, private val height: Int,
    imageWidth: Int, imageHeight: Int, requested: Camera, grid: MapGrid? = null,
    private val zoomRange: ClosedFloatingPointRange<Double> = NORMAL_MAP_ZOOM
) {
    init { require(width > 0 && height > 0 && imageWidth > 0 && imageHeight > 0) }

    private val bounds = grid?.imageBounds() ?: VisibleMap(0.0, 0.0, 1.0, 1.0)
    private val fit = min(width / (imageWidth * (bounds.right - bounds.left)),
        height / (imageHeight * (bounds.bottom - bounds.top)))
    private val fitWidth = imageWidth * fit
    private val fitHeight = imageHeight * fit

    private fun bounded(cu: Double, cv: Double, zoom: Double): Camera {
        fun axis(center: Double, half: Double, low: Double, high: Double): Double {
            val middle = (low + high) * .5
            // A letterboxed axis stays centred. In particular Camera() must centre an offset crop.
            return if (half >= (high - low) * .5 || !center.isFinite()) middle
                else center.coerceIn(low + half, high - half)
        }
        val z = if (zoom.isFinite()) zoom.coerceIn(zoomRange) else 1.0
        return Camera(axis(cu, width / (2 * fitWidth * z), bounds.left, bounds.right),
            axis(cv, height / (2 * fitHeight * z), bounds.top, bounds.bottom), z)
    }

    // A resize can temporarily constrain one axis; never write that back to the saved camera.
    val camera = bounded(requested.cu, requested.cv, requested.zoom)
    val scale = fit * camera.zoom
    private val drawnWidth = fitWidth * camera.zoom
    private val drawnHeight = fitHeight * camera.zoom

    fun x(u: Double) = width * .5 + (u - camera.cu) * drawnWidth
    fun y(v: Double) = height * .5 + (v - camera.cv) * drawnHeight
    fun uv(x: Double, y: Double) = Uv(camera.cu + (x - width * .5) / drawnWidth,
        camera.cv + (y - height * .5) / drawnHeight)

    /** Compose reports the previous centroid and the translation to the new centroid. */
    fun gesture(x: Double, y: Double, panX: Double, panY: Double, factor: Double): Camera {
        if (!factor.isFinite() || factor <= 0.0 || !x.isFinite() || !y.isFinite() ||
            !panX.isFinite() || !panY.isFinite()) return camera
        val anchor = uv(x, y)
        val zoom = (camera.zoom * factor).coerceIn(zoomRange)
        return bounded(anchor.u - (x + panX - width * .5) / (fitWidth * zoom),
            anchor.v - (y + panY - height * .5) / (fitHeight * zoom), zoom)
    }

    fun visible(grid: MapGrid? = null): VisibleMap? {
        val clip = if (grid == null) bounds else grid.imageBounds() ?: return null
        val start = uv(0.0, 0.0)
        val end = uv(width.toDouble(), height.toDouble())
        val left = maxOf(start.u, bounds.left, clip.left)
        val top = maxOf(start.v, bounds.top, clip.top)
        val right = minOf(end.u, bounds.right, clip.right)
        val bottom = minOf(end.v, bounds.bottom, clip.bottom)
        return if (left < right && top < bottom) VisibleMap(left, top, right, bottom) else null
    }

    // Project the vector with the linear part of the same world-to-screen transform as the icon.
    fun gunAngle(direction: Vec3, world: WorldBounds): Float? {
        if (!direction.finite || !world.valid || kotlin.math.hypot(direction.x.toDouble(), direction.z.toDouble()) <= 1e-6) return null
        val dx = direction.x * drawnWidth / world.width
        val dy = -direction.z * drawnHeight / world.height
        if (!dx.isFinite() || !dy.isFinite() || dx == 0.0 && dy == 0.0) return null
        return Math.toDegrees(kotlin.math.atan2(dx, -dy)).toFloat()
    }

    /** Outward bearing from the visible viewer. Keep the actual off-map missile position. */
    fun incomingArrow(me: Uv, missile: Uv, inset: Double, controls: Boolean = false): EdgeArrow? {
        val region = visible() ?: return null
        if (me.u !in region.left..region.right || me.v !in region.top..region.bottom ||
            missile.u in region.left..region.right && missile.v in region.top..region.bottom) return null
        val cx = x(me.u)
        val cy = y(me.v)
        val dx = x(missile.u) - cx
        val dy = y(missile.v) - cy
        if (!dx.isFinite() || !dy.isFinite() || dx == 0.0 && dy == 0.0) return null
        val left = x(region.left) + inset
        val right = x(region.right) - inset
        val top = y(region.top) + inset
        val bottom = y(region.bottom) - inset
        if (left >= right || top >= bottom) return null
        fun exit(p: Double, d: Double, low: Double, high: Double) = when {
            d > 0 -> (high - p) / d
            d < 0 -> (low - p) / d
            else -> Double.POSITIVE_INFINITY
        }
        val t = min(exit(cx, dx, left, right), exit(cy, dy, top, bottom)).coerceAtLeast(0.0)
        var ax = (cx + dx * t).coerceIn(left, right)
        var ay = (cy + dy * t).coerceIn(top, bottom)
        // The two overlay actions occupy the top right while the panels are hidden.
        if (controls && ax > width - 11 * inset && ay < 7 * inset) {
            if (ax == right && bottom >= 7 * inset) ay = 7 * inset
            else ax = maxOf(left, width - 11 * inset)
        }
        return EdgeArrow(ax, ay, Math.toDegrees(kotlin.math.atan2(dx, -dy)).toFloat())
    }

    /** Ray from the actual visible image centre, including letterboxing and grid crop. */
    fun edgeArrow(point: Uv, inset: Double): EdgeArrow? {
        if (!point.u.isFinite() || !point.v.isFinite()) return null
        val region = visible() ?: return null
        if (point.u in region.left..region.right && point.v in region.top..region.bottom) return null
        val left = x(region.left)
        val right = x(region.right)
        val top = y(region.top)
        val bottom = y(region.bottom)
        val cx = (left + right) * .5
        val cy = (top + bottom) * .5
        val dx = x(point.u) - cx
        val dy = y(point.v) - cy
        val hw = ((right - left) * .5 - inset).coerceAtLeast(0.0)
        val hh = ((bottom - top) * .5 - inset).coerceAtLeast(0.0)
        if (hw == 0.0 || hh == 0.0 || dx == 0.0 && dy == 0.0) return null
        val t = min(if (dx == 0.0) Double.POSITIVE_INFINITY else hw / kotlin.math.abs(dx),
            if (dy == 0.0) Double.POSITIVE_INFINITY else hh / kotlin.math.abs(dy))
        return EdgeArrow(cx + dx * t, cy + dy * t,
            Math.toDegrees(kotlin.math.atan2(dx, -dy)).toFloat())
    }
}

private fun MapGrid.imageBounds(): VisibleMap? {
    if (!listOf(left, top, right, bottom).all(Double::isFinite)) return null
    val region = VisibleMap(maxOf(0.0, left), maxOf(0.0, top), minOf(1.0, right), minOf(1.0, bottom))
    return region.takeIf { it.left < it.right && it.top < it.bottom }
}

/** Start at the first visible tick, even when the grid origin is outside the image. */
internal inline fun gridTicks(low: Double, high: Double, origin: Double, step: Double, draw: (Double) -> Unit) {
    if (step <= 0.0 || !step.isFinite()) return
    val first = ceil((low - origin) / step - 1e-9)
    val last = floor((high - origin) / step + 1e-9)
    val count = last - first + 1.0
    // Never loop over unbounded or degenerate grid metadata from the network.
    if (count !in 1.0..256.0) return
    repeat(count.toInt()) { i -> draw(origin + (first + i) * step) }
}
