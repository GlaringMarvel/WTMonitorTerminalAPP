package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.fishfy.wtmonitorterminal.data.link.Entity
import com.fishfy.wtmonitorterminal.data.link.Munition
import com.fishfy.wtmonitorterminal.data.link.Snapshot
import com.fishfy.wtmonitorterminal.data.link.Vec3
import com.fishfy.wtmonitorterminal.domain.Camera
import com.fishfy.wtmonitorterminal.domain.MapMarker
import com.fishfy.wtmonitorterminal.domain.MapViewport
import com.fishfy.wtmonitorterminal.domain.MarkerKind
import com.fishfy.wtmonitorterminal.domain.MarkerSide
import com.fishfy.wtmonitorterminal.domain.Uv
import com.fishfy.wtmonitorterminal.domain.WorldBounds
import com.fishfy.wtmonitorterminal.domain.linkMarkers
import com.fishfy.wtmonitorterminal.domain.LinkTracks
import com.fishfy.wtmonitorterminal.domain.PlayerDirectory
import com.fishfy.wtmonitorterminal.domain.ThreatScene
import com.fishfy.wtmonitorterminal.domain.assessThreats
import com.fishfy.wtmonitorterminal.settings.*
import com.fishfy.wtmonitorterminal.ui.MapSymbols
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Host-only software-bitmap regression coverage. Timings include marker projection and drawing,
 * but exclude fixture creation, pixel assertions and PNG encoding. They have no pass/fail budget
 * and make no claim about a phone's frame rate, RAM usage or GPU allocation.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31])
class MapRenderStressTest {
    @Test
    fun nonSquareMapAndRealSymbolsShareTheSameFitZoomAndPanCoordinates() {
        val source = terrain()
        val rendered = outputBitmap()
        val background = outputBitmap()
        try {
            val image = source.asImageBitmap()
            val scope = CanvasDrawScope()
            val symbols = MapSymbols()
            val snapshot = snapshot(players = listOf(
                entity(0, ANCHOR_A, enemy = true, name = "ANCHOR-A"),
                entity(1, ANCHOR_B, enemy = false, name = "ANCHOR-B")
            ))
            val markers = markers(snapshot)
            assertEquals(2, markers.size)
            assertEquals(ANCHOR_A, markers[0].point)
            assertEquals(ANCHOR_B, markers[1].point)

            val fit = viewport(Camera())
            assertEquals(.46875, fit.scale, 1e-9)
            assertEquals(0.0, fit.x(0.0), 1e-9)
            assertEquals(60.0, fit.y(0.0), 1e-9)
            assertEquals(960.0, fit.x(1.0), 1e-9)
            assertEquals(660.0, fit.y(1.0), 1e-9)
            assertEquals(360.0, fit.x(ANCHOR_A.u), 1e-9)
            assertEquals(285.0, fit.y(ANCHOR_A.v), 1e-9)
            drawFrame(rendered, image, fit, markers, scope, symbols)
            drawFrame(background, image, fit, emptyList(), scope, symbols)
            assertEquals(LETTERBOX, rendered.getPixel(WIDTH / 2, 20))
            assertEquals(LETTERBOX, rendered.getPixel(WIDTH / 2, HEIGHT - 20))
            assertAnchor(rendered, background, fit, ANCHOR_A, BEACON_A, ENEMY)
            assertAnchor(rendered, background, fit, ANCHOR_B, BEACON_B, FRIEND)
            val fitPixels = pixels(rendered)
            assertTrue("Real symbols must change pixels beyond the background",
                differentPixels(fitPixels, pixels(background)) > 50)

            val zoom = viewport(fit.gesture(480.0, 360.0, -48.0, 28.8, 2.4))
            assertEquals(144.0, zoom.x(ANCHOR_A.u), 1e-6)
            assertEquals(208.8, zoom.y(ANCHOR_A.v), 1e-6)
            assertEquals(720.0, zoom.x(ANCHOR_B.u), 1e-6)
            assertEquals(568.8, zoom.y(ANCHOR_B.v), 1e-6)
            for (point in listOf(ANCHOR_A, ANCHOR_B, Uv(.5, .5), Uv(.2, .8))) {
                val inverse = zoom.uv(zoom.x(point.u), zoom.y(point.v))
                assertEquals(point.u, inverse.u, 1e-9)
                assertEquals(point.v, inverse.v, 1e-9)
            }
            drawFrame(rendered, image, zoom, markers, scope, symbols)
            drawFrame(background, image, zoom, emptyList(), scope, symbols)
            assertAnchor(rendered, background, zoom, ANCHOR_A, BEACON_A, ENEMY)
            assertAnchor(rendered, background, zoom, ANCHOR_B, BEACON_B, FRIEND)
            assertTrue("Zoom and pan must move the rendered map and overlays",
                differentPixels(fitPixels, pixels(rendered)) > WIDTH * HEIGHT / 5)
        } finally {
            background.recycle()
            rendered.recycle()
            source.recycle()
        }
    }

