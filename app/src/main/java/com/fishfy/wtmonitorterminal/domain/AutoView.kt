package com.fishfy.wtmonitorterminal.domain

import com.fishfy.wtmonitorterminal.settings.MapDisplay
import kotlin.math.abs

/** One per display map. The owner suspends automatic movement during a gesture lock or grid crop. */
internal class AutoView {
    private var fitted: Camera? = null
    private var edgePan = false

    fun reset() { fitted = null }

    /** Use the unfiltered, fresh 8111 points, never a public layout or a data-link player. */
    fun camera(
        current: Camera, markers: List<MapMarker>, display: MapDisplay, airborne: Boolean, airMap: Boolean,
        width: Int, height: Int, imageWidth: Int, imageHeight: Int
    ): Camera {
        if (width <= 0 || height <= 0 || imageWidth <= 0 || imageHeight <= 0) return current
        fun view(camera: Camera) = MapViewport(width, height, imageWidth, imageHeight, camera)
        val self = markers.firstOrNull { it.kind == MarkerKind.SELF && it.point.inside }?.point
        if (display.follow) {
            reset()
            if (self == null) return current
            return view(Camera(self.u, self.v, display.followZoom.coerceIn(1.0, 10.0))).camera
        }
        if (!display.autoZoom || airborne || airMap) {
            // Entering air mode only undoes a previous automatic fit, not another camera choice.
            val restore = display.autoZoom && fitted != null
            reset()
            return if (restore) Camera() else current
        }

        val target = activityFit(markers, display.fill)
        val old = fitted
        var base = current
        if (target != null && (old == null || abs(old.cu - target.cu) >= 1e-5 ||
                abs(old.cv - target.cv) >= 1e-5 || abs(1 / old.zoom - 1 / target.zoom) >= 1e-5)) {
            fitted = target
            base = view(target).camera
        } else if (old != null && edgePan != display.edgePan) {
            base = view(old).camera
        }
        edgePan = display.edgePan
        if (!edgePan || fitted == null || self == null) return base

        // Pan only by the distance outside the inner rectangle. Re-fitting on every poll would
        // undo this pan when the player turns back towards the middle of the screen.
        val viewport = view(base)
        val margin = minOf(width, height) * .15
        val x = viewport.x(self.u)
        val y = viewport.y(self.v)
        val dx = x.coerceIn(margin, width - margin) - x
        val dy = y.coerceIn(margin, height - margin) - y
        return if (dx == 0.0 && dy == 0.0) base else viewport.gesture(x, y, dx, dy, 1.0)
    }
}

private fun activityFit(markers: List<MapMarker>, fill: Int): Camera? {
    var left = 1.0
    var top = 1.0
    var right = 0.0
    var bottom = 0.0
    for (marker in markers) {
        if (marker.kind != MarkerKind.SPAWN && marker.kind != MarkerKind.CAPTURE) continue
        val point = marker.point
        if (!point.inside) continue
        left = minOf(left, point.u)
        top = minOf(top, point.v)
        right = maxOf(right, point.u)
        bottom = maxOf(bottom, point.v)
    }
    val span = maxOf(right - left, bottom - top)
    if (span <= 0.0) return null // Empty or coincident points do not establish an activity region.
    val side = (span * 100 / fill.coerceIn(30, 100)).coerceIn(.06, 1.0)
    return Camera((left + right) * .5, (top + bottom) * .5, 1 / side)
}
