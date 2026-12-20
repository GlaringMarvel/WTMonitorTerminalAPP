package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.domain.*
import org.junit.Assert.*
import org.junit.Test

class MapViewportTest {
    private fun near(expected: Double, actual: Double) = assertEquals(expected, actual, 1e-9)

    @Test fun fitAndInverseUseTheSameLetterboxedImage() {
        val view = MapViewport(600, 600, 400, 200, Camera())
        near(1.5, view.scale)
        near(0.0, view.x(0.0))
        near(150.0, view.y(0.0))
        near(600.0, view.x(1.0))
        near(450.0, view.y(1.0))
        near(225.0, view.x(.375))
        near(337.5, view.y(.625))
        assertEquals(Uv(.375, .625), view.uv(225.0, 337.5))
        assertEquals(VisibleMap(0.0, 0.0, 1.0, 1.0), view.visible(null))
    }

    @Test fun pinchKeepsTheOldFocusUnderTheTranslatedCentroid() {
        fun view(camera: Camera) = MapViewport(800, 600, 800, 600, camera)
        val start = view(Camera())
        val anchor = start.uv(310.0, 220.0)
        val next = view(start.gesture(310.0, 220.0, 45.0, -15.0, 2.0))
        near(355.0, next.x(anchor.u))
        near(205.0, next.y(anchor.v))
        val dragged = view(next.gesture(355.0, 205.0, 20.0, 80.0, 1.0))
        near(375.0, dragged.x(anchor.u))
        near(285.0, dragged.y(anchor.v))
        assertEquals(Camera(), dragged.gesture(300.0, 200.0, 0.0, 0.0, .1))
    }

    @Test fun panAndZoomAreBoundedEvenAtTheEdges() {
        val view = MapViewport(600, 600, 400, 200, Camera())
        assertEquals(Camera(), view.gesture(300.0, 300.0, 250.0, 50.0, 1.0))
        assertEquals(Camera(.25, .5, 2.0), view.gesture(300.0, 300.0, 900.0, -900.0, 2.0))
        assertEquals(Camera(.96875, .0625, 16.0), view.gesture(300.0, 300.0, -9000.0, 9000.0, 99.0))
        assertEquals(Camera(), view.gesture(Double.NaN, 0.0, 0.0, 0.0, 2.0))
    }

    @Test fun rotationRecomputesFitWithoutLosingTheSavedCamera() {
        val saved = Camera(.3, .7, 2.0)
        val portrait = MapViewport(400, 800, 256, 256, saved)
        near(.3, portrait.camera.cu)
        near(.5, portrait.camera.cv)
        val landscape = MapViewport(800, 400, 256, 256, saved)
        near(.5, landscape.camera.cu)
        near(.7, landscape.camera.cv)
        assertEquals(saved, MapViewport(500, 500, 256, 256, saved).camera)
    }

    @Test fun gridOnlyClipsTheIntersectionWithTheVisibleImage() {
        val grid = MapGrid(-.5, .375, .625, 1.2, Uv(.125, .125), Uv(.125, .125))
        val view = MapViewport(600, 600, 600, 600, Camera(zoom = 2.0))
        assertEquals(VisibleMap(.25, .25, .75, .75), view.visible(null))
        assertEquals(VisibleMap(.25, .375, .625, .75), view.visible(grid))
        near(300.0, view.x(.5))
        near(300.0, view.y(.5))
        assertNull(view.visible(grid.copy(left = .8, right = .9)))
        assertNull(view.visible(grid.copy(top = Double.NaN)))
    }

    @Test fun offsetGridIsUniformlyFittedAndDefaultCameraUsesItsFullImageUvCenter() {
        val grid = MapGrid(.625, .125, .875, .625, Uv(.625, .125), Uv(.0625, .125))
        val view = MapViewport(600, 400, 800, 400, Camera(), grid)
        assertEquals(Camera(.75, .375), view.camera)
        near(2.0, view.scale)
        near(100.0, view.x(grid.left))
        near(500.0, view.x(grid.right))
        near(0.0, view.y(grid.top))
        near(400.0, view.y(grid.bottom))
        assertEquals(Uv(.75, .375), view.uv(300.0, 200.0))
        assertEquals(VisibleMap(grid.left, grid.top, grid.right, grid.bottom), view.visible())
        // Even a crop smaller than 1/16 of the full image gets its own fit at zoom 1.
        val tiny = grid.copy(left = .75, right = .765625, top = .25, bottom = .28125)
        val small = MapViewport(400, 400, 800, 400, Camera(), tiny)
        assertEquals(Camera(.7578125, .265625), small.camera)
        near(0.0, small.x(tiny.left))
        near(400.0, small.x(tiny.right))
        near(0.0, small.y(tiny.top))
        near(400.0, small.y(tiny.bottom))
    }

