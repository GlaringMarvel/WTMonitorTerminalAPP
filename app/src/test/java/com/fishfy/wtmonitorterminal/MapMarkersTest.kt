package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.fishfy.wtmonitorterminal.data.link.Entity
import com.fishfy.wtmonitorterminal.data.link.Munition
import com.fishfy.wtmonitorterminal.data.link.Snapshot
import com.fishfy.wtmonitorterminal.data.link.Vec3
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.ui.MapSymbols
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private val markerBounds = WorldBounds(-100.0, -200.0, 400.0, 800.0)

private fun markerEntity(
    id: Long = 1, name: String? = "enemy", enemy: Boolean = true, state: Int = 0,
    type: String? = "exp_tank", position: Vec3 = Vec3(100f, 20f, 200f), yaw: Int? = null
) = Entity(id.toInt(), id, 1, enemy, state, 0, position, yaw, null,
    null, null, null, name, "vehicle-$id", type)

private fun markerAmmo(id: Long = 1, position: Vec3 = Vec3(100f, 20f, 200f)) =
    Munition(id.toInt(), id, 1, position, Vec3(0f, 0f, 0f), "ammo-$id")

private fun markerSnapshot(
    players: List<Entity> = emptyList(), units: List<Entity> = emptyList(),
    rockets: List<Munition> = emptyList(), bombs: List<Munition> = emptyList(), fallback: Boolean = false
) = Snapshot(1, 0uL, 1, 1uL, false, fallback, true, players, units, rockets, bombs)

class MapMarkersTest {
    private fun json(vararg fields: Pair<String, Any?>) = JSONObject().apply {
        fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
    }

    private fun point(type: String, icon: String = "none", color: Any = "#174dff") =
        json("type" to type, "icon" to icon, "color" to color, "x" to .5, "y" to .5)

    private fun rows(vararg values: Any) = JSONArray().apply { values.forEach { put(it) } }
    private fun game(data: JSONArray, full: Boolean = false) =
        gameMarkers(data, markerBounds, markerBounds, false, full)
    private fun link(data: Snapshot, full: Boolean = true, nickname: String = "", stale: Boolean = false) =
        linkMarkers(data, markerBounds, nickname, full, stale)

    @Test fun gameModeRetainsFriendlyNeutralAndEnemyDynamicPoints() {
        val markers = game(rows(
            point("aircraft"),
            point("ground_model", "medium_tank", "#fa0c00"),
            point("unknown", "unknown", "#888888"),
            point("aircraft", "player", "#faC81E"),
            point("point_of_interest")
        ))
        assertEquals(5, markers.size)
        assertEquals(listOf(MarkerSide.FRIEND, MarkerSide.ENEMY, MarkerSide.NEUTRAL,
            MarkerSide.SELF, MarkerSide.ENEMY), markers.map { it.side })
        assertEquals(listOf(MarkerKind.AIRCRAFT, MarkerKind.UNIT, MarkerKind.DOT,
            MarkerKind.SELF, MarkerKind.FIRE_CONTROL), markers.map { it.kind })
        assertEquals(VehicleGlyph.TANK, markers[1].vehicle)
    }

    @Test fun fullModeHidesAllDynamicTypesAndKeepsStaticTypesFromEitherField() {
        val markers = game(rows(
            point("aircraft", "player"), point("ground_model", "medium_tank"),
            point("point_of_interest"), point("unknown", "point_of_interest"),
            point("unknown", "none"), point("ship"), point("aircraft"),
            point("respawn_base_tank"), point("unknown", "respawn_base_fighter"),
            point("capture_zone"), point("unknown", "capture_zone"),
            point("bombing_point"), point("unknown", "defending_point"),
            point("ground_model", "Light-Pillbox")
        ), full = true)
        assertEquals(listOf(MarkerKind.SPAWN, MarkerKind.SPAWN, MarkerKind.CAPTURE,
            MarkerKind.CAPTURE, MarkerKind.BOMBING, MarkerKind.DEFENDING, MarkerKind.PILLBOX), markers.map { it.kind })
        assertTrue(markers.take(2).all { it.label.isEmpty() })
        assertEquals(MarkerSide.ENEMY, markers[4].side)
        assertEquals(MarkerSide.FRIEND, markers[5].side)
    }

