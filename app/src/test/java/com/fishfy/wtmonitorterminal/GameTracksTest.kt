package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.game.GameDeath
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.MapDisplay
import org.junit.Assert.*
import org.junit.Test

class GameTracksTest {
    private val tracks = GameTracks()
    private val display = MapDisplay(selfTrail = true, allyTrails = true, allyDeaths = true, shotDown = true)
    private val zone = MapMarker(Uv(.8, .8), MarkerKind.CAPTURE, MarkerSide.FRIEND)
    private fun player(x: Double) = MapMarker(Uv(x, .5), MarkerKind.SELF, MarkerSide.SELF)
    private fun friend(x: Double) = MapMarker(Uv(x, .5), MarkerKind.UNIT, MarkerSide.FRIEND, vehicle = VehicleGlyph.TANK)
    private fun plane(x: Double) = MapMarker(Uv(x, .6), MarkerKind.AIRCRAFT, MarkerSide.FRIEND)
    private fun death(name: String, at: Long) = GameDeath(name, at / 1000.0, at, name == "me")
    private fun update(
        at: Long?, vararg markers: MapMarker, events: List<GameDeath> = emptyList(),
        options: MapDisplay = display, flying: Boolean = false, ground: Boolean = true, now: Long = at ?: 0
    ) = tracks.update(markers.toList(), at, events, options, flying, ground, now)

    @Test fun onlyConsecutiveLiveFramesAdvanceTracksOrReportDisappearance() {
        assertTrue(update(100, player(.3), friend(.2)).isEmpty())
        assertTrue(update(100, zone, now = 400).isEmpty())
        assertTrue(update(500).isEmpty())
        assertTrue(update(600, zone).isEmpty())
        update(700, player(.32), friend(.21))
        assertTrue(update(2_701, zone).isEmpty())
        update(3_000, player(.34))
        assertTrue(update(null, zone, now = 3_100).isEmpty())
        assertTrue(update(3_200, player(.35)).isEmpty())
        assertTrue(update(3_300, zone, now = 5_301).isEmpty())
    }

    @Test fun selfJumpClearsPathButOnlyDeathProducesACrossAndRespawnStartsOver() {
        update(100, player(.2))
        val line = update(200, player(.22)).single()
        assertEquals(MapMarker(player(.2).point, MarkerKind.SEGMENT, MarkerSide.SELF, end = player(.22).point), line)
        assertTrue(update(300, player(.85)).isEmpty())
        update(400, player(.86))
        val lost = update(500, zone)
        assertEquals(2, lost.size)
        val cross = lost.single { it.kind == MarkerKind.CROSS }
        assertEquals(player(.86).point, cross.point)
        assertEquals(MarkerSide.SELF, cross.side)
        assertEquals(listOf(cross), update(600, player(.88), events = listOf(death("me", 500))))
        assertEquals(1, update(700, player(.89), flying = true, ground = false).size)
    }

    @Test fun hudOnAnUnchangedFrameIsConsumedOnlyOnceAndClearDoesNotReplayIt() {
        val hud = listOf(death("me", 200))
        update(100, player(.3))
        val cross = update(100, player(.3), events = hud, now = 200).single()
        assertEquals(MarkerKind.CROSS, cross.kind)
        assertEquals(listOf(cross), update(300, zone, events = hud))
        assertTrue(update(400, zone, events = hud, flying = true).isEmpty())
        tracks.clear(hud)
        assertTrue(update(200, player(.4), events = hud, now = 500).isEmpty())
        tracks.clear()
        assertEquals(1, update(200, player(.4), events = hud).size)
    }

    @Test fun hudAloneDoesNotFreezeAPlayerStillVisibleOnTheMap() {
        val hud = listOf(death("me", 200))
        update(100, player(.3))
        update(100, player(.3), events = hud, now = 200)
        val moving = update(300, player(.31), events = hud)
        assertEquals(1, moving.count { it.kind == MarkerKind.SEGMENT })
        assertEquals(1, moving.count { it.kind == MarkerKind.CROSS })
        assertEquals(1, update(400, zone, events = hud).count { it.kind == MarkerKind.CROSS })
        val respawned = update(500, player(.32))
        assertEquals(0, respawned.count { it.kind == MarkerKind.SEGMENT })
        assertEquals(1, respawned.count { it.kind == MarkerKind.CROSS })
    }

