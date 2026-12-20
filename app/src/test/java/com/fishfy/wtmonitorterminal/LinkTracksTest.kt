package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.link.*
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.LinkEffects
import org.junit.Assert.*
import org.junit.Test

class LinkTracksTest {
    private val tracks = LinkTracks()
    private val directory = PlayerDirectory()
    private val box = WorldBounds(0.0, 0.0, 100.0, 200.0)
    private val on = LinkEffects(edgeArrows = true, ghosts = true, enemyCross = true, allyCross = true,
        enemySeconds = 6, allySeconds = 5, ghostSeconds = 5)
    private val zero = Vec3(0f, 0f, 0f)
    private fun pos(x: Int) = Vec3(x.toFloat(), 0f, 100f)
    private val enemy = Entity(1, 1, 1, true, 0, 0, pos(25), 0, null, null, null, null,
        "enemy", "tank-1", "exp_tank")
    private val ally = enemy.copy(id = 2, enemy = false, name = "wing")
    private val me = ally.copy(id = 3, name = "self", type = null)
    private val missing = enemy.copy(position = zero)
    private val dead = enemy.copy(state = 255, position = pos(50))
    // 场景测试使用能通过 P5 默认火箭弹筛选的样本。
    private val ammo = Munition(1, 1, 1, pos(50), Vec3(-500f, 0f, 0f), "test")

    private fun frame(seq: Long, vararg players: Entity) = Snapshot(seq, 0uL, 1, 1uL, false, false,
        true, players.toList(), emptyList(), emptyList(), emptyList())

    private fun show(f: Snapshot, time: Long, full: Boolean = true, opt: LinkEffects = on,
                     stream: Long = 0, nick: String = "self"): List<MapMarker> {
        val accepted = requireNotNull(directory.accept(f, stream, time, nick, setOf("wing")))
        return tracks.observe(accepted, stream, time, box, full, opt, directory)
    }

    @Test fun bothModesShareMapAndAmmoButOnlyFullModeUsesTheSameFramePlayerDirectory() {
        val f = frame(1, enemy, ally, me).copy(units = listOf(ally, enemy), rockets = listOf(ammo), bombs = listOf(ammo))
        show(f, 0)
        directory.setMark(1, true)
        directory.setMark(2, true)
        val full = show(f, 5)
        assertTrue(full.all { it.link })
        assertEquals(7, full.size)
        assertEquals(listOf(MarkerKind.PLAYER, MarkerKind.PLAYER), full.filter { it.marked }.map { it.kind })
        assertEquals(MarkerKind.PLAYER, full.single { it.squad }.kind)
        assertEquals(1, full.count { it.kind == MarkerKind.SELF })
        val partial = show(f, 10, full = false)
        assertEquals(listOf(MarkerKind.PLAYER, MarkerKind.UNIT, MarkerKind.ROCKET, MarkerKind.BOMB), partial.map { it.kind })
        assertTrue(partial.none { it.marked || it.squad })
        assertEquals(full, show(f, 15))
        val mismatch = tracks.observe(f.copy(), 0, 20, box, true, on, directory)
        assertTrue(mismatch.none { it.marked || it.squad || it.kind == MarkerKind.SELF })
        tracks.clearView()
        assertTrue(tracks.markers.isEmpty())
        assertTrue(directory.rows[1].marked)
        assertTrue(show(frame(2, dead, ally), 25).single().marked)
    }

    @Test fun invalidAliveEnemiesUseOnlyTheirOwnLastDrawablePointUntilRecoveryOrAbsence() {
        val noId = enemy.copy(id = 0)
        val unit = enemy.copy(position = pos(75))
        show(frame(1, enemy, ally, noId).copy(units = listOf(unit)), 0)
        directory.setMark(1, true)
        val f = frame(2, missing, ally.copy(position = zero), noId.copy(position = zero), missing.copy(id = 9))
            .copy(units = listOf(unit.copy(type = null, revision = 2)))
        val ghosts = show(f, 10)
        assertEquals(listOf(.25, .75), ghosts.map { it.point.u })
        assertTrue(ghosts.all { it.ghost && !it.edge && !it.marked && it.label.isEmpty() && it.from == null })
        assertEquals(.9625f, ghosts.first().ghostOpacity, .0001f)
        assertSame(ghosts, show(f, 20))
        assertSame(ghosts, tracks.tick(21))
        val recovered = show(frame(3, enemy.copy(position = pos(85))), 50).single()
        assertTrue(recovered.marked && !recovered.ghost && recovered.from == null)
        assertEquals(.85, show(frame(4, missing), 100).single().point.u, 0.0)
        assertTrue(show(frame(5), 110).isEmpty())
        assertTrue(show(frame(6, missing), 120).isEmpty())
        assertTrue(show(frame(7, enemy), 130).single().from == null)
        assertTrue(show(frame(8, missing.copy(enemy = false)), 140).isEmpty())
        assertTrue(show(frame(9, missing), 150).isEmpty())
    }