    @Test fun jointClassificationAndCaptureMetadataAreNormalized() {
        val capture = point("ground_model", " CAPTURE_ZONE ", "#FaC81E")
            .put("zone_id", 2).put("zone_label", "")
        val contested = point("capture_zone", color = "#174dff").put("blink", 1).put("zone_label", " B ")
        val markers = game(rows(capture, contested, point("GROUND_MODEL", " SPAA "),
            point("unknown", "Heavy_Pillbox"), point("RESPAWN_BASE_TANK")))
        assertEquals("C", markers[0].label)
        assertEquals(MarkerSide.FRIEND, markers[0].side)
        assertEquals("B", markers[1].label)
        assertEquals(MarkerSide.NEUTRAL, markers[1].side)
        assertEquals(MarkerSide.FRIEND, markers[1].zoneSweep)
        assertEquals(VehicleGlyph.SPAA, markers[2].vehicle)
        assertEquals(MarkerKind.PILLBOX, markers[3].kind)
        assertEquals(MarkerKind.SPAWN, markers[4].kind)
        assertTrue(markers[4].label.isEmpty())
    }

    @Test fun onlyBlinkingZonesSweepAndTheirTintNeverCountsAsOwnership() {
        for (full in listOf(false, true)) {
            val zone = point("unknown", "capture_zone", "#fa0c00").put("zone_id", 0)
            fun current() = game(rows(zone), full).single()
            val owned = current()
            assertEquals(MarkerSide.ENEMY, owned.side)
            assertNull(owned.zoneSweep)
            zone.put("blink", "1")
            assertEquals(owned.copy(side = MarkerSide.NEUTRAL, zoneSweep = MarkerSide.ENEMY), current())
            zone.put("color", "#fac81e")
            assertEquals(MarkerSide.FRIEND, current().zoneSweep)
            zone.put("color", "#ffffff").put("blink", -2)
            assertEquals(MarkerSide.NEUTRAL, current().zoneSweep)
            zone.put("color", "#174dff").put("blink", 0)
            assertEquals(owned.copy(side = MarkerSide.FRIEND), current())
            zone.put("blink", "NaN")
            assertNull(current().zoneSweep)
            assertNull(game(rows(point("respawn_base_tank").put("blink", 1)), full).single().zoneSweep)
        }
    }

    @Test fun colorsUseRgbValuesAndMalformedColorsCannotMasqueradeAsFriendsOrEnemies() {
        val markers = game(rows(
            point("unknown", color = " #FA0C00 "), point("unknown", color = "#174DFF"),
            point("unknown", color = "#39D921"), point("unknown", color = "#67d756"),
            point("unknown", color = "#faC81E"), point("unknown", color = "#17zzzz"),
            point("unknown", color = "#fa"), point("unknown", color = "#faaabb"),
            point("unknown", color = JSONArray("[250,12,0]")),
            point("unknown", color = "bad").put("color[]", JSONArray("[23,77,255]")),
            point("unknown", color = "bad").put("color[]", JSONArray("[23,-1,255]"))
        ))
        assertEquals(listOf(MarkerSide.ENEMY, MarkerSide.FRIEND, MarkerSide.FRIEND, MarkerSide.FRIEND,
            MarkerSide.SELF, MarkerSide.NEUTRAL, MarkerSide.NEUTRAL, MarkerSide.NEUTRAL,
            MarkerSide.ENEMY, MarkerSide.FRIEND, MarkerSide.NEUTRAL), markers.map { it.side })
    }

    @Test fun malformedPointRowsAreIsolatedAndNumericStringsAreAccepted() {
        val data = rows("broken", json("x" to "bad", "y" to .5), json("x" to .5),
            point("aircraft").put("x", JSONObject.NULL), point("aircraft").put("x", -1),
            point("aircraft").put("x", ".25").put("y", ".75"))
        val markers = game(data)
        assertEquals(1, markers.size)
        assertEquals(Uv(.25, .75), markers.single().point)
    }

