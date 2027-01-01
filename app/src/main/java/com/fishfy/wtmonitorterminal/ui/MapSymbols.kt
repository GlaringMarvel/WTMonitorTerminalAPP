package com.fishfy.wtmonitorterminal.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.PathParser
import androidx.core.graphics.withScale
import androidx.core.graphics.withRotation
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.data.link.monotonic
import com.fishfy.wtmonitorterminal.settings.AmmoOptions
import com.fishfy.wtmonitorterminal.settings.LinkEffects
import com.fishfy.wtmonitorterminal.settings.VEHICLE_SIZE_RANGE
import kotlin.math.hypot

private const val AMMO_BOX = 24f // PC 图标基准方盒；实际屏幕边长由各弹种的设置决定。

/** 固定屏幕 dp 尺寸。Path/Paint 由画布实例持有，密集帧不为每个目标创建绘制资源。 */
internal class MapSymbols {
    private class Symbol(val fill: Path? = null, val stroke: Path? = null, val extent: Float = 11f,
                         val shadow: Path? = null) {
        val span = RectF().let { rect ->
            (fill ?: stroke)?.computeBounds(rect, true)
            maxOf(rect.width(), rect.height(), 1f)
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ammoShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF080B10.toInt() }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xEE101820.toInt()
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val textOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val clip = Rect()
    private val captureBounds = Rect()
    private val font = Paint.FontMetrics()
    private val warningLayout = WarningLayout()
    private val warnings = WarningPainter()
    private val gunTip = path("M0 -14 L3.5 -7 L-3.5 -7 Z")
    private var textSize = 0f
    private var textDensity = 0f

    // 一次投影供图标、圈命中和文字共用。重用可见目标的文字位置，绘制结束不持有旧帧。
    private class Overlay {
        var center = Offset.Zero
        var extent = 0f
        var vehicle = false
        var block: InfoBlock? = null
    }
    private val overlays = ArrayList<Overlay>()
    private var overlayCount = 0

    private fun path(data: String, scale: Float = 1f, x: Float = 0f, y: Float = 0f): Path =
        PathParser().parsePathString(data).toPath().asAndroidPath().apply {
            if (scale != 1f || x != 0f || y != 0f) {
                transform(Matrix().apply {
                    setValues(floatArrayOf(scale, 0f, -x * scale, 0f, scale, -y * scale, 0f, 0f, 1f))
                })
            }
        }

    private fun circle(radius: Float) = Path().apply { addCircle(0f, 0f, radius, Path.Direction.CW) }

    private val dot = Symbol(circle(3.5f), extent = 5f)
    private val triangle = Symbol(path("M0 -9 L5.2 7 L-5.2 7 Z"))
    private val headingTip = path("M0 -8 L4 0 L0 -2 L-4 0 Z")
    private val shield = path("M-8 -6 L0 -9 L8 -6 V0 Q8 6 0 10 Q-8 6 -8 0 Z")
    private val diamond = Symbol(path("M0 -7 L7 0 L0 7 L-7 0 Z"))
    private val aircraft = Symbol(path("M0 -7 L5.5 6 L-5.5 6 Z"))
    private val spawn = Symbol(path("M-22 -7 L-5 -7 L-3 -9 L3 -9 L3 -10 L7 -10 L7 -8 L11 -7 " +
        "L12 -2 L20 -2 L22 3 L18 8 L-12 8 L-18 4 L-18 -1 L-9 -1 L-8 -4 L-22 -4 Z", .42f))
    private val capture = Symbol(path("M0 -8 L8 0 L0 8 L-8 0 Z"))
    // 争夺时使用 PC 的 26 单位菱形，给固定在中心的字母和扇区各自留出空间。
    private val contested = Symbol(path("M0 -13 L13 0 L0 13 L-13 0 Z"), extent = 15f)
    private val sweepClip = path("M0 -10.5 L10.5 0 L0 10.5 L-10.5 0 Z")
    private val contestedOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFEEF2F6.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        pathEffect = DashPathEffect(floatArrayOf(2.8f * strokeWidth, 1.6f * strokeWidth), 0f)
    }
    private val bombing = Symbol(stroke = circle(8.5f).apply {
        addCircle(0f, 0f, 4.5f, Path.Direction.CW)
        moveTo(-11f, 0f); lineTo(-2.5f, 0f)
        moveTo(2.5f, 0f); lineTo(11f, 0f)
        moveTo(0f, -11f); lineTo(0f, -2.5f)
        moveTo(0f, 2.5f); lineTo(0f, 11f)
    }, extent = 13f)
    private val defending = Symbol(path("M0 -6 L5 -4.5 L4 2 Q3 5 0 7 Q-3 5 -4 2 L-5 -4.5 Z"), circle(9f))
    private val pillbox = Symbol(path("M-7 5 L-7 1 L-5 1 L-5 -6 L-2.5 -6 L-2.5 -1 L-1 -1 " +
        "L-1 -4 L1 -4 L1 -1 L2.5 -1 L2.5 -6 L5 -6 L5 1 L7 1 L7 5 Z"))
    private val fireControl = Symbol(stroke = path("M-8 -4 L-8 -8 L-4 -8 M4 -8 L8 -8 L8 -4 " +
        "M8 4 L8 8 L4 8 M-4 8 L-8 8 L-8 4"))