    @Test fun groundBattleAircraftPathsExpireEarlierThanOtherTrails() {
        update(100, player(.1), friend(.3), plane(.6), flying = true)
        val lines = update(200, player(.11), friend(.31), plane(.65), flying = true)
        assertEquals(3, lines.size)
        assertTrue(lines.all { it.kind == MarkerKind.SEGMENT })
        assertEquals(lines, update(null, now = 10_199))
        assertEquals(friend(.3).point, update(null, now = 10_200).single().point)
        assertTrue(update(null, now = 45_200).isEmpty())
        tracks.clear()
        update(100, player(.1), plane(.6), flying = true, ground = false)
        update(200, player(.11), plane(.65), flying = true, ground = false)
        assertEquals(2, update(null, now = 10_200).size)
        assertEquals(MarkerSide.SELF, update(null, now = 45_200).single().side)
    }

    @Test fun noLineAcrossModeChangesAndSelfHistoryIsBounded() {
        update(1, player(.4))
        assertTrue(update(2, player(.41), flying = true).isEmpty())
        assertTrue(update(3, player(.42)).isEmpty())
        repeat(1_505) { update(4L + it, player(.43 + (it % 2) * .01)) }
        assertEquals(1_499, update(null, now = 2_000).size)
    }

    @Test fun modeChangesPreserveExistingHistoryUntilEachSegmentExpires() {
        update(100, player(.3))
        val ground = update(200, player(.31)).single()
        assertEquals(listOf(ground), update(300, player(.32), flying = true))
        val mixed = update(400, player(.33), flying = true)
        assertEquals(2, mixed.size)
        assertEquals(mixed, update(500, player(.34)))
        assertEquals(listOf(ground), update(null, now = 10_400))
    }

    @Test fun ambiguousDistantOrDifferentTypesDoNotProduceAllyLines() {
        update(100, friend(.2), friend(.202), friend(.4), friend(.6), zone)
        assertTrue(update(200, friend(.201), friend(.44), friend(.61).copy(vehicle = VehicleGlyph.SPAA),
            zone.copy(point = Uv(.81, .8))).isEmpty())
        tracks.clear()
        update(300, friend(.5))
        assertTrue(update(400, friend(.499), friend(.501)).isEmpty())
        tracks.clear()
        update(500, friend(.2), friend(.5))
        val pairs = update(600, friend(.51), friend(.21))
        assertEquals(setOf(friend(.21).point, friend(.51).point), pairs.map { it.end }.toSet())
    }

    @Test fun headingUsesPreferredVectorThenNearestSameTypeMotionAndNeverRotatesIcon() {
        update(100, friend(.4), friend(.43).copy(vehicle = VehicleGlyph.SPAA))
        update(200, friend(.42))
        val moving = tracks.withHeading(friend(.42))
        assertEquals(90f, moving.heading!!, .001f)
        assertNull(moving.angle)
        assertEquals(0f, tracks.withHeading(friend(.42).copy(heading = 0f)).heading!!, 0f)
        assertNull(tracks.withHeading(friend(.42).copy(side = MarkerSide.ENEMY)).heading)
        assertNull(tracks.withHeading(friend(.6)).heading)
        update(200, friend(.42), now = 250)
        assertEquals(90f, tracks.withHeading(friend(.42)).heading!!, .001f)
        update(300, friend(.42))
        assertNull(tracks.withHeading(friend(.42)).heading)
        update(null, now = 400)
        assertNull(tracks.withHeading(friend(.43)).heading)
    }