    @Test fun pairedMapReprojectsPositionAndScalesDirectionBeforeConvertingAngle() {
        val source = WorldBounds(-100.0, -200.0, 400.0, 800.0)
        val target = WorldBounds(-300.0, 0.0, 800.0, 800.0)
        val data = rows(point("aircraft", "player").put("x", .25).put("y", .25)
            .put("dx", 1).put("dy", -1))
        val marker = gameMarkers(data, source, target, true, false).single()
        assertEquals(Uv(.375, .5), marker.point)
        assertEquals(26.565051, marker.angle!!.toDouble(), 1e-5)
        assertNotEquals(45f, marker.angle)
        val reverse = rows(point("aircraft", "player").put("x", marker.point.u).put("y", marker.point.v)
            .put("dx", .5).put("dy", -1))
        val back = gameMarkers(reverse, target, source, true, false).single()
        assertEquals(Uv(.25, .25), back.point)
        assertEquals(45f, back.angle!!, .0001f)
    }

    @Test fun gameHeadingKeepsUnknownDistinctFromLegitimateNorthAndGroundDoesNotRotate() {
        val markers = game(rows(
            point("aircraft", "player").put("dx", 0).put("dy", -1),
            point("aircraft"),
            point("ground_model", "medium_tank").put("dx", 1).put("dy", 0)
        ))
        assertEquals(0f, markers[0].angle!!, 0f)
        assertNull(markers[1].angle)
        assertNull(markers[2].angle)
    }

    @Test fun pairedMapDiscardsOnlyPointsOutsideTheTargetAfterProjection() {
        val source = WorldBounds(-100.0, -200.0, 400.0, 800.0)
        val target = WorldBounds(-300.0, -200.0, 800.0, 800.0)
        val markers = gameMarkers(rows(point("aircraft").put("x", -.25),
            point("aircraft").put("x", -2)), source, target, true, false)
        assertEquals(1, markers.size)
        assertEquals(Uv(.125, .5), markers.single().point)
    }

    @Test fun segmentsFollowPcRawUvAndAreAddedOnce() {
        val segment = json("type" to "airfield", "color" to "#174dff",
            "sx" to .2, "sy" to .3, "ex" to .8, "ey" to .7)
        val markers = game(rows(segment))
        assertEquals(1, markers.size)
        val marker = markers.single()
        assertEquals(MarkerKind.SEGMENT, marker.kind)
        assertEquals(Uv(.2, .3), marker.point)
        assertEquals(Uv(.8, .7), marker.end)
        assertEquals(MarkerSide.FRIEND, marker.side)
        assertEquals(markers, game(rows(segment), full = true))
    }

    @Test fun segmentsKeepAnOutsideToOutsideCrossingAndRejectNonIntersectingOrBrokenRows() {
        val markers = targetSegments(rows(
            json("sx" to -.5, "sy" to .5, "ex" to 1.5, "ey" to .5),
            json("sx" to -1, "sy" to .8, "ex" to .8, "ey" to -1),
            json("sx" to 2, "sy" to 2, "ex" to 3, "ey" to 3),
            json("sx" to .5, "sy" to .5, "ex" to .8),
            json("type" to "capture_zone", "sx" to .1, "sy" to .1, "ex" to .9, "ey" to .9),
            point("airfield").put("sx", .1).put("sy", .1).put("ex", .9).put("ey", .9)
        ), markerBounds, markerBounds)
        assertEquals(1, markers.size)
        assertEquals(Uv(-.5, .5), markers.single().point)
        assertEquals(Uv(1.5, .5), markers.single().end)
    }

    @Test fun segmentsNeverLeakAcrossMapsButTargetOwnedSegmentsCanBeUsed() {
        val data = rows(json("sx" to .1, "sy" to .2, "ex" to .9, "ey" to .8))
        val pair = markerBounds.copy(width = 800.0)
        assertTrue(targetSegments(data, markerBounds, pair, true).isEmpty())
        assertTrue(gameMarkers(data, markerBounds, pair, true, false).isEmpty())
        assertEquals(1, targetSegments(data, pair, pair).size)
        // 同图采用更新的边界时，端点仍为原图 UV，不额外要求两个世界矩形完全相等。
        assertEquals(Uv(.1, .2), targetSegments(data, markerBounds, pair).single().point)
    }