    // 以原 SVG 的 viewBox 而非黄色主体的边界为准，两层共用中心和比例。
    // 半对角线包含旋转后的尾翼，供裁切与文字留白共用。
    private fun ammoSymbol(width: Float, height: Float, body: Path, shadow: Path): Symbol {
        val scale = AMMO_BOX / maxOf(width, height)
        val normalize = Matrix().apply {
            setTranslate(-width / 2f, -height / 2f)
            postScale(scale, scale)
        }
        body.transform(normalize)
        shadow.transform(normalize)
        return Symbol(body, shadow = shadow, extent = hypot(width, height) * scale / 2f)
    }

    // assets/datalink/yellow_missile.svg：组变换只烘焙一次，0° 弹头朝上。
    private val rocket = run {
        val group = Matrix().apply { setRotate(-90f); postTranslate(144f, 515f) }
        val body = path("M-480-43H-462L-486-124Q-488-129-482-129H-435Q-430-129-426-126L-332-43H-70" +
            "L-84-139Q-85-144-79-144H-42Q-37-144-33-141L104-43H266C365-43 440-27 515 0" +
            "C440 27 365 43 266 43H104L-33 141Q-37 144-42 144H-79Q-85 144-84 139L-70 43H-332" +
            "L-426 126Q-430 129-435 129H-482Q-488 129-486 124L-462 43H-480Z")
        val shadow = path("M-461-25H-443L-467-106Q-469-111-463-111H-416Q-411-111-407-108L-313-25H-51" +
            "L-65-121Q-66-126-60-126H-23Q-18-126-14-123L123-25H285C384-25 443-22 515 0" +
            "C434 40 363 61 285 61H123L-14 159Q-18 162-23 162H-60Q-66 162-65 157L-51 61H-313" +
            "L-407 144Q-411 147-416 147H-463Q-469 147-467 142L-443 61H-461Z")
        body.transform(group)
        shadow.transform(group)
        ammoSymbol(306f, 1002f, body, shadow)
    }
    // assets/datalink/yellow_bomb.svg：主体和阴影的路径相同，平移不同。
    private val bomb = run {
        val body = path("M29 0A28 28 0 0 1 57 28V89Q57 97 41 114V126L58 139V154H0V139L17 126V114" +
            "Q1 97 1 89V28A28 28 0 0 1 29 0Z")
        val shadow = Path(body).apply { offset(3f, 0f) }
        body.offset(0f, 3f)
        ammoSymbol(61f, 157f, body, shadow)
    }

    private fun ammoScale(dp: Int) =
        (if (dp in AmmoOptions.ICON_SIZE_RANGE) dp else AmmoOptions.DEFAULT_ICON_SIZE) / AMMO_BOX

