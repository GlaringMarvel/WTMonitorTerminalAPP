package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.link.Entity
import com.fishfy.wtmonitorterminal.data.link.Snapshot
import com.fishfy.wtmonitorterminal.data.link.Vec3
import com.fishfy.wtmonitorterminal.domain.*
import org.junit.Assert.*
import org.junit.Test

internal val testWing = Entity(0, 7, 1, false, 0, 0, Vec3(0f, 0f, 0f),
    null, null, protect = null, superTime = null, name = "Wing Man", vehicle = "F-16A", type = "fighter")

internal fun rosterFrame(seq: Long, vararg players: Entity) = Snapshot(seq, 0uL, 1, 1uL,
    false, false, true, players.toList(), listOf(testWing.copy(id = 90, name = "Pilot")),
    emptyList(), emptyList())

class P5PlayersTest {
    private val directory = PlayerDirectory()
    private val wing = testWing
    private val rival = wing.copy(id = 8, slot = 1, enemy = true)
    private fun accept(frame: Snapshot?, nick: String = "", saved: Set<String> = emptySet()) {
        directory.accept(frame, 1, 100, nick, saved)
        assertEquals(directory.version, directory.changes.value)
    }

    @Test fun identityUsesPlayersOnlyAndKeepsDeadSelfDistinctFromAmbiguity() {
        val dead = wing.copy(state = 1, name = "Pi\u200Blot")
        val similar = wing.copy(id = 9, name = "[TAG] Pilot")
        val first = rosterFrame(1, dead, similar, rival.copy(name = "Pilot"))
        accept(first)
        assertEquals("未设置本人昵称", directory.identity.message)
        val old = directory.rows.first().target
        accept(first, " PILOT ")
        assertSame(dead, directory.identity.me)
        assertTrue(directory.rows.first().let { it.self && it.locked && it.dead && !it.mine })
        assertFalse(directory.setMark(old, true))
        assertNull(directory.squadAfter(old, true))
        assertTrue(directory.rows.drop(1).all { !it.locked && !it.self })
        accept(rosterFrame(2, similar), "Pilot")
        assertTrue(directory.rows.single().self)
        accept(rosterFrame(3, similar, similar.copy(id = 10)), "Pilot")
        assertEquals("昵称匹配存在歧义", directory.identity.message)
        assertTrue(directory.rows.none { it.locked || it.self })
        accept(rosterFrame(4, dead, dead.copy(id = 10)), "Pilot")
        assertTrue(directory.rows.all { it.locked && !it.self && !it.canMark && !it.canSquad })
        accept(rosterFrame(5, rival), "Pilot")
        assertEquals("当前未匹配到本人", directory.identity.message)
    }

    @Test fun zeroIdCanEditExactSquadNameButCannotMarkOrActAfterLeaving() {
        val zero = wing.copy(id = 0, name = "  WING\u200B  MAN ")
        val frame = rosterFrame(10, zero, wing, rival, wing.copy(id = 9, name = "[TAG] Wing Man"))
        accept(frame)
        val target = directory.rows.first().target
        assertFalse(directory.setMark(target, true))
        assertNull(directory.squadAfter(directory.rows[2].target, true))
        val squad = requireNotNull(directory.squadAfter(target, true))
        accept(frame, saved = squad + "Wing Man" + "Other")
        assertEquals(listOf(true, true, false, false), directory.rows.map { it.squad })
        assertEquals(setOf("Other"), directory.squadAfter(target, false))
        accept(rosterFrame(11, wing))
        accept(frame.copy(seq = 12))
        assertNull(directory.squadAfter(target, true))
    }

    @Test fun menuFollowsIdNotSlotAndCannotRebindAfterMissedIntermediateFrames() {
        accept(rosterFrame(10, wing, rival))
        val target = directory.rows.first().target
        accept(rosterFrame(11, rival.copy(slot = 0), wing.copy(slot = 1, vehicle = "F-5", state = 1)))
        assertTrue(directory.setMark(target, true))
        assertEquals(directory.version, directory.changes.value)
        assertTrue(directory.rows.last().marked)
        assertTrue(directory.setMark(rival.id, true))
        accept(rosterFrame(12, rival))
        accept(rosterFrame(13, wing, rival))
        assertEquals(listOf(false, true), directory.rows.map { it.marked })
        assertFalse(directory.setMark(target, true))
        assertNull(directory.squadAfter(target, true))
        val next = directory.rows.first().target
        accept(rosterFrame(14, wing.copy(name = "Replacement")))
        assertFalse(directory.setMark(next, true))
        assertNull(directory.squadAfter(next, true))
    }

    @Test fun resetAndRollbackInvalidateEvenIdenticalPlayersAndClearConfirmations() {
        accept(rosterFrame(20, wing))
        for (boundary in listOf(true, false)) {
            val epoch = directory.epoch
            val old = directory.rows.single().target
            assertTrue(directory.setMark(old, true))
            if (boundary) directory.boundary()
            accept(rosterFrame(if (boundary) 20 else 1, wing))
            assertFalse(directory.rows.single().marked)
            assertFalse(directory.setMark(old, true))
            assertNull(directory.squadAfter(old, true))
            assertTrue(directory.setMark(wing.id, true))
            assertFalse(directory.clearMarks(epoch))
            assertTrue(directory.clearMarks(directory.epoch))
            assertEquals(directory.version, directory.changes.value)
        }
    }

    @Test fun livePlayersComeFirstOnEachSideWithoutChangingTheFrameOrItsTargets() {
        val frame = rosterFrame(1,
            wing.copy(id = 9, state = 1), rival.copy(id = 6, state = 2),
            rival, wing, wing.copy(id = 5, state = 255), rival.copy(id = 3, state = 1),
            wing.copy(id = 4), rival.copy(id = 2))
        accept(frame)
        val rows = directory.rows
        val (enemies, allies) = rows.filterPlayers("f-16", false).partition { it.enemy }
        assertEquals(listOf(7L, 4L, 9L, 5L), allies.map { it.id })
        assertEquals(listOf(8L, 2L, 6L, 3L), enemies.map { it.id })
        assertEquals(listOf(8L, 7L, 4L, 2L), rows.filterPlayers("wing", true).map { it.id })
        assertEquals(frame.players.map { it.id }, directory.rows.map { it.id })
        assertSame(rows[0].target, allies[2].target)
        assertSame(rows[2].target, enemies[0].target)
    }

    @Test fun staleRowsAreReadOnlyAndSearchUsesModelNotIconClass() {
        val missing = wing.copy(id = 0, name = null, vehicle = null, state = 2)
        accept(rosterFrame(1, wing, missing))
        val target = directory.rows.first().target
        val rows = directory.rows
        assertEquals(2, rows.filterPlayers("", false).size)
        assertFalse(rows.last().canSquad)
        assertEquals(7L, rows.filterPlayers("  wIng  MAN", false).single().id)
        assertEquals(7L, rows.filterPlayers("f-16", false).single().id)
        assertEquals(7L, rows.filterPlayers("", true).single().id)
        assertTrue(rows.filterPlayers("fighter", false).isEmpty())
        val before = directory.changes.value
        accept(null)
        assertEquals(before, directory.changes.value)
        directory.tick(3100)
        assertEquals(before + 1, directory.changes.value)
        assertFalse(directory.setMark(target, true))
        assertNull(directory.squadAfter(target, true))
        accept(rosterFrame(2, wing))
        assertFalse(directory.setMark(target, true))
        assertTrue(directory.setMark(directory.rows.single().target, true))
    }
}
