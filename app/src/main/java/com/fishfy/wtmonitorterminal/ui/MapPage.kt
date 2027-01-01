package com.fishfy.wtmonitorterminal.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fishfy.wtmonitorterminal.Detail
import com.fishfy.wtmonitorterminal.TerminalModel
import com.fishfy.wtmonitorterminal.data.game.GameStatus
import com.fishfy.wtmonitorterminal.data.link.LinkStatus
import com.fishfy.wtmonitorterminal.data.maps.MapLibraryState
import com.fishfy.wtmonitorterminal.data.maps.MapRuntimeState
import com.fishfy.wtmonitorterminal.domain.Camera
import com.fishfy.wtmonitorterminal.settings.Preferences
import com.fishfy.wtmonitorterminal.settings.QuickPriority
import kotlin.math.*

private val mapBackground: Color
    @Composable get() = if (colors.background.luminance() > .5f) Color(0xFFE5F3F0) else Color(0xFF111F22)

@Composable
internal fun MapPage(terminal: TerminalModel, runtimeState: State<MapRuntimeState>, panelsHidden: Boolean,
                     inputSession: Int, open: (Detail) -> Unit) {
    val prefs = terminal.settings.value
    val game by terminal.game.collectAsState()
    val link by terminal.link.collectAsState()
    val runtime = runtimeState.value
    if (runtime.image != null) {
        val generation = runtime.cameraGeneration
        val follow = if (runtime.followMessage.isEmpty()) null else remember(terminal, generation) {
            val map = terminal.mapRuntime
            FollowControls({ camera, zoom -> map.transform(generation, camera, zoom) },
                { map.finishGesture(generation) }, map::showWholeMap, { time -> map.onFollowFrame(generation, time) })
        }
        BattleMapLayout(prefs, game, link, runtime, open, terminal.mapRuntime::setCamera,
            terminal.mapRuntime::resetCamera, swap = {
                terminal.mapRuntime.swap()?.let { next -> terminal.settings.change { it.copy(mapSource = next) } }
            }, viewport = terminal.mapRuntime::viewport, quick = terminal.mapRuntime::setQuick,
            circle = terminal.mapRuntime::setCircle, collapse = { folded ->
                terminal.settings.change { it.copy(info = it.info.copy(collapsed = folded)) }
            }, panelsHidden = panelsHidden, fullscreen = terminal.settings.mapWindow.fullscreen,
            inputSession = inputSession, follow = follow, toggleFullscreen = {
                terminal.mapRuntime.cancelHold()
                terminal.settings.setMapFullscreen(!terminal.settings.mapWindow.fullscreen)
            }, togglePanels = {
                terminal.mapRuntime.cancelHold()
                terminal.settings.setMapPanelsHidden(!panelsHidden)
            })
        return
    }
    val library by terminal.library.state.collectAsState()
    WaitingMapLayout(prefs, game, link, runtime.problem, library, open)
}

@Composable
internal fun WaitingMapLayout(prefs: Preferences, game: GameStatus, link: LinkStatus, problem: String,
                              library: MapLibraryState, open: (Detail) -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp).padding(top = 10.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Long connection or image errors must not push the library entry out of the window.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            Column(Modifier.heightIn(max = maxHeight * .5f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MapConnections(prefs, game, link, open)
                if (link.stale || link.fallback || link.problem.isNotBlank() || (link.active && !link.full)) {
                    Text(if (link.stale) "数据已过期，等待新帧" else link.label,
                        Modifier.fillMaxWidth().clickable { open(Detail.Link) }.padding(horizontal = 6.dp),
                        color = if (link.stale) colors.error else colors.onSurfaceVariant, fontSize = 14.sp)
                }
                if (problem.isNotBlank()) Text(problem, color = colors.error, fontSize = 13.sp)
            }
        }
        val accent = colors.primary
        val shape = RoundedCornerShape(24.dp)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clip(shape).background(mapBackground)
            .border(1.dp, accent.copy(.14f), shape).terrain(accent), contentAlignment = Alignment.Center) {
            val horizontal = maxWidth >= 515.dp && maxHeight < 354.dp
            val short = maxHeight < 355.dp
            val dialSize = if (horizontal) 152.dp else if (short) 90.dp else 180.dp
            val explanation: @Composable () -> Unit = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(when {
                        library.loading -> "正在读取地图库"
                        library.mapCount > 0 -> "地图库已就绪"
                        library.error != null -> "地图库状态异常"
                        else -> "尚未导入地图包"
                    }, color = colors.onSurface, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center)
                    Spacer(Modifier.height(7.dp))
                    Text(when {
                        library.loading -> "正在读取已安装地图和坐标索引"
                        library.mapCount > 0 -> "已安装 ${library.mapCount} 张底图，等待 8111 战场原图"
                        library.error != null -> library.error.orEmpty()
                        else -> "地图包单独提供，离线也可查看坐标索引"
                    }, color = colors.onSurfaceVariant,
                        fontSize = 14.sp, lineHeight = 21.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(if (short) 16.dp else 26.dp))
                    PrimaryButton("打开地图库", { open(Detail.Library) }, icon = Glyph.Layers)
                }
            }
            // The empty state can scroll even on a very short screen.
            if (horizontal) Row(Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(38.dp)) {
                Compass(Modifier.size(dialSize))
                explanation()
            } else Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Compass(Modifier.size(dialSize))
                Spacer(Modifier.height(if (short) 10.dp else 28.dp))
                explanation()
            }
        }
    }
}