    // 空中几何复用 assets/datalink SVG 的 silhouette，等比缩放并以图形中心为原点。
    // 地面几何对应 PC air_target_icons，独立于本人方向三角，普通载具始终不旋转。
    private val vehicles = mapOf(
        VehicleGlyph.FIGHTER to Symbol(path("M40 0 L80 36 L40 72 L0 36 Z", .20f, 40f, 36f)),
        VehicleGlyph.ASSAULT to Symbol(path("M50 0 L100 27 L50 54 L0 27 Z", .16f, 50f, 27f)),
        VehicleGlyph.BOMBER to Symbol(path("M0 0 H80 V31 L40 70 L0 31 Z", .20f, 40f, 35f)),
        VehicleGlyph.HELICOPTER to Symbol(path("M27 0 L54 50 L27 100 L0 50 Z", .16f, 27f, 50f)),
        VehicleGlyph.DRONE to Symbol(path("M128 0 L256 69 V94 L128 52 L0 94 V69 Z", .07f, 128f, 47f)),
        VehicleGlyph.SPAA to Symbol(path("M-6.5 5 L-6.5 1 L-5.5 1 L-5.5 -5 L-1.5 -5 L-1.5 1 " +
            "L1.5 1 L1.5 -5 L5.5 -5 L5.5 1 L6.5 1 L6.5 5 Z", 1.2f)),
        VehicleGlyph.LIGHT_TANK to Symbol(path("M-6.5 -2.5 H6.5 V2.5 H-6.5 Z", 1.2f)),
        VehicleGlyph.TANK to Symbol(path("M-6.5 -4 H6.5 V4 H3.5 V0 H-3.5 V4 H-6.5 Z", 1.2f)),
        VehicleGlyph.HEAVY_TANK to Symbol(path("M-6.5 -2 H-3.5 V-5 H3.5 V-2 H6.5 V5 H3.5 V2 " +
            "H-3.5 V5 H-6.5 Z", 1.2f)),
        VehicleGlyph.DESTROYER to Symbol(path("M-6.5 5 V0 L-.5 -6 H3.5 L-1.5 0 H6.5 V5 Z", 1.2f)),
        VehicleGlyph.IFV to Symbol(path("M-6 -3 H6 V3 H-6 Z"), circle(2.5f))
    )

    fun draw(scope: DrawScope, markers: List<MapMarker>, now: Long = monotonic(),
             effects: LinkEffects = LinkEffects(), airMap: Boolean = false, viewport: MapViewport? = null,
             quick: Boolean = false, circleCenter: Offset? = null, circleRadius: Float = 0f,
             rocketSize: Int = AmmoOptions.DEFAULT_ICON_SIZE, bombSize: Int = AmmoOptions.DEFAULT_ICON_SIZE,
             sample: FollowSample? = null, threats: ThreatScene? = null, world: WorldBounds? = null,
             linkUntil: Long = Long.MAX_VALUE, controls: Boolean = false, project: (Uv) -> Offset): Unit = with(scope) {
        val canvas = drawContext.canvas.nativeCanvas
        if (!canvas.getClipBounds(clip) || clip.isEmpty) return@with
        val pixels = density
        val fontPixels = 11f * pixels * fontScale
        if (fontPixels != textSize || pixels != textDensity) {
            textSize = fontPixels
            textDensity = pixels
            text.textSize = fontPixels
            textOutline.textSize = fontPixels
            textOutline.strokeWidth = 2.5f * pixels
            text.getFontMetrics(font)
        }
        overlayCount = 0
        val rocketScale = ammoScale(rocketSize)
        val scene = threats?.takeIf { now < linkUntil }
        if (scene != null) warningLayout.begin(clip, pixels)
        val anchor = scene?.anchor(now, sample)
        val target = anchor?.let(project)
        fun drawOne(marker: MapMarker, scale: Float = 1f) {
            if (marker.link && now >= linkUntil) return
            drawMarker(canvas, marker, project, pixels,
                if (sample != null && marker === sample.marker) sample.time else now,
                effects, airMap, viewport, quick, circleCenter, circleRadius, scale, world, scene)
        }
        if (scene != null && target != null) for (marker in markers) {
            if (marker.aimAlpha <= 0 && marker.missile == null) continue
            val center = project(marker.positionAt(now))
            val extent = warningExtent(marker, effects, rocketScale, pixels)
            val inside = circleCenter != null && circleRadius > 0f &&
                (center - circleCenter).getDistanceSquared() <= circleRadius * circleRadius
            val block = marker.info?.select(quick, inside)
            val angle = if (viewport != null && world != null) block?.gun?.let { viewport.gunAngle(it, world) } else null
            val outer = decoration(marker, scene, block, angle) * pixels
            warnings.line(canvas, clip, center, target, extent + outer, pixels, marker, scene)
        }
        var hasSelf = false
        for (marker in markers) {
            if (marker.kind == MarkerKind.SELF) {
                hasSelf = true
                continue
            }
            if (marker.kind != MarkerKind.ROCKET && marker.kind != MarkerKind.BOMB)
                drawOne(marker)
        }
        // 本人在普通载具之上，弹药在最上层。
        if (hasSelf) for (marker in markers) if (marker.kind == MarkerKind.SELF) drawOne(marker)
        val bombScale = ammoScale(bombSize)
        for (marker in markers) when (marker.kind) {
            MarkerKind.ROCKET -> drawOne(marker, rocketScale)
            MarkerKind.BOMB -> drawOne(marker, bombScale)
            else -> Unit
        }
        if (scene != null && anchor != null) for (marker in markers) {
            val threat = marker.missile
            if (marker.aimAlpha <= 0 && threat?.strong != true) continue
            val point = marker.positionAt(now)
            val center = project(point)
            val color = (threat?.color ?: 0) or -0x1000000
            if (threat != null && scene.missile.edge && viewport != null) {
                val arrow = viewport.incomingArrow(anchor, point, 12.0 * pixels, controls)
                if (arrow != null) {
                    drawEdge(canvas, warningLayout.edge(arrow, pixels, controls, size.width), pixels, color)
                    continue
                }
            }
            if (!point.inside || center.x < clip.left || center.x > clip.right ||
                center.y < clip.top || center.y > clip.bottom) continue
            val extent = warningExtent(marker, effects, rocketScale, pixels)
            if (threat != null && scene.missile.reticle) warnings.reticle(canvas, center, extent, color, pixels)
            if (marker.aimAlpha > 0 && scene.aim.ring) warnings.ring(canvas, center,
                extent + (if (marker.marked) 11f else 4f) * pixels, pixels, marker.aimAlpha, now, scene.aim.frequency)
        }
        for (i in 0 until overlayCount) {
            val hit = overlays[i]
            drawInfo(canvas, hit, pixels, scene != null)
            hit.block = null
        }
    }

