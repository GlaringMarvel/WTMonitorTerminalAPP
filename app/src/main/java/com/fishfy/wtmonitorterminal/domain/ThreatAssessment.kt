package com.fishfy.wtmonitorterminal.domain

import com.fishfy.wtmonitorterminal.data.link.*
import com.fishfy.wtmonitorterminal.settings.*
import kotlin.math.hypot

internal data class ThreatScene(
    val self: MapMarker?, val position: Uv, val aim: AimWarning, val missile: MissileWarning
) {
    fun anchor(time: Long, sample: FollowSample?): Uv =
        self?.positionAt(if (sample != null && sample.marker === self) sample.time else time) ?: position
}

internal enum class ThreatLevel { CONFIRMED, RELEASED, NEAR_Q, OUTER_Q, NONE }
internal enum class ThreatStroke { SOLID, DASHED, DOTTED }

internal data class RocketThreat(
    val level: ThreatLevel, val color: Int?, val stroke: ThreatStroke,
    val distance: Double, val deviation: Double?
) {
    val strong get() = level != ThreatLevel.NONE && level != ThreatLevel.OUTER_Q
}

internal data class GunAim(val offset: Double, val strength: Double, val alpha: Float)

// Indices refer to the original, unsorted snapshot. No display filter changes the count.
internal class ThreatAssessment(
    val me: Entity? = null, val lockCount: Int? = null,
    val rockets: List<RocketThreat> = emptyList(), val guns: List<GunAim?> = emptyList()
) {
    companion object { val UNAVAILABLE = ThreatAssessment() }
}

private const val RED = 0xFF4040
private const val ORANGE = 0xFF9E30
private const val YELLOW = 0xFFFF00
private const val CYAN = 0x00FFFF
private const val BLUE = 0x50A0FF

private fun gradient(a: Int, b: Int, x: Double, low: Double, high: Double): Int {
    val t = ((x - low) / (high - low)).coerceIn(0.0, 1.0)
    fun channel(shift: Int): Int {
        val start = a shr shift and 255
        val end = b shr shift and 255
        return (start + (end - start) * t + .5).toInt() shl shift
    }
    return channel(16) or channel(8) or channel(0)
}

internal fun missileThreat(row: Munition, me: Entity, ranges: ThreatRanges, validReference: Boolean = true): RocketThreat {
    val d = distance(me.position, row.position)
    val e = row.referencePoint?.takeIf { it.finite }?.let { distance(me.position, it) }
    val relation = if (validReference && row.id != 0L && row.targetEntityId == me.id) row.trackingFlags and 3 else 0
    val orange = ranges.orangeKm * 1000.0
    fun warm() = gradient(RED, ORANGE, d, ranges.redKm * 1000.0, orange)
    return when {
        relation == 1 -> RocketThreat(ThreatLevel.CONFIRMED, RED, ThreatStroke.SOLID, d, e)
        relation == 2 -> RocketThreat(ThreatLevel.RELEASED, warm(), ThreatStroke.SOLID, d, e)
        e != null && e <= ranges.near -> if (d <= orange)
            RocketThreat(ThreatLevel.NEAR_Q, warm(), ThreatStroke.SOLID, d, e)
        else RocketThreat(ThreatLevel.NEAR_Q, gradient(ORANGE, YELLOW, d, orange, ranges.yellowKm * 1000.0),
            ThreatStroke.DASHED, d, e)
        e != null && e <= ranges.outer -> {
            val color = if (e <= ranges.cyan) gradient(YELLOW, CYAN, e, ranges.near, ranges.cyan)
                else gradient(CYAN, BLUE, e, ranges.cyan, ranges.outer)
            RocketThreat(ThreatLevel.OUTER_Q, color, ThreatStroke.DOTTED, d, e)
        }
        else -> RocketThreat(ThreatLevel.NONE, null, ThreatStroke.SOLID, d, e)
    }
}

internal fun gunAim(enemy: Entity, me: Vec3, settings: AimWarning): GunAim? {
    val u = enemy.gunDirection ?: return null
    if (!enemy.enemy || enemy.id == 0L || enemy.state != 0 || enemy.flags and 32 == 0 ||
        !enemy.position.finite || !me.finite || !u.unitDirection()) return null
    val x = enemy.position.x.toDouble() - me.x
    val y = enemy.position.y.toDouble() - me.y
    val z = enemy.position.z.toDouble() - me.z
    // Forward check uses the original 3D ray, before the vertical tolerance transform.
    if (x * u.x + y * u.y + z * u.z >= 0.0) return null
    val ay = y / settings.vertical
    val bx = u.x.toDouble()
    val by = u.y / settings.vertical
    val bz = u.z.toDouble()
    val den = bx * bx + by * by + bz * bz
    if (!den.isFinite() || den <= 1e-18) return null
    val t = maxOf(0.0, -(x * bx + ay * by + z * bz) / den)
    val offset = hypot(hypot(x + t * bx, ay + t * by), z + t * bz)
    if (!offset.isFinite()) return null
    val strength = ((settings.radius - offset) / (settings.radius - settings.full)).coerceIn(0.0, 1.0)
    val alpha = (settings.minAlpha + (settings.maxAlpha - settings.minAlpha) * strength) / 100.0
    return GunAim(offset, strength, if (strength == 0.0) 0f else alpha.toFloat())
}

internal fun assessThreats(frame: Snapshot, me: Entity?, options: InfoOptions): ThreatAssessment {
    if (frame.version != VERSION_V4 || frame.fallback || me == null || me.enemy || me.state != 0 ||
        me.id == 0L || !me.position.finite || frame.players.none { it === me } ||
        frame.players.count { it.id == me.id } != 1 || frame.units.any { it.id == me.id })
        return ThreatAssessment.UNAVAILABLE
    val ranges = options.missileWarning.ranges(me.type)
    // A repeated projectile may only count once. Contradictory claims invalidate its ID relation, not Q.
    val seen = HashMap<Long, Munition>(frame.rockets.size)
    val conflicts = HashSet<Long>()
    for (r in frame.rockets) {
        val old = seen.put(r.id, r) ?: continue
        if (old.targetEntityId != r.targetEntityId || (old.trackingFlags xor r.trackingFlags) and 3 != 0)
            conflicts.add(r.id)
    }
    var count = 0
    val rockets = frame.rockets.map { row ->
        val result = missileThreat(row, me, ranges, row.id !in conflicts)
        if (result.level == ThreatLevel.CONFIRMED && seen.remove(row.id) != null) count++
        result
    }
    val guns = if (frame.air) emptyList() else frame.players.map { gunAim(it, me.position, options.aimWarning) }
    return ThreatAssessment(me, count, rockets, guns)
}
