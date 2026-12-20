package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.MapDisplay
import org.junit.Assert.*
import org.junit.Test

class AutoViewTest {
    private val view = AutoView()
    private val display = MapDisplay(follow = false, autoZoom = true, fill = 80, edgePan = false)
    private val spawn = MapMarker(Uv(.3, .5), MarkerKind.SPAWN, MarkerSide.FRIEND)
    private val zone = MapMarker(Uv(.7, .5), MarkerKind.CAPTURE, MarkerSide.NEUTRAL)
    private val points = listOf(spawn, zone)
    private fun self(x: Double, y: Double) = MapMarker(Uv(x, y), MarkerKind.SELF, MarkerSide.SELF)
    private fun near(expected: Double, actual: Double) = assertEquals(expected, actual, 1e-9)

    private fun camera(
        current: Camera = Camera(), markers: List<MapMarker> = points, options: MapDisplay = display,
        flying: Boolean = false, air: Boolean = false, width: Int = 1000, height: Int = 1000
    ) = view.camera(current, markers, options, flying, air, width, height, 1000, 1000)

    @Test fun onlyDistinctActivityPointsDefineTheFit() {
        val current = Camera(.4, .5, 3.0)
        val ignored = listOf(self(.02, .98), spawn.copy(kind = MarkerKind.BOMBING, point = Uv(.9, .1)),
            spawn.copy(kind = MarkerKind.SEGMENT, point = Uv(.1, .1), end = Uv(.96, .96)),
            zone.copy(point = Uv(Double.NaN, .5)), zone.copy(point = Uv(-1.0, .6)))
        assertEquals(current, camera(current, ignored + spawn + spawn.copy(kind = MarkerKind.CAPTURE)))
        val fitted = camera(current, ignored + points)
        near(.5, fitted.cu)
        near(.5, fitted.cv)
        near(2.0, fitted.zoom)
        near(2.5, camera(fitted, options = display.copy(fill = 100)).zoom)
        near(1.0, camera(fitted, options = display.copy(fill = 30)).zoom)
        near(16.0, camera(markers = listOf(spawn, zone.copy(point = Uv(.301, .5)))).zoom)
    }

    @Test fun followingWinsEvenInTheAirAndNeverCentersOnOtherPlayers() {
        val current = Camera(.4, .6, 3.0)
        val follow = display.copy(follow = true, followZoom = 4.5)
        val others = points + self(.55, .45).copy(kind = MarkerKind.PLAYER) + self(1.1, .3)
        assertEquals(current, camera(current, others, follow))
        assertEquals(Camera(.25, .7, 4.5), camera(current, others + self(.25, .7), follow, true, true))
        assertEquals(Camera(.05, .95, 10.0), camera(current, listOf(self(.0, 1.0)), follow.copy(followZoom = 11.0)))
        assertEquals(current, camera(current, points + self(.5, .5), follow, width = 0))
    }

    @Test fun flightUndoesOnlyAnExistingGroundFit() {
        val current = Camera(.4, .6, 3.0)
        assertEquals(current, camera(current, flying = true))
        assertEquals(current, camera(current, air = true))
        val fitted = camera(current)
        assertEquals(Camera(), camera(fitted, flying = true))
        assertEquals(Camera(), camera(camera(), air = true))
        val next = camera()
        assertEquals(next, camera(next, options = display.copy(autoZoom = false)))
        assertEquals(current, camera(current, air = true))
    }

    @Test fun edgePanIsMinimalAndNotUndoneByTheNextFrame() {
        val pan = display.copy(edgePan = true)
        val moved = camera(markers = points + self(.73, .5), options = pan)
        val viewport = MapViewport(1000, 1000, 1000, 1000, moved)
        near(850.0, viewport.x(.73))
        near(.5, moved.cv)
        assertEquals(moved, camera(moved, points + self(.6, .5), pan))
        assertEquals(moved, camera(moved, options = pan, width = 600))
        near(.5, camera(moved, points + self(.73, .5)).cu)
        view.reset()
        near(.5, camera(moved, options = pan).cu)
    }

    @Test fun rectangularViewportUsesTheShortSideMarginAndKeepsImageAspect() {
        val moved = camera(markers = points + self(.5, .73), options = display.copy(edgePan = true),
            width = 1200, height = 600)
        val viewport = MapViewport(1200, 600, 1000, 1000, moved)
        near(510.0, viewport.y(.73))
        near(viewport.x(.7) - viewport.x(.3), viewport.y(.7) - viewport.y(.3))
        near(.5, moved.cu)
    }
}
