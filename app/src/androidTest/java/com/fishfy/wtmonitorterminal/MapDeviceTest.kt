package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import com.fishfy.wtmonitorterminal.data.link.*
import com.fishfy.wtmonitorterminal.data.maps.*
import com.fishfy.wtmonitorterminal.settings.*
import com.fishfy.wtmonitorterminal.domain.MarkerKind
import com.fishfy.wtmonitorterminal.domain.ThreatLevel
import java.io.DataInputStream
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Run on an unlocked device with the standalone debug package and no configured connections. */
class MapDeviceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private fun action(label: String) = ui.onNodeWithContentDescription(label)
    private fun canvas() = ui.onNodeWithTag("battle-canvas")

    // Exercise Android's actual event timestamps even after advancing the Compose clock for idle hiding.
    private fun doubleTap() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val point = canvas().fetchSemanticsNode().boundsInWindow.center
        var previousUp = 0L
        repeat(2) {
            check(ui.activity.hasWindowFocus()) { "Debug map lost focus before double tap" }
            val down = SystemClock.uptimeMillis()
            if (previousUp != 0L) assertTrue("Device tap interval ${down - previousUp} ms", down - previousUp in 50..250)
            fun send(action: Int) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
                try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
            }
            send(MotionEvent.ACTION_DOWN)
            SystemClock.sleep(40)
            previousUp = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_UP)
            SystemClock.sleep(90)
        }
    }
    private fun bars(hidden: Boolean) {
        ui.waitUntil(6000) {
            ui.runOnIdle {
                val insets = ViewCompat.getRootWindowInsets(ui.activity.window.decorView)
                insets != null && insets.isVisible(WindowInsetsCompat.Type.statusBars()) != hidden &&
                    insets.isVisible(WindowInsetsCompat.Type.navigationBars()) != hidden
            }
        }
    }

    private fun capture(name: String) {
        val dir = ui.activity.cacheDir
        val bitmap = ui.onRoot().captureToImage().asAndroidBitmap()
        dir.resolve("map-check-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun prepareMap(directory: File): LibraryMap {
        val image = Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888)
        try {
            val surface = Canvas(image)
            val line = Paint().apply { color = 0xff789084.toInt(); strokeWidth = 2f }
            surface.drawColor(0xff435b56.toInt())
            for (i in 0..16) {
                val p = i * 64f
                surface.drawLine(0f, p, 1024f, p, line)
                surface.drawLine(p, 0f, p, 1024f, line)
            }
            directory.resolve("base.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { image.recycle() }
        return LibraryMap("offline-check", "离线测试地图", MapKind.GROUND,
            MapArea("offline-check", "离线测试地图", false, 0.0, 0.0, 100.0, 100.0, null), directory, emptyList())
    }

    private fun frames(name: String, fallback: Boolean = false): List<Snapshot> {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val decoder = Decoder(fallback, VERSION_V4, lz4 = true)
        return DataInputStream(assets.open(name)).use { input ->
            buildList {
                while (input.available() > 0) decoder.feed(input.receive(META, SNAP))?.let { add(it) }
            }
        }
    }

    @Test fun layoutTwoViewerReplaysOnTheMap() {
        val terminal = ui.runOnIdle { ViewModelProvider(ui.activity)[TerminalModel::class.java] }
        val settings = terminal.settings
        val initial = settings.value
        val window = settings.mapWindow
        assumeTrue(!initial.hasLink && initial.gameHost.isEmpty())
        val map = terminal.mapRuntime
        val dir = kotlin.io.path.createTempDirectory(ui.activity.cacheDir.toPath(), "v4-").toFile()
        try {
            ui.waitUntil(10000) { !terminal.library.state.value.loading }
            val entry = prepareMap(dir).copy(area = MapArea("offline-check", "离线测试地图", false,
                -9900.0, -9700.0, 20000.0, 20000.0, null))
            val info = InfoOptions(missileWarning = MissileWarning(enabled = true),
                aimWarning = AimWarning(enabled = true), rockets = AmmoOptions(draw = false))
            ui.runOnIdle {
                settings.setMapPanelsHidden(true)
                assertTrue(settings.change { it.copy(nickname = "一号", fullMap = true, keepAwake = true,
                    info = info, linkFollow = LinkFollowOptions(enabled = true, zoom = 1.0)) })
                terminal.configure(settings.value)
                map.updateLibrary(MapLibraryState(loading = false, catalog = listOf(entry), areas = listOf(entry.area!!)))
                map.selectManual(entry.scene)
            }
            ui.waitUntil(6000) { map.state.value.image != null && map.state.value.projectionAllowed }
            val feed = Feed()
            fun accept(frame: Snapshot, locks: Int?, source: LinkSource = LinkSource.HUB) = ui.runOnIdle {
                val time = monotonic()
                assertTrue(feed.accept(frame, time, source))
                map.updateLink(LinkStatus(active = true, heartbeat = true, server = if (frame.fallback) null else 1,
                    fallback = frame.fallback, protocol = VERSION_V4, source = source,
                    snapshot = frame, stream = feed.stream, count = feed.count, receivedAt = time))
                assertEquals(locks, map.lockCount)
                map.state.value.markers
            }
            val withdraw = frames("03-withdraw-v4.bin")
            val first = accept(withdraw[0], 1)
            assertEquals(ThreatLevel.CONFIRMED, first.single { it.missile != null }.missile!!.level)
            assertTrue(first.any { it.aimAlpha > 0 })
            canvas().assertIsDisplayed()
            capture("v4-confirmed")
            ui.runOnIdle { map.resetLinkSource() }
            val d1 = frames("17-d1-v4.bin").single()
            assertEquals(d1, frames("18-z1-v4.bin").single())
            val direct = accept(d1.copy(keyframe = true), null, LinkSource.FRP)
            assertTrue(direct.none { it.link && (it.from != null || it.missile != null || it.aimAlpha > 0) })
            val details = direct.single { it.kind == MarkerKind.PLAYER }.info!!.select(true, false)
            assertTrue(details.shield)
            assertEquals("0.5s", details.protectionTime)
            assertEquals(listOf("Enemy", "T1"), details.lines.take(2))
            ui.runOnIdle { map.setQuick(true) }
            capture("layout2-protection")
            val fallback = accept(frames("19-f1-v4.bin", fallback = true).single(), null, LinkSource.FRP)
            assertTrue(fallback.none { it.missile != null || it.kind == MarkerKind.BOMB || it.kind == MarkerKind.ROCKET })
            assertEquals(Vec3(4f, 5f, 6f), frames("20-d2-v4.bin").single().players.single().velocity)
            ui.runOnIdle {
                map.setQuick(false)
                map.resetLinkSource()
                assertTrue(settings.change { it.copy(nickname = "Pilot") })
                terminal.configure(settings.value)
            }
            val own = accept(frames("21-w1-v4.bin").single(), 1)
            assertEquals(ThreatLevel.CONFIRMED, own.single { it.missile != null }.missile!!.level)
            ui.runOnIdle {
                map.resetLinkSource()
                assertTrue(settings.change { it.copy(nickname = "一号") })
                terminal.configure(settings.value)
            }
            assertTrue(accept(withdraw[0], 1).none { it.link && it.from != null })
            val near = accept(withdraw[1], 0)
            assertEquals(ThreatLevel.NEAR_Q, near.single { it.missile != null }.missile!!.level)
            assertTrue(near.none { it.aimAlpha > 0 })
            assertTrue(accept(withdraw[2], 0).none { it.kind == MarkerKind.ROCKET })
            assertTrue(accept(withdraw[3], null).none { it.link })
            val air = frames("04-air-u32-v4.bin").single()
            assertEquals(ThreatLevel.RELEASED, accept(air, 0).single { it.missile != null }.missile!!.level)
            assertEquals(2147483650L, map.directory.identity.me!!.id)
            val rooms = frames("10-room-switch-v4.bin")
            accept(rooms.first(), 1)
            val old = ui.runOnIdle {
                val target = map.directory.rows[1].target
                assertTrue(map.directory.setMark(target, true))
                target
            }
            val next = accept(rooms.last(), null)
            assertEquals(listOf("三号", "四号"), map.directory.rows.map { it.name })
            assertTrue(next.none { it.marked || it.missile != null || it.aimAlpha > 0 || it.from != null })
            ui.runOnIdle { assertFalse(map.directory.setMark(old, true)) }
            val death = frames("13-meta-death-v4.bin")
            accept(death.first(), 1)
            val lost = accept(death.last(), null)
            assertEquals(2, map.directory.identity.me?.state)
            assertTrue(lost.none { it.kind == MarkerKind.SELF || it.missile != null || it.aimAlpha > 0 })
            assertNull(map.state.value.threats)
            val land = accept(frames("11-relations-v4.bin").single(), 2)
            assertEquals(3, land.count { it.missile != null })
            capture("v4-ground")
            ui.runOnIdle {
                assertTrue(settings.change { it.copy(linkFollow = it.linkFollow.copy(zoom = 35.0)) })
                terminal.configure(settings.value)
            }
            val guns = accept(frames("15-guns-v4.bin").single(), 0)
            assertEquals(4, guns.count { it.aimAlpha > 0 })
            ui.runOnIdle { map.setQuick(true) }
            ui.waitUntil(1500) { map.state.value.camera.zoom == 35.0 }
            capture("v4-guns")
            val received = feed.changedAt!!
            ui.waitUntil(5000) { map.state.value.markers.none { it.link } }
            assertTrue(monotonic() - received >= STALE_MS)
            assertNull(map.lockCount)
            assertNull(map.directory.identity.me)
            assertTrue(map.directory.stale)
            assertNull(map.state.value.threats)
            assertNotNull(map.state.value.image)
        } finally {
            ui.runOnIdle {
                map.setQuick(false)
                map.resetLinkSource()
                settings.change { initial }
                settings.setMapFullscreen(window.fullscreen)
                settings.setMapPanelsHidden(window.panelsHidden)
                map.updateLibrary(terminal.library.state.value)
            }
            dir.resolve("base.png").delete()
            dir.delete()
        }
    }

    @Test fun offlineWindowAndFollow() {
        val terminal = ui.runOnIdle { ViewModelProvider(ui.activity)[TerminalModel::class.java] }
        val settings = terminal.settings
        val initial = settings.value
        val window = settings.mapWindow
        assumeTrue(!initial.hasLink && initial.gameHost.isEmpty())
        val map = terminal.mapRuntime
        val dir = kotlin.io.path.createTempDirectory(ui.activity.cacheDir.toPath(), "check-").toFile()
        try {
            ui.waitUntil(10000) { !terminal.library.state.value.loading }
            val entry = prepareMap(dir)
            ui.runOnIdle {
                settings.setMapFullscreen(false)
                settings.setMapPanelsHidden(false)
                settings.change { it.copy(orientation = Orientation.Portrait, fullMap = true, nickname = "Pilot",
                    linkFollow = LinkFollowOptions(true, 3, 5.0)) }
                map.updateLibrary(MapLibraryState(loading = false, catalog = listOf(entry), areas = listOf(entry.area!!)))
                map.selectManual(entry.scene)
            }
            ui.waitUntil(6000) { map.state.value.image != null }
            fun position(seq: Long, x: Float) = ui.runOnIdle {
                val player = Entity(0, 1, 1, false, 0, 0, Vec3(x, 0f, 50f), 0, null, protect = null, superTime = null,
                    name = "Pilot", vehicle = null, type = null)
                val frame = Snapshot(seq, 1uL, 1, 1uL, false, false, true, listOf(player),
                    emptyList(), emptyList(), emptyList())
                map.updateLink(LinkStatus(active = true, server = 1, snapshot = frame, receivedAt = monotonic()))
            }
            position(1, 55f)
            ui.waitUntil(5000) { map.state.value.camera.zoom == 5.0 }
            bars(false)
            action("全屏").performScrollTo().assertIsDisplayed()
            capture("normal")
            action("全屏").performTouchInput { click() }
            bars(true)
            action("收起功能栏").performScrollTo().performTouchInput { click() }
            val pure = canvas().fetchSemanticsNode().boundsInRoot
            action("退出全屏").assertDoesNotExist()
            fun reveal() {
                canvas().performTouchInput { click() }
                ui.mainClock.advanceTimeBy(500)
                action("退出全屏").assertIsDisplayed()
                action("展开功能栏").assertIsDisplayed()
                assertEquals(pure, canvas().fetchSemanticsNode().boundsInRoot)
            }
            reveal()
            capture("overlay")
            canvas().performTouchInput { click() }
            ui.mainClock.advanceTimeBy(500)
            action("退出全屏").assertDoesNotExist()
            reveal()
            ui.mainClock.advanceTimeBy(4300)
            action("退出全屏").assertDoesNotExist()
            position(2, 62f)
            ui.waitUntil(3000) { map.state.value.camera.cu == .62 }
            canvas().performTouchInput { swipe(center, center + Offset(-180f, 0f), 250) }
            val held = map.state.value.camera
            assertTrue(map.state.value.manualCamera)
            position(3, 48f)
            assertEquals(held, map.state.value.camera)
            SystemClock.sleep(2200)
            position(4, 48f)
            ui.waitUntil(4000) { map.state.value.camera.cu == .48 && !map.state.value.manualCamera }
            doubleTap()
            ui.mainClock.advanceTimeBy(400)
            assertEquals(1.0, map.state.value.camera.zoom, 0.0)
            action("退出全屏").assertDoesNotExist()
            assertEquals(5.0, settings.value.linkFollow.zoom, 0.0)
            ui.runOnIdle { settings.change { it.copy(orientation = Orientation.Landscape) } }
            ui.waitUntil(8000) {
                val rect = canvas().fetchSemanticsNode().boundsInRoot
                rect.width > rect.height
            }
            bars(true)
            canvas().performTouchInput { click() }
            ui.mainClock.advanceTimeBy(500)
            action("展开功能栏").assertIsDisplayed()
            capture("landscape")
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            bars(false)
            assertEquals(MapWindowOptions(false, true), settings.mapWindow)
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            action("全屏").performScrollTo().assertIsDisplayed()
        } finally {
            ui.runOnIdle {
                settings.change { initial }
                settings.setMapFullscreen(window.fullscreen)
                settings.setMapPanelsHidden(window.panelsHidden)
                map.updateLink(LinkStatus())
                map.updateLibrary(terminal.library.state.value)
            }
            dir.resolve("base.png").delete()
            dir.delete()
        }
    }
}
