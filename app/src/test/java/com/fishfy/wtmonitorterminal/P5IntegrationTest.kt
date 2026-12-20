package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.link.*
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.*
import org.junit.Assert.*
import org.junit.Test

class P5IntegrationTest {
    private val directory = PlayerDirectory()
    private val tracks = LinkTracks()
    private val bounds = WorldBounds(0.0, 0.0, 1000.0, 1000.0)
    private val defaults = InfoOptions()
    private val still = Vec3(0f, 0f, 0f)
    private val west = Vec3(-500f, 0f, 0f)
    private fun at(x: Int) = Vec3(x.toFloat(), 100f, 500f)
    private val me = Entity(0, 1, 1, false, 0, 0, at(100), 0, still, null, null, null,
        "SELF", "model-1", "exp_fighter")
    private val wing = me.copy(id = 2, slot = 1, name = "Wing", position = at(200))
    private val enemy = me.copy(id = 3, slot = 2, enemy = true, name = "enemy", position = at(600),
        velocity = west, reload = 8, protect = 1, superTime = 2f)
    private val ammo = Munition(0, 3, 1, at(500), west, "X")
    private val frame = Snapshot(1, 1u, 1, 1u, true, false, true, listOf(me, wing, enemy),
        listOf(wing), listOf(ammo), listOf(ammo))

    private fun observe(f: Snapshot, time: Long, options: InfoOptions = defaults, nick: String = "self",
                        stream: Long = 1, full: Boolean = true): List<MapMarker> {
        val accepted = requireNotNull(directory.accept(f, stream, time, nick, setOf("wing")))
        return tracks.observe(accepted, stream, time, bounds, full, LinkEffects(edgeArrows = true),
            directory, options = options)
    }

    @Test fun hiddenProjectilesKeepTheirOwnMotionAndDirectionEvenWhenBothHaveTheSameId() {
        val init = frame.copy(air = false, rockets = listOf(ammo.copy(position = at(300))),
            bombs = listOf(ammo.copy(position = at(700))))
        observe(init, 0)
        val hidden = init.copy(seq = 2, rockets = listOf(ammo.copy(position = at(400), velocity = Vec3(10f, 0f, 0f))),
            bombs = listOf(ammo.copy(position = at(600), velocity = Vec3(0f, 0f, -10f))))
        val hideBombs = defaults.copy(bombs = defaults.bombs.copy(draw = false))
        assertFalse(observe(hidden, 100, hideBombs).any { it.side == MarkerSide.AMMO })
        val vertical = ammo.copy(velocity = Vec3(0f, -480f, 0f))
        val next = init.copy(seq = 3, rockets = listOf(vertical), bombs = listOf(vertical))
        val (rocket, bomb) = observe(next, 200).filter { it.side == MarkerSide.AMMO }
        assertEquals(90f, rocket.angle!!, 0f)
        assertEquals(180f, bomb.angle!!, 0f)
        assertEquals(.4, rocket.from!!.u, 1e-6)
        assertEquals(.6, bomb.from!!.u, 1e-6)
        assertEquals(.45, rocket.positionAt(250).u, 1e-6)
        assertEquals(.55, bomb.positionAt(250).u, 1e-6)
        assertTrue(observe(next, 220, stream = 2).filter { it.side == MarkerSide.AMMO }
            .all { it.angle == null && it.from == null })
    }

    @Test fun noDirectionLeakToAnAnonymousObjectOrAfterAbsenceFallbackAndRollback() {
        val f = frame.copy(rockets = emptyList(), bombs = listOf(ammo, ammo.copy(id = 0)))
        val slow = f.copy(seq = 2, bombs = f.bombs.map { it.copy(velocity = still) })
        observe(f, 0)
        val pair = observe(slow, 100).filter { it.kind == MarkerKind.BOMB }
        assertEquals(270f, pair.first().angle!!, 0f)
        assertNull(pair.last().angle)
        observe(f.copy(seq = 3, bombs = emptyList()), 200)
        assertTrue(observe(slow.copy(seq = 4), 300).filter { it.kind == MarkerKind.BOMB }.all { it.angle == null })
        observe(f.copy(seq = 5), 400)
        assertTrue(observe(f.copy(seq = 6, fallback = true), 500).none { it.side == MarkerSide.AMMO })
        assertTrue(observe(slow.copy(seq = 7), 600).filter { it.kind == MarkerKind.BOMB }.all { it.angle == null })
        observe(f.copy(seq = 8), 700)
        assertTrue(observe(slow, 800).filter { it.kind == MarkerKind.BOMB }.all { it.angle == null })
    }

