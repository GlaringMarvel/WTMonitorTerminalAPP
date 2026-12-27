package com.fishfy.wtmonitorterminal.domain

import com.fishfy.wtmonitorterminal.data.link.LinkStatus
import com.fishfy.wtmonitorterminal.data.link.STALE_MS
import com.fishfy.wtmonitorterminal.settings.LinkFollowOptions

internal data class FollowTarget(val point: Uv, val expires: Long, val marker: MapMarker? = null)
internal data class FollowSample(val marker: MapMarker, val time: Long)

internal fun LinkStatus.followTarget(directory: PlayerDirectory, bounds: WorldBounds, tracks: LinkTracks?,
                                     now: Long): FollowTarget? {
    val frame = snapshot ?: return null
    val received = receivedAt ?: return null
    if (!active || stale || (if (frame.fallback) !fallback else server == null) ||
        directory.frame !== frame || directory.stream != stream || directory.stale ||
        received != directory.receivedAt || now - received !in 0L until STALE_MS || !bounds.valid) return null
    val me = directory.identity.me ?: return null
    if (me.enemy || !me.hasLivePosition) return null
    val point = bounds.project(me.position.x.toDouble(), me.position.z.toDouble())
    if (!point.inside) return null
    return FollowTarget(point, received + STALE_MS, tracks?.selfPath(frame, stream, bounds, me))
}

internal data class FollowView(
    val camera: Camera, val message: String, val manual: Boolean = false,
    val sample: FollowSample? = null, val animateUntil: Long = 0L, val wakeAt: Long? = null
)

/** One clock for manual holds, freshness and recentering. No work is scheduled here. */
internal class LinkPlayerFollow {
    private var dragging = false
    private var released: Long? = null
    private var needsReturn = false
    private var tracking = false
    private var returning: Camera? = null
    private var started = 0L
    private var pinch: Double? = null

    fun reset() {
        dragging = false
        released = null
        needsReturn = false
        tracking = false
        returning = null
        pinch = null
    }

    fun lost() {
        needsReturn = needsReturn || tracking
        tracking = false
        returning = null
    }

    fun gesture(camera: Camera, zoomChanged: Boolean) {
        lost()
        needsReturn = true
        dragging = true
        released = null
        if (zoomChanged) pinch = camera.zoom
    }

    fun release(now: Long): Double? {
        if (!dragging) return null
        dragging = false
        released = now
        return pinch.also { pinch = null }
    }

    fun wholeMap(now: Long) {
        lost()
        needsReturn = true
        dragging = false
        released = now
        pinch = null
    }

    fun resume() { released = null }

    fun view(now: Long, camera: Camera, options: LinkFollowOptions, target: FollowTarget?, waiting: String): FollowView {
        val live = target?.takeIf { now < it.expires }
        if (live == null) lost()
        if (dragging) return FollowView(camera, "手动查看 · 松手后计时", manual = true, wakeAt = live?.expires)
        released?.let {
            val left = it + options.pauseSeconds * 1000L - now
            if (left > 0L) {
                val seconds = (left + 999L) / 1000L
                val next = now + left - (seconds - 1) * 1000L
                return FollowView(camera, "手动查看 · ${seconds} 秒后恢复", manual = true,
                    wakeAt = minOf(next, live?.expires ?: next))
            }
            released = null
        }
        if (live == null) return FollowView(camera, waiting)
        if (needsReturn) {
            returning = camera
            started = now
            needsReturn = false
        }
        tracking = true
        val marker = live.marker?.takeIf { it.from != null && now < it.started + 100 }
        val point = marker?.positionAt(now) ?: live.point
        val end = Camera(point.u, point.v, options.zoom)
        val start = returning
        val until = marker?.let { it.started + 100 } ?: 0L
        val sample = marker?.let { FollowSample(it, now) }
        if (start == null || now >= started + 300) {
            returning = null
            return FollowView(end, "跟随中", sample = sample, animateUntil = until, wakeAt = live.expires)
        }
        val t = ((now - started) / 300.0).coerceIn(0.0, 1.0)
        val w = t * t * (3 - 2 * t)
        fun blend(a: Double, b: Double) = a + (b - a) * w
        return FollowView(Camera(blend(start.cu, end.cu), blend(start.cv, end.cv), blend(start.zoom, end.zoom)),
            "正在回位", sample = sample, animateUntil = maxOf(until, started + 300), wakeAt = live.expires)
    }
}
