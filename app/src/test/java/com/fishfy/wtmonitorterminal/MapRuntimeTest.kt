package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import android.graphics.Color
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import com.fishfy.wtmonitorterminal.data.game.*
import com.fishfy.wtmonitorterminal.data.link.*
import com.fishfy.wtmonitorterminal.data.maps.*
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.InfoOptions
import com.fishfy.wtmonitorterminal.settings.LinkConfig
import com.fishfy.wtmonitorterminal.settings.LinkSource
import com.fishfy.wtmonitorterminal.settings.LinkEffects
import com.fishfy.wtmonitorterminal.settings.LinkFollowOptions
import com.fishfy.wtmonitorterminal.settings.MapDisplay
import com.fishfy.wtmonitorterminal.settings.MapSource
import com.fishfy.wtmonitorterminal.settings.Preferences
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31])
class MapRuntimeTest {
    private val looper get() = shadowOf(Looper.getMainLooper())

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private fun bitmap(color: Int = Color.rgb(40, 80, 120)) =
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun geometry(
        generation: Long = 1,
        hud: Int = 1,
        minX: Double = 0.0,
        minY: Double = 0.0,
        maxX: Double = 100.0,
        maxY: Double = 100.0
    ) = Geometry(generation, hud, Point(minX, minY), Point(maxX, maxY),
        Point(minX, maxY), Point(10.0, 10.0), Point(maxX - minX, maxY - minY))

    private fun area(
        scene: String,
        air: Boolean = false,
        pairedScene: String? = null,
        left: Double = 0.0,
        bottom: Double = 0.0,
        width: Double = 100.0,
        height: Double = 100.0
    ) = MapArea(scene, scene, air, left, bottom, width, height, pairedScene)

    private fun map(
        scene: String,
        area: MapArea?,
        directory: String = scene
    ) = LibraryMap(scene, scene, if (area?.air == true) MapKind.AIR else MapKind.GROUND,
        area, File("/runtime-map/$directory"), emptyList())

    private fun live(g: Geometry, scene: String, trusted: Boolean = true, color: Int = Color.GRAY) =
        LiveMap(g, bitmap(color), scene.toByteArray(), trusted)

    private fun status(
        g: Geometry,
        live: LiveMap,
        objects: ObjectFrame? = null,
        epoch: Long = 1
    ) = GameStatus(online = true, info = g, map = live, objects = objects, epoch = epoch)

    private fun objects(g: Geometry, received: Long = 1_000L) = ObjectFrame(g, JSONArray().apply {
        put(JSONObject().put("type", "ground_model").put("icon", "tank")
            .put("color", "#fa0000").put("x", .5).put("y", .5))
    }, received)

    private fun snapshot(seq: Long, name: String = "Enemy", x: Float = 50f, z: Float = 50f) = Snapshot(
        seq = seq, tick = seq.toULong(), mode = 1, modeVersion = 1uL,
        air = false, fallback = false, keyframe = true,
        players = listOf(Entity(0, seq, 1, true, 0, 0, Vec3(x, 0f, z),
            0, null, protect = null, superTime = null, name = name, vehicle = "exp_tank", type = "exp_tank")),
        units = emptyList(), rockets = emptyList(), bombs = emptyList()
    )

    private fun link(seq: Long, stale: Boolean = false) = LinkStatus(
        active = true, heartbeat = true, server = 1, stale = stale, snapshot = snapshot(seq)
    )

    private fun matcher(): suspend (ByteArray, List<LibraryMap>) -> LibraryMap? = { bytes, catalog ->
        catalog.firstOrNull { it.scene == bytes.decodeToString() }
    }

    private fun runtime(
        scope: CoroutineScope,
        match: suspend (ByteArray, List<LibraryMap>) -> LibraryMap? = matcher(),
        readImage: (LibraryMap) -> Bitmap = { bitmap(if (it.scene == "air") Color.BLUE else Color.RED) }
    ) = MapRuntime(scope, match, readImage) { 1_000L }

    private fun install(runtime: MapRuntime, vararg maps: LibraryMap) {
        runtime.updateLibrary(MapLibraryState(loading = false, areas = maps.mapNotNull { it.area }, catalog = maps.toList()))
    }