    @Test fun sameRevisionMayReuseOnlyGlyphMetadataAndOutsideIsNotLossOfData() {
        show(frame(1, enemy), 0)
        val noMeta = enemy.copy(type = null, name = null, vehicle = null)
        val reused = show(frame(2, noMeta), 10).single()
        assertTrue(!reused.ghost && reused.label.isEmpty() && reused.vehicle == VehicleGlyph.TANK)
        val outside = show(frame(3, enemy.copy(position = pos(150))), 20).single()
        assertTrue(outside.edge && !outside.ghost && !outside.point.inside)
        assertEquals(.25, show(frame(4, missing), 30).single().point.u, 0.0)
        assertTrue(show(frame(5, noMeta.copy(id = 2)), 40).isEmpty())
        show(frame(6, enemy.copy(position = pos(-50))), 50)
        assertTrue(show(frame(7, missing), 60).isEmpty())
    }

    @Test fun timedGhostExpiresOnceAndPersistentGhostFadesByFramesButEndsOnDeath() {
        show(frame(1, enemy), 0)
        show(frame(2, missing), 100)
        assertTrue(tracks.tick(5099).single().ghost)
        assertTrue(tracks.tick(5100).isEmpty())
        assertTrue(show(frame(3, missing), 5200).isEmpty())
        val hold = on.copy(persistentGhosts = true)
        show(frame(4, enemy), 5300, opt = hold)
        repeat(24) { i -> show(frame(5L + i, missing), 5400L + i, opt = hold) }
        assertEquals(.25f, tracks.tick(100_000).single().ghostOpacity, 0f)
        assertTrue(show(frame(29, dead), 100_001, opt = hold).isEmpty())
        show(frame(30, enemy), 100_002, opt = hold)
        val lost = frame(31, missing)
        show(lost, 100_003, opt = hold)
        assertTrue(show(lost, 100_004, opt = on).isEmpty())
        assertTrue(show(lost, 100_005, opt = hold).isEmpty())
    }

    @Test fun bothSidesDieOnceOnTheInclusiveTwoSecondBoundaryAndRespawnKeepsHistory() {
        show(frame(1, enemy, ally), 100)
        val killed = frame(2, dead, ally.copy(state = 1))
        val crosses = show(killed, 2100)
        assertEquals(listOf(MarkerSide.ENEMY, MarkerSide.FRIEND), crosses.map { it.side })
        assertTrue(crosses.all { it.kind == MarkerKind.CROSS && it.from == null })
        assertEquals(dead.position.x / 100.0, crosses.first().point.u, 0.0)
        assertEquals(crosses, show(killed.copy(seq = 3), 2200))
        val revived = show(frame(4, enemy, ally), 2300)
        assertEquals(2, revived.count { it.kind == MarkerKind.CROSS })
        assertTrue(revived.all { it.from == null })
        assertEquals(2, tracks.tick(7099).count { it.kind == MarkerKind.CROSS })
        assertEquals(MarkerSide.ENEMY, tracks.tick(7100).single { it.kind == MarkerKind.CROSS }.side)
        assertTrue(tracks.tick(8100).none { it.kind == MarkerKind.CROSS })
    }

    @Test fun noDeathWithoutAPreviousTypedLiveRowInSameFeedWithCompatibleOwnerAndVehicle() {
        assertTrue(show(frame(1, dead), 0).isEmpty())
        show(frame(2, enemy), 100)
        assertTrue(show(frame(3, dead), 2101).isEmpty())
        for ((before, after) in listOf(enemy to dead.copy(name = "other"), enemy to dead.copy(vehicle = "new"),
            enemy to dead.copy(enemy = false), enemy to dead.copy(position = pos(101)),
            enemy.copy(type = null) to dead, enemy.copy(id = 0) to dead.copy(id = 0))) {
            tracks.clearView()
            show(frame(4, before), 2200)
            assertTrue(show(frame(5, after), 2201).isEmpty())
        }
        show(frame(6, enemy), 2300)
        assertTrue(show(frame(7, dead), 2299).isEmpty())
    }

    @Test fun changingDisplayKeepsOnlyEnemyHistoryAndDisablingAnEffectCannotReplayIt() {
        val other = enemy.copy(id = 9, name = "other")
        show(frame(1, enemy, ally, other), 0)
        val deaths = frame(2, dead, ally.copy(state = 1), other.copy(position = zero))
        val all = show(deaths, 100)
        assertEquals(3, all.size)
        val retained = all.filter { it.side == MarkerSide.ENEMY }
        assertEquals(retained, show(deaths, 110, full = false))
        assertEquals(retained, show(deaths, 120))
        assertTrue(show(deaths, 130, opt = on.copy(ghosts = false, enemyCross = false)).isEmpty())
        assertTrue(show(deaths, 140).isEmpty())
        show(frame(3, enemy, other), 150)
        assertTrue(show(frame(4, dead, other.copy(position = zero)), 160, full = false).isEmpty())
    }