    private fun vehicleScale(glyph: VehicleGlyph, symbol: Symbol, effects: LinkEffects): Float {
        val size = when (glyph) {
            VehicleGlyph.FIGHTER, VehicleGlyph.ASSAULT, VehicleGlyph.BOMBER,
            VehicleGlyph.HELICOPTER, VehicleGlyph.DRONE -> effects.airSize
            else -> effects.groundSize
        }
        return size.coerceIn(VEHICLE_SIZE_RANGE) / symbol.span
    }

    private fun warningExtent(marker: MapMarker, effects: LinkEffects, scale: Float, pixels: Float): Float {
        if (marker.kind == MarkerKind.ROCKET) return rocket.extent * scale * pixels
        val vehicle = marker.vehicle ?: return diamond.extent * pixels
        val symbol = vehicles.getValue(vehicle)
        return symbol.extent * vehicleScale(vehicle, symbol, effects) * pixels
    }

    private fun decoration(marker: MapMarker, scene: ThreatScene?, block: InfoBlock?, gunAngle: Float?): Float =
        maxOf(if (gunAngle != null) 15f else if (block?.heading != null) 9f else if (block?.shield == true) 5f else 0f,
            if (marker.aimAlpha > 0 && scene?.aim?.ring == true) (if (marker.marked) 12f else 5f) else 0f,
            if (marker.marked || marker.missile?.strong == true && scene?.missile?.reticle == true) 9f else 0f)

    private fun drawEdge(canvas: Canvas, arrow: EdgeArrow, pixels: Float, color: Int) {
        val saved = canvas.save()
        try {
            canvas.translate(arrow.x.toFloat(), arrow.y.toFloat())
            canvas.rotate(arrow.angle)
            canvas.scale(pixels, pixels)
            fill.color = color
            outline.alpha = 238
            outline.strokeWidth = 2.5f
            canvas.drawPath(triangle.fill!!, outline)
            canvas.drawPath(triangle.fill, fill)
        } finally { canvas.restoreToCount(saved) }
    }

    private fun markerColor(side: MarkerSide) = when (side) {
        MarkerSide.ENEMY -> 0xFFFA0C00.toInt()
        MarkerSide.FRIEND -> 0xFF174DFF.toInt()
        MarkerSide.SELF -> Color.WHITE
        MarkerSide.AMMO -> 0xFFFFDC38.toInt()
        MarkerSide.NEUTRAL -> 0xFFD9E3EE.toInt()
    }