    @Test
    fun allFourMaximumSectionsRenderAcross48ChangingViewsAndProduceHostReports() {
        val source = terrain()
        val rendered = outputBitmap()
        val background = outputBitmap()
        try {
            val image = source.asImageBitmap()
            val snapshot = denseSnapshot()
            assertEquals(listOf(64, 768, 1024, 1024), listOf(snapshot.players.size,
                snapshot.units.size, snapshot.rockets.size, snapshot.bombs.size))
            assertEquals(64, snapshot.players.count { !it.name.isNullOrBlank() })
            assertTrue(snapshot.units.all { it.name == null && it.vehicle == null })

            // The first frame includes constructing the real renderer and its cached Path/Paint.
            // Android/native library initialization may already be warm in this JVM.
            val coldStart = System.nanoTime()
            val scope = CanvasDrawScope()
            val symbols = MapSymbols()
            val full = markers(snapshot)
            val fit = viewport(Camera())
            drawFrame(rendered, image, fit, full, scope, symbols)
            val coldNanos = System.nanoTime() - coldStart
            assertFullPopulation(full)

            drawFrame(background, image, fit, emptyList(), scope, symbols)
            val fitPixels = pixels(rendered)
            assertTrue("The 2,880-marker layer must add substantial non-background pixels",
                differentPixels(fitPixels, pixels(background)) > 5_000)
            assertSymbolColors(fitPixels)
            val reports = reportDirectory()
            writePng(rendered, File(reports, "stress-fit.png"))

            val warmNanos = LongArray(WARM_FRAMES)
            val fingerprints = mutableSetOf<Long>()
            var camera = fit.camera
            var minAnchorX = fit.x(ANCHOR_A.u)
            var maxAnchorX = minAnchorX
            repeat(WARM_FRAMES) { frame ->
                val before = viewport(camera)
                val factor = when (frame / 12) {
                    0 -> 1.085
                    1 -> 1.035
                    2 -> .965
                    else -> 1.02
                }
                val panX = if (frame % 12 < 6) 5.5 else -4.0
                val panY = if (frame % 10 < 5) 3.2 else -2.4
                camera = before.gesture(480.0, 360.0, panX, panY, factor)
                val view = viewport(camera)
                val started = System.nanoTime()
                val frameMarkers = markers(snapshot)
                drawFrame(rendered, image, view, frameMarkers, scope, symbols)
                warmNanos[frame] = System.nanoTime() - started
                assertEquals(TOTAL, frameMarkers.size)
                val anchorX = view.x(ANCHOR_A.u)
                minAnchorX = minOf(minAnchorX, anchorX)
                maxAnchorX = maxOf(maxAnchorX, anchorX)
                assertTrue(anchorX.isFinite() && view.y(ANCHOR_A.v).isFinite())
                val inverse = view.uv(anchorX, view.y(ANCHOR_A.v))
                assertEquals(ANCHOR_A.u, inverse.u, 1e-9)
                assertEquals(ANCHOR_A.v, inverse.v, 1e-9)
                fingerprints.add(fingerprint(rendered))
                if (frame % 12 == 11) assertSymbolColors(pixels(rendered))
            }
            assertTrue("Repeated gestures must change projected point positions",
                maxAnchorX - minAnchorX > 50.0)
            assertTrue("Repeated gestures must change actual native-rendered pixels",
                fingerprints.size >= WARM_FRAMES / 2)

            // A fixed final view makes the two visual reports directly reproducible.
            val zoom = viewport(fit.gesture(480.0, 360.0, -48.0, 28.8, 2.4))
            drawFrame(rendered, image, zoom, full, scope, symbols)
            drawFrame(background, image, zoom, emptyList(), scope, symbols)
            val zoomPixels = pixels(rendered)
            assertTrue("The zoomed view must contain actual symbols beyond its background",
                differentPixels(zoomPixels, pixels(background)) > 1_000)
            assertSymbolColors(zoomPixels)
            assertTrue("Fit and zoom reports must have visibly different pixels",
                differentPixels(fitPixels, zoomPixels) > WIDTH * HEIGHT / 5)
            writePng(rendered, File(reports, "stress-zoom.png"))

            val sorted = warmNanos.sorted()
            println("MapRenderStressTest host-only Robolectric NATIVE API31 software bitmap " +
                "${WIDTH}x${HEIGHT}, source ${IMAGE_WIDTH}x${IMAGE_HEIGHT}, " +
                "64 players + 768 units + 1024 rockets + 1024 bombs = $TOTAL, " +
                "64 named players, density 1.0, $WARM_FRAMES changing warm frames")
            println("Host first-frame renderer construction + marker projection + draw " +
                "${millis(coldNanos)} ms. Warm projection + draw mean " +
                "${millis(warmNanos.sum().toDouble() / WARM_FRAMES)} ms, median " +
                "${millis(sorted[sorted.size / 2])} ms, p95 " +
                "${millis(sorted[((sorted.size - 1) * .95).roundToInt()])} ms, max " +
                "${millis(sorted.last())} ms. No elapsed-time assertions or phone performance claim.")
            val imagePayloadUpperBound = 2L * 2048 * 2048 * 4
            println("Two images each at most 2048x2048 ARGB_8888 have an estimated raw pixel " +
                "payload upper bound of $imagePayloadUpperBound bytes = 32 MiB. " +
                "This arithmetic excludes decoder/cache/rendering overhead and is not a " +
                "measurement of phone RAM, GPU memory or this test process. Real-phone " +
                "performance remains to be measured in the separate device session.")
            println("Host visual reports ${File(reports, "stress-fit.png").absolutePath} " +
                "and ${File(reports, "stress-zoom.png").absolutePath}")
        } finally {
            background.recycle()
            rendered.recycle()
            source.recycle()
        }
    }