    @Test fun croppedPinchKeepsFocusAndPanCannotLeaveTheCropEmpty() {
        val grid = MapGrid(.625, .125, .875, .625, Uv(.625, .125), Uv(.0625, .125))
        fun view(camera: Camera) = MapViewport(600, 400, 800, 400, camera, grid)
        val start = view(Camera())
        val anchor = start.uv(300.0, 200.0)
        val zoomed = view(start.gesture(300.0, 200.0, 30.0, 10.0, 2.0))
        near(330.0, zoomed.x(anchor.u))
        near(210.0, zoomed.y(anchor.v))
        for (panX in listOf(-1e6, 1e6)) for (panY in listOf(-1e6, 1e6)) {
            val panned = view(zoomed.gesture(300.0, 200.0, panX, panY, 100.0))
            near(16.0, panned.camera.zoom)
            val visible = requireNotNull(panned.visible())
            assertTrue(visible.left >= grid.left && visible.right <= grid.right)
            assertTrue(visible.top >= grid.top && visible.bottom <= grid.bottom)
            assertTrue(panned.x(grid.left) <= 1e-9 && panned.x(grid.right) >= 600.0 - 1e-9)
            assertTrue(panned.y(grid.top) <= 1e-9 && panned.y(grid.bottom) >= 400.0 - 1e-9)
            assertEquals(start.camera, view(panned.gesture(300.0, 200.0, 0.0, 0.0, .001)).camera)
        }
    }

    @Test fun cropResizeConstrainsOnlyTheEffectiveCameraAndResetRefitsItsOffset() {
        val grid = MapGrid(.125, .25, .625, .75, Uv(.125, .25), Uv(.125, .125))
        val saved = Camera(.3, .6, 2.0)
        val portrait = MapViewport(400, 800, 800, 400, saved, grid)
        val landscape = MapViewport(800, 400, 800, 400, saved, grid)
        near(.5, portrait.camera.cv)
        near(saved.cu, portrait.camera.cu)
        near(saved.cv, landscape.camera.cv)
        assertEquals(saved, MapViewport(400, 200, 800, 400, saved, grid).camera)
        assertEquals(Camera(.375, .5), MapViewport(400, 800, 800, 400, Camera(), grid).camera)
        assertEquals(Camera(.375, .5), MapViewport(800, 400, 800, 400, Camera(), grid).camera)
    }

    @Test fun cropUsesOnlyTheImageIntersectionAndInvalidCropFallsBackToFullImage() {
        val grid = MapGrid(-.5, .25, .5, 1.25, Uv(-.5, .25), Uv(.125, .125))
        val clipped = MapViewport(400, 400, 800, 400, Camera(), grid)
        assertEquals(Camera(.25, .625), clipped.camera)
        assertEquals(VisibleMap(0.0, .25, .5, 1.0), clipped.visible())
        for (bad in listOf(grid.copy(left = Double.NaN), grid.copy(left = .75),
            grid.copy(top = 2.0), grid.copy(right = Double.POSITIVE_INFINITY))) {
            val view = MapViewport(400, 400, 800, 400, Camera(), bad)
            assertEquals(Camera(), view.camera)
            near(.5, view.scale)
            assertEquals(VisibleMap(0.0, 0.0, 1.0, 1.0), view.visible())
        }
    }

    @Test fun gridTicksRespectOriginViewportAndWorkLimits() {
        fun ticks(origin: Double, step: Double) = buildList {
            gridTicks(.25, .75, origin, step) { add(it) }
        }
        assertEquals(listOf(.25, .5, .75), ticks(1.5, .25))
        assertEquals(listOf(.375, .625), ticks(-.125, .25))
        assertTrue(ticks(Double.NaN, .25).isEmpty())
        for (step in listOf(0.0, -.1, Double.NaN, Double.POSITIVE_INFINITY, 1e-12)) {
            assertTrue(ticks(0.0, step).isEmpty())
        }
    }

    @Test fun edgeArrowsUseTheVisibleImageRectangleWithInsetAndNoLetterbox() {
        val view = MapViewport(600, 600, 400, 200, Camera())
        val right = requireNotNull(view.edgeArrow(Uv(2.0, .5), 12.0))
        near(588.0, right.x)
        near(300.0, right.y)
        near(90.0, right.angle.toDouble())
        val up = requireNotNull(view.edgeArrow(Uv(.5, -1.0), 12.0))
        near(300.0, up.x)
        near(162.0, up.y)
        assertNull(view.edgeArrow(Uv(.8, .9), 12.0))
        val zoom = MapViewport(600, 600, 400, 200, Camera(.25, .5, 3.0))
        val arrow = requireNotNull(zoom.edgeArrow(Uv(1.0, .1), 10.0))
        assertTrue(arrow.x in 10.0..590.0)
        assertTrue(arrow.y in 10.0..590.0)
        assertNull(zoom.edgeArrow(Uv(Double.NaN, 0.0), 10.0))
    }
}