    @Test fun linkModeComplementsOnlyEnemiesAndFullModeShowsBothSides() {
        val data = markerSnapshot(
            players = listOf(markerEntity(1, "me", enemy = false), markerEntity(2)),
            units = listOf(markerEntity(3, enemy = false), markerEntity(4)),
            rockets = listOf(markerAmmo()), bombs = listOf(markerAmmo()))
        val gameMode = link(data, full = false, nickname = "me")
        assertEquals(listOf(MarkerSide.ENEMY, MarkerSide.ENEMY, MarkerSide.AMMO, MarkerSide.AMMO),
            gameMode.map { it.side })
        val fullMode = link(data, nickname = "me")
        assertEquals(listOf(MarkerSide.SELF, MarkerSide.ENEMY, MarkerSide.FRIEND, MarkerSide.ENEMY,
            MarkerSide.AMMO, MarkerSide.AMMO), fullMode.map { it.side })
        assertEquals(MarkerKind.SELF, fullMode.first().kind)
        assertEquals("", fullMode.first().label)
        assertEquals("", fullMode[2].label)
    }

    @Test fun ordinaryEntitiesNeedAnExactSupportedClassificationAndSelfMayLackIt() {
        val data = markerSnapshot(players = listOf(
            markerEntity(1, "me", enemy = false, type = null),
            markerEntity(2, type = null), markerEntity(3, type = ""),
            markerEntity(4, type = "tank"), markerEntity(5, type = "exp_spaa"),
            markerEntity(6, type = "exp_SPAA")),
            units = listOf(markerEntity(7, type = "unknown")))
        val markers = link(data, nickname = "me")
        assertEquals(2, markers.size)
        assertEquals(MarkerKind.SELF, markers[0].kind)
        assertEquals(VehicleGlyph.SPAA, markers[1].vehicle)
    }

    @Test fun allProtocolVehicleTypesHaveDistinctUsableClassifications() {
        val types = listOf("exp_SPAA", "exp_tank", "exp_heavy_tank", "exp_tank_destroyer",
            "exp_bomber", "exp_assault", "exp_fighter", "exp_helicopter")
        val markers = link(markerSnapshot(players = types.mapIndexed { i, type -> markerEntity(i + 1L, type = type) }))
        assertEquals(listOf(VehicleGlyph.SPAA, VehicleGlyph.TANK, VehicleGlyph.HEAVY_TANK,
            VehicleGlyph.DESTROYER, VehicleGlyph.BOMBER, VehicleGlyph.ASSAULT, VehicleGlyph.FIGHTER,
            VehicleGlyph.HELICOPTER), markers.map { it.vehicle })
    }

    @Test fun dirtyZeroRequiresAllThreeAxesBelowToleranceAndLegalZerosArePreserved() {
        val positions = listOf(Vec3(0f, 0f, 0f), Vec3(.009f, -.009f, .009f),
            Vec3(.01f, 0f, 0f), Vec3(0f, .01f, 0f), Vec3(0f, 0f, -.01f),
            Vec3(0f, 100f, 0f), Vec3(Float.NaN, 10f, 0f), Vec3(1f, Float.POSITIVE_INFINITY, 1f))
        val markers = link(markerSnapshot(players = positions.mapIndexed { i, position ->
            markerEntity(i + 1L, position = position)
        }))
        assertEquals(listOf("enemy", "enemy", "enemy", "enemy"), markers.map { it.label })
        assertEquals(4, markers.size)
        assertEquals(markerBounds.project(0.0, 0.0), markers.last().point)
        assertTrue(link(markerSnapshot(players = listOf(markerEntity(name = "me", enemy = false,
            type = null, position = Vec3(.009f, .009f, .009f)))), nickname = "me").isEmpty())
    }

    @Test fun nonzeroStatesAreAllDeadAndAnInitialDeadSelfCannotBeReplacedByASimilarName() {
        val data = markerSnapshot(players = listOf(
            markerEntity(1, "me", enemy = false, state = 1),
            markerEntity(2, "[TAG] me", enemy = false),
            markerEntity(3, state = 2), markerEntity(4, state = 255)),
            units = listOf(markerEntity(5, state = 3)))
        val markers = link(data, nickname = "me")
        assertEquals(1, markers.size)
        assertEquals(MarkerKind.PLAYER, markers.single().kind)
        assertEquals(MarkerSide.FRIEND, markers.single().side)
        assertTrue(markers.none { it.kind == MarkerKind.SELF })
    }

