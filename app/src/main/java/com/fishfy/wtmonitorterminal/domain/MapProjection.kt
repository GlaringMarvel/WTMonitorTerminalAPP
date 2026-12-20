package com.fishfy.wtmonitorterminal.domain

import com.fishfy.wtmonitorterminal.data.game.Geometry
import com.fishfy.wtmonitorterminal.data.maps.MapArea
import kotlin.math.hypot

/** 原点在图像左上。保留图外坐标，交给图层决定是否显示。 */
internal data class Uv(val u: Double, val v: Double) {
    val inside get() = u in 0.0..1.0 && v in 0.0..1.0
}

internal data class WorldBounds(val left: Double, val bottom: Double, val width: Double, val height: Double) {
    private val top = bottom + height
    private val valid get() = listOf(left, bottom, width, height).all { it.isFinite() } &&
        width > 0.0 && height > 0.0 && (left + width).isFinite() && (bottom + height).isFinite()

    fun project(x: Double, z: Double) = if (valid && x.isFinite() && z.isFinite())
        Uv((x - left) / width, (top - z) / height) else Uv(Double.NaN, Double.NaN)

    fun reproject(point: Uv, target: WorldBounds) =
        target.project(left + width * point.u, top - height * point.v)

    fun direction(vector: Uv, target: WorldBounds): Uv {
        val x = vector.u * width / target.width
        val y = vector.v * height / target.height
        val length = hypot(x, y)
        return if (length.isFinite() && length > 0) Uv(x / length, y / length) else Uv(0.0, 0.0)
    }
}

internal fun Geometry.bounds() = WorldBounds(min.x, min.y, max.x - min.x, max.y - min.y)
internal fun MapArea.bounds() = WorldBounds(left, bottom, width, height)

internal data class MapGrid(
    val left: Double, val top: Double, val right: Double, val bottom: Double,
    val origin: Uv, val step: Uv
)

/** 网格只来自目标图实测几何。把显示窗口平移入图，格线仍从原始原点起算。 */
internal fun Geometry.mapGrid(target: WorldBounds = bounds()): MapGrid? {
    if (target.width <= 0 || target.height <= 0 || !target.width.isFinite() || !target.height.isFinite()) return null
    val start = target.project(origin.x, origin.y)
    val step = Uv(steps.x / target.width, steps.y / target.height)
    val width = grid.x / target.width
    val height = grid.y / target.height
    if (!listOf(width, height, step.u, step.v).all { it.isFinite() && it > 0.0 } ||
        !start.u.isFinite() || !start.v.isFinite() || start.u >= 1 || start.v >= 1 ||
        start.u + width <= 0 || start.v + height <= 0) return null
    val w = minOf(width, 1.0)
    val h = minOf(height, 1.0)
    val left = start.u.coerceIn(0.0, 1 - w)
    val top = start.v.coerceIn(0.0, 1 - h)
    if (left + w <= left || top + h <= top) return null
    return MapGrid(left, top, left + w, top + h, start, step)
}