    private fun drawMarker(canvas: Canvas, marker: MapMarker, project: (Uv) -> Offset, pixels: Float,
                           now: Long, effects: LinkEffects, airMap: Boolean, viewport: MapViewport?,
                           quick: Boolean, circleCenter: Offset?, circleRadius: Float, scale: Float,
                           world: WorldBounds?, scene: ThreatScene?) {
        val point = marker.positionAt(now)
        val center = project(point)
        if (!center.x.isFinite() || !center.y.isFinite()) return
        val color = if (marker.kind == MarkerKind.CROSS && !marker.link) 0xFFFF3B30.toInt() else markerColor(marker.side)
        if (marker.kind == MarkerKind.SEGMENT) {
            val end = marker.end?.let(project) ?: return
            if (!end.x.isFinite() || !end.y.isFinite() ||
                maxOf(center.x, end.x) < clip.left || minOf(center.x, end.x) > clip.right ||
                maxOf(center.y, end.y) < clip.top || minOf(center.y, end.y) > clip.bottom) return
            outline.strokeWidth = 4f * pixels
            ink.strokeWidth = 2f * pixels
            ink.color = color
            canvas.drawLine(center.x, center.y, end.x, end.y, outline)
            canvas.drawLine(center.x, center.y, end.x, end.y, ink)
            return
        }
        if (marker.edge) viewport?.edgeArrow(point, 12.0 * pixels)?.let { arrow ->
            drawEdge(canvas, arrow, pixels, color)
            return
        }
        if (!point.inside) return
        if (marker.kind == MarkerKind.CROSS) {
            val r = 6f * pixels
            if (center.x + r < clip.left || center.x - r > clip.right ||
                center.y + r < clip.top || center.y - r > clip.bottom) return
            ink.color = color
            ink.strokeWidth = 2.2f * pixels
            canvas.drawLine(center.x - r, center.y - r, center.x + r, center.y + r, ink)
            canvas.drawLine(center.x + r, center.y - r, center.x - r, center.y + r, ink)
            if (marker.side == MarkerSide.SELF && !marker.link) canvas.drawCircle(center.x, center.y, r * 1.7f, ink)
            drawLabel(canvas, marker, center, r, pixels)
            return
        }
        val symbol = marker.vehicle?.let { vehicles[it] } ?: when (marker.kind) {
            MarkerKind.SELF -> triangle
            MarkerKind.PLAYER -> diamond
            MarkerKind.AIRCRAFT -> aircraft
            MarkerKind.FIRE_CONTROL -> fireControl
            MarkerKind.ROCKET -> rocket
            MarkerKind.BOMB -> bomb
            MarkerKind.SPAWN -> spawn
            MarkerKind.CAPTURE -> if (marker.zoneSweep != null) contested else capture
            MarkerKind.BOMBING -> bombing
            MarkerKind.DEFENDING -> defending
            MarkerKind.PILLBOX -> pillbox
            else -> dot
        }
        val symbolScale = if (marker.link && marker.vehicle != null)
            vehicleScale(marker.vehicle, symbol, effects) else scale
        val extent = symbol.extent * symbolScale * pixels
        if (center.x + extent < clip.left || center.x - extent > clip.right ||
            center.y + extent < clip.top || center.y - extent > clip.bottom) return
        if (!marker.ghost && marker.info != null && center.x >= clip.left && center.x <= clip.right &&
            center.y >= clip.top && center.y <= clip.bottom) {
            val inside = circleCenter != null && circleRadius > 0f &&
                (center - circleCenter).getDistanceSquared() <= circleRadius * circleRadius
            val block = marker.info.select(quick, inside)
            val angle = if (viewport != null && world != null) block.gun?.let { viewport.gunAngle(it, world) } else null
            if (block.heading != null || block.shield || angle != null)
                drawIndicators(canvas, center, extent, block, pixels, angle)
            if (overlayCount == overlays.size) overlays.add(Overlay())
            val hit = overlays[overlayCount++]
            hit.center = center
            hit.vehicle = marker.kind == MarkerKind.PLAYER || marker.kind == MarkerKind.UNIT
            hit.extent = extent + if (angle != null || marker.missile != null || marker.aimAlpha > 0)
                decoration(marker, scene, block, angle) * pixels else 0f
            hit.block = block
            if (scene != null) warningLayout.reserve(center, hit.extent)
        } else if (scene != null && marker.link) warningLayout.reserve(center, extent)
        val save = canvas.save()
        try {
            canvas.translate(center.x, center.y)
            canvas.scale(pixels * symbolScale, pixels * symbolScale)
            if (marker.kind == MarkerKind.SELF || marker.kind == MarkerKind.AIRCRAFT || marker.vehicle == VehicleGlyph.DRONE ||
                marker.kind == MarkerKind.ROCKET || marker.kind == MarkerKind.BOMB)
                marker.angle?.takeIf { it.isFinite() }?.let { canvas.rotate(it) }
            val iconColor = if (marker.squad) 0xFF39D921.toInt() else color
            val opacity = when {
                marker.ghost -> marker.ghostOpacity.coerceIn(0f, 1f)
                marker.kind == MarkerKind.SPAWN -> (if (airMap) effects.airOpacity else effects.groundOpacity) / 100f
                else -> 1f
            }.coerceIn(0f, 1f)
            fill.color = iconColor
            ink.color = iconColor
            fill.alpha = (255 * opacity).toInt()
            ink.alpha = fill.alpha
            outline.alpha = (238 * opacity).toInt()
            symbol.fill?.let {
                if (symbol === contested) {
                    fill.color = 0xFF24303C.toInt()
                    canvas.drawPath(it, fill)
                    canvas.drawPath(it, contestedOutline)
                    canvas.clipPath(sweepClip)
                    fill.color = markerColor(requireNotNull(marker.zoneSweep))
                    // Android 正角为顺时针。固定 90° 扇区逆时针转一圈用 1.8 秒，不表示进度。
                    val angle = -90f - (now % 1800L) * .2f
                    canvas.drawArc(-13f, -13f, 13f, 13f, angle, -90f, true, fill)
                    return@let
                }
                if (symbol.shadow != null) {
                    ammoShadow.alpha = (158 * opacity).toInt() // SVG fill-opacity="0.62"
                    canvas.drawPath(symbol.shadow, ammoShadow)
                } else {
                    outline.strokeWidth = 2.5f
                    canvas.drawPath(it, outline)
                }
                canvas.drawPath(it, fill)
            }
            symbol.stroke?.let {
                outline.strokeWidth = 3.5f
                ink.strokeWidth = 1.6f
                canvas.drawPath(it, outline)
                canvas.drawPath(it, ink)
            }
        } finally {
            canvas.restoreToCount(save)
            outline.alpha = 238
            ink.alpha = 255
            fill.alpha = 255
        }
        if (marker.heading?.isFinite() == true) {
            val radius = extent + 3 * pixels
            ink.color = color
            ink.strokeWidth = 1.3f * pixels
            canvas.drawCircle(center.x, center.y, radius, ink)
            val radians = Math.toRadians(marker.heading.toDouble() - 90)
            val dx = kotlin.math.cos(radians).toFloat()
            val dy = kotlin.math.sin(radians).toFloat()
            canvas.drawLine(center.x + dx * radius, center.y + dy * radius,
                center.x + dx * (radius + 6 * pixels), center.y + dy * (radius + 6 * pixels), ink)
        }
        if (marker.marked) warnings.reticle(canvas, center, extent, 0xFFFFC83D.toInt(), pixels)
        if (!marker.ghost && marker.info == null) drawLabel(canvas, marker, center, extent, pixels)
    }