    @Test fun selfRequiresUniqueFriendlyPlayerFromThisFrameAndNeverComesFromUnits() {
        val me = markerEntity(1, "me", enemy = false, yaw = 16384)
        // 即使测试故意让两个段持有同一对象引用，独立载具段也不能成为本人。
        val markers = link(markerSnapshot(players = listOf(me, markerEntity(2, "me")),
            units = listOf(me)), nickname = "me")
        assertEquals(1, markers.count { it.kind == MarkerKind.SELF })
        assertEquals(MarkerKind.UNIT, markers.last().kind)
        val ambiguous = link(markerSnapshot(players = listOf(me, me.copy(id = 3, slot = 3))), nickname = "me")
        assertTrue(ambiguous.none { it.kind == MarkerKind.SELF })
        assertTrue(link(markerSnapshot(units = listOf(me)), nickname = "me").none { it.kind == MarkerKind.SELF })
        assertTrue(link(markerSnapshot(players = listOf(me)), nickname = "").none { it.kind == MarkerKind.SELF })
    }

    @Test fun yawRotatesSelfAndNamelessIndependentFightersButNeverOrdinaryVehicles() {
        val me = markerEntity(1, "me", enemy = false, yaw = 16384)
        val markers = link(markerSnapshot(players = listOf(me, markerEntity(2, yaw = 0),
            markerEntity(3, name = null, type = "exp_fighter", yaw = 32768)),
            units = listOf(markerEntity(4, name = null, type = "exp_fighter", yaw = 0),
                markerEntity(5, name = "pilot", type = "exp_fighter", yaw = 49152))), nickname = "me")
        assertEquals(0f, markers[0].angle!!, 0f)
        assertNull(markers[1].angle)
        assertEquals(VehicleGlyph.FIGHTER, markers[2].vehicle)
        assertNull(markers[2].angle)
        assertEquals(VehicleGlyph.DRONE, markers[3].vehicle)
        assertEquals(90f, markers[3].angle!!, 0f)
        assertEquals(VehicleGlyph.FIGHTER, markers[4].vehicle)
        assertNull(markers[4].angle)
        val unknown = link(markerSnapshot(players = listOf(me.copy(yaw = null))), nickname = "me").single()
        assertNull(unknown.angle)
        for ((yaw, expected) in listOf(0 to 90f, 16384 to 0f, 32768 to 270f, 49152 to 180f)) {
            val own = link(markerSnapshot(players = listOf(me.copy(yaw = yaw))), nickname = "me").single()
            assertEquals(expected, own.angle!!, 0f)
        }
    }

    @Test fun staleRetainsIconsButClearsAllTextAndFallbackUsesPlayersOnly() {
        val data = markerSnapshot(players = listOf(markerEntity()), units = listOf(markerEntity(2)),
            rockets = listOf(markerAmmo()), bombs = listOf(markerAmmo()))
        val fresh = link(data)
        val stale = link(data, stale = true)
        assertEquals(fresh.map { it.copy(label = "") }, stale)
        assertEquals(4, stale.size)
        assertEquals(1, link(data.copy(fallback = true)).size)
    }

    @Test fun ammoUsesYellowBaseSymbolsWithoutSpeedOrTextFilters() {
        val markers = link(markerSnapshot(rockets = listOf(markerAmmo(position = Vec3(0f, 0f, 0f))),
            bombs = listOf(markerAmmo())))
        assertEquals(listOf(MarkerKind.ROCKET, MarkerKind.BOMB), markers.map { it.kind })
        assertTrue(markers.all { it.side == MarkerSide.AMMO && it.label.isEmpty() && it.angle == null })
    }

    @Test fun onlyTargetInsidePointsAreDrawnAndVerticalHeightDoesNotMoveThem() {
        val positions = listOf(Vec3(-100f, 50f, 600f), Vec3(300f, -50f, -200f),
            Vec3(100f, 0f, 200f), Vec3(100f, 1000f, 200f), Vec3(301f, 50f, 200f))
        val markers = link(markerSnapshot(players = positions.mapIndexed { i, pos -> markerEntity(i + 1L, position = pos) }))
        assertEquals(listOf(Uv(0.0, 0.0), Uv(1.0, 1.0), Uv(.5, .5), Uv(.5, .5)), markers.map { it.point })
        val paired = markerBounds.copy(left = -300.0, width = 800.0)
        val entity = markerEntity(position = Vec3(0f, 100f, 200f))
        val before = link(markerSnapshot(players = listOf(entity))).single()
        val after = linkMarkers(markerSnapshot(players = listOf(entity)), paired, "", true, false).single()
        assertEquals(.25, before.point.u, 0.0)
        assertEquals(.375, after.point.u, 0.0)
    }

