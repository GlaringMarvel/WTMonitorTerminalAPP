package com.fishfy.wtmonitorterminal.domain

import com.fishfy.wtmonitorterminal.data.game.GameDeath
import com.fishfy.wtmonitorterminal.settings.MapDisplay
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

private const val FRAME_GAP = 2_000L
private const val HUD_TTL = 5_000L
private const val AIR_TRAIL = 10_000L
private const val DEATH_RADIUS = .025
private const val MAX_FRIENDS = 128
private const val MAX_CROSSES = 256

private fun Uv.distance(other: Uv) = hypot(u - other.u, v - other.v)
private fun MapMarker.sameType(other: MapMarker) = kind == other.kind && vehicle == other.vehicle
private fun GameDeath.key() = name to matchTime

private data class Match(val old: Int, val new: Int, val distance: Double)

/** Anonymous icons and HUD events both require nearest-first, one-to-one matching. */
private inline fun matches(before: Int, after: Int, distance: (Int, Int) -> Double): List<Match> {
    if (before == 0 || after == 0) return emptyList()
    val candidates = mutableListOf<Match>()
    for (i in 0 until before) for (j in 0 until after) {
        val d = distance(i, j)
        if (d.isFinite()) candidates += Match(i, j, d)
    }
    candidates.sortBy { it.distance }
    val usedOld = BooleanArray(before)
    val usedNew = BooleanArray(after)
    return buildList {
        for (match in candidates) {
            if (usedOld[match.old] || usedNew[match.new]) continue
            usedOld[match.old] = true
            usedNew[match.new] = true
            add(match)
        }
    }
}

/** History for one 8111 map only. Times are monotonic milliseconds, not HUD match seconds. */
internal class GameTracks {
    private data class Line(val marker: MapMarker, val until: Long)
    private data class Loss(val at: Long, val point: Uv)
    private data class Cross(val point: Uv, var until: Long)

    private var lastFrame: Long? = null
    private var self: Uv? = null
    private var lifeStarted = 0L
    private var dead = false
    private var selfMarked = false
    private var recording = false
    private var shortTrail = false
    private val selfLines = ArrayDeque<Line>()
    private val selfCrosses = ArrayDeque<MapMarker>()
    private var previous = emptyList<MapMarker>()
    private var friends = emptyList<MapMarker>()
    private var deathFriends = emptyList<MapMarker>()
    private val allyLines = ArrayDeque<Line>()
    private val pending = mutableMapOf<MarkerKind, ArrayDeque<Loss>>()
    private val losses = mutableListOf<Loss>()
    private val events = mutableListOf<GameDeath>()
    private val seen = mutableMapOf<Pair<String, Double>, Long>()
    private val allyCrosses = mutableListOf<Cross>()

    fun clear(deaths: List<GameDeath> = emptyList()) {
        disconnect()
        dead = false
        selfMarked = false
        selfLines.clear()
        selfCrosses.clear()
        allyLines.clear()
        allyCrosses.clear()
        seen.clear()
        // The live HUD window is delivered repeatedly, including immediately after pressing Clear.
        for (death in deaths) seen[death.key()] = death.at
    }

    private fun disconnect() {
        lastFrame = null
        self = null
        recording = false
        previous = emptyList()
        friends = emptyList()
        forgetEvidence()
    }

    private fun forgetEvidence() {
        deathFriends = emptyList()
        pending.clear()
        losses.clear()
        events.clear()
    }