    @Test fun v4TracksAndWarningsAcrossFortyEightViews() {
        val source = terrain()
        val output = outputBitmap()
        val image = source.asImageBitmap()
        val scope = CanvasDrawScope()
        val symbols = MapSymbols()
        val dense = denseSnapshot()
        val me = dense.players.first().copy(enemy = false)
        val frame = dense.copy(version = 4, keyframe = false, players = listOf(me) + dense.players.drop(1),
            rockets = dense.rockets.mapIndexed { i, row ->
                if (i % 8 == 0) row.copy(trackingFlags = 1, targetEntityId = me.id) else row
            })
        val blank = AmmoOptions(speedOn = false, closureOn = false, distanceOn = false,
            fields = FieldGroups(emptySet(), emptySet(), emptySet()))
        val effects = LinkEffects()
        val gc = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()
        val allocation = (java.lang.management.ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean)
            ?.takeIf { it.isThreadAllocatedMemorySupported && it.isThreadAllocatedMemoryEnabled }
        fun allocated() = allocation?.currentThreadAllocatedBytes ?: 0L
        fun collections() = gc.sumOf { it.collectionCount }
        val views = List(WARM_FRAMES) { viewport(Camera(.5, .5, 1.0 + it * .035)) }
        var first: IntArray? = null
        try {
            for (enabled in listOf(false, true)) {
                val options = InfoOptions(rockets = blank, bombs = blank, missileWarning = MissileWarning(enabled = enabled))
                val tracks = LinkTracks()
                val directory = PlayerDirectory()
                val times = LongArray(WARM_FRAMES)
                var bytes = 0L
                val startGc = collections()
                for (i in -3 until WARM_FRAMES) {
                    val snap = frame.copy(seq = i + 4L)
                    val now = snap.seq * 50L
                    val before = allocated()
                    val start = System.nanoTime()
                    directory.accept(snap, 1, now, me.name!!, emptySet())
                    val threats = assessThreats(snap, directory.identity.me, options)
                    val markers = tracks.observe(snap, 1, now, BOUNDS, true, effects, directory,
                        options = options, threats = threats)
                    val scene = if (enabled) ThreatScene(tracks.selfPath(snap, 1, BOUNDS, me), ANCHOR_A,
                        options.aimWarning,
                        options.missileWarning) else null
                    drawFrame(output, image, views[i.coerceAtLeast(0)], markers, scope, symbols, scene)
                    val elapsed = System.nanoTime() - start
                    if (i < 0) continue
                    times[i] = elapsed
                    bytes += allocated() - before
                    assertEquals(TOTAL, markers.size)
                    assertEquals(1, markers.count { it.kind == MarkerKind.SELF })
                    assertEquals(1024, markers.count { it.kind == MarkerKind.ROCKET })
                    assertEquals(128, threats.lockCount)
                    assertEquals(if (enabled) 128 else 0, markers.count { it.missile != null })
                    if (i == 0) {
                        if (enabled) assertTrue(differentPixels(requireNotNull(first), pixels(output)) > 100)
                        else first = pixels(output)
                    }
                }
                assertTrue(tracks.tick(directory.receivedAt + 3000).isEmpty())
                times.sort()
                val perFrame = if (allocation == null) "unavailable" else (bytes / WARM_FRAMES).toString()
                println("v4 host enabled=$enabled, median=${millis(times[WARM_FRAMES / 2])} ms, " +
                    "p95=${millis(times[WARM_FRAMES * 95 / 100])} ms, bytes/frame=$perFrame, " +
                    "GC=${collections() - startGc}, over16.7ms=${times.count { it > 16_700_000L }}/$WARM_FRAMES")
            }
        } finally {
            output.recycle()
            source.recycle()
        }
    }

