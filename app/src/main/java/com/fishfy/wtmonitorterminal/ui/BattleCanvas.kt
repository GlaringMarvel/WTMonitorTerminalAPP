package com.fishfy.wtmonitorterminal.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.fishfy.wtmonitorterminal.data.link.monotonic
import com.fishfy.wtmonitorterminal.data.maps.PublicLayoutBounds
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.AmmoOptions
import com.fishfy.wtmonitorterminal.settings.LinkEffects
import com.fishfy.wtmonitorterminal.settings.LinkFollowOptions
import com.fishfy.wtmonitorterminal.settings.MapDisplay
import kotlinx.coroutines.delay
import kotlin.math.abs

internal val BattleCanvasCamera = SemanticsPropertyKey<Camera>("BattleCanvasCamera")
internal val BattleCanvasVisibleMap = SemanticsPropertyKey<VisibleMap>("BattleCanvasVisibleMap")
internal val BattleCanvasCropped = SemanticsPropertyKey<Boolean>("BattleCanvasCropped")
internal val BattleCircleCenter = SemanticsPropertyKey<Offset>("BattleCircleCenter")

private class CanvasCameraInput(var current: Camera) {
    var supplied = current
    var manual = false
}

internal class FollowControls(
    val transform: (Camera, Boolean) -> Unit, val finish: () -> Unit,
    val reset: () -> Unit, val frame: (Long) -> Unit
)

// The probe belongs to the canvas, not to the projected or cropped image.
private class CanvasCircle(private val size: IntSize, density: Float, percent: Int) {
    val radius = minOf(size.width, size.height).toFloat() * (percent.takeIf { it in 5..50 } ?: 15) / 100f
    val handle = minOf(24f * density, radius / 2f) // Leave an annulus for map drags even on small circles.
    val outline = Stroke(3.5f * density)
    val stroke = Stroke(1.5f * density)

    fun clamp(at: Offset?): Offset {
        if (at == null || at == Offset.Unspecified || !at.x.isFinite() || !at.y.isFinite())
            return Offset(size.width / 2f, size.height / 2f)
        return Offset(at.x.coerceIn(handle, size.width - handle), at.y.coerceIn(handle, size.height - handle))
    }
}