    /** Pass only original projected game markers; a missing/stale frame is not an icon loss. */
    fun update(
        markers: List<MapMarker>, frameAt: Long?, deaths: List<GameDeath>, display: MapDisplay,
        airborne: Boolean, groundBattle: Boolean, now: Long
    ): List<MapMarker> {
        if (!display.selfTrail) recording = false
        if (!display.allyDeaths) forgetEvidence()
        if (frameAt == null || now - frameAt !in 0..FRAME_GAP || markers.isEmpty()) {
            disconnect()
        } else if (frameAt != lastFrame) {
            val last = lastFrame
            if (last != null && frameAt - last !in 1..FRAME_GAP) disconnect()
            val player = markers.firstOrNull { it.kind == MarkerKind.SELF && it.point.inside }?.point
            observeSelf(player, frameAt, groundBattle && airborne, display)
            observeFriends(markers, frameAt, groundBattle, display)
            lastFrame = frameAt
        }

        seen.entries.removeAll { now - it.value > HUD_TTL }
        for (death in deaths) {
            if (!death.matchTime.isFinite() || death.matchTime <= 0 || now - death.at !in 0..HUD_TTL ||
                seen.putIfAbsent(death.key(), death.at) != null || lastFrame == null) continue
            if (death.self) {
                if (display.shotDown && death.at >= lifeStarted) self?.let(::markSelf)
            } else if (display.allyDeaths && events.size < MAX_FRIENDS) events += death
        }
        allyCrosses.removeAll { it.until <= now }
        resolveDeaths(now)
        selfLines.removeAll { it.until <= now }
        allyLines.removeAll { it.until <= now }
        return buildList {
            if (display.allyTrails) allyLines.mapTo(this) { it.marker }
            if (display.selfTrail) selfLines.mapTo(this) { it.marker }
            if (!airborne && display.allyDeaths) addAll(groupCrosses())
            if (!airborne && display.shotDown) addAll(selfCrosses)
        }
    }

    private fun observeSelf(point: Uv?, at: Long, short: Boolean, display: MapDisplay) {
        val old = self
        if (point == null) {
            if (old != null) {
                if (display.shotDown) markSelf(old)
                dead = true
            }
        } else if (old == null || point.distance(old) > .08) {
            // A jump breaks the path, but is never itself a death event.
            if (dead || old != null) selfLines.clear()
            lifeStarted = at
            dead = false
            selfMarked = false
        } else if (display.selfTrail && recording && short == shortTrail && old != point && !dead) {
            val line = MapMarker(old, MarkerKind.SEGMENT, MarkerSide.SELF, end = point)
            selfLines.addLast(Line(line, if (short) at + AIR_TRAIL else Long.MAX_VALUE))
            if (selfLines.size > 1_499) selfLines.removeFirst()
        }
        self = point
        recording = display.selfTrail
        shortTrail = short
    }

    private fun markSelf(point: Uv) {
        if (selfMarked) return // HUD and disappearance may describe the same life, in either order.
        selfMarked = true
        selfCrosses.addLast(MapMarker(point, MarkerKind.CROSS, MarkerSide.SELF))
        if (selfCrosses.size > MAX_CROSSES) selfCrosses.removeFirst()
    }

    private fun observeFriends(markers: List<MapMarker>, at: Long, ground: Boolean, display: MapDisplay) {
        val current = markers.asSequence().filter {
            it.side == MarkerSide.FRIEND && it.point.inside && (it.kind == MarkerKind.UNIT ||
                it.kind == MarkerKind.AIRCRAFT || it.kind == MarkerKind.DOT)
        }.take(MAX_FRIENDS + 1).toList()
        // A truncated frame would both manufacture casualties and allow an unbounded pair search.
        if (current.size > MAX_FRIENDS) {
            previous = emptyList()
            friends = emptyList()
            forgetEvidence()
            return
        }
        previous = friends
        friends = current
        if (display.allyDeaths) observeLosses(at)
        if (!display.allyTrails) return
        val pairs = matches(previous.size, friends.size) { i, j ->
            val a = previous[i]
            val b = friends[j]
            val limit = if (a.kind == MarkerKind.AIRCRAFT) .08 else .02
            val d = a.point.distance(b.point)
            if (a.sameType(b) && d <= limit) d else Double.POSITIVE_INFINITY
        }
        for ((i, j, distance) in pairs) {
            if (distance == 0.0) continue
            val a = previous[i]
            val b = friends[j]
            // A plausible alternative at either end makes this path ambiguous. Never join units.
            val limit = distance + maxOf(.002, distance * .5)
            if (previous.indices.any { it != i && previous[it].sameType(b) &&
                    previous[it].point.distance(b.point) <= limit } ||
                friends.indices.any { it != j && friends[it].sameType(a) &&
                    friends[it].point.distance(a.point) <= limit }) continue
            val ttl = if (ground && b.kind == MarkerKind.AIRCRAFT) AIR_TRAIL else 45_000L
            val line = MapMarker(a.point, MarkerKind.SEGMENT, MarkerSide.FRIEND, end = b.point)
            allyLines.addLast(Line(line, at + ttl))
            if (allyLines.size > 8_192) allyLines.removeFirst()
        }
    }