    private fun assertFullPopulation(markers: List<MapMarker>) {
        assertEquals(TOTAL, markers.size)
        assertEquals(TOTAL, markers.map { it.point }.distinct().size)
        assertEquals(64, markers.count { it.kind == MarkerKind.PLAYER })
        assertEquals(768, markers.count { it.kind == MarkerKind.UNIT })
        assertEquals(1024, markers.count { it.kind == MarkerKind.ROCKET })
        assertEquals(1024, markers.count { it.kind == MarkerKind.BOMB })
        assertEquals(64, markers.count { it.label.isNotBlank() })
        assertTrue(markers.any { it.side == MarkerSide.ENEMY })
        assertTrue(markers.any { it.side == MarkerSide.FRIEND })
        assertTrue(markers.filter { it.kind == MarkerKind.PLAYER || it.kind == MarkerKind.UNIT }
            .all { it.vehicle != null })
    }

    private fun markers(snapshot: Snapshot) = linkMarkers(snapshot, BOUNDS,
        nickname = "unmatched-offline-self", full = true, stale = false)

    private fun denseSnapshot(): Snapshot {
        // A coprime permutation distributes each section over the entire 60x48 lattice.
        fun point(index: Int): Uv {
            if (index == 0) return ANCHOR_A
            if (index == 1) return ANCHOR_B
            val cell = index * 1543 % TOTAL
            return Uv(.035 + (cell % 60 + .5) / 60 * .93,
                .035 + (cell / 60 + .5) / 48 * .93)
        }
        val players = List(64) { slot ->
            val name = when (slot) {
                0 -> "A-U375-V375"
                1 -> "B-U625-V625"
                else -> "P${slot + 1}"
            }
            entity(slot, point(slot), enemy = true, name = name, type = TYPES[slot % TYPES.size])
        }
        val units = List(768) { slot ->
            entity(slot, point(64 + slot), enemy = slot % 2 == 0,
                type = TYPES[slot % TYPES.size]).copy(id = 10_000L + slot)
        }
        fun ammo(count: Int, start: Int) = List(count) { slot ->
            Munition(slot, 20_000L + start + slot, 1L, world(point(start + slot)),
                Vec3(8f, -2f, 4f), name = null)
        }
        return snapshot(players, units, ammo(1024, 64 + 768), ammo(1024, 64 + 768 + 1024))
    }