    @Test fun unreliableBoundsCannotProjectLinkOrCrossMapButSameSourceUvRemainsUsable() {
        val data = rows(point("aircraft"))
        for (bounds in listOf(markerBounds.copy(width = 0.0), markerBounds.copy(height = -1.0),
            markerBounds.copy(left = Double.NaN), markerBounds.copy(bottom = Double.POSITIVE_INFINITY))) {
            assertTrue(linkMarkers(markerSnapshot(players = listOf(markerEntity())), bounds, "", true, false).isEmpty())
            assertTrue(gameMarkers(data, bounds, markerBounds, true, false).isEmpty())
            assertTrue(gameMarkers(data, markerBounds, bounds, true, false).isEmpty())
            assertEquals(Uv(.5, .5), gameMarkers(data, bounds, bounds, false, false).single().point)
        }
    }

    @Test fun denseProtocolMaximumIs2880BaseMarkersAndInputDoesNotChange() {
        val data = markerSnapshot(
            players = List(64) { markerEntity(it + 1L, "player-$it") },
            units = List(768) { markerEntity(it + 1L) },
            rockets = List(1024) { markerAmmo(it + 1L) },
            bombs = List(1024) { markerAmmo(it + 1L) })
        val first = link(data)
        assertEquals(2880, first.size)
        assertEquals(64, first.count { it.kind == MarkerKind.PLAYER })
        assertEquals(768, first.count { it.kind == MarkerKind.UNIT })
        assertEquals(2048, first.count { it.side == MarkerSide.AMMO })
        repeat(4) { assertEquals(first, link(data)) }
        assertEquals(64, link(data.copy(fallback = true)).size)
        assertEquals("player-0", data.players.first().name)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31])