    @Test fun ownerDepartureClearsPlayerAndAssociatedVehicleCrossesWithoutInventingDeaths() {
        show(frame(1, enemy).copy(units = listOf(enemy)), 0)
        assertEquals(2, show(frame(2, dead).copy(units = listOf(dead)), 100).size)
        assertTrue(show(frame(3).copy(units = listOf(enemy)), 150).isEmpty())
        val returned = show(frame(4, enemy).copy(units = listOf(enemy)), 200)
        assertEquals(2, returned.size)
        assertTrue(returned.none { it.from != null || it.kind == MarkerKind.CROSS })
    }

    @Test fun streamModeVersionFallbackAndRollbackNeverBridgeEventsOrMotion() {
        val live = frame(9, enemy, ally).copy(units = listOf(enemy), rockets = listOf(ammo), bombs = listOf(ammo))
        show(live, 0)
        directory.setMark(2, true)
        val first = frame(10, missing, ally)
        assertTrue(show(first, 10).first().ghost)
        assertTrue(show(first, 20, stream = 1).none { it.ghost })
        val changed = live.copy(seq = 10, mode = 2)
        assertTrue(show(changed, 30, stream = 1).all { it.from == null })
        val version = frame(10, dead, ally).copy(mode = 2, modeVersion = 2uL)
        assertEquals(1, show(version, 40, stream = 1).size)
        val fallback = changed.copy(modeVersion = 2uL, fallback = true)
        assertEquals(2, show(fallback, 50, stream = 1).size)
        assertTrue(show(fallback.copy(seq = 11, players = listOf(missing, ally)), 60, stream = 1).single().marked)
        show(live.copy(seq = 12), 70)
        assertEquals(1, show(frame(13, dead), 80).count { it.kind == MarkerKind.CROSS })
        assertTrue(show(frame(1, dead), 90).isEmpty())
    }

    @Test fun earlyFramesBlendAllFourSectionsFromTheirOwnCurrentLocationsAndNeverBlendYaw() {
        fun moving(seq: Long, x: Int, yaw: Int, id: Long = 1) = frame(seq,
            me.copy(id = id, position = pos(x), slot = seq.toInt(), revision = seq, vehicle = "model-$seq", yaw = yaw))
            .copy(units = listOf(enemy.copy(id = id, position = pos(x + 10))),
                rockets = listOf(ammo.copy(id = id, position = pos(x + 20))),
                bombs = listOf(ammo.copy(id = id, position = pos(x + 30))))
        show(moving(1, 0, 0), 100)
        val next = show(moving(2, 50, 16384), 200)
        assertEquals(0f, next.first().angle!!, 0f)
        val current = moving(3, 150, 32768)
        val early = show(current, 250)
        assertEquals(270f, early.first().angle!!, 0f)
        assertEquals(4, early.size)
        early.forEachIndexed { i, marker ->
            assertEquals(.25 + i * .1, marker.from!!.u, 1e-9)
            assertEquals(next[i].positionAt(250), marker.positionAt(250))
            assertEquals(.875 + i * .1, marker.positionAt(300).u, 1e-9)
            assertEquals(marker.point, marker.positionAt(350))
            assertEquals(marker.point, marker.positionAt(8000))
        }
        assertSame(early, show(current, 275))
        assertEquals(early, show(current, 280, opt = on.copy(edgeArrows = false)).mapIndexed { i, m -> m.copy(edge = early[i].edge) })
        assertTrue(show(current, 290, full = false).all { it.from == null })
        show(moving(4, 5, 0, 0), 300)
        assertTrue(show(moving(5, 45, 0, 0), 320).all { it.from == null })
        show(moving(6, 50, 0), 350)
        show(frame(7), 370)
        assertTrue(show(moving(8, 0, 0), 400).all { it.from == null })
    }

    @Test fun staleFreezesLastPointAndHidesArrowsAndTextUntilANewAcceptedFrame() {
        val f = frame(1, enemy.copy(position = pos(200)), ally).copy(rockets = listOf(ammo))
        val live = show(f, 100)
        assertTrue(live.first().edge && live.first().label.isNotEmpty())
        assertTrue(live.drop(1).none { it.edge })
        assertSame(live, tracks.tick(3099))
        val stale = tracks.tick(3100)
        assertEquals(live.map { it.point }, stale.map { it.point })
        assertTrue(stale.all { !it.edge && it.label.isEmpty() })
        assertSame(stale, tracks.tick(3101, stale = false))
        assertTrue(show(f, 3200).none { it.edge })
        assertTrue(show(f.copy(seq = 2), 3300).first().edge)
        assertTrue(tracks.tick(3301, stale = true).none { it.edge })
        assertTrue(show(f.copy(seq = 2), 3302).none { it.edge })
    }
}
