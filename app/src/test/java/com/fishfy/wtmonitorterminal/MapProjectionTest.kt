package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.game.*
import com.fishfy.wtmonitorterminal.data.maps.MapArea
import com.fishfy.wtmonitorterminal.data.maps.readMapIndex
import com.fishfy.wtmonitorterminal.domain.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MapProjectionTest {
    private fun near(expected: Double, actual: Double) = assertEquals(expected, actual, 1e-9)

    @Test fun indexKeepsExplicitPairScenesAndRejectsUnsafePaths() {
        val areas = readMapIndex("""{"version":1,"pairs":[{"label":"pair",
            "ground":{"scene":" g ","x_min":-100,"y_min":-50,"width":200,"height":100},
            "air":{"scene":"a","x_min":-200,"y_min":-100,"width":400,"height":200}}],"singles":[]}""")
        assertEquals("g", areas[0].scene)
        assertEquals("a", areas[0].pairedScene)
        assertEquals("g", areas[1].pairedScene)
        for (bad in listOf("../A", "a/b", "C:drive", "a\\b")) {
            val quoted = JSONObject.quote(bad)
            val json = """{"version":1,"pairs":[],"singles":[{"scene":$quoted,"side":"ground",
                "x_min":0,"y_min":0,"width":1,"height":1}]}"""
            assertThrows(IllegalArgumentException::class.java) { readMapIndex(json) }
        }
    }

    @Test fun mandatedFourCornersCenterAndAltitudeIndependence() {
        val bounds = WorldBounds(-100.0, -200.0, 400.0, 800.0)
        assertEquals(Uv(0.0, 0.0), bounds.project(-100.0, 600.0))
        assertEquals(Uv(1.0, 0.0), bounds.project(300.0, 600.0))
        assertEquals(Uv(0.0, 1.0), bounds.project(-100.0, -200.0))
        assertEquals(Uv(1.0, 1.0), bounds.project(300.0, -200.0))
        assertEquals(Uv(.5, .5), bounds.project(100.0, 200.0))
        assertFalse(bounds.project(301.0, 200.0).inside)
        val target = WorldBounds(-500.0, -1000.0, 2000.0, 4000.0)
        for (point in listOf(Uv(0.0, 0.0), Uv(.37, .65), Uv(1.0, 1.0), Uv(-.2, 1.3))) {
            val roundTrip = target.reproject(bounds.reproject(point, target), bounds)
            near(point.u, roundTrip.u)
            near(point.v, roundTrip.v)
        }
        val direction = bounds.direction(Uv(1.0, 1.0), WorldBounds(0.0, 0.0, 800.0, 800.0))
        near(1.0 / kotlin.math.sqrt(5.0), direction.u)
        near(2.0 / kotlin.math.sqrt(5.0), direction.v)
        assertFalse(WorldBounds(0.0, 0.0, 0.0, 1.0).project(0.0, 0.0).inside)
        assertFalse(WorldBounds(Double.NaN, 0.0, 1.0, 1.0).project(0.0, 0.0).inside)
    }

    @Test fun projectNegativeNonSquareBoundsAndRoundTrip() {
        val source = WorldBounds(-100.0, -50.0, 200.0, 100.0)
        val target = WorldBounds(-200.0, -100.0, 400.0, 200.0)
        val point = source.project(-50.0, -25.0)
        assertEquals(Uv(.25, .75), point)
        val projected = source.reproject(point, target)
        near(.375, projected.u)
        near(.625, projected.v)
        assertEquals(Uv(0.0, 1.0), source.project(-100.0, -50.0))
        assertEquals(Uv(1.0, 0.0), source.project(100.0, 50.0))
        assertFalse(source.project(101.0, 50.0).inside)
    }

    @Test fun geometryWithInvalidBoundsCannotCreateProjectionOrGrid() {
        val valid = Geometry(1, 1, Point(-100.0, -50.0), Point(100.0, 50.0),
            Point(-50.0, 25.0), Point(50.0, 50.0), Point(200.0, 100.0))
        val grid = valid.mapGrid()
        assertNotNull(grid)
        assertTrue(grid!!.left >= 0 && grid.right <= 1 && grid.top >= 0 && grid.bottom <= 1)
        assertNull(valid.copy(steps = Point(0.0, 0.0)).mapGrid())
        val target = MapArea("x", "x", false, -200.0, -100.0, 400.0, 200.0).bounds()
        val reprojectedGrid = valid.mapGrid(target)
        assertNotNull(reprojectedGrid)
        assertTrue(reprojectedGrid!!.left >= 0 && reprojectedGrid.right <= 1)
    }
}
