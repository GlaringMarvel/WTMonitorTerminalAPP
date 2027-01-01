package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.link.Entity
import com.fishfy.wtmonitorterminal.data.link.Snapshot
import com.fishfy.wtmonitorterminal.data.link.Vec3
import com.fishfy.wtmonitorterminal.domain.PlayerDirectory
import org.junit.Assert.*
import org.junit.Test

class PlayerDirectoryTest {
    private val directory = PlayerDirectory()
    private val me = Entity(0, 1, 1, false, 0, 0, Vec3(100f, 0f, 200f),
        null, null, protect = null, superTime = null, name = "Pilot", vehicle = "tank-1", type = "exp_tank")
    private val ally = me.copy(id = 2, name = "Wing Man")
    private val enemy = ally.copy(id = 3, enemy = true)
    private val frame = Snapshot(10, 0uL, 1, 1uL, false, false, true,
        listOf(me, ally, enemy), listOf(ally.copy(id = 4)), emptyList(), emptyList())
    private val saved = setOf("  WING\u200B   MAN ", "Pilot")

    private fun accept(f: Snapshot?, at: Long = 100, stream: Long = 1, nick: String = "pilot") =
        directory.accept(f, stream, at, nick, saved)

    @Test fun onlyPlayersParticipateAndChangingIdentityDoesNotRefreshTheFrame() {
        accept(frame)
        assertEquals(listOf(1L, 2L, 3L), directory.rows.map { it.id })
        assertSame(me, directory.identity.me)
        assertTrue(directory.rows[0].mine && directory.rows[0].locked && !directory.rows[0].squad)
        assertEquals(listOf(false, true, false), directory.rows.map { it.squad })
        assertFalse(directory.setMark(1, true))
        assertFalse(directory.setMark(4, true))
        assertTrue(directory.setMark(2, true))
        assertTrue(directory.setMark(3, true))
        val same = accept(frame.copy(players = emptyList()), 500, nick = "Wing Man")
        assertSame(frame, same)
        assertSame(ally, directory.identity.me)
        assertFalse(directory.rows[1].marked || directory.rows[1].squad)
        assertTrue(directory.rows[2].marked)
        assertEquals(100L, directory.receivedAt)
        directory.accept(frame, 1, 700, "Pilot", emptySet())
        assertTrue(directory.rows[1].marked && !directory.rows[1].squad)
        directory.clearMarks()
        assertTrue(directory.rows.none { it.marked })
    }

    @Test fun deadOrAmbiguousSelfStaysLockedAndAnonymousRowsAreNotDropped() {
        val dead = me.copy(state = 255)
        val prefix = me.copy(id = 5, name = "[TAG] Pilot")
        val noId = ally.copy(id = 0)
        val unknown = me.copy(id = 8, name = null, vehicle = null, type = null)
        accept(frame.copy(players = listOf(dead, prefix, noId, unknown, ally)))
        assertSame(dead, directory.identity.me)
        assertTrue(directory.rows[0].dead && directory.rows[0].locked && !directory.rows[0].mine)
        assertFalse(directory.setMark(1, true))
        assertFalse(directory.setMark(0, true))
        assertEquals(listOf(0L, 2L), directory.rows.filter { it.squad }.map { it.id })
        assertEquals("", directory.rows[3].name)
        assertEquals("", directory.rows[3].vehicle)
        accept(frame.copy(seq = 11, players = listOf(me, me.copy(id = 2, name = " PILOT "))))
        assertNull(directory.identity.me)
        assertTrue(directory.rows.all { it.locked && !it.mine && !it.squad })
        accept(frame.copy(seq = 12, players = listOf(prefix)))
        assertTrue(directory.rows.single().mine)
    }

    @Test fun repeatsAndAbsenceOfReportsDoNotActLikeValidEmptyFrames() {
        accept(frame)
        directory.setMark(2, true)
        directory.setMark(3, true)
        val version = directory.version
        val rows = directory.rows
        assertSame(frame, accept(null, 3099))
        assertFalse(directory.stale)
        assertSame(rows, directory.rows)
        assertEquals(version, directory.version)
        accept(frame, 3100)
        assertTrue(directory.stale)
        assertTrue(directory.rows[1].marked)
        accept(frame.copy(seq = 11, players = listOf(ally.copy(state = 1))), 3200)
        assertTrue(directory.rows.single().marked && directory.rows.single().dead)
        assertFalse(directory.stale)
        accept(frame.copy(seq = 12), 3300)
        assertTrue(directory.rows[1].marked)
        assertFalse(directory.rows[2].marked)
        accept(frame.copy(seq = 13, players = emptyList()), 3400)
        assertTrue(directory.rows.isEmpty())
        accept(frame.copy(seq = 14), 3500)
        assertTrue(directory.rows.none { it.marked })
    }

    @Test fun everyHardBoundaryClearsMarksEvenWithMatchingSequenceAndIds() {
        accept(frame)
        directory.setMark(2, true)
        val epoch = directory.epoch
        val mode = frame.copy(mode = 2)
        val version = mode.copy(modeVersion = 2uL)
        val fallback = version.copy(fallback = true)
        assertSame(mode, accept(mode, 200))
        assertSame(version, accept(version, 300))
        assertSame(fallback, accept(fallback, 400))
        assertSame(fallback, accept(fallback, 500, stream = 2))
        assertEquals(500L, directory.receivedAt)
        assertEquals(epoch + 4, directory.epoch)
        assertFalse(directory.rows[1].marked)
        accept(frame.copy(seq = 1), 600, stream = 3)
        assertEquals(epoch + 5, directory.epoch)
        assertFalse(directory.rows[1].marked)
        directory.setMark(2, true)
        directory.boundary()
        assertNull(directory.frame)
        assertTrue(directory.rows.isEmpty())
        accept(frame, 700)
        assertFalse(directory.rows[1].marked)
        assertTrue(directory.rows[1].squad)
    }
}
