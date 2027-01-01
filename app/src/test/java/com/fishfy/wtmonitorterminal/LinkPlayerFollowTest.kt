package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.link.*
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.LinkFollowOptions
import org.junit.Assert.*
import org.junit.Test

class LinkPlayerFollowTest {
    private val opts = LinkFollowOptions(true, 3, 4.5)
    private val me = Entity(7, 11, 1, false, 0, 0, Vec3(60f, 11f, 25f), null, null, protect = null, superTime = null,
        name = "Pilot", vehicle = null, type = null)
    private val bounds = WorldBounds(0.0, 0.0, 100.0, 100.0)
    private val snap = Snapshot(1, 1uL, 0, 1uL, false, false, true, listOf(me), listOf(me), emptyList(), emptyList())
    private val link = LinkStatus(active = true, server = 2, stream = 7L, snapshot = snap, receivedAt = 1000L)
    private val directory = PlayerDirectory()

    private fun target(value: LinkStatus = link, now: Long = 1000, name: String = "Pilot"): FollowTarget? {
        val players = PlayerDirectory()
        players.accept(value.snapshot, value.stream, now, name, emptySet(), value.receivedAt ?: now)
        return value.followTarget(players, bounds, null, now)
    }

    @Test fun onlyTheUniqueLivingFriendInTheExactPlayerFrameCanMoveTheCamera() {
        fun rows(vararg players: Entity) = target(link.copy(snapshot = snap.copy(players = players.toList())))
        val alias = me.copy(name = "[A] Pilot", id = 22)
        assertEquals(Uv(.6, .75), rows(me)?.point)
        assertNotNull(rows(alias))
        assertNull(rows(alias, alias.copy(name = "[B] Pilot")))
        assertNull(rows(me.copy(state = 1), alias))
        assertNull(rows(me.copy(enemy = true)))
        assertNull(rows())
        assertNull(rows(me.copy(position = Vec3(.009f, .009f, .009f))))
        assertNull(rows(me.copy(position = Vec3(1f, Float.NaN, 2f))))
        assertNull(rows(me.copy(position = Vec3(-1f, 2f, 3f))))
        assertEquals(Uv(1.0, 0.0), rows(me.copy(id = 0, position = Vec3(100f, 0f, 100f)))?.point)
        directory.accept(snap, 7, 1000, "Pilot", emptySet())
        assertNull(link.copy(snapshot = snap.copy()).followTarget(directory, bounds, null, 1000))
        assertNull(link.copy(stream = 6).followTarget(directory, bounds, null, 1000))
        assertNull(target(name = ""))
    }

    @Test fun bothStreamsUseSocketTimeAcrossQueuesAndDuplicatesDoNotExtendIt() {
        val fallback = link.copy(server = null, fallback = true, heartbeat = true, snapshot = snap.copy(fallback = true))
        for (report in listOf(link, fallback)) {
            assertNotNull(target(report, 3999))
            assertNull(target(report, 4000))
            assertNull(target(report.copy(receivedAt = null)))
            assertNull(target(report.copy(active = false)))
            assertNull(target(report.copy(fallback = false, server = null)))
            assertNull(target(report, 999))
            val feed = Feed()
            val frame = requireNotNull(report.snapshot)
            feed.accept(frame, 1000)
            val queued = report.copy(receivedAt = feed.changedAt, age = feed.age(2750))
            assertFalse(feed.accept(frame, 3900))
            assertEquals(1000L, feed.changedAt)
            assertNull(target(queued, 4050))
            val roster = PlayerDirectory()
            roster.accept(frame, 7, 4050, "Pilot", emptySet(), 1000)
            assertTrue(roster.stale)
            roster.accept(frame, 7, 4200, "Pilot", emptySet(), 4200)
            assertEquals(1000L, roster.receivedAt)
            assertTrue(roster.stale)
        }
    }

    private val manual = Camera(.35, .4, 2.0)
    private val live = FollowTarget(Uv(.65, .6), 11000)

    @Test fun aTieExpiresFirstAndLateRecoveryUsesOneFixedStartEvenAsTheTargetMoves() {
        val controller = LinkPlayerFollow()
        controller.gesture(manual, true)
        assertEquals("手动查看 · 松手后计时", controller.view(7800, manual, opts, live, "").message)
        assertEquals(2.0, controller.release(8000))
        assertNull(controller.release(9000))
        assertEquals(11000L, controller.view(10999, manual, opts, live, "").wakeAt)
        for (t in 11000L..11001L) {
            val waiting = controller.view(t, manual, opts, live, "等待")
            assertEquals("等待", waiting.message)
            assertEquals(manual, waiting.camera)
            assertNull(waiting.wakeAt)
        }
        val new = live.copy(expires = 15000)
        assertEquals(manual, controller.view(13000, manual, opts, new, "").camera)
        val half = controller.view(13150, manual, opts, new, "")
        assertEquals(Camera(.5, .5, 3.25), half.camera)
        val moved = new.copy(point = Uv(.7, .45))
        assertEquals(Camera(.7, .45, 4.5), controller.view(13300, half.camera, opts, moved, "").camera)
    }

    @Test fun stationaryFreshPlayerReturnsOnTimeAndLossAndNewGesturesInterruptIt() {
        val controller = LinkPlayerFollow()
        val fresh = live.copy(expires = 13800)
        controller.gesture(manual, false)
        controller.release(8000)
        assertTrue(controller.view(9000, manual, opts, null, "").manual)
        assertTrue(controller.view(10999, manual, opts, fresh, "").manual)
        assertEquals(11300L, controller.view(11000, manual, opts, fresh, "").animateUntil)
        val midway = controller.view(11150, manual, opts, fresh, "")
        assertEquals(midway.camera, controller.view(11200, midway.camera, opts, null, "").camera)
        controller.gesture(manual, false)
        controller.release(11250)
        assertTrue(controller.view(12250, manual, opts, fresh, "").manual)
        assertEquals(12550L, controller.view(12250, manual, opts.copy(pauseSeconds = 1), fresh, "").animateUntil)
        assertFalse(controller.view(12300, manual, opts.copy(pauseSeconds = 30), fresh, "").manual)
        controller.wholeMap(13000)
        assertTrue(controller.view(13100, Camera(), opts, fresh, "").manual)
        controller.resume()
        assertEquals(13400L, controller.view(13100, Camera(), opts, fresh, "").animateUntil)
        assertEquals(opts.zoom, controller.view(13400, Camera(), opts, fresh, "").camera.zoom, 0.0)
    }

    @Test fun zoomBoundsAndFingerAnchorUseTheSameRangeForEveryAspectRatio() {
        for (width in listOf(220, 700)) {
            val small = MapViewport(width, 380, 640, 512, Camera(.3, .4, .15), zoomRange = LinkFollowOptions.ZOOM)
            assertEquals(Camera(zoom = .25), small.camera)
            assertEquals(VisibleMap(0.0, 0.0, 1.0, 1.0), small.visible())
            assertEquals(50.0, small.gesture(80.0, 80.0, 0.0, 0.0, 400.0).zoom, 0.0)
            val normal = MapViewport(width, 380, 640, 512, Camera(zoom = 50.0))
            assertEquals(16.0, normal.camera.zoom, 0.0)
            assertEquals(1.0, normal.gesture(80.0, 80.0, 0.0, 0.0, .001).zoom, 0.0)
        }
    }
}