class MapMarkersDrawTest {
    private fun render(symbols: MapSymbols, markers: List<MapMarker>, density: Float = 1f,
        clipped: Boolean = false, outside: Boolean = false, fontScale: Float = 1f, now: Long = 0L): Bitmap {
        val image = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image.asImageBitmap())
        CanvasDrawScope().draw(Density(density, fontScale), LayoutDirection.Ltr, canvas, Size(256f, 256f)) {
            fun draw() = symbols.draw(this, markers, now = now) {
                if (outside) Offset(-1000f, -1000f) else Offset((it.u * 256).toFloat(), (it.v * 256).toFloat())
            }
            if (clipped) clipRect(0f, 0f, 96f, 96f) { draw() } else draw()
        }
        return image
    }

    @Test fun allCachedGlyphsRenderAndChangingDensityDoesNotReuseTheWrongTextSize() {
        val symbols = MapSymbols()
        val markers = VehicleGlyph.entries.mapIndexed { i, glyph ->
            MapMarker(Uv(.15 + i % 4 * .22, .15 + i / 4 * .22), MarkerKind.UNIT, MarkerSide.ENEMY,
                "test", angle = 90f, vehicle = glyph)
        } + MarkerKind.entries.filter { it != MarkerKind.UNIT }.map { kind ->
            MapMarker(Uv(.5, .5), kind, MarkerSide.FRIEND, "A", 45f, Uv(.9, .9))
        }
        val first = render(symbols, markers)
        assertTrue((0 until first.width).any { x -> (0 until first.height).any { first.getPixel(x, it) != Color.TRANSPARENT } })
        val larger = render(symbols, markers, density = 2f)
        assertFalse(first.sameAs(larger))
        assertTrue(first.sameAs(render(symbols, markers)))
    }

    @Test fun contestedSweepTurnsCounterclockwiseInsideTheDiamondWithoutFillingUp() {
        val symbols = MapSymbols()
        val point = MapMarker(Uv(.5, .5), MarkerKind.CAPTURE, MarkerSide.NEUTRAL, zoneSweep = MarkerSide.ENEMY)
        fun draw(at: Long, zone: MapMarker = point) = render(symbols, listOf(zone), density = 4f, now = at)
        val red = 0xFFFA0C00.toInt()
        val dark = 0xFF24303C.toInt()
        val centers = listOf(116 to 116, 116 to 140, 140 to 140, 140 to 116)
        for (i in centers.indices) {
            val frame = draw(i * 450L)
            for ((j, xy) in centers.withIndex()) {
                assertEquals(if (i == j) red else dark, frame.getPixel(xy.first, xy.second))
            }
            assertTrue(frame.sameAs(draw(1_800L + i * 450L)))
        }
        val start = draw(0L)
        assertEquals(dark, start.getPixel(105, 105)) // 内菱形之外、虚线框之内。
        assertEquals(Color.TRANSPARENT, start.getPixel(95, 95))
        assertEquals(0xFF174DFF.toInt(), draw(0L, point.copy(zoneSweep = MarkerSide.FRIEND)).getPixel(116, 116))
        assertEquals(0xFFD9E3EE.toInt(), draw(0L, point.copy(zoneSweep = MarkerSide.NEUTRAL)).getPixel(116, 116))
        val settled = point.copy(zoneSweep = null, side = MarkerSide.ENEMY, label = "A")
        assertTrue(draw(0L, settled).sameAs(draw(450L, settled)))
        val labeled = point.copy(label = "A")
        assertFalse(draw(0L, labeled).sameAs(draw(450L, labeled)))
        assertTrue(draw(0L, labeled).sameAs(draw(1_800L, labeled)))
    }

    @Test fun captureLettersStayCenteredInsideTheSymbolAtLargeFontScales() {
        val symbols = MapSymbols()
        val zone = MapMarker(Uv(.5, .5), MarkerKind.CAPTURE, MarkerSide.FRIEND)
        val blank = render(symbols, listOf(zone))
        for (scale in listOf(1f, 1.5f)) for (letter in listOf("A", "B", "C")) {
            val labeled = render(symbols, listOf(zone.copy(label = letter)), fontScale = scale)
            val changes = android.graphics.Rect()
            for (x in 0 until 256) for (y in 0 until 256) {
                if (labeled.getPixel(x, y) != blank.getPixel(x, y)) changes.union(x, y, x + 1, y + 1)
            }
            assertFalse(changes.isEmpty)
            assertEquals(128f, changes.exactCenterX(), 1.5f)
            assertEquals(128f, changes.exactCenterY(), 1.5f)
            assertTrue(android.graphics.Rect(120, 120, 136, 136).contains(changes))
        }
    }

    @Test fun ordinaryVehiclesIgnoreAnglesWhileSelfAndDroneRotate() {
        val symbols = MapSymbols()
        val tank = MapMarker(Uv(.5, .5), MarkerKind.UNIT, MarkerSide.ENEMY, vehicle = VehicleGlyph.TANK)
        assertTrue(render(symbols, listOf(tank)).sameAs(render(symbols, listOf(tank.copy(angle = 90f)))))
        val self = MapMarker(Uv(.5, .5), MarkerKind.SELF, MarkerSide.SELF)
        assertFalse(render(symbols, listOf(tank)).sameAs(render(symbols, listOf(self))))
        assertFalse(render(symbols, listOf(self)).sameAs(render(symbols, listOf(self.copy(angle = 90f)))))
        val drone = tank.copy(vehicle = VehicleGlyph.DRONE)
        assertFalse(render(symbols, listOf(drone)).sameAs(render(symbols, listOf(drone.copy(angle = 90f)))))
    }

    @Test fun denseOutsideTargetsAndClippedLabelsLeaveTheViewportUntouched() {
        val symbols = MapSymbols()
        val empty = render(symbols, emptyList())
        val dense = List(2880) { MapMarker(Uv(.5, .5), MarkerKind.PLAYER, MarkerSide.ENEMY,
            "dense-label-$it", vehicle = VehicleGlyph.FIGHTER) }
        assertTrue(empty.sameAs(render(symbols, dense, outside = true)))
        assertTrue(empty.sameAs(render(symbols, dense, clipped = true)))
        // 图标在右边裁切线旁，文字起点落在 clip 外时也不应画入其余画布。
        val edge = MapMarker(Uv(.35, .2), MarkerKind.PLAYER, MarkerSide.ENEMY, "long label")
        assertTrue(render(symbols, listOf(edge), clipped = true).sameAs(
            render(symbols, listOf(edge.copy(label = "")), clipped = true)))
    }
}