    /** Keep the icon upright. The ring alone can fall back to the previous frame's tangent. */
    fun withHeading(marker: MapMarker): MapMarker {
        if (marker.heading != null || marker.side != MarkerSide.FRIEND || marker.kind != MarkerKind.UNIT) return marker
        val p = marker.point
        val old = previous.asSequence().filter { it.sameType(marker) }.minByOrNull { it.point.distance(p) }
            ?.point ?: return marker
        val distance = old.distance(p)
        if (distance <= 1e-6 || distance > .06) return marker
        val degrees = Math.toDegrees(atan2(p.u - old.u, old.v - p.v))
        return marker.copy(heading = ((degrees + 360) % 360).toFloat())
    }

    /** Locate a loss by count, not by a failed trail match. A new icon retracts the oldest claim. */
    private fun observeLosses(at: Long) {
        val before = deathFriends.groupBy { it.kind }
        val after = friends.groupBy { it.kind }
        for (kind in before.keys + after.keys + pending.keys) {
            val old = before[kind].orEmpty()
            val new = after[kind].orEmpty()
            val queue = pending.getOrPut(kind) { ArrayDeque() }
            if (old.size > new.size) {
                val retained = matches(old.size, new.size) { i, j -> old[i].point.distance(new[j].point) }
                    .mapTo(mutableSetOf()) { it.old }
                for (i in old.indices) if (i !in retained) queue.addLast(Loss(at, old[i].point))
            } else repeat(minOf(queue.size, new.size - old.size)) { queue.removeFirst() }
            while (queue.isNotEmpty() && at - queue.first().at >= 1_000L) {
                val loss = queue.removeFirst()
                if (losses.size < MAX_FRIENDS) losses += loss
            }
        }
        deathFriends = friends
    }

    private fun resolveDeaths(now: Long) {
        losses.removeAll { now - it.at > HUD_TTL }
        events.removeAll { now - it.at > HUD_TTL }
        val pairs = matches(losses.size, events.size) { i, j ->
            val dt = abs(losses[i].at - events[j].at)
            if (dt <= 2_000L) dt.toDouble() else Double.POSITIVE_INFINITY
        }
        if (pairs.isEmpty()) return
        val positions = pairs.map { losses[it.old].point }
        for (i in pairs.map { it.old }.sortedDescending()) losses.removeAt(i)
        for (j in pairs.map { it.new }.sortedDescending()) events.removeAt(j)
        for (cross in allyCrosses) if (positions.any { it.distance(cross.point) <= DEATH_RADIUS }) {
            cross.until = now + 90_000L
        }
        for (point in positions) allyCrosses += Cross(point, now + 540_000L)
        if (allyCrosses.size > MAX_CROSSES) allyCrosses.subList(0, allyCrosses.size - MAX_CROSSES).clear()
    }

    /** Connected components, not just points near the first member. */
    private fun groupCrosses(): List<MapMarker> = buildList {
        val remaining = allyCrosses.map { it.point }.toMutableList()
        while (remaining.isNotEmpty()) {
            val group = mutableListOf(remaining.removeAt(remaining.lastIndex))
            var i = 0
            while (i < group.size) {
                val point = group[i++]
                for (j in remaining.indices.reversed()) if (remaining[j].distance(point) <= DEATH_RADIUS) {
                    group += remaining.removeAt(j)
                }
            }
            val center = Uv(group.sumOf { it.u } / group.size, group.sumOf { it.v } / group.size)
            val label = if (group.size == 1) "" else group.size.toString()
            add(MapMarker(center, MarkerKind.CROSS, MarkerSide.FRIEND, label))
        }
    }
}