@Composable
internal fun BattleCanvas(
    image: Bitmap, grid: MapGrid?, camera: Camera, onCamera: (Camera) -> Unit,
    markers: List<MapMarker>, modifier: Modifier = Modifier, crop: Boolean = false,
    effects: LinkEffects = LinkEffects(), display: MapDisplay = MapDisplay(), airMap: Boolean = false,
    layout: PublicLayoutBounds? = null, quick: Boolean = false, circleEnabled: Boolean = false,
    radiusPercent: Int = 15, circleCenter: Offset? = null, onCircle: (Offset) -> Unit = {},
    rocketSize: Int = AmmoOptions.DEFAULT_ICON_SIZE, bombSize: Int = AmmoOptions.DEFAULT_ICON_SIZE,
    overlay: MapOverlay? = null, scene: Long = 0, inputSession: Int = 0,
    follow: FollowControls? = null, followUntil: Long = 0, sample: FollowSample? = null,
    threats: ThreatScene? = null, world: WorldBounds? = null, linkUntil: Long = Long.MAX_VALUE
) {
    val zoomRange = if (follow != null) LinkFollowOptions.ZOOM else NORMAL_MAP_ZOOM
    val bitmap = remember(image) { image.asImageBitmap() }
    val symbols = remember { MapSymbols() }
    val density = LocalDensity.current.density
    val dashed = remember(density) {
        Stroke(1.8f * density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f * density, 4f * density)))
    }
    // 一次遍历决定画布何时需要重绘；连续收到相同争夺状态不会重置扇区相位。
    val (until, sweeping) = remember(markers) {
        var end = 0L
        var contested = false
        for (marker in markers) {
            if (marker.from != null) end = maxOf(end, marker.started + 100L)
            // 布局 2 停用装填补间，不再延长刷新。
            // end = maxOf(end, marker.info?.animationEnd ?: 0L)
            if (marker.zoneSweep != null) contested = true
        }
        end to contested
    }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val pulsing = remember(markers, threats, canvasSize, camera, grid, crop, image, zoomRange) {
        if (threats?.aim?.ring == true && threats.aim.enabled && canvasSize.width > 0 && canvasSize.height > 0) {
            val region = MapViewport(canvasSize.width, canvasSize.height, image.width, image.height,
                camera, grid.takeIf { crop }, zoomRange).visible()
            region != null && markers.any { it.aimAlpha > 0 && it.point.u in region.left..region.right &&
                it.point.v in region.top..region.bottom }
        } else false
    }
    var drawTime by remember { mutableLongStateOf(0L) }
    val animateUntil = maxOf(until, followUntil)
    val followFrame by rememberUpdatedState(follow?.frame)
    LaunchedEffect(animateUntil, sweeping, followUntil, follow, pulsing, linkUntil) {
        // 位移和跟随按帧绘制，扇区与告警脉冲限频。使用与网络时间戳相同的单调时钟。
        while (drawTime < animateUntil || sweeping || pulsing && drawTime < linkUntil) {
            if (drawTime >= animateUntil) delay(50L)
            val advance = drawTime < followUntil
            drawTime = withFrameNanos { monotonic() }
            if (advance) followFrame?.invoke(drawTime)
        }
    }
    val update by rememberUpdatedState(onCamera)
    val currentGrid by rememberUpdatedState(grid)
    val currentCrop by rememberUpdatedState(crop)
    // Multiple pointer events can arrive before the parent recomposes with the new camera.
    val input = remember(scene, follow) { CanvasCameraInput(camera) }
    SideEffect {
        if (!input.manual && input.supplied != camera) {
            input.supplied = camera
            input.current = camera
        }
    }
    val circle = remember(canvasSize, density, circleEnabled, radiusPercent) {
        if (circleEnabled && canvasSize.width > 0 && canvasSize.height > 0)
            CanvasCircle(canvasSize, density, radiusPercent) else null
    }
    val probeCenter = circle?.clamp(circleCenter)
    val currentCenter by rememberUpdatedState(probeCenter)
    val moveCircle by rememberUpdatedState(onCircle)
    if (probeCenter != null && probeCenter != circleCenter) {
        LaunchedEffect(probeCenter, circleCenter) { moveCircle(probeCenter) }
    }
    val semanticView = if (canvasSize.width > 0 && canvasSize.height > 0)
        MapViewport(canvasSize.width, canvasSize.height, image.width, image.height,
            camera, grid.takeIf { crop }, zoomRange) else null
    Canvas(modifier.testTag("battle-canvas").onSizeChanged { canvasSize = it }.semantics {
        contentDescription = "战场地图"
        if (overlay != null && !overlay.visible) onClick("显示地图操作") { overlay.display(true); true }
        this[BattleCanvasCamera] = semanticView?.camera ?: camera
        this[BattleCanvasCropped] = crop && grid != null
        if (probeCenter != null) this[BattleCircleCenter] = probeCenter
        semanticView?.visible()?.let { this[BattleCanvasVisibleMap] = it }
    }
        .pointerInput(scene, inputSession, overlay, canvasSize, image.width, image.height, circle, follow) {
            var lastTapTime: Long? = null
            var lastTapPosition = Offset.Zero
            // One detector owns taps and transforms, so a tap detector cannot consume a drag's down.
            try { awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                overlay?.mapDown()
                val elapsed = lastTapTime?.let { down.uptimeMillis - it }
                val second = elapsed != null && elapsed in viewConfiguration.doubleTapMinTimeMillis..
                    viewConfiguration.doubleTapTimeoutMillis &&
                    (down.position - lastTapPosition).getDistance() <= viewConfiguration.touchSlop * 2
                // Hit-test once. A second canvas pointer hands this gesture to the map until all lift.
                val grip = currentCenter?.takeIf { circle != null && (down.position - it).getDistance() <= circle.handle }
                var accumulatedPan = Offset.Zero
                var accumulatedZoom = 1f
                var transforming = false
                var multiplePointers = false
                var cancelled = false
                var upTime = down.uptimeMillis
                var upPosition = down.position
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.any { it.position.x !in 0f..size.width.toFloat() ||
                            it.position.y !in 0f..size.height.toFloat() }) cancelled = true
                    if (event.changes.any { it.isConsumed }) {
                        cancelled = true
                        break
                    }
                    if (!multiplePointers && event.changes.count { it.pressed } > 1) {
                        multiplePointers = true
                        if (grip != null) {
                            accumulatedPan = Offset.Zero
                            continue // Don't transfer the last handle delta to the camera.
                        }
                    }
                    val zoom = event.calculateZoom()
                    val pan = event.calculatePan()
                    if (!transforming) {
                        accumulatedPan += pan
                        accumulatedZoom *= zoom
                        val zoomMotion = abs(1 - accumulatedZoom) * event.calculateCentroidSize(false)
                        transforming = accumulatedPan.getDistance() > viewConfiguration.touchSlop ||
                            zoomMotion > viewConfiguration.touchSlop
                    }
                    if (transforming) {
                        lastTapTime = null
                        if (circle != null && grip != null && !multiplePointers) {
                            // Preserve the finger's offset from the handle, including motion up to touch slop.
                            if (pan != Offset.Zero) {
                                val delta = event.changes.first().position - down.position
                                moveCircle(circle.clamp(grip + delta))
                            }
                        } else if ((pan != Offset.Zero || zoom != 1f) && size.width > 0 && size.height > 0) {
                            // These helpers use only pointers pressed in BOTH frames. A finger joining
                            // or leaving therefore cannot shift the focus or create a synthetic pan.
                            val focus = event.calculateCentroid(useCurrent = false)
                            val view = MapViewport(size.width, size.height, image.width, image.height,
                                input.current, currentGrid.takeIf { currentCrop }, zoomRange)
                            val next = view.gesture(focus.x.toDouble(), focus.y.toDouble(),
                                pan.x.toDouble(), pan.y.toDouble(), zoom.toDouble())
                            if (follow == null) {
                                input.current = next
                                update(next)
                            } else if (next != view.camera) {
                                input.current = next
                                input.manual = true
                                follow.transform(next, next.zoom != view.camera.zoom)
                            }
                        }
                        event.changes.forEach { it.consume() }
                    }
                    event.changes.firstOrNull { it.id == down.id }?.let {
                        upTime = it.uptimeMillis
                        upPosition = it.position
                    }
                } while (event.changes.any { it.pressed })
                val tapped = !cancelled && !transforming && !multiplePointers &&
                    upTime - down.uptimeMillis <= viewConfiguration.longPressTimeoutMillis &&
                    (upPosition - down.position).getDistance() <= viewConfiguration.touchSlop
                if (tapped && second) {
                    input.current = Camera()
                    if (follow != null) follow.reset() else update(input.current)
                }
                if (input.manual) {
                    input.manual = false
                    follow?.finish?.invoke()
                }
                lastTapTime = upTime.takeIf { tapped && !second }
                lastTapPosition = upPosition
                overlay?.mapUp(if (lastTapTime != null) viewConfiguration.doubleTapTimeoutMillis else null)
            } } finally {
                if (input.manual) {
                    input.manual = false
                    follow?.finish?.invoke()
                }
                overlay?.cancelInput()
            }
        }) {
        if (size.width < 1f || size.height < 1f) return@Canvas
        val view = MapViewport(size.width.toInt(), size.height.toInt(), image.width, image.height,
            camera, grid.takeIf { crop }, zoomRange)
        val region = view.visible() ?: return@Canvas
        val left = view.x(region.left).toFloat()
        val top = view.y(region.top).toFloat()
        val right = view.x(region.right).toFloat()
        val bottom = view.y(region.bottom).toFloat()
        clipRect(left, top, right, bottom) {
            withTransform({
                translate(view.x(0.0).toFloat(), view.y(0.0).toFloat())
                scale(view.scale.toFloat(), view.scale.toFloat(), Offset.Zero)
            }) { drawImage(bitmap) }
            val gridRegion = grid?.let { view.visible(it) }
            if (grid != null && gridRegion != null) {
                val gridLeft = view.x(gridRegion.left).toFloat()
                val gridTop = view.y(gridRegion.top).toFloat()
                val gridRight = view.x(gridRegion.right).toFloat()
                val gridBottom = view.y(gridRegion.bottom).toFloat()
                val stroke = .75.dp.toPx()
                fun line(start: Offset, end: Offset) {
                    drawLine(Color(0x55000000), start, end, stroke * 2)
                    drawLine(Color(0x99FFFFFF), start, end, stroke)
                }
                gridTicks(gridRegion.left, gridRegion.right, grid.origin.u, grid.step.u) {
                    val x = view.x(it).toFloat()
                    line(Offset(x, gridTop), Offset(x, gridBottom))
                }
                gridTicks(gridRegion.top, gridRegion.bottom, grid.origin.v, grid.step.v) {
                    val y = view.y(it).toFloat()
                    line(Offset(gridLeft, y), Offset(gridRight, y))
                }
            }
            fun project(uv: Uv) = Offset(view.x(uv.u).toFloat(), view.y(uv.v).toFloat())
            if (layout != null) {
                val corner = project(Uv(layout.left, layout.top))
                val end = project(Uv(layout.right, layout.bottom))
                drawRect(Color(0xFFFFD60A), corner, Size(end.x - corner.x, end.y - corner.y), style = dashed)
            }
            if (display.warning) markers.firstOrNull { it.kind == MarkerKind.SELF && !it.link }?.let {
                val center = project(it.point)
                val radius = minOf(right - left, bottom - top) * display.warningPercent / 100f
                drawCircle(Color(0x32FFFFFF), radius, center)
                drawCircle(Color(0xFFFFD60A), radius, center, style = dashed)
            }
            symbols.draw(this, markers, maxOf(drawTime, monotonic()), effects, airMap, view,
                quick = quick, circleCenter = probeCenter, circleRadius = circle?.radius ?: 0f,
                rocketSize = rocketSize, bombSize = bombSize, sample = sample, project = ::project,
                threats = threats, world = world, linkUntil = linkUntil, controls = overlay?.visible == true)
        }
        if (circle != null && probeCenter != null) clipRect {
            fun ring(radius: Float) {
                drawCircle(Color(0xCC10242A), radius, probeCenter, style = circle.outline)
                drawCircle(Color(0xFF65F5E6), radius, probeCenter, style = circle.stroke)
            }
            ring(circle.radius)
            drawCircle(Color(0x2265F5E6), circle.handle, probeCenter)
            ring(minOf(8.dp.toPx(), circle.handle))
        }
    }
}