@Composable
internal fun BattleMapLayout(
    prefs: Preferences, game: GameStatus, link: LinkStatus, runtime: MapRuntimeState, open: (Detail) -> Unit,
    onCamera: (Camera) -> Unit, reset: () -> Unit, swap: () -> Unit,
    viewport: (Int, Int) -> Unit = { _, _ -> }, quick: (Boolean) -> Unit = {},
    circle: (Offset) -> Unit = {}, collapse: (Boolean) -> Unit = {}, panelsHidden: Boolean = false,
    fullscreen: Boolean = false, inputSession: Int = 0, toggleFullscreen: () -> Unit = {}, togglePanels: () -> Unit = {},
    follow: FollowControls? = null
) {
    val image = requireNotNull(runtime.image)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Measure the space remaining after navigation and insets, not the physical display.
        val sidePanel = maxWidth > maxHeight && maxWidth >= 320.dp
        val headerLimit = maxHeight * (if (sidePanel) .5f else .4f)
        val separateEta = sidePanel || maxWidth < 180.dp * LocalDensity.current.fontScale
        val overlay = if (panelsHidden) rememberMapOverlay(fullscreen, runtime.sceneGeneration, inputSession) else null
        val canvas: @Composable (Modifier) -> Unit = { modifier ->
            val surface = if (panelsHidden) modifier else modifier.clip(RoundedCornerShape(if (sidePanel) 12.dp else 24.dp))
            BattleCanvas(image, runtime.grid, runtime.camera, onCamera, runtime.markers,
                surface.onSizeChanged { viewport(it.width, it.height) }.background(mapBackground),
                crop = runtime.cropActive, effects = prefs.effects, display = prefs.display,
                airMap = runtime.airMap, layout = runtime.layout?.bounds, quick = runtime.quickActive,
                circleEnabled = prefs.info.circleEnabled, radiusPercent = prefs.info.radiusPercent,
                circleCenter = runtime.circleCenter, onCircle = circle, overlay = overlay,
                scene = runtime.sceneGeneration, inputSession = inputSession,
                follow = follow, followUntil = runtime.followUntil, sample = runtime.followSample,
                threats = runtime.threats, world = runtime.targetBounds, linkUntil = runtime.linkUntil,
                rocketSize = prefs.info.rockets.iconSize, bombSize = prefs.info.bombs.iconSize)
        }
        if (panelsHidden) {
            canvas(Modifier.fillMaxSize())
            if (overlay?.visible == true) {
                MapWindowActions(fullscreen, overlay, toggleFullscreen, togglePanels,
                    Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.safeContent).padding(8.dp))
            }
            return@BoxWithConstraints
        }
        val folded = prefs.info.collapsed
        val connections: @Composable () -> Unit = {
            if (folded && !sidePanel) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { MapConnections(prefs, game, link, open) }
                    TextButton({ collapse(false) }) { Text("展开") }
                }
            } else MapConnections(prefs, game, link, open)
            // The configured link always gets one line, including while the heartbeat recovers.
            if (prefs.hasLink) {
                val text = when {
                    link.stale -> "数据已过期，等待新帧"
                    link.problem.isNotBlank() && !link.active -> link.problem
                    else -> link.label
                }
                Text(text, Modifier.fillMaxWidth().clickable { open(Detail.Link) }.padding(horizontal = 5.dp),
                    color = if (link.stale || link.problem.isNotBlank()) colors.error else colors.onSurfaceVariant,
                    fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        val summary: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier.clickable { open(Detail.MapSettings) }.padding(horizontal = 5.dp)) {
                Text("${runtime.sourceLabel} · ${runtime.selectedTitle}", color = colors.onSurface,
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp,
                    maxLines = if (sidePanel) 2 else 1, overflow = TextOverflow.Ellipsis)
                val mode = if (prefs.fullMap) "完全数据链" else "8111 绘制"
                Row(Modifier.fillMaxWidth()) {
                    Text("$mode · 源图 ${runtime.sourceScene ?: "未匹配"}", Modifier.weight(1f),
                        color = colors.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp,
                        maxLines = if (sidePanel) 2 else 1, overflow = TextOverflow.Ellipsis)
                    if (!separateEta && runtime.eta.isNotBlank()) Text(runtime.eta, color = colors.primary,
                        fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
                }
                if (separateEta && runtime.eta.isNotBlank()) Text(runtime.eta, color = colors.primary,
                    fontSize = 12.sp, lineHeight = 16.sp)
                if (runtime.followMessage.isNotEmpty()) Text("数据链 · ${runtime.followMessage}", color = colors.primary,
                    fontSize = 12.sp, lineHeight = 16.sp)
                Text(runtime.message, fontSize = 12.sp, lineHeight = 16.sp,
                    color = if (runtime.projectionAllowed) colors.onSurfaceVariant else colors.error,
                    maxLines = if (sidePanel) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                if (runtime.problem.isNotBlank()) Text(runtime.problem, color = colors.error,
                    fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        val info: @Composable () -> Unit = {
            if (sidePanel || maxWidth < 260.dp) {
                MapWindowActions(fullscreen, null, toggleFullscreen, togglePanels)
                summary(Modifier.fillMaxWidth())
            } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                summary(Modifier.weight(1f))
                MapWindowActions(fullscreen, null, toggleFullscreen, togglePanels)
            }
        }
        val actions: @Composable () -> Unit = {
            if (!folded) QuickControls(sidePanel, prefs.info, runtime.pairedMapAvailable,
                runtime.quickActive, swap, quick, reset, { collapse(true) }, open)
        }
        if (sidePanel) {
            val compactScale = minOf(1f, maxWidth / 400.dp)
            val panelWidth = if (folded) 136.dp * compactScale else when (prefs.info.priority) {
                QuickPriority.MAP -> (maxWidth * .30f).coerceIn(156.dp * compactScale, 232.dp)
                QuickPriority.BALANCED -> (maxWidth * .37f).coerceIn(176.dp * compactScale, 288.dp)
                QuickPriority.QUICK -> (maxWidth * .43f).coerceIn(192.dp * compactScale, 336.dp)
            }
            Row(Modifier.fillMaxSize().padding(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                canvas(Modifier.weight(1f).fillMaxHeight())
                // Pin the connection area, but reserve room for actions even with wrapped status text.
                Column(Modifier.width(panelWidth).fillMaxHeight().padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Column(Modifier.heightIn(max = headerLimit).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) { connections() }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (folded) TextButton({ collapse(false) }, Modifier.fillMaxWidth()) { Text("展开") }
                        info()
                        actions()
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(horizontal = 14.dp).padding(top = 10.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                // Scroll only the summary, never the canvas or its gesture surface.
                Column(Modifier.heightIn(max = headerLimit).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    connections()
                    info()
                }
                canvas(Modifier.weight(1f).fillMaxWidth())
                actions()
            }
        }
    }
}

@Composable
private fun MapConnections(prefs: Preferences, game: GameStatus, link: LinkStatus, open: (Detail) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(19.dp)).background(colors.surface),
        verticalAlignment = Alignment.CenterVertically) {
        Status(Glyph.Desktop, "8111", if (prefs.gameHost.isBlank()) "未配置" else game.short,
            game.online, game.problem.isNotBlank()) { open(Detail.Game) }
        VerticalDivider(Modifier.height(24.dp), color = colors.outlineVariant)
        Status(Glyph.Radio, "数据链", if (!prefs.hasLink) "未配置" else link.short,
            link.full, link.stale || link.problem.isNotBlank()) { open(Detail.Link) }
    }
}

@Composable
private fun RowScope.Status(icon: Glyph, name: String, stateText: String, ready: Boolean, warning: Boolean,
                            open: () -> Unit) {
    BoxWithConstraints(Modifier.weight(1f).clickable(onClick = open).heightIn(min = 59.dp)
        .padding(horizontal = 6.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
        val scale = LocalDensity.current.fontScale
        val stacked = maxWidth < 140.dp || scale > 1.12f
        val compact = maxWidth < 52.dp + 48.dp * scale
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!compact) Symbol(icon, 21, colors.primary)
            val label: @Composable () -> Unit = {
                Text(name, color = colors.onSurface, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
            }
            val state: @Composable () -> Unit = {
                Text(stateText, color = when {
                    warning -> colors.error
                    ready -> colors.primary
                    else -> colors.onSurfaceVariant
                }, fontSize = 13.sp, lineHeight = 17.sp)
            }
            if (stacked) Column(horizontalAlignment = Alignment.CenterHorizontally) { label(); state() }
            else { label(); state() }
            if (!compact) Symbol(Glyph.Right, 14, colors.outline)
        }
    }
}

// Decorative contour lines are cached with the viewport while waiting for the 8111 image.
private fun Modifier.terrain(tint: Color) = drawWithCache {
    val step = 38.dp.toPx()
    val unit = min(size.minDimension, size.maxDimension * .6f)
    val contours = List(17) { i ->
        val r = unit * (.16f + i * .028f)
        Path().apply {
            for (j in 0..240) {
                val a = j * 2 * PI / 240
                val k = r * (1 + .16 * sin(3*a) + .07 * cos(7*a + i*.07) + .024 * sin(13*a + i*.22))
                val x = (k * cos(a) - unit * .14f).toFloat()
                val y = (k * sin(a) * 1.18 + unit * .015f).toFloat()
                if (j == 0) moveTo(x, y) else lineTo(x, y)
            }
        }
    }
    val glow = Brush.radialGradient(listOf(tint.copy(.08f), Color.Transparent), radius = unit * .66f)
    onDrawBehind {
        drawRect(glow)
        val grid = tint.copy(.065f)
        var x = center.x % step
        while (x < size.width) {
            drawLine(grid, Offset(x, 0f), Offset(x, size.height))
            x += step
        }
        var y = center.y % step
        while (y < size.height) {
            drawLine(grid, Offset(0f, y), Offset(size.width, y))
            y += step
        }
        repeat(2) { corner ->
            rotate(corner * 180f) {
                contours.forEachIndexed { i, path ->
                    drawPath(path, tint.copy(if (i % 5 == 0) .18f else .085f), style = Stroke(.75.dp.toPx()))
                }
                val c = Offset(size.width - step * .72f, step * .72f)
                val d = step * .13f
                drawLine(tint.copy(.5f), Offset(c.x - d, c.y), Offset(c.x + d, c.y), 1.dp.toPx())
                drawLine(tint.copy(.5f), Offset(c.x, c.y - d), Offset(c.x, c.y + d), 1.dp.toPx())
            }
        }
    }
}

@Composable
private fun Compass(modifier: Modifier) {
    val accent = colors.primary
    val ink = colors.onSurface
    val base = colors.surface
    Canvas(modifier) {
        val s = size.minDimension / 200
        scale(s, pivot = Offset.Zero) {
            val c = Offset(100f, 100f)
            drawCircle(accent.copy(.09f), 95f, c)
            drawCircle(accent.copy(.35f), 95f, c, style = Stroke(1f))
            drawCircle(Brush.radialGradient(listOf(base, base.copy(.6f)), c, 85f), 85f, c)
            drawCircle(accent.copy(.7f), 85f, c, style = Stroke(1.5f))
            drawCircle(ink.copy(.15f), 60f, c, style = Stroke(1f))
            repeat(72) { i ->
                rotate(i * 5f, c) {
                    val major = i % 9 == 0
                    drawLine(if (major) accent else ink.copy(.36f), Offset(100f, 20f),
                        Offset(100f, if (major) 31f else if (i % 3 == 0) 27f else 24f),
                        if (major) 2.2f else 1.2f)
                    if (i % 18 == 0) drawCircle(accent, 2.2f, Offset(100f, 5f))
                }
            }
            val north = Path().apply {
                moveTo(96f, 50f); lineTo(96f, 38f); lineTo(104f, 50f); lineTo(104f, 38f)
            }
            drawPath(north, ink, style = Stroke(2f, join = StrokeJoin.Round))
            rotate(31f, c) {
                repeat(2) { i ->
                    rotate(i * 180f, c) {
                        val tip = if (i == 0) accent else ink
                        drawPath(Path().apply {
                            moveTo(100f, 38f); lineTo(120f, 100f); lineTo(80f, 100f); close()
                        }, tip)
                        drawPath(Path().apply {
                            moveTo(100f, 38f); lineTo(120f, 100f); lineTo(100f, 100f); close()
                        }, Color.Black.copy(.25f))
                    }
                }
            }
            drawCircle(base, 10f, c)
            drawCircle(ink, 5.5f, c)
        }
    }
}