    @Test fun deathNeedsCountDropForOneSecondAndOneUniqueFriendlyHudEvent() {
        val event = death("ally", 200)
        update(100, friend(.2), friend(.6))
        assertTrue(update(200, zone, events = listOf(event)).isEmpty())
        assertTrue(update(200, zone, events = listOf(event), now = 1_200).isEmpty())
        val cross = update(1_200, zone, events = listOf(event, event)).single()
        assertEquals(MarkerKind.CROSS, cross.kind)
        assertEquals(MarkerSide.FRIEND, cross.side)
        assertEquals(listOf(cross), update(1_300, zone, events = listOf(event)))
        assertEquals(2, update(1_400, zone, events = listOf(death("second", 250))).size)
        assertTrue(update(1_500, zone, flying = true).isEmpty())
    }

    @Test fun aMovingOrBrieflyMissingUnitIsNotDeadAndLongGapsCancelEvidence() {
        val hud = listOf(death("ally", 200))
        update(100, friend(.2))
        update(200, friend(.8), events = hud)
        assertTrue(update(1_300, friend(.8)).isEmpty())
        update(1_400, zone)
        update(1_900, friend(.1))
        assertTrue(update(2_400, friend(.1)).isEmpty())
        update(2_500, zone, events = listOf(death("other", 2_500)))
        assertTrue(update(4_501, zone).isEmpty())
    }

    @Test fun evidencePairsByOriginalTimeWithTwoSecondWindowAndFiveSecondExpiry() {
        update(100, friend(.2), friend(.6))
        update(200, friend(.6))
        update(1_100, zone)
        assertTrue(update(2_100, zone).isEmpty())
        val late = update(2_200, zone, events = listOf(death("ally", 1_000))).single()
        assertEquals(friend(.6).point, late.point)
        assertEquals(listOf(late), update(2_201, zone, events = listOf(death("far", 2_201))))
        update(4_000, zone)
        assertEquals(listOf(late), update(5_201, zone, events = listOf(death("expired", 1_000))))
    }

    @Test fun nearbyCrossesAreTransitiveAndExpireAsIndividualEvents() {
        update(100, friend(.20), friend(.22), friend(.24))
        update(200, zone, events = listOf(death("a", 200), death("b", 200), death("c", 200)))
        val combined = update(1_200, zone).single()
        assertEquals("3", combined.label)
        assertEquals(.22, combined.point.u, 1e-9)
        assertEquals("3", update(null, now = 100_000).single().label)
        assertTrue(update(null, now = 541_200).isEmpty())

        update(550_000, friend(.5))
        update(550_100, zone, events = listOf(death("d", 550_100)))
        update(551_100, zone)
        update(551_200, friend(.51))
        update(551_300, zone, events = listOf(death("e", 551_300)))
        assertEquals("2", update(552_300, zone).single().label)
        assertEquals(friend(.51).point, update(null, now = 642_300).single().point)
    }

    @Test fun disablingHistoryOrClearingItDoesNotReplayOldEvidence() {
        val off = display.copy(selfTrail = false, allyTrails = false, shotDown = false, allyDeaths = false)
        val events = listOf(death("me", 200), death("friend", 200))
        update(100, player(.3), friend(.4), options = off)
        assertTrue(update(200, player(.31), friend(.41), options = off, events = events).isEmpty())
        assertTrue(update(300, player(.32), events = events).isEmpty())
        assertTrue(update(1_300, player(.32), events = events).isEmpty())
        tracks.clear(events)
        update(1_400, friend(.4), events = events)
        update(1_500, zone, events = events)
        assertTrue(update(2_500, zone, events = events).isEmpty())
    }

    @Test fun overLimitFramesBreakAllyContinuityAndNeverInventCasualties() {
        update(100, friend(.2))
        val crowded = List(129) { friend(.3 + it * .001) }.toTypedArray()
        assertTrue(update(200, *crowded, events = listOf(death("ally", 200))).isEmpty())
        assertTrue(update(300, zone).isEmpty())
        assertTrue(update(1_300, zone).isEmpty())
        assertNull(tracks.withHeading(friend(.21)).heading)
    }
}