    private fun entity(slot: Int, point: Uv, enemy: Boolean, name: String? = null,
                       type: String = "exp_tank") = Entity(
        slot = slot, id = 1_000L + slot, revision = 1L, enemy = enemy, state = 0,
        flags = 4, position = world(point), yaw = slot * 997 % 65536, velocity = null,
        protect = null, superTime = null, name = name, vehicle = null, type = type
    )

    private fun world(point: Uv) = Vec3(
        (BOUNDS.left + point.u * BOUNDS.width).toFloat(), 100f,
        (BOUNDS.bottom + (1.0 - point.v) * BOUNDS.height).toFloat()
    )

    private fun snapshot(players: List<Entity>, units: List<Entity> = emptyList(),
                         rockets: List<Munition> = emptyList(), bombs: List<Munition> = emptyList()) =
        Snapshot(seq = 1L, tick = 1uL, mode = 0, modeVersion = 1uL, air = false,
            fallback = false, keyframe = true, players = players, units = units,
            rockets = rockets, bombs = bombs)

    private fun viewport(camera: Camera) = MapViewport(WIDTH, HEIGHT,
        IMAGE_WIDTH, IMAGE_HEIGHT, camera)

    private fun drawFrame(target: Bitmap, image: ImageBitmap, view: MapViewport,
                          markers: List<MapMarker>, scope: CanvasDrawScope, symbols: MapSymbols,
                          scene: ThreatScene? = null) {
        scope.draw(Density(1f, 1f), LayoutDirection.Ltr,
            Canvas(AndroidCanvas(target)), Size(WIDTH.toFloat(), HEIGHT.toFloat())) {
            drawRect(Color(LETTERBOX))
            val region = requireNotNull(view.visible(null))
            clipRect(view.x(region.left).toFloat(), view.y(region.top).toFloat(),
                view.x(region.right).toFloat(), view.y(region.bottom).toFloat()) {
                withTransform({
                    translate(view.x(0.0).toFloat(), view.y(0.0).toFloat())
                    scale(view.scale.toFloat(), view.scale.toFloat(), Offset.Zero)
                }) { drawImage(image) }
                symbols.draw(this, markers, viewport = view, threats = scene, world = BOUNDS) { point ->
                    Offset(view.x(point.u).toFloat(), view.y(point.v).toFloat())
                }
            }
        }
    }

    private fun assertAnchor(rendered: Bitmap, background: Bitmap, view: MapViewport,
                             point: Uv, beacon: Int, symbol: Int) {
        val x = view.x(point.u).roundToInt()
        val y = view.y(point.v).roundToInt()
        assertEquals("The background UV beacon must project to the same location", beacon,
            background.getPixel(x, y))
        var changed = 0
        var filled = 0
        for (py in y - 12..y + 12) for (px in x - 12..x + 12) {
            val pixel = rendered.getPixel(px, py)
            if (pixel != background.getPixel(px, py)) changed++
            if (pixel == symbol) filled++
        }
        assertTrue("A real symbol must change pixels around its projected world point", changed > 10)
        assertTrue("The expected enemy/friend fill must be drawn at the UV beacon", filled > 2)
    }