    @Test fun playerRocketAndBombShowTheSameClosureInNormalQuickAndCircleGroups() {
        val configured = defaults.copy(
            players = defaults.players.copy(normal = setOf(PlayerField.CLOSURE)),
            rockets = defaults.rockets.copy(fields = defaults.rockets.fields.copy(normal = setOf(AmmoField.CLOSURE))),
            bombs = defaults.bombs.copy(fields = defaults.bombs.fields.copy(normal = setOf(AmmoField.CLOSURE)))
        )
        val targets = observe(frame, 0, configured).filter { it.info != null }
        assertEquals(setOf(MarkerKind.PLAYER, MarkerKind.ROCKET, MarkerKind.BOMB), targets.map { it.kind }.toSet())
        for (marker in targets) {
            val info = requireNotNull(marker.info)
            assertEquals(listOf("C:+1800Km/h"), info.select(false, false).lines)
            assertEquals("C:+1800Km/h", info.select(true, false).lines.last())
            assertEquals("C:+1800Km/h", info.select(false, true).lines.last())
        }
    }

    @Test fun identityAndFilteringChangeImmediatelyWithoutResendingTheFrame() {
        val far = frame.copy(rockets = listOf(ammo.copy(position = at(30101))))
        val first = observe(far, 0)
        assertTrue(first.none { it.kind == MarkerKind.ROCKET })
        assertTrue(directory.setMark(3, true))
        val marked = observe(far, 1)
        assertEquals(MarkerKind.PLAYER, marked.single { it.squad }.kind)
        assertEquals(listOf("enemy", "D:500m"), marked.single { it.marked }.info!!.select(false, false).lines)
        val edited = observe(far, 2, nick = "Wing")
        assertTrue(edited.none { it.squad })
        assertEquals(listOf("enemy", "D:400m"), edited.single { it.marked }.info!!.select(false, false).lines)
        assertEquals("D:29.90km", edited.single { it.kind == MarkerKind.ROCKET }.info!!.select(false, false).lines.last())
        val partial = observe(far, 3, nick = "Wing", full = false)
        assertTrue(partial.none { it.marked || it.squad || it.side == MarkerSide.FRIEND || it.kind == MarkerKind.SELF })
        assertEquals("D:400m", partial.single { it.kind == MarkerKind.PLAYER }.info!!.select(false, false).lines.last())
        val missing = observe(far, 4, nick = "absent")
        assertTrue(missing.single { it.kind == MarkerKind.ROCKET }.info!!.select(true, false).lines
            .none { it.startsWith("D:") || it.startsWith("C:") })
    }

    @Test fun changedGroupsAreNotCachedAndStaleDecorationsWaitForANewSequence() {
        val f = frame.copy(players = listOf(me, enemy))
        val first = observe(f, 100)
        val changed = defaults.copy(players = FieldGroups(emptySet(), setOf(PlayerField.VEHICLE), setOf(PlayerField.HEADING)),
            rockets = defaults.rockets.copy(draw = false))
        val edited = observe(f, 120, changed)
        assertEquals(1, edited.count { it.side == MarkerSide.AMMO })
        val p = edited.single { it.side == MarkerSide.ENEMY }.info!!
        assertTrue(p.select(false, false).lines.isEmpty())
        assertEquals(listOf("model-1"), p.select(true, false).lines)
        assertEquals(90f, p.select(true, true).heading!!, 0f)
        assertEquals(3, first.count { it.info != null })
        val stale = tracks.tick(3100)
        assertEquals(edited.map { it.point }, stale.map { it.point })
        assertTrue(stale.all { !it.edge && it.info == null && it.label.isEmpty() })
        assertTrue(observe(f, 3200).all { !it.edge && it.info == null })
        val recovered = observe(f.copy(seq = 2), 3300)
        assertEquals(3, recovered.count { it.info != null })
        assertTrue(recovered.single { it.side == MarkerSide.ENEMY }.edge)
    }
}