    private fun drawIndicators(canvas: Canvas, center: Offset, extent: Float, block: InfoBlock, pixels: Float,
                               gunAngle: Float?) {
        val saved = canvas.save()
        try {
            canvas.translate(center.x, center.y)
            canvas.scale(pixels, pixels)
            if (block.shield) {
                val scale = maxOf(1f, (extent / pixels + 2f) / 8f)
                canvas.withScale(scale, scale) {
                    outline.strokeWidth = 3.5f / scale
                    ink.strokeWidth = 1.6f / scale
                    ink.color = 0xFFFFD45C.toInt()
                    drawPath(shield, outline)
                    drawPath(shield, ink)
                }
            }
            if (gunAngle != null) canvas.withRotation(gunAngle) {
                canvas.translate(0f, -extent / pixels)
                fill.color = 0xFF42E8FF.toInt()
                outline.strokeWidth = 2f
                canvas.drawPath(gunTip, outline)
                canvas.drawPath(gunTip, fill)
            }
            block.heading?.let { angle ->
                canvas.rotate(angle)
                canvas.translate(0f, -extent / pixels)
                fill.color = 0xFFF2FBFF.toInt()
                outline.strokeWidth = 2f
                canvas.drawPath(headingTip, outline)
                canvas.drawPath(headingTip, fill)
            }
        } finally { canvas.restoreToCount(saved) }
    }