    private fun terrain(): Bitmap = Bitmap.createBitmap(IMAGE_WIDTH, IMAGE_HEIGHT,
        Bitmap.Config.ARGB_8888).apply {
        density = Bitmap.DENSITY_NONE
        val canvas = AndroidCanvas(this)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (row in 0 until 10) for (column in 0 until 16) {
            paint.color = AndroidColor.rgb(34 + column * 3, 50 + row * 4,
                38 + (column + row) % 4 * 5)
            canvas.drawRect(column * 128f, row * 128f,
                (column + 1) * 128f, (row + 1) * 128f, paint)
        }
        paint.color = 0xFF718584.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 30f
        canvas.drawPath(Path().apply {
            moveTo(0f, 1050f)
            lineTo(600f, 330f)
            lineTo(1350f, 900f)
            lineTo(2048f, 120f)
        }, paint)
        paint.strokeWidth = 2f
        paint.color = 0x5589A89B
        for (x in 0..16) canvas.drawLine(x * 128f, 0f, x * 128f, IMAGE_HEIGHT.toFloat(), paint)
        for (y in 0..10) canvas.drawLine(0f, y * 128f, IMAGE_WIDTH.toFloat(), y * 128f, paint)
        paint.style = Paint.Style.FILL
        for ((point, color) in listOf(ANCHOR_A to BEACON_A, ANCHOR_B to BEACON_B)) {
            paint.color = color
            val x = (point.u * IMAGE_WIDTH).toFloat()
            val y = (point.v * IMAGE_HEIGHT).toFloat()
            canvas.drawRect(x - 36f, y - 36f, x + 36f, y + 36f, paint)
        }
    }

    private fun outputBitmap() = Bitmap.createBitmap(WIDTH, HEIGHT,
        Bitmap.Config.ARGB_8888).apply { density = Bitmap.DENSITY_NONE }

    private fun pixels(bitmap: Bitmap) = IntArray(WIDTH * HEIGHT).also {
        bitmap.getPixels(it, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
    }

    private fun differentPixels(a: IntArray, b: IntArray): Int = a.indices.count { a[it] != b[it] }

    private fun assertSymbolColors(pixels: IntArray) {
        for (color in listOf(ENEMY, FRIEND, AMMO)) {
            assertTrue("Actual non-background red/blue/ammunition symbol fills must survive clipping",
                pixels.count { it == color } > 20)
        }
    }

    private fun fingerprint(bitmap: Bitmap): Long {
        var value = 1125899906842597L
        for (y in 7 until HEIGHT step 23) for (x in 11 until WIDTH step 23) {
            value = 31L * value + bitmap.getPixel(x, y)
        }
        return value
    }

    private fun reportDirectory(): File {
        val current = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        val module = when {
            File(current, "src/main/AndroidManifest.xml").isFile -> current
            File(current, "app/src/main/AndroidManifest.xml").isFile -> File(current, "app")
            else -> error("Cannot locate app module from ${current.absolutePath}")
        }
        return File(module, "build/reports/p3").apply {
            check(isDirectory || mkdirs()) { "Cannot create report directory $absolutePath" }
        }
    }

    private fun writePng(bitmap: Bitmap, file: File) {
        file.outputStream().use { output ->
            assertTrue("Native canvas report must encode successfully",
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        assertTrue("Native canvas report must contain data", file.length() > 0L)
    }

    private fun millis(nanos: Long) = millis(nanos.toDouble())
    private fun millis(nanos: Double) = String.format(Locale.ROOT, "%.3f", nanos / 1_000_000.0)

    private companion object {
        const val WIDTH = 960
        const val HEIGHT = 720
        const val IMAGE_WIDTH = 2048
        const val IMAGE_HEIGHT = 1280
        const val TOTAL = 2880
        const val WARM_FRAMES = 48
        val BOUNDS = WorldBounds(1_000.0, 2_000.0, 16_000.0, 10_000.0)
        val ANCHOR_A = Uv(.375, .375)
        val ANCHOR_B = Uv(.625, .625)
        val LETTERBOX = 0xFF101820.toInt()
        val BEACON_A = 0xFF2ED6C4.toInt()
        val BEACON_B = 0xFFB95BE2.toInt()
        val ENEMY = 0xFFFA0C00.toInt()
        val FRIEND = 0xFF174DFF.toInt()
        val AMMO = 0xFFFFDC38.toInt()
        val TYPES = listOf("exp_SPAA", "exp_tank", "exp_heavy_tank", "exp_tank_destroyer",
            "exp_bomber", "exp_assault", "exp_fighter", "exp_helicopter")
    }
}