    private fun pumpUntil(timeoutMs: Long = 4_000L, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!condition()) {
            looper.idle()
            if (System.nanoTime() >= deadline) fail("Timed out waiting for MapRuntime state")
            Thread.sleep(3)
        }
        looper.idle()
    }

    private fun gameFrame(g: Geometry, time: Long, selfX: Double) = ObjectFrame(g, JSONArray().apply {
        put(JSONObject().put("type", "ground_model").put("icon", "Player").put("x", selfX).put("y", .5))
        put(JSONObject().put("type", "ground_model").put("icon", "tank").put("color", "#0000ff")
            .put("x", .4).put("y", .5).put("dx", 1).put("dy", 0))
        put(JSONObject().put("type", "capture_zone").put("x", .5).put("y", .5).put("zone_label", "A"))
        put(JSONObject().put("type", "respawn_base_tank").put("x", .3).put("y", .3))
    }, time)

    private fun pilot(seq: Long, at: Long, x: Float = 70f, name: String = "Pilot", id: Long = 16) =
        link(seq).copy(receivedAt = at, snapshot = snapshot(seq, name, x).run {
            copy(players = listOf(players.single().copy(enemy = false, id = id, slot = seq.toInt())))
        })

    private val following = Preferences(nickname = "Pilot", linkFollow = LinkFollowOptions(enabled = true))

    @Test fun bothDrawingModesFollowTheLinkAndOnlyDisablingRestores8111() {
        val scope = scope()
        var time = 1000L
        val runtime = MapRuntime(scope, matcher(), { bitmap() }) { time }
        try {
            val g = geometry()
            val prefs = following.copy(display = MapDisplay(follow = true, followZoom = 3.0, autoZoom = false),
                linkFollow = LinkFollowOptions(true, 3, 50.0))
            runtime.viewport(600, 600)
            runtime.updatePreferences(prefs)
            install(runtime, map("ground", area("ground")))
            val live = live(g, "ground")
            runtime.updateGame(status(g, live, gameFrame(g, time, .35)))
            pumpUntil { runtime.state.value.markers.any { it.kind == MarkerKind.CAPTURE } }
            runtime.updateLink(pilot(1, time))
            fun state() = runtime.state.value
            assertEquals(Camera(.7, .5, 50.0), state().camera)
            assertTrue(state().markers.single { it.kind == MarkerKind.SELF }.link)
            runtime.updatePreferences(prefs.copy(fullMap = false))
            pumpUntil { state().markers.any { it.kind == MarkerKind.SELF && !it.link } }
            assertEquals(1, state().markers.count { it.kind == MarkerKind.SELF })
            assertEquals(Camera(.7, .5, 50.0), state().camera)
            runtime.updateLink(pilot(1, time).copy(server = null))
            runtime.updateGame(status(g, live, gameFrame(g, time, .3)))
            runtime.tick()
            assertEquals(Camera(.7, .5, 50.0), state().camera)
            val off = prefs.copy(fullMap = false, linkFollow = prefs.linkFollow.copy(enabled = false))
            runtime.updatePreferences(off)
            pumpUntil { state().camera == Camera(.3, .5, 3.0) }
            runtime.updatePreferences(prefs)
            runtime.updateLink(pilot(2, time))
            assertEquals(50.0, state().camera.zoom, 0.0)
            time += 3000
            runtime.tick()
            runtime.updatePreferences(off)
            assertEquals(Camera(), state().camera)
            runtime.setCamera(Camera(.4, .5, 2.0))
            runtime.updateGame(status(g, live, gameFrame(g, time, .6)))
            pumpUntil { state().markers.any { it.kind == MarkerKind.SELF && !it.link && it.point.u == .6 } }
            assertEquals(Camera(.4, .5, 2.0), state().camera)
        } finally { runtime.close(); scope.cancel() }
    }

    @Test fun cameraAndPlayerShareOnlyTheLivePathAndThePinchWritesOnceAtRelease() {
        val scope = scope()
        var time = 1000L
        val saved = mutableListOf<Double>()
        val runtime = MapRuntime(scope, matcher(), { bitmap() }, { _, z -> saved.add(z) }) { time }
        fun state() = runtime.state.value
        try {
            install(runtime, map("offline", area("offline")))
            runtime.updatePreferences(following)
            runtime.selectManual("offline")
            pumpUntil { state().manualSelection }
            val generation = state().cameraGeneration
            runtime.updateLink(pilot(1, time, 40f))
            time += 100
            runtime.updateLink(pilot(2, time, 60f))
            val self = state().markers.single { it.kind == MarkerKind.SELF }
            for (step in listOf(1100L, 1150L, 1200L)) {
                time = step
                runtime.onFollowFrame(generation, time)
                val point = self.positionAt(time)
                val view = MapViewport(500, 500, 1000, 1000, state().camera, zoomRange = LinkFollowOptions.ZOOM)
                assertEquals(250.0, view.x(point.u), .5)
                if (time < 1200) assertSame(self, state().followSample?.marker)
            }
            runtime.resetCamera()
            assertEquals(Camera(), state().camera)
            assertTrue(saved.isEmpty())
            runtime.transform(generation, Camera(zoom = .25), true)
            runtime.transform(generation, Camera(.4, .5, 23.4567), true)
            runtime.transform(generation, Camera(.45, .5, 23.4567), false)
            val hand = state().camera
            assertTrue(saved.isEmpty())
            time += 4000
            runtime.updateLink(pilot(3, time, 50f))
            assertTrue(state().manualCamera)
            assertEquals(hand, state().camera)
            runtime.finishGesture(generation)
            runtime.finishGesture(generation)
            assertEquals(listOf(23.4567), saved)
            time += 2800
            runtime.updateLink(pilot(4, time, 55f))
            assertNull(state().followSample)
            val moving = state().markers.single { it.kind == MarkerKind.SELF }
            assertNotEquals(moving.positionAt(time), moving.positionAt(time + 100))
            assertEquals(hand, state().camera)
            time += 200
            runtime.onFollowFrame(generation, time)
            assertEquals("正在回位", state().followMessage)
            time += 300
            runtime.onFollowFrame(generation, time)
            assertEquals(Camera(.55, .5, 23.4567), state().camera)
            runtime.showWholeMap()
            assertEquals(Camera(), state().camera)
            runtime.resumeCamera()
            time += 300
            runtime.onFollowFrame(generation, time)
            assertEquals(23.4567, state().camera.zoom, 0.0)
            assertEquals(1, saved.size)
        } finally { runtime.close(); scope.cancel() }
    }

    @Test fun nicknameChangeRejectsQueuedFramesAndAnExpiredSampleCannotWinTheReleaseTimer() {
        val scope = scope()
        var time = 1000L
        val runtime = MapRuntime(scope, matcher(), { bitmap() }) { time }
        fun state() = runtime.state.value
        try {
            runtime.updatePreferences(following)
            install(runtime, map("ground", area("ground")))
            runtime.selectManual("ground")
            pumpUntil { state().manualSelection }
            runtime.updateLink(pilot(1, time))
            runtime.setCamera(Camera(.4, .5, .25))
            val held = state().camera
            time += 3000
            runtime.updateLink(pilot(1, 1000))
            runtime.onFollowFrame(state().cameraGeneration, time)
            assertEquals(held, state().camera)
            assertEquals("等待数据链", state().followMessage)
            runtime.updateLink(pilot(2, time, 80f))
            assertEquals("正在回位", state().followMessage)
            time += 130
            runtime.onFollowFrame(state().cameraGeneration, time)
            val halfway = state().camera
            runtime.updatePreferences(following.copy(nickname = ""))
            assertNull(state().followSample)
            assertTrue(state().followMessage.contains("本人昵称"))
            time += 100
            runtime.updatePreferences(following.copy(nickname = "Other"))
            time += 100
            runtime.updateLink(pilot(3, time - 150, 20f, "Other"))
            assertEquals("等待本人", state().followMessage)
            assertEquals(halfway, state().camera)
            time += 200
            runtime.updateLink(pilot(4, time, 35f, "Other"))
            assertEquals("正在回位", state().followMessage)
            assertNull(state().markers.single { it.kind == MarkerKind.SELF }.from)
            assertEquals(halfway, state().camera)
            time += 300
            runtime.tick()
            assertEquals(Camera(.35, .5, 2.0), state().camera)
            runtime.pause()
            time += 4100
            runtime.resume()
            assertEquals("等待数据链", state().followMessage)
            runtime.updateLink(pilot(5, time - 3100, 15f, "Other"))
            assertEquals(Camera(.35, .5, 2.0), state().camera)
        } finally { runtime.close(); scope.cancel() }
    }

    @Test fun sameSceneRecognitionAndLibraryReloadPreserveManualDeadlineButChangedBoundsBlockOldFrames() {
        val scope = scope()
        var time = 1000L
        var gate = CompletableDeferred<Unit>().also { it.complete(Unit) }
        val runtime = MapRuntime(scope, { bytes, entries ->
            gate.await()
            entries.firstOrNull { it.scene == bytes.decodeToString() }
        }, { bitmap() }) { time }
        fun state() = runtime.state.value
        try {
            val g = geometry()
            runtime.updatePreferences(following)
            install(runtime, map("ground", area("ground")))
            runtime.updateGame(status(g, live(g, "ground")))
            pumpUntil { state().identity == MapIdentityStatus.MATCHED }
            runtime.updateLink(pilot(1, time))
            val hand = Camera(.4, .5, 6.0)
            runtime.setCamera(hand)
            val scene = state().sceneGeneration
            time += 1000
            gate = CompletableDeferred()
            runtime.updateGame(status(g, live(g, "ground", color = Color.BLUE)))
            assertEquals(MapIdentityStatus.RECOGNIZING, state().identity)
            assertEquals(hand, state().camera)
            assertEquals(scene, state().sceneGeneration)
            gate.complete(Unit)
            pumpUntil { state().identity == MapIdentityStatus.MATCHED }
            assertEquals(hand, state().camera)
            time += 1000
            install(runtime, map("ground", area("ground"), directory = "new-directory/ground"))
            pumpUntil { state().identity == MapIdentityStatus.MATCHED }
            assertEquals(hand, state().camera)
            assertEquals(scene, state().sceneGeneration)
            runtime.updateLink(pilot(2, time))
            time = 4000
            runtime.tick()
            assertEquals("正在回位", state().followMessage)
            time += 150
            runtime.tick()
            val midway = state().camera
            assertNotEquals(hand, midway)
            val larger = geometry(maxX = 125.0)
            runtime.updateGame(status(larger, live(larger, "ground")))
            assertEquals(midway, state().camera)
            pumpUntil { state().identity == MapIdentityStatus.MATCHED }
            assertNotEquals(scene, state().sceneGeneration)
            assertEquals(Camera(), state().camera)
            assertTrue(state().markers.none { it.link })
            assertNotNull(runtime.directory.identity.me)
            runtime.updateLink(pilot(2, 3000))
            assertEquals(Camera(), state().camera)
            runtime.updateLink(pilot(3, time, 75f))
            assertEquals(Camera(.6, .5, 2.0), state().camera)
            gate = CompletableDeferred()
            runtime.updateGame(status(larger, live(larger, "ground")))
            val chosen = Camera(.32, .45, 5.0)
            runtime.setCamera(chosen)
            gate.complete(Unit)
            pumpUntil { state().identity == MapIdentityStatus.MATCHED }
            assertEquals(chosen, state().camera)
            runtime.updateGame(status(larger, live(larger, "unknown")))
            pumpUntil { state().identity == MapIdentityStatus.UNMATCHED }
            assertNotNull(state().image)
            assertFalse(state().projectionAllowed)
            assertFalse(state().manualCamera)
            assertNull(state().followSample)
        } finally { runtime.close(); scope.cancel() }
    }

    @Test fun pauseFollowsTheMapNotTheDisplayOrConnectionAndOldCallbacksCannotWriteAfterReset() {
        val scope = scope()
        var time = 1000L
        val runtime = MapRuntime(scope, matcher(), { bitmap() }) { time }
        fun state() = runtime.state.value
        try {
            val prefs = following.copy(fixedCrop = true, display = MapDisplay(autoZoom = false))
            runtime.updatePreferences(prefs)
            install(runtime, map("ground", area("ground")), map("offline", null))
            val g = geometry()
            runtime.updateGame(status(g, live(g, "ground")))
            pumpUntil { state().grid != null }
            assertFalse(state().cropActive)
            runtime.updateLink(pilot(1, time))
            val old = state().cameraGeneration
            runtime.transform(old, Camera(.4, .65, .25), true)
            runtime.finishGesture(old)
            time += 800
            runtime.viewport(1024, 768)
            runtime.updatePreferences(prefs.copy(fullMap = false, linkFollow = prefs.linkFollow.copy(zoom = 4.0)))
            assertEquals(4.0, state().camera.zoom, 0.0)
            runtime.resetLinkSource(sameSource = true)
            runtime.updateLink(pilot(1, time).copy(stream = 22))
            assertTrue(state().manualCamera)
            runtime.updatePreferences(prefs.copy(linkFollow = LinkFollowOptions()))
            assertTrue(state().cropActive)
            assertEquals(Camera(), state().camera)
            runtime.transform(old, Camera(zoom = 50.0), true)
            runtime.finishGesture(old)
            runtime.onFollowFrame(old, time + 4000)
            assertEquals(Camera(), state().camera)
            runtime.updatePreferences(prefs)
            runtime.selectManual("offline")
            pumpUntil { state().manualSelection }
            assertEquals("等待地图坐标", state().followMessage)
            runtime.updateLink(pilot(2, time))
            assertEquals(Camera(), state().camera)
            runtime.clearManual()
            assertEquals(Camera(), state().camera)
            runtime.updateLink(pilot(3, time))
            assertEquals(Camera(.7, .5, 2.0), state().camera)
        } finally { runtime.close(); scope.cancel() }
    }

    @Test fun twoInstancesReceiveTheSameFramesButDoNotShareMarksSquadViewOrSelection() {
        val scope = scope()
        val a = runtime(scope)
        var time = 1_000L
        val b = MapRuntime(scope, matcher(), { bitmap() }) { time }
        val g = geometry()
        val playing = status(g, live(g, "ground"))
        val options = Preferences(info = InfoOptions(circleEnabled = true))
        val f = snapshot(8)
        val wing = f.players.single().copy(id = 9, slot = 1, enemy = false, name = "Wing")
        val same = link(8).copy(snapshot = f.copy(players = f.players + wing))
        try {
            for (r in listOf(a, b)) {
                r.updatePreferences(options)
                install(r, map("ground", area("ground")), map("air", area("air", air = true)))
                r.updateGame(playing)
                pumpUntil { r.state.value.identity == MapIdentityStatus.MATCHED }
                r.updateLink(same)
            }
            a.updatePreferences(options.copy(squad = setOf("wing")))
            assertTrue(a.directory.setMark(8, true))
            a.refreshDirectory()
            assertTrue(a.state.value.markers.first().marked)
            assertTrue(a.state.value.markers.last().squad)
            assertFalse(b.state.value.markers.any { it.marked || it.squad })
            b.updatePreferences(options.copy(nickname = "Wing"))
            assertNull(b.directory.identity.me)
            assertTrue(b.directory.stale)
            assertTrue(b.state.value.markers.none { it.link })
            // A nickname change waits for a new formal keyframe, even at the same sequence.
            time++
            val renamed = same.copy(stream = same.stream + 1, snapshot = same.snapshot!!.copy(), receivedAt = time)
            b.updateLink(renamed)
            assertEquals(wing, b.directory.identity.me)
            assertTrue(b.directory.rows.last().locked)
            assertNull(a.directory.identity.me)
            assertTrue(a.directory.rows.last().squad)
            a.setCamera(Camera(.3, .3, 2.0))
            a.setQuick(true)
            a.setCircle(Offset(35f, 24f))
            assertTrue(a.state.value.quickActive)
            assertNotEquals(a.state.value.camera, b.state.value.camera)
            assertNull(b.state.value.circleCenter)
            assertFalse(b.state.value.quickActive)
            b.setQuick(true)
            b.setCircle(Offset(50f, 60f))
            a.selectManual("air")
            pumpUntil { a.state.value.selected?.scene == "air" }
            assertNull(a.state.value.circleCenter)
            assertFalse(a.state.value.quickActive)
            assertTrue(a.directory.rows.first().marked)
            assertEquals("ground", b.state.value.selected?.scene)
            assertTrue(b.state.value.quickActive)
            assertEquals(Offset(50f, 60f), b.state.value.circleCenter)

            // A 先退出战局，B 不得丢失本机准星、身份和视图，仍能接收后续帧。
            assertTrue(b.directory.setMark(8, true))
            b.refreshDirectory()
            a.updateGame(playing.copy(epoch = 2, battleClosed = true))
            assertFalse(a.directory.hasMarks)
            assertNull(a.directory.frame)
            val next = requireNotNull(renamed.snapshot).copy(seq = 9, keyframe = false)
            time++
            b.updateLink(renamed.copy(snapshot = next, receivedAt = time))
            assertSame(next, b.directory.frame)
            assertNull(a.directory.frame)
            assertEquals(wing, b.directory.identity.me)
            assertTrue(b.state.value.markers.any { it.marked })
            assertEquals("ground", b.state.value.selected?.scene)
            assertTrue(b.state.value.quickActive)
            assertEquals(Offset(50f, 60f), b.state.value.circleCenter)
        } finally { a.close(); b.close(); scope.cancel() }
    }

    @Test fun quickAndCircleHaveSeparateLifetimesAcrossPauseModeSizeAndBattles() {
        val scope = scope()
        val r = runtime(scope)
        val g = geometry()
        val playing = status(g, live(g, "ground"))
        val p = Preferences(info = InfoOptions(circleEnabled = true))
        val center = Offset(66f, 78f)
        try {
            r.updatePreferences(p)
            install(r, map("ground", area("ground")))
            r.updateGame(playing)
            pumpUntil { r.state.value.identity == MapIdentityStatus.MATCHED }
            r.updateLink(link(8))
            r.viewport(400, 640)
            r.setQuick(true); r.setCircle(center)
            r.viewport(640, 400); r.cancelHold()
            r.updatePreferences(p.copy(light = true))
            assertTrue(r.state.value.quickActive)
            r.updatePreferences(p.copy(fullMap = false))
            assertFalse(r.state.value.quickActive)
            assertEquals(center, r.state.value.circleCenter)
            r.setQuick(true); r.pause(); r.setQuick(true); r.resume()
            assertFalse(r.state.value.quickActive)
            assertEquals(center, r.state.value.circleCenter)
            r.updatePreferences(p.copy(info = p.info.copy(hold = true)))
            r.setQuick(true); r.cancelHold()
            assertFalse(r.state.value.quickActive)
            r.setQuick(true); r.viewport(420, 600)
            assertFalse(r.state.value.quickActive)
            r.setQuick(true); r.updateLink(link(1))
            assertFalse(r.state.value.quickActive)
            assertNull(r.state.value.circleCenter)
            r.setQuick(true); r.setCircle(center)
            r.updateGame(playing.copy(epoch = 2, battleClosed = true))
            assertFalse(r.state.value.quickActive)
            assertNull(r.state.value.circleCenter)
        } finally { r.close(); scope.cancel() }
    }

    @Test fun mapChangesOnlyBlockProjectionButRollbackAndSettlementDiscardOldIdentities() {
        val scope = scope()
        val runtime = runtime(scope)
        val g = geometry()
        val playing = status(g, live(g, "ground"))
        val first = snapshot(8)
        fun receive(seq: Long) = runtime.updateLink(link(seq).copy(snapshot = first.copy(seq = seq)))
        try {
            receive(8)
            assertTrue(runtime.directory.setMark(8, true))
            assertTrue(runtime.state.value.markers.isEmpty())
            install(runtime, map("ground", area("ground")), map("air", area("air", air = true)))
            runtime.updateGame(playing)
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
            receive(9)
            assertTrue(runtime.state.value.markers.single().marked)
            runtime.selectManual("air")
            pumpUntil { runtime.state.value.manualSelection && runtime.state.value.selected?.scene == "air" }
            receive(9)
            assertTrue(runtime.state.value.markers.isEmpty())
            assertTrue(runtime.directory.rows.single().marked)
            receive(10)
            assertTrue(runtime.state.value.markers.single().marked)
            receive(1)
            assertFalse(runtime.directory.rows.single().marked)
            assertNull(runtime.state.value.markers.single().from)
            assertTrue(runtime.directory.setMark(8, true))
            val end = playing.copy(epoch = 2, battleClosed = true)
            runtime.updateGame(end)
            val boundary = runtime.directory.epoch
            assertTrue(runtime.directory.rows.isEmpty())
            assertNull(receive(2).snapshot)
            runtime.updateGame(end)
            runtime.updateGame(end.copy(battleClosed = false))
            assertEquals(boundary, runtime.directory.epoch)
            assertNull(receive(2).snapshot)
            assertTrue(runtime.directory.rows.isEmpty())
            receive(3)
            assertFalse(runtime.directory.rows.single().marked)
            assertEquals("air", runtime.state.value.selected?.scene)
            assertTrue(runtime.state.value.manualSelection)
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun onlyLongConfirmedOfflineClearsMarksAndNeitherReconnectLosesSquad() {
        for (gap in listOf(2_900L, 3_000L)) {
            val scope = scope()
            val runtime = runtime(scope)
            val battle = Battle()
            val friend = snapshot(1, "Wing").players.single().copy(enemy = false)
            fun report(seq: Long) = runtime.updateLink(link(seq).copy(snapshot = snapshot(seq).copy(players = listOf(friend))))
            try {
                runtime.updatePreferences(Preferences(squad = setOf("Wing")))
                battle.state(true, 0)
                runtime.updateGame(GameStatus(online = true, epoch = battle.epoch))
                report(1)
                assertTrue(runtime.directory.setMark(1, true))
                battle.state(false, 100)
                battle.state(false, 2_100)
                assertFalse(battle.online)
                runtime.updateGame(GameStatus(online = false, epoch = battle.epoch))
                assertTrue(runtime.directory.rows.single().marked)
                battle.state(true, 2_100 + gap)
                runtime.updateGame(GameStatus(online = true, epoch = battle.epoch))
                report(2)
                assertEquals(gap < 3_000, runtime.directory.rows.single().marked)
                assertTrue(runtime.directory.rows.single().squad)
            } finally {
                runtime.close()
                scope.cancel()
            }
        }
    }

    @Test fun sameSceneModesChooseOneSelfAndOneSetOfStaticPointsWithoutLosingAmmoOrMarks() {
        val scope = scope()
        val runtime = runtime(scope)
        val g = geometry()
        val layout = PublicLayout("one", "One", null, listOf(
            MapMarker(Uv(.7, .6), MarkerKind.CAPTURE, MarkerSide.NEUTRAL, "B")))
        val ground = map("ground", area("ground")).copy(layouts = listOf(layout))
        val prefs = Preferences(nickname = "Me", squad = setOf("Wing"), display = MapDisplay(directions = true))
        val enemy = snapshot(1).players.single()
        val self = enemy.copy(id = 2, slot = 1, name = "Me", enemy = false, position = Vec3(80f, 0f, 50f))
        val wing = self.copy(id = 3, slot = 2, name = "Wing")
        val round = Munition(0, 4, 1, Vec3(20f, 0f, 50f), Vec3(500f, 0f, 0f), null)
        val frame = snapshot(1).copy(players = listOf(enemy, self, wing), rockets = listOf(round))
        fun markers() = runtime.state.value.markers
        fun capture() = markers().single { it.kind == MarkerKind.CAPTURE }.label
        try {
            install(runtime, ground)
            runtime.updatePreferences(prefs)
            runtime.updateGame(status(g, live(g, "ground"), gameFrame(g, 1_000, .35)))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED && markers().any { it.kind == MarkerKind.CAPTURE } }
            val view = runtime.state.value.viewKey
            runtime.updateLink(link(1).copy(snapshot = frame))
            assertTrue(runtime.directory.setMark(1, true))
            runtime.tick()
            assertTrue(markers().single { it.kind == MarkerKind.SELF }.link)
            assertTrue(markers().single { it.side == MarkerSide.ENEMY }.marked)
            assertEquals(1, markers().count { it.squad })
            assertEquals(1, markers().count { it.kind == MarkerKind.ROCKET })
            assertTrue(markers().none { it.kind == MarkerKind.UNIT })
            assertEquals("A", capture())
            runtime.selectLayout(layout)
            runtime.viewport(360, 720)
            runtime.viewport(720, 360)
            assertSame(layout, runtime.state.value.layout)
            assertEquals("B", capture())
            assertEquals(1, markers().count { it.kind == MarkerKind.SPAWN })
            runtime.pause()
            runtime.resume()
            assertNull(runtime.state.value.layout)
            assertEquals("A", capture())
            runtime.selectLayout(layout)
            runtime.updatePreferences(prefs.copy(fullMap = false))
            assertTrue(runtime.state.value.layouts.isEmpty())
            assertNull(runtime.state.value.layout)
            assertEquals("A", capture())
            assertFalse(markers().single { it.kind == MarkerKind.SELF }.link)
            assertNotNull(markers().single { it.kind == MarkerKind.UNIT }.heading)
            assertEquals(1, markers().count { it.kind == MarkerKind.PLAYER && it.side == MarkerSide.ENEMY })
            assertEquals(1, markers().count { it.kind == MarkerKind.ROCKET })
            assertTrue(markers().none { it.squad || it.marked })
            runtime.updatePreferences(prefs)
            assertEquals(view, runtime.state.value.viewKey)
            assertEquals("A", capture())
            assertTrue(markers().single { it.kind == MarkerKind.SELF }.link)
            assertTrue(markers().single { it.side == MarkerSide.ENEMY }.marked)
            assertSame(frame, runtime.directory.frame)
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun onlyFreshLiveZonesAnimateEvenWhenAPublicPreviewReplacesJustSpawns() {
        val scope = scope()
        var time = 1_000L
        val runtime = MapRuntime(scope, matcher(), { bitmap() }) { time }
        val g = geometry()
        val source = live(g, "ground")
        val preview = PublicLayout("spawn", "Spawn", null, listOf(
            MapMarker(Uv(.3, .6), MarkerKind.SPAWN, MarkerSide.FRIEND)))
        val frame = gameFrame(g, time, .35)
        frame.rows.getJSONObject(2).put("blink", 1).put("color", "#fa0c00")
        val playing = status(g, source, frame)
        fun zone() = runtime.state.value.markers.singleOrNull { it.kind == MarkerKind.CAPTURE }
        try {
            install(runtime, map("ground", area("ground")).copy(layouts = listOf(preview)))
            runtime.updateGame(playing)
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED && zone()?.zoneSweep == MarkerSide.ENEMY }
            assertEquals(MarkerSide.NEUTRAL, zone()!!.side)
            runtime.selectLayout(preview)
            assertNull(zone()!!.zoneSweep)
            runtime.selectLayout(null)
            assertEquals(MarkerSide.ENEMY, zone()!!.zoneSweep)
            runtime.updateGame(playing.copy(online = false))
            assertNull(zone()!!.zoneSweep)
            runtime.updateGame(playing)
            assertEquals(MarkerSide.ENEMY, zone()!!.zoneSweep)
            runtime.pause()
            assertNull(zone()!!.zoneSweep)
            runtime.resume()
            assertEquals(MarkerSide.ENEMY, zone()!!.zoneSweep)
            time += 2_001L
            runtime.tick()
            assertNull(zone())
            runtime.updatePreferences(Preferences(fullMap = false))
            runtime.updateGame(playing.copy(objects = frame.copy(received = time)))
            pumpUntil { zone()?.zoneSweep == MarkerSide.ENEMY }
            runtime.updateGame(playing.copy(objects = gameFrame(g, time, .35)))
            pumpUntil { zone()?.let { it.zoneSweep == null } == true }
            runtime.updateGame(playing.copy(objects = frame.copy(received = time)))
            pumpUntil { zone()?.zoneSweep == MarkerSide.ENEMY }
            runtime.pause()
            time += 2_001L
            runtime.resume()
            assertNull(zone())
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun fullModeFollowsHiddenGameSelfUntilManualOverrideAndHidesExpiredEstimate() {
        val scope = scope()
        var time = 1_000L
        val runtime = MapRuntime(scope, matcher(), { bitmap() }) { time }
        val g = geometry()
        val source = live(g, "ground")
        val prefs = Preferences(display = MapDisplay(follow = true, followZoom = 3.0, autoZoom = false))
        fun submit(x: Double) = runtime.updateGame(status(g, source, gameFrame(g, time, x)).copy(eta = "预计结束 09:32"))
        try {
            runtime.viewport(400, 400)
            install(runtime, map("ground", area("ground")))
            runtime.updatePreferences(prefs)
            submit(.35)
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED && runtime.state.value.camera.cu == .35 }
            assertEquals(Camera(.35, .5, 3.0), runtime.state.value.camera)
            assertTrue(runtime.state.value.markers.none { it.kind == MarkerKind.SELF })
            assertEquals("预计结束 09:32", runtime.state.value.eta)
            val moved = Camera(.6, .6, 4.0)
            runtime.setCamera(moved)
            time += 200
            submit(.65)
            runtime.tick()
            assertEquals(moved, runtime.state.value.camera)
            runtime.resumeCamera()
            pumpUntil { runtime.state.value.camera.cu == .65 }
            runtime.showWholeMap()
            runtime.tick()
            assertEquals(Camera(), runtime.state.value.camera)
            assertTrue(runtime.state.value.manualCamera)
            time += 2_001
            runtime.tick()
            assertEquals("", runtime.state.value.eta)
            runtime.resumeCamera()
            assertEquals(Camera(), runtime.state.value.camera)
            assertTrue(runtime.state.value.markers.isEmpty())
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun clearingOriginalTrailsDoesNotClearLinkHistoryOrPlayerPreferences() {
        val scope = scope()
        var time = 1_000L
        val runtime = MapRuntime(scope, matcher(), { bitmap() }) { time }
        val g = geometry()
        val source = live(g, "ground")
        val prefs = Preferences(fullMap = false, squad = setOf("Wing"), effects = LinkEffects(ghosts = true, enemyCross = true))
        val enemy = snapshot(1).players.single()
        val other = enemy.copy(slot = 1, id = 2, name = "Other")
        val friend = enemy.copy(slot = 2, id = 3, name = "Wing", enemy = false)
        fun markers() = runtime.state.value.markers
        try {
            install(runtime, map("ground", area("ground")))
            runtime.updatePreferences(prefs)
            runtime.updateGame(status(g, source, gameFrame(g, time, .35)))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED && markers().any { it.kind == MarkerKind.SELF } }
            runtime.updateLink(link(1).copy(snapshot = snapshot(1).copy(players = listOf(enemy, other, friend))))
            assertTrue(runtime.directory.setMark(1, true))
            time += 200
            runtime.updateGame(status(g, source, gameFrame(g, time, .36)))
            runtime.updateLink(link(2).copy(snapshot = snapshot(2).copy(players = listOf(
                enemy.copy(position = Vec3(0f, 0f, 0f)), other.copy(state = 1), friend))))
            pumpUntil { markers().any { it.kind == MarkerKind.SEGMENT && it.side == MarkerSide.SELF } }
            runtime.clearTrails()
            assertTrue(markers().none { it.kind == MarkerKind.SEGMENT })
            assertTrue(runtime.directory.rows.first().marked)
            assertTrue(runtime.directory.rows.last().squad)
            for (full in listOf(false, true, false)) {
                runtime.updatePreferences(prefs.copy(fullMap = full))
                assertEquals(1, markers().count { it.link && it.ghost })
                assertEquals(1, markers().count { it.link && it.kind == MarkerKind.CROSS })
                assertTrue(markers().none { it.kind == MarkerKind.SEGMENT })
            }
            runtime.updateGame(status(g, source, epoch = 2))
            assertTrue(markers().isEmpty())
            assertTrue(runtime.directory.rows.isEmpty())
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun duplicateCannotReviveStaleMarkersButNewSessionWithSameSeqCan() {
        val scope = scope()
        var time = 1_000L
        val runtime = MapRuntime(scope, matcher(), { bitmap() }) { time }
        try {
            val g = geometry()
            install(runtime, map("ground", area("ground")))
            runtime.updateGame(status(g, live(g, "ground")))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
            runtime.updatePreferences(Preferences(effects = LinkEffects(edgeArrows = true)))
            runtime.updateLink(link(1).copy(stream = 1))
            assertTrue(runtime.directory.setMark(1, true))
            time += 3_000
            runtime.tick()
            assertTrue(runtime.state.value.markers.isEmpty())
            assertNull(runtime.directory.identity.me)
            runtime.updateLink(link(1).copy(stream = 1))
            assertTrue(runtime.state.value.markers.isEmpty())
            runtime.resetLinkSource(sameSource = true)
            assertTrue(runtime.directory.rows.single().marked)
            runtime.updateLink(link(1).copy(stream = 2))
            val fresh = runtime.state.value.markers.single()
            assertTrue(!fresh.marked && fresh.edge && fresh.label == "Enemy")
            assertNull(fresh.from)
            runtime.resetLinkSource()
            assertTrue(runtime.directory.rows.isEmpty())
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun autoRecognitionUsesOnlyTheMatchingCatalogSceneAndLearnsCoordinates() {
        val scope = scope()
        val g = geometry()
        val source = live(g, "ground")
        val ground = map("ground", area("ground"))
        val runtime = runtime(scope)
        try {
            install(runtime, ground)
            runtime.updateGame(status(g, source, objects(g)))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
            assertEquals("ground", runtime.state.value.sourceScene)
            assertEquals(ground, runtime.state.value.selected)
            assertSame(source.image, runtime.state.value.image)
            assertNotNull(runtime.state.value.targetBounds)
            assertNotNull(runtime.state.value.grid)
            assertTrue(runtime.state.value.projectionAllowed)
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun fixedPreferenceWithoutPairKeepsThe8111Image() {
        val scope = scope()
        val g = geometry()
        val source = live(g, "ground")
        val ground = map("ground", area("ground"))
        var reads = 0
        val runtime = runtime(scope, readImage = { reads++; error("fixed source must not load a pair") })
        try {
            runtime.updatePreferences(Preferences(mapSource = MapSource.AIR))
            install(runtime, ground)
            runtime.updateGame(status(g, source))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
            assertEquals("ground", runtime.state.value.selected?.scene)
            assertSame(source.image, runtime.state.value.image)
            assertEquals(0, reads)
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun failedPairedImageFallsBackToThe8111Image() {
        val scope = scope()
        val g = geometry()
        val source = live(g, "ground")
        val ground = map("ground", area("ground", air = false, pairedScene = "air"))
        val air = map("air", area("air", air = true, pairedScene = "ground"))
        val runtime = runtime(scope, readImage = { throw IllegalStateException("synthetic image failure") })
        try {
            runtime.updatePreferences(Preferences(mapSource = MapSource.AIR))
            install(runtime, ground, air)
            runtime.updateGame(status(g, source))
            pumpUntil { runtime.state.value.problem.contains("目标底图无法加载") }
            assertEquals("ground", runtime.state.value.selected?.scene)
            assertSame(source.image, runtime.state.value.image)
            assertTrue(runtime.state.value.message.contains("等待地图坐标") ||
                runtime.state.value.message.contains("已启用目标地图坐标"))
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun manualSelectionDoesNotChangeFixedPreferenceAndIsNotRetainedByANewRuntime() {
        val prefs = Preferences(mapSource = MapSource.AIR)
        val g = geometry()
        val source = live(g, "ground")
        val ground = map("ground", area("ground", air = false, pairedScene = "air"))
        val air = map("air", area("air", air = true, pairedScene = "ground"))
        val firstScope = scope()
        val first = runtime(firstScope)
        try {
            first.updatePreferences(prefs)
            install(first, ground, air)
            first.updateGame(status(g, source))
            pumpUntil { first.state.value.selected?.scene == "air" && !first.state.value.loading }
            assertEquals(MapSource.GROUND, first.swap())
            first.selectManual("ground")
            pumpUntil { first.state.value.manualSelection && first.state.value.selected?.scene == "ground" }
            assertNull(first.swap())
            pumpUntil { first.state.value.manualSelection && first.state.value.selected?.scene == "air" }
            first.clearManual()
            pumpUntil { !first.state.value.manualSelection && first.state.value.selected?.scene == "air" }
            assertEquals(MapSource.AIR, prefs.mapSource)
            first.selectManual("ground")
            pumpUntil { first.state.value.manualSelection && first.state.value.selected?.scene == "ground" }
        } finally {
            first.close()
            firstScope.cancel()
        }

        val secondScope = scope()
        val second = runtime(secondScope)
        try {
            second.updatePreferences(prefs)
            install(second, ground, air)
            second.updateGame(status(g, source))
            pumpUntil { second.state.value.selected?.scene == "air" && !second.state.value.manualSelection }
        } finally {
            second.close()
            secondScope.cancel()
        }
    }

    @Test fun cameraSurvivesAStateRefreshForTheSameDisplayedObject() {
        val scope = scope()
        val g = geometry()
        val source = live(g, "ground")
        val ground = map("ground", area("ground"))
        val runtime = runtime(scope)
        try {
            install(runtime, ground)
            runtime.updateGame(status(g, source))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
            val saved = Camera(.22, .73, 2.5)
            runtime.setCamera(saved)
            runtime.updateGame(status(g, source, objects(g)))
            looper.idle()
            assertEquals(saved, runtime.state.value.camera)
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun togglingFullMapForTheSameMapKeepsTheLastFrameAndCamera() {
        val scope = scope()
        val g = geometry()
        val source = live(g, "ground")
        val ground = map("ground", area("ground"))
        val runtime = runtime(scope)
        try {
            runtime.updatePreferences(Preferences(fullMap = true))
            install(runtime, ground)
            runtime.updateGame(status(g, source))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
            runtime.updateLink(link(1))
            pumpUntil { runtime.state.value.markers.any { it.kind == MarkerKind.PLAYER } }
            val savedCamera = Camera(.22, .73, 2.5)
            runtime.setCamera(savedCamera)
            val oldKey = runtime.state.value.viewKey
            val oldMarkers = runtime.state.value.markers
            runtime.updatePreferences(Preferences(fullMap = false))
            assertEquals(oldKey, runtime.state.value.viewKey)
            assertEquals(savedCamera, runtime.state.value.camera)
            assertEquals(oldMarkers, runtime.state.value.markers)
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun unrelatedManualMapUsesItsOwnCoordinatesWithout8111ObjectMarkers() {
        val scope = scope()
        val g = geometry()
        val source = live(g, "ground")
        val ground = map("ground", area("ground"))
        val unrelated = map("unrelated", area("unrelated", left = 1_000.0, bottom = 1_000.0))
        val runtime = runtime(scope)
        try {
            runtime.updatePreferences(Preferences(fullMap = false))
            install(runtime, ground, unrelated)
            runtime.updateGame(status(g, source, objects(g)))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
            runtime.selectManual("unrelated")
            pumpUntil { runtime.state.value.manualSelection && runtime.state.value.selected?.scene == "unrelated" }
            assertEquals(unrelated.area!!.bounds(), runtime.state.value.targetBounds)
            assertTrue(runtime.state.value.markers.none { it.kind == MarkerKind.DOT })
            assertTrue(runtime.state.value.message.contains("未叠加当前战场的 8111 对象"))
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun learnedGeometryIsNotReusedForAnUnrelatedOrLostSourceManualMap() {
        val scope = scope()
        val learned = geometry(generation = 1, hud = 1)
        val unrelatedGeometry = geometry(generation = 2, hud = 2, minX = -50.0, maxX = 150.0)
        val areaA = area("A", left = 1_000.0, bottom = 2_000.0, width = 300.0, height = 200.0)
        val areaC = area("C", left = -1_000.0, bottom = -2_000.0, width = 500.0, height = 400.0)
        val mapA = map("A", areaA)
        val mapC = map("C", areaC)
        val runtime = runtime(scope)
        try {
            install(runtime, mapA, mapC)
            runtime.updateGame(status(learned, live(learned, "A"), objects(learned)))
            pumpUntil { runtime.state.value.sourceScene == "A" && runtime.state.value.grid != null }

            runtime.updateGame(status(unrelatedGeometry, live(unrelatedGeometry, "C")))
            pumpUntil { runtime.state.value.sourceScene == "C" && runtime.state.value.identity == MapIdentityStatus.MATCHED }
            runtime.selectManual("A")
            pumpUntil { runtime.state.value.manualSelection && runtime.state.value.selected?.scene == "A" }
            assertEquals(areaA.bounds(), runtime.state.value.targetBounds)
            assertNull(runtime.state.value.grid)

            // Losing the 8111 source in the same battle must still use only A's local index area.
            runtime.updateGame(GameStatus(online = true, epoch = 1))
            pumpUntil { runtime.state.value.sourceScene == null && runtime.state.value.manualSelection }
            assertEquals(areaA.bounds(), runtime.state.value.targetBounds)
            assertNull(runtime.state.value.grid)
            assertTrue(runtime.state.value.message.contains("未叠加当前战场的 8111 对象"))
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun unindexedMapIsManualOnlyAndNeverDrawsLinkMarkers() {
        val scope = scope()
        val g = geometry()
        val source = live(g, "uncalibrated")
        val uncalibrated = map("uncalibrated", null)
        val calls = AtomicInteger()
        val runtime = runtime(scope, match = { _, entries ->
            calls.incrementAndGet()
            entries.firstOrNull()
        })
        try {
            install(runtime, uncalibrated, map("missing", area("missing")).copy(directory = null))
            runtime.updateGame(status(g, source))
            assertEquals(MapIdentityStatus.UNMATCHED, runtime.state.value.identity)
            assertNull(runtime.state.value.sourceScene)
            assertSame(source.image, runtime.state.value.image)
            assertEquals(0, calls.get())
            runtime.selectManual(uncalibrated.scene)
            pumpUntil { runtime.state.value.manualSelection && runtime.state.value.selected == uncalibrated }
            runtime.updateLink(link(1))
            assertFalse(runtime.state.value.pairedMapAvailable)
            assertFalse(runtime.state.value.projectionAllowed)
            assertTrue(runtime.state.value.markers.none { it.kind == MarkerKind.PLAYER })
            runtime.clearManual()
            assertNull(runtime.state.value.selected)
            assertSame(source.image, runtime.state.value.image)
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun recognitionAndSwappingUseOnlyTheCurrentIndexWithMatchingInstalledDirectories() {
        val scope = scope()
        val g = geometry()
        val ground = map("ground", area("ground", pairedScene = "sky"))
        val sky = map("sky", area("sky", air = true, pairedScene = "ground"))
        val catalog = listOf(ground, sky, map("other", null), map("missing", area("missing")).copy(directory = null),
            map("alias", area("alias"), directory = "other"), map("wrong", area("different")))
        val seen = mutableListOf<List<String>>()
        val runtime = runtime(scope, match = { _, candidates ->
            seen.add(candidates.map { it.scene })
            candidates.firstOrNull()
        })
        try {
            val library = MapLibraryState(loading = false, catalog = catalog, areas = catalog.mapNotNull { it.area })
            runtime.updateLibrary(library)
            runtime.updateGame(status(g, live(g, "ground")))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
            assertEquals(listOf("ground", "sky"), seen.single())
            assertEquals(MapSource.AIR, runtime.swap())

            // A retained directory or an old area on a catalog row cannot restore a removed index entry.
            runtime.updateLibrary(library.copy(areas = listOf(requireNotNull(ground.area))))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
            assertEquals(listOf("ground"), seen.last())
            assertFalse(runtime.state.value.pairedMapAvailable)
            assertNull(runtime.swap())
            runtime.updateLibrary(library.copy(areas = emptyList()))
            assertEquals(MapIdentityStatus.UNMATCHED, runtime.state.value.identity)
            assertNull(runtime.state.value.selected)
            assertEquals(2, seen.size)
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun fixedAndManualSwitchingRequireInstalledReciprocalOppositeSides() {
        val scope = scope()
        val g = geometry()
        val source = live(g, "ground")
        val ground = map("ground", area("ground", pairedScene = "sky"))
        val sky = map("sky", area("sky", air = true, pairedScene = "ground"))
        val runtime = runtime(scope)
        try {
            runtime.updatePreferences(Preferences(mapSource = MapSource.AIR))
            runtime.updateGame(status(g, source, objects(g)))
            for (invalid in listOf(sky.copy(directory = null), map("sky", null),
                map("sky", area("sky", air = true, pairedScene = "other")),
                map("sky", area("sky", pairedScene = "ground")))) {
                install(runtime, ground, invalid)
                pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
                assertEquals(ground, runtime.state.value.selected)
                assertSame(source.image, runtime.state.value.image)
                assertNull(runtime.swap())
                if (invalid.directory != null) {
                    runtime.selectManual(invalid.scene)
                    pumpUntil { runtime.state.value.manualSelection && runtime.state.value.selected == invalid }
                    assertFalse(runtime.state.value.pairedMapAvailable)
                    if (invalid.area != null) assertTrue(runtime.state.value.message.contains("未叠加当前战场"))
                    runtime.clearManual()
                }
            }
            install(runtime, ground, sky)
            pumpUntil { runtime.state.value.selected == sky && !runtime.state.value.loading }
            assertEquals(MapSource.GROUND, runtime.swap())
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun changingOnlyTheIndexRedirectsThePairOnTheSameLiveFrame() {
        val scope = scope()
        val runtime = runtime(scope)
        val g = geometry()
        fun configure(air: String, single: String) {
            fun entry(scene: String, side: String) =
                """{"scene":"$scene","side":"$side","x_min":0,"y_min":0,"width":100,"height":100}"""
            val areas = readMapIndex("""{"version":1,"pairs":[{
                "ground":${entry("field", "ground")},"air":${entry(air, "air")}
            }],"singles":[${entry(single, "air")}]}""")
            val maps = listOf("field", "map_01", "缓存图").map { scene -> map(scene, areas.single { it.scene == scene }) }
            runtime.updateLibrary(MapLibraryState(loading = false, areas = areas, catalog = maps))
        }
        try {
            runtime.updatePreferences(Preferences(mapSource = MapSource.AIR))
            runtime.updateGame(status(g, live(g, "field")))
            configure("map_01", "缓存图")
            pumpUntil { runtime.state.value.selected?.scene == "map_01" && !runtime.state.value.loading }
            assertEquals(MapSource.GROUND, runtime.swap())
            configure("缓存图", "map_01")
            pumpUntil { runtime.state.value.selected?.scene == "缓存图" && !runtime.state.value.loading }
            assertEquals("field", runtime.state.value.sourceScene)
            assertEquals(MapSource.GROUND, runtime.swap())
            runtime.selectManual("map_01")
            pumpUntil { runtime.state.value.manualSelection && runtime.state.value.selected?.scene == "map_01" }
            assertFalse(runtime.state.value.pairedMapAvailable)
            assertNull(runtime.swap())
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun switchingMapsAfterALinkUpdateBlocksThatSequenceUntilANewerFrame() {
        val scope = scope()
        val g = geometry()
        val source = live(g, "ground")
        val ground = map("ground", area("ground", air = false, pairedScene = "air"))
        val air = map("air", area("air", air = true, pairedScene = "ground"))
        val runtime = runtime(scope)
        try {
            install(runtime, ground, air)
            runtime.updateGame(status(g, source))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
            runtime.updateLink(link(1))
            pumpUntil { runtime.state.value.markers.any { it.kind == MarkerKind.PLAYER } }
            runtime.selectManual("air")
            pumpUntil { runtime.state.value.manualSelection && runtime.state.value.selected?.scene == "air" }
            assertTrue(runtime.state.value.markers.none { it.kind == MarkerKind.PLAYER })
            runtime.updateLink(link(2))
            pumpUntil { runtime.state.value.markers.any { it.kind == MarkerKind.PLAYER } }
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun staleLinkRemovesAllDynamicMarkersButKeepsTheMap() {
        val scope = scope()
        val g = geometry()
        val source = live(g, "ground")
        val ground = map("ground", area("ground"))
        val runtime = runtime(scope)
        try {
            install(runtime, ground)
            runtime.updateGame(status(g, source))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
            runtime.updateLink(link(1))
            pumpUntil { runtime.state.value.markers.any { it.kind == MarkerKind.PLAYER && it.label == "Enemy" } }
            runtime.updateLink(link(1, stale = true))
            assertTrue(runtime.state.value.markers.none { it.link })
            assertNotNull(runtime.state.value.image)
            assertTrue(runtime.directory.stale)
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun changedUntrustedGeometryDoesNotReuseThePreviouslyRecognizedMap() {
        val scope = scope()
        val g1 = geometry(generation = 1, hud = 1)
        val g2 = geometry(generation = 2, hud = 2, minX = 10.0, maxX = 110.0)
        val ground = map("ground", area("ground"))
        val runtime = runtime(scope)
        try {
            install(runtime, ground)
            runtime.updateGame(status(g1, live(g1, "ground")))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
            val changedSource = live(g2, "ground", trusted = false)
            runtime.updateGame(status(g2, changedSource))
            pumpUntil { runtime.state.value.sourceScene == null && runtime.state.value.image != null }
            assertNull(runtime.state.value.selected)
            assertEquals(MapIdentityStatus.UNMATCHED, runtime.state.value.identity)
            assertFalse(runtime.state.value.projectionAllowed)
            assertSame(changedSource.image, runtime.state.value.image)
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun lateRecognitionFromAnOldSourceCannotOverwriteTheNewSource() {
        val scope = scope()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val oldMatcherReturned = CompletableDeferred<Unit>()
        val match: suspend (ByteArray, List<LibraryMap>) -> LibraryMap? = { bytes, catalog ->
            if (bytes.decodeToString() == "ground") {
                withContext(NonCancellable) {
                    started.complete(Unit)
                    release.await()
                    oldMatcherReturned.complete(Unit)
                }
            }
            catalog.firstOrNull { it.scene == bytes.decodeToString() }
        }
        val g = geometry()
        val ground = map("ground", area("ground"))
        val air = map("air", area("air", air = true))
        val runtime = runtime(scope, match)
        try {
            install(runtime, ground, air)
            runtime.updateGame(status(g, live(g, "ground")))
            pumpUntil { started.isCompleted }
            runtime.updateGame(status(g, live(g, "air")))
            pumpUntil { runtime.state.value.sourceScene == "air" && runtime.state.value.selected?.scene == "air" }
            release.complete(Unit)
            pumpUntil { oldMatcherReturned.isCompleted }
            assertEquals("air", runtime.state.value.sourceScene)
            assertEquals("air", runtime.state.value.selected?.scene)
        } finally {
            release.complete(Unit)
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun pendingCommitStopsRecognitionAndFailureRestartsOnLatestTrustedSource() {
        val scope = scope()
        val ground = map("ground", area("ground"))
        val air = map("air", area("air", air = true))
        val ready = MapLibraryState(false, listOf(ground.area!!, air.area!!), listOf(ground, air))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val runtime = runtime(scope, match = { bytes, catalog ->
            if (calls.incrementAndGet() == 1) withContext(NonCancellable) {
                started.complete(Unit)
                release.await()
                finished.complete(Unit)
            }
            catalog.single { it.scene == bytes.decodeToString() }
        })
        val g = geometry()
        try {
            runtime.updateLibrary(ready)
            runtime.updateGame(status(g, live(g, ground.scene)))
            pumpUntil { started.isCompleted }
            runtime.updateLibrary(ready.copy(phase = MapImportPhase.COMMITTING))
            val latest = live(g, air.scene)
            runtime.updateGame(status(g, latest))
            release.complete(Unit)
            pumpUntil { finished.isCompleted }
            assertEquals(1, calls.get())
            assertNull(runtime.state.value.sourceScene)
            assertFalse(runtime.state.value.projectionAllowed)
            assertSame(latest.image, runtime.state.value.image)
            runtime.updateLibrary(ready.copy(error = "commit failed"))
            pumpUntil { runtime.state.value.selected == air }
            assertEquals(2, calls.get())
            runtime.updateLibrary(ready.copy(phase = MapImportPhase.CHECKING))
            runtime.updateLibrary(ready)
            assertEquals(2, calls.get())
        } finally {
            release.complete(Unit)
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun unpublishedCommitAndNewCatalogCannotAcceptOldResult() {
        val scope = scope()
        val first = map("first", area("first"))
        val next = map("next", area("next"))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var active = true
        val runtime = runtime(scope, match = { _, catalog ->
            started.complete(Unit)
            release.await()
            catalog.single()
        })
        val g = geometry()
        try {
            runtime.updateLibrary(MapLibraryState(false, listOf(first.area!!), listOf(first), isCurrent = { active }))
            runtime.updateGame(status(g, live(g, first.scene)))
            pumpUntil { started.isCompleted }
            // The publisher is already committing. The main thread has not collected that state yet.
            active = false
            release.complete(Unit)
            pumpUntil { runtime.state.value.identity != MapIdentityStatus.RECOGNIZING }
            assertNull(runtime.state.value.sourceScene)
            assertFalse(runtime.state.value.projectionAllowed)
            install(runtime, next)
            pumpUntil { runtime.state.value.selected == next }
            assertEquals(next.scene, runtime.state.value.sourceScene)
        } finally {
            release.complete(Unit)
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun delayedIdentityCannotOverrideManualChoiceAndChangingPreferenceRequiresNewFrame() {
        val scope = scope()
        val ground = map("ground", area("ground", pairedScene = "air"))
        val air = map("air", area("air", air = true, pairedScene = "ground"))
        val other = map("other", area("other"))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val runtime = runtime(scope, match = { _, catalog ->
            started.complete(Unit)
            release.await()
            catalog.single { it.scene == ground.scene }
        })
        val g = geometry()
        try {
            runtime.updatePreferences(Preferences(mapSource = MapSource.AIR, fullMap = true))
            install(runtime, ground, air, other)
            runtime.updateGame(status(g, live(g, ground.scene)))
            pumpUntil { started.isCompleted }
            runtime.selectManual(other.scene)
            pumpUntil { runtime.state.value.manualSelection }
            runtime.updateLink(link(1))
            release.complete(Unit)
            pumpUntil { runtime.state.value.sourceScene == ground.scene }
            assertEquals(other, runtime.state.value.selected)
            runtime.clearManual()
            pumpUntil { runtime.state.value.selected == air && !runtime.state.value.loading }
            runtime.updateLink(link(1))
            assertTrue(runtime.state.value.markers.none { it.link })
            runtime.updateLink(link(2))
            assertTrue(runtime.state.value.markers.single { it.link }.from == null)
        } finally {
            release.complete(Unit)
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun replacingTheLibraryCatalogRerunsRecognitionAndRetainsCurrentGeometry() {
        val scope = scope()
        val g = geometry()
        val source = live(g, "ground")
        val first = map("ground", area("ground", left = 0.0, width = 100.0), directory = "v1/ground")
        val indexReplacement = first.copy(area = area("ground", left = 500.0, width = 200.0))
        val directoryReplacement = indexReplacement.copy(directory = File("/runtime-map/v2/ground"))
        val matches = AtomicInteger()
        val runtime = runtime(scope, match = { bytes, catalog ->
            matches.incrementAndGet()
            catalog.firstOrNull { it.scene == bytes.decodeToString() }
        })
        try {
            install(runtime, first)
            runtime.updateGame(status(g, source, objects(g)))
            pumpUntil { runtime.state.value.selected == first }
            val oldBounds = runtime.state.value.targetBounds
            for (replacement in listOf(indexReplacement, directoryReplacement)) {
                val before = matches.get()
                install(runtime, replacement)
                pumpUntil { matches.get() > before && runtime.state.value.selected == replacement &&
                    runtime.state.value.identity == MapIdentityStatus.MATCHED }
                assertEquals(oldBounds, runtime.state.value.targetBounds)
                assertEquals(g.bounds(), runtime.state.value.targetBounds)
                assertNotNull(runtime.state.value.grid)
            }
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun manualMapHasNoInventedGridUntilThatSameSceneProvidesRealGeometry() {
        val scope = scope()
        val g = geometry()
        val ground = map("ground", area("ground", left = 1_000.0, bottom = 2_000.0))
        val runtime = runtime(scope)
        try {
            install(runtime, ground)
            runtime.selectManual("ground")
            pumpUntil { runtime.state.value.manualSelection && runtime.state.value.image != null }
            assertEquals(ground.area!!.bounds(), runtime.state.value.targetBounds)
            assertNull(runtime.state.value.grid)
            runtime.updateGame(status(g, live(g, "ground")))
            pumpUntil { runtime.state.value.sourceScene == "ground" && runtime.state.value.grid != null }
            assertEquals(g.bounds(), runtime.state.value.targetBounds)
            assertNotNull(runtime.state.value.grid)
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun pairedMapHasNoGridUntilItsOwnGeometryWasSeenThenCanBeReusedThisBattle() {
        val scope = scope()
        val groundGeometry = geometry(generation = 10, hud = 10)
        val airGeometry = geometry(generation = 11, hud = 11, minX = -50.0, maxX = 150.0)
        val ground = map("ground", area("ground", air = false, pairedScene = "air"))
        val air = map("air", area("air", air = true, pairedScene = "ground"))
        val runtime = runtime(scope)
        try {
            runtime.updatePreferences(Preferences(mapSource = MapSource.GROUND))
            install(runtime, ground, air)
            runtime.updateGame(status(airGeometry, live(airGeometry, "air")))
            pumpUntil { runtime.state.value.selected?.scene == "ground" && !runtime.state.value.loading }
            assertNull(runtime.state.value.grid)

            runtime.updateGame(status(groundGeometry, live(groundGeometry, "ground")))
            pumpUntil { runtime.state.value.selected?.scene == "ground" && runtime.state.value.grid != null }
            assertNotNull(runtime.state.value.grid)

            runtime.updateGame(status(airGeometry, live(airGeometry, "air")))
            pumpUntil { runtime.state.value.selected?.scene == "ground" && runtime.state.value.grid != null }
            assertNotNull(runtime.state.value.grid)
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun reopenedBattleAndExplicitRetryDoNotReuseTheResultsScreenGrid() {
        val scope = scope()
        val ground = map("ground", area("ground", pairedScene = "air"))
        val air = map("air", area("air", air = true, pairedScene = "ground"))
        val g = geometry()
        val a = geometry(generation = 2, hud = 2, minX = -200.0, maxX = 300.0)
        val runtime = runtime(scope)
        try {
            runtime.updatePreferences(Preferences(mapSource = MapSource.GROUND))
            install(runtime, ground, air)
            for (closed in listOf(true, false)) {
                runtime.updateGame(status(g, live(g, "ground")).copy(battleClosed = closed))
                pumpUntil { runtime.state.value.sourceScene == "ground" && runtime.state.value.grid != null }
                if (!closed) runtime.resetGameSource()
                // No epoch advance on reopening. The ground map now needs its own new sample.
                runtime.updateGame(status(a, live(a, "air")))
                pumpUntil { runtime.state.value.sourceScene == "air" && runtime.state.value.selected == ground &&
                    !runtime.state.value.loading }
                assertNull(runtime.state.value.grid)
                assertEquals(ground.area!!.bounds(), runtime.state.value.targetBounds)
            }
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun cacheEvictionAndLibraryReloadDoNotInvalidatePublishedImages() {
        val scope = scope()
        val runtime = runtime(scope)
        val maps = listOf("ground", "air", "other").map { map(it, area(it)) }
        try {
            install(runtime, *maps.toTypedArray())
            val snapshots = maps.map { entry ->
                runtime.selectManual(entry.scene)
                pumpUntil { runtime.state.value.selected == entry && !runtime.state.value.loading }
                requireNotNull(runtime.state.value.image)
            }
            // The first bitmap has left the two-entry cache but may still be on screen.
            assertEquals(Color.RED, snapshots.first().getPixel(0, 0))
            install(runtime)
            assertNull(runtime.state.value.image)
            assertEquals(Color.BLUE, snapshots[1].getPixel(0, 0))
            assertEquals(Color.RED, snapshots.last().getPixel(0, 0))
        } finally {
            runtime.close()
            scope.cancel()
        }
    }

    @Test fun closingTheRuntimeDoesNotRecycleTheLastPublishedSnapshot() {
        val scope = scope()
        val runtime = runtime(scope)
        val snapshot = try {
            install(runtime, map("ground", area("ground")))
            runtime.selectManual("ground")
            pumpUntil { runtime.state.value.image != null }
            requireNotNull(runtime.state.value.image)
        } finally {
            runtime.close()
            scope.cancel()
        }
        assertEquals(Color.RED, snapshot.getPixel(0, 0))
    }

    @Test fun mapImageOwnershipRejectsOldPixelsAfterGenerationOrHudChangesUntilPixelsChange() {
        var clock = 0L
        val ownership = MapImageOwnership { clock }
        val firstGeometry = geometry(generation = 1, hud = 1)
        val changedGeneration = geometry(generation = 2, hud = 1)
        val changedHud = geometry(generation = 2, hud = 2)
        val firstImage = bitmap(Color.RED)
        val sameImage = bitmap(Color.RED)
        val changedImage = bitmap(Color.BLUE)
        try {
            assertTrue(ownership.accept(LiveMap(firstGeometry, firstImage, byteArrayOf())))
            assertFalse(ownership.needsRecheck)

            assertFalse(ownership.accept(LiveMap(changedGeneration, sameImage, byteArrayOf())))
            assertTrue(ownership.needsRecheck)
            clock = 2_000L
            assertFalse(ownership.accept(LiveMap(changedGeneration, sameImage, byteArrayOf())))
            assertTrue(ownership.needsRecheck)
            assertTrue(ownership.accept(LiveMap(changedGeneration, changedImage, byteArrayOf())))
            assertFalse(ownership.needsRecheck)

            assertTrue(ownership.accept(LiveMap(changedHud, sameImage, byteArrayOf())))
            assertFalse(ownership.needsRecheck)
            val sameGenerationChangedHud = changedHud.copy(hud = 3)
            assertFalse(ownership.accept(LiveMap(sameGenerationChangedHud, sameImage, byteArrayOf())))
            assertTrue(ownership.needsRecheck)
            assertTrue(ownership.accept(LiveMap(sameGenerationChangedHud, changedImage, byteArrayOf())))
            assertFalse(ownership.needsRecheck)
        } finally {
            firstImage.recycle()
            sameImage.recycle()
            changedImage.recycle()
        }
    }

    @Test fun newBattleRejectsPriorPixelsWithDifferentBoundsUntilTheGameRedraws() {
        var clock = 0L
        val ownership = MapImageOwnership { clock }
        val ground = geometry(minX = -2048.0, maxX = 2048.0)
        val air = geometry(minX = -16384.0, maxX = 16384.0)
        val previous = live(ground, "ground", color = Color.RED)
        val late = live(air, "ground", color = Color.RED)
        val updated = live(air, "air", color = Color.BLUE)
        assertTrue(ownership.accept(previous))
        previous.image.recycle()
        ownership.newEpoch()
        assertFalse(ownership.accept(late))
        clock = 10_000L
        assertFalse(ownership.accept(late))
        assertTrue(ownership.needsRecheck)
        assertTrue(ownership.accept(updated))
        assertFalse(ownership.needsRecheck)
    }

    @Test fun anExtentJumpIsNotASameGenerationBoundaryCorrection() {
        var clock = 0L
        val ownership = MapImageOwnership { clock }
        val first = live(geometry(), "ground")
        val late = first.copy(info = geometry(maxX = 800.0))
        assertTrue(ownership.accept(first))
        assertFalse(ownership.accept(late))
        clock = 10_000
        assertFalse(ownership.accept(late))
        assertTrue(ownership.needsRecheck)
    }

    @Test fun newBattleCannotReuseOldPixelsWithADifferentGridOrHud() {
        var clock = 0L
        val ownership = MapImageOwnership { clock }
        val first = live(geometry(), "ground")
        assertTrue(ownership.accept(first))
        ownership.newEpoch()
        val changed = Point(5.0, 7.0)
        for (info in listOf(geometry(hud = 2), first.info.copy(origin = changed),
            first.info.copy(steps = changed), first.info.copy(grid = changed))) {
            val late = first.copy(info = info)
            assertFalse(ownership.accept(late))
            clock += 10_000
            assertFalse(ownership.accept(late))
            assertTrue(ownership.needsRecheck)
        }
    }

    @Test fun nextBattleOnTheSameMapMustConfirmStableGeometryAndPixels() {
        var clock = 0L
        val ownership = MapImageOwnership { clock }
        val first = live(geometry(), "same")
        assertTrue(ownership.accept(first))
        for (generation in listOf(1L, 2L)) {
            ownership.newEpoch()
            val next = first.copy(info = geometry(generation))
            assertFalse(ownership.accept(next))
            assertTrue(ownership.needsRecheck)
            clock += 1_999L
            assertFalse(ownership.accept(next))
            clock++
            assertTrue(ownership.accept(next))
            assertFalse(ownership.needsRecheck)
        }
    }

    @Test fun mapImageOwnershipAcceptsSameGenerationBoundaryCorrectionOnlyAfterStableOldPixels() {
        var clock = 0L
        val ownership = MapImageOwnership { clock }
        val original = geometry(generation = 7, hud = 4, minX = 0.0, maxX = 100.0)
        val correctedBounds = geometry(generation = 7, hud = 4, minX = 1.0, maxX = 101.0)
        val image = bitmap(Color.RED)
        try {
            assertTrue(ownership.accept(LiveMap(original, image, byteArrayOf())))
            assertFalse(ownership.accept(LiveMap(correctedBounds, image, byteArrayOf())))
            assertTrue(ownership.needsRecheck)
            clock = 1_999L
            assertFalse(ownership.accept(LiveMap(correctedBounds, image, byteArrayOf())))
            assertTrue(ownership.needsRecheck)
            clock = 2_000L
            assertTrue(ownership.accept(LiveMap(correctedBounds, image, byteArrayOf())))
            assertFalse(ownership.needsRecheck)
        } finally {
            image.recycle()
        }
    }

    @Test fun v4RoomAndExpiryKeepAlertLayersInSyncWithTheDirectoryAndFollow() {
        val scope = scope()
        var time = 1000L
        val runtime = MapRuntime(scope, matcher(), { bitmap() }) { time }
        try {
            val world = geometry(maxX = 40000.0, maxY = 40000.0)
            install(runtime, map("ground", area("ground", width = 40000.0, height = 40000.0)))
            runtime.updateGame(status(world, live(world, "ground")))
            pumpUntil { runtime.state.value.identity == MapIdentityStatus.MATCHED }
            val options = InfoOptions().let { it.copy(rockets = it.rockets.copy(draw = false),
                missileWarning = it.missileWarning.copy(enabled = true), aimWarning = it.aimWarning.copy(enabled = true)) }
            val prefs = Preferences(nickname = "一号", info = options, linkFollow = LinkFollowOptions(enabled = true))
            runtime.updatePreferences(prefs)
            val rooms = ViewerFixtures.load("10")
            val feed = Feed()
            fun send(frame: Snapshot): LinkStatus {
                time += 10
                assertTrue(feed.accept(frame, time))
                return runtime.updateLink(link(frame.seq).copy(snapshot = frame, receivedAt = time,
                    protocol = 4, stream = feed.stream))
            }
            send(rooms.first())
            assertEquals(1, runtime.lockCount)
            val state = runtime.state.value
            assertNotNull(state.threats)
            assertSame(state.markers.single { it.kind == MarkerKind.SELF }, state.threats!!.self)
            assertTrue(state.markers.any { it.aimAlpha > 0 })
            assertTrue(state.markers.any { it.missile != null })
            val menu = runtime.directory.rows[1].target
            assertTrue(runtime.directory.setMark(menu, true))
            runtime.updatePreferences(prefs.copy(fullMap = false))
            val mixed = runtime.state.value
            assertTrue(mixed.markers.none { it.link && it.kind == MarkerKind.SELF })
            assertNull(mixed.threats!!.self)
            assertEquals(state.threats.position, mixed.threats.position)
            runtime.updatePreferences(prefs)
            send(rooms.last())
            assertNull(runtime.lockCount)
            assertNull(runtime.state.value.threats)
            assertFalse(runtime.directory.setMark(menu, true))
            assertFalse(runtime.directory.hasMarks)
            assertTrue(runtime.state.value.markers.none { it.from != null || it.aimAlpha > 0 || it.missile != null })
            val first = send(rooms.first())
            assertEquals(1, runtime.lockCount)
            time += 2999
            runtime.tick()
            assertEquals(1, runtime.lockCount)
            time++
            runtime.updateLink(first)
            assertNull(runtime.lockCount)
            assertNull(runtime.directory.identity.me)
            assertTrue(runtime.state.value.markers.none { it.link })
            assertNull(runtime.state.value.threats)
            assertNotNull(runtime.state.value.image)
        } finally { runtime.close(); scope.cancel() }
    }

    @Test fun roomSwitchThenHubDirectHubThroughBothSocketsAndTheViewModel() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val address = InetAddress.getByName("127.0.0.1")
        val store = ViewModelStore()
        val factory = viewModelFactory {
            initializer<TerminalModel> { TerminalModel(app) { _, port -> InetSocketAddress(address, port) } }
        }
        val terminal = ViewModelProvider.create(store, factory)[TerminalModel::class]
        val initial = terminal.settings.value
        val runtime = terminal.mapRuntime
        val scene = "local-session"
        val dir = kotlin.io.path.createTempDirectory(app.cacheDir.toPath(), scene).toFile()
        val image = dir.resolve("base.png")
        val workers = scope()
        fun listener() = ServerSocket(0, 4, address).apply { soTimeout = 6000 }
        try {
            pumpUntil { !terminal.library.state.value.loading }
            image.outputStream().use { bitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
            install(runtime, map(scene, area(scene, width = 40000.0, height = 40000.0)).copy(directory = dir))
            runtime.selectManual(scene)
            pumpUntil { runtime.state.value.projectionAllowed }
            listener().use { hb -> listener().use { data ->
                val hub = LinkConfig("test.invalid", hb.localPort, "12".repeat(16), true, null)
                val frp = hub.copy(key = "34".repeat(16), autoConnect = false)
                val payload = ViewerFixtures.bytes("10-room-switch-v4.bin")
                val split = ViewerFixtures.index.getJSONObject("10-room-switch-v4.bin")
                    .getJSONArray("frames").getJSONObject(2).getInt("wire_offset")
                val allowSwitch = CompletableDeferred<Unit>()
                val server = workers.async(Dispatchers.IO) {
                    for ((i, endpoint) in listOf(hub, frp, hub).withIndex()) hb.accept().use { control ->
                        control.soTimeout = 4000
                        val hello = DataInputStream(control.getInputStream()).receive(HELLO).fields()
                        assertTrue(hello["key"] == endpoint.key)
                        assertEquals("4", hello["v"])
                        assertEquals("2", hello["snap_layout"])
                        control.getOutputStream().send(WELCOME,
                            "v=4 snap_layout=2 sid=s tok=t ttl=60000 hb=1000 srv=4,test.invalid,${data.localPort},1,0")
                        data.accept().use { socket ->
                            socket.soTimeout = 4000
                            val input = DataInputStream(socket.getInputStream())
                            val dataHello = input.receive(DHELLO).fields()
                            assertEquals("4", dataHello["v"])
                            assertEquals("2", dataHello["snap_layout"])
                            assertNull(dataHello["lz4"])
                            val out = socket.getOutputStream()
                            out.send(DACK, "ok=1 code=0 v=4 snap_layout=2")
                            input.receive(DSTART)
                            out.write(payload, 0, split)
                            if (i == 0) {
                                withTimeout(3000) { allowSwitch.await() }
                                out.write(payload, split, payload.size - split)
                            }
                            // Cancellation must release the old socket before the next request starts.
                            assertEquals(DBYE, assertThrows(Refused::class.java) { input.receive(DSTART) }.messageType)
                        }
                    }
                }
                fun awaitFrame(source: LinkSource, count: Long): LinkStatus {
                    pumpUntil {
                        if (server.isCompleted) runBlocking { server.await() }
                        terminal.link.value.run { this.source == source && full && this.count == count }
                    }
                    return terminal.link.value.also { assertSame(it.snapshot, runtime.directory.frame) }
                }
                assertTrue(terminal.settings.change { it.copy(link = hub, frpLink = frp, nickname = "一号",
                    info = it.info.copy(missileWarning = it.info.missileWarning.copy(enabled = true))) })
                terminal.configure(terminal.settings.value)
                val first = awaitFrame(LinkSource.HUB, 1)
                assertEquals(1, runtime.lockCount)
                assertTrue(runtime.state.value.markers.any { it.missile != null })
                allowSwitch.complete(Unit)
                val other = awaitFrame(LinkSource.HUB, 2)
                assertEquals(first.snapshot!!.seq, other.snapshot!!.seq)
                assertEquals(first.stream + 1, other.stream)
                assertEquals(listOf("三号", "四号"), runtime.directory.rows.map { it.name })
                assertNull(runtime.lockCount)
                var stream = other.stream
                for (source in listOf(LinkSource.FRP, LinkSource.HUB)) {
                    terminal.switchLink(source)
                    assertTrue(runtime.directory.rows.isEmpty())
                    assertTrue(runtime.state.value.markers.none { it.link })
                    assertNull(runtime.lockCount)
                    assertNull(runtime.state.value.threats)
                    val next = awaitFrame(source, 1)
                    assertTrue(runtime.state.value.markers.none { it.link && it.from != null })
                    assertTrue(next.stream > stream)
                    stream = next.stream
                    assertEquals(1, runtime.lockCount)
                    assertNotNull(runtime.state.value.threats)
                }
                terminal.disconnectLink()
                pumpUntil { server.isCompleted && !terminal.link.value.active }
                runBlocking { server.await() }
                assertNull(runtime.lockCount)
                assertTrue(runtime.state.value.markers.none { it.link })
            } }
        } finally {
            workers.cancel()
            terminal.settings.change { initial }
            store.clear()
            image.delete()
            dir.delete()
        }
    }
}