    private fun drawInfo(canvas: Canvas, hit: Overlay, pixels: Float, avoidOverlap: Boolean) {
        val center = hit.center
        val block = requireNotNull(hit.block)
        val spacing = font.descent - font.ascent + pixels
        val gap = hit.extent + 3f * pixels
        // 布局 2 停用装填条，保护时间仍使用 gap。
        // val reload = block.reloadAt(now)
        // val barTop = maxOf(20f * pixels, gap)
        val height = spacing * block.lines.size
        val top = if (hit.vehicle) {
            // 与 PC 一致，整组底边锚定在中心上方 6 dp，允许覆盖方向指针和相邻上标。
            center.y - 6f * pixels - height
        } else {
            val above = center.y - gap - height
            val below = center.y + gap
            val preferred = if (above < clip.top && below + height <= clip.bottom) below else above
            if (avoidOverlap && block.lines.isNotEmpty()) {
                val width = block.lines.maxOf { text.measureText(it) } + textOutline.strokeWidth
                warningLayout.labelTop(center, width, height, above - 3 * pixels, below + 3 * pixels, preferred)
            } else preferred
        }
        var y = top - font.ascent
        for (line in block.lines) {
            val width = text.measureText(line)
            val left = center.x - width / 2f
            val x = if (hit.vehicle) left else left.coerceIn(clip.left.toFloat(), maxOf(clip.left.toFloat(), clip.right - width))
            canvas.drawText(line, x, y, textOutline)
            canvas.drawText(line, x, y, text)
            y += spacing
        }
        block.protectionTime?.let { value ->
            val width = text.measureText(value)
            val side = maxOf(20f * pixels, gap)
            val x = if (center.x + side + width <= clip.right) center.x + side else center.x - side - width
            val baseline = center.y - (font.ascent + font.descent) / 2f
            text.color = 0xFFFFD45C.toInt()
            canvas.drawText(value, x, baseline, textOutline)
            canvas.drawText(value, x, baseline, text)
            text.color = Color.WHITE
        }
        /* 布局 2 停用装填条。
        reload?.let { fraction ->
            val half = 12f * fraction * pixels
            val top = center.y + barTop
            fill.color = 0xFF4ADE80.toInt()
            canvas.drawRoundRect(center.x - half, top, center.x + half, top + 3f * pixels, pixels, pixels, fill)
        }
        */
    }

    private fun drawLabel(canvas: Canvas, marker: MapMarker, center: Offset, extent: Float, pixels: Float) {
        val label = marker.label
        if (label.isBlank()) return
        if (marker.kind == MarkerKind.CAPTURE && label.length == 1) {
            // The zone letter is part of the diamond, not an adjacent unit label.
            text.getTextBounds(label, 0, 1, captureBounds)
            val scale = minOf(1f, 8f * pixels / maxOf(1, captureBounds.width(), captureBounds.height()))
            val saved = canvas.save()
            try {
                canvas.translate(center.x, center.y)
                canvas.scale(scale, scale)
                val x = -captureBounds.exactCenterX()
                val y = -captureBounds.exactCenterY()
                canvas.drawText(label, x, y, textOutline)
                canvas.drawText(label, x, y, text)
            } finally {
                canvas.restoreToCount(saved)
            }
            return
        }
        val x = center.x + extent + 2f * pixels
        val y = center.y - 2f * pixels
        // 先裁切后走文字 shaping，视口外密集目标不会进入文字绘制或产生截短字符串。
        if (x >= clip.right || y + font.descent < clip.top || y + font.ascent > clip.bottom) return
        val count = minOf(label.length, 24)
        canvas.drawText(label, 0, count, x, y, textOutline)
        canvas.drawText(label, 0, count, x, y, text)
    }
}
