package com.fishfy.wtmonitorterminal.domain

import com.fishfy.wtmonitorterminal.data.link.Entity
import com.fishfy.wtmonitorterminal.data.link.Munition
import com.fishfy.wtmonitorterminal.data.link.Vec3
import com.fishfy.wtmonitorterminal.settings.AmmoField
import com.fishfy.wtmonitorterminal.settings.AmmoOptions
import com.fishfy.wtmonitorterminal.settings.FieldGroups
import com.fishfy.wtmonitorterminal.settings.PlayerField
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/** Immutable per-frame values. A selected group is formatted once and reused by every redraw. */
internal class TargetInfo internal constructor(
    private val normal: Int,
    private val quick: Int,
    private val circle: Int,
    // internal val reload: ReloadTransition? = null,  // 布局 2 停用装填。
    private val build: (Int) -> InfoBlock
) {
    private val blocks = arrayOfNulls<InfoBlock>(3)
    // val animationEnd: Long get() = reload?.animationEnd ?: 0L

    fun select(quick: Boolean, inside: Boolean): InfoBlock {
        val index = if (inside) 2 else if (quick) 1 else 0
        blocks[index]?.let { return it }
        val mask = when (index) { 2 -> circle; 1 -> this.quick; else -> normal }
        // Equal groups share both the formatted text and the block instance.
        for (i in blocks.indices) {
            val other = when (i) { 2 -> circle; 1 -> this.quick; else -> normal }
            if (other == mask) blocks[i]?.let { blocks[index] = it; return it }
        }
        return (if (mask == 0) emptyInfo else build(mask)).also { blocks[index] = it }
    }
}

internal class InfoBlock internal constructor(
    val lines: List<String>,
    val heading: Float? = null,
    val gun: Vec3? = null,
    val shield: Boolean = false,
    val protectionTime: String? = null,
    // private val reload: ReloadTransition? = null
)

/* 布局 2 停用装填补间。
fun reloadAt(now: Long): Float? = reload?.at(now)
internal class ReloadTransition(val from: Float, val target: Float, val started: Long) {
    val animationEnd = if (from == target) 0L else started + 150L

    fun at(now: Long): Float {
        if (from == target || now >= animationEnd) return target
        if (now <= started) return from
        return from + (target - from) * ((now - started) / 150f)
    }
}
*/

private val emptyInfo = InfoBlock(emptyList())
private fun <T : Enum<T>> Set<T>.mask(): Int = fold(0) { bits, field -> bits or (1 shl field.ordinal) }
private fun Int.has(field: Enum<*>) = this and (1 shl field.ordinal) != 0

/** Protocol validity bits have already been applied to the nullable row fields. */
internal fun playerInfo(
    row: Entity, me: Entity?, air: Boolean, fields: FieldGroups<PlayerField>
): TargetInfo? {
    if (!row.enemy || row.state != 0 || !row.position.finite) return null
    val normal = fields.normal.mask()
    val quick = fields.quick.mask()
    val circle = fields.circle.mask()
    val mine = me?.takeIf { it.state == 0 && it.position.finite }
    val distance = mine?.let { distance(it.position, row.position) }
    val velocity = row.velocity?.takeIf { air && it.finite }
    val speed = velocity?.let(::magnitude)
    val rate = velocity?.let { closure(mine, row.position, it, distance) }
    /* 布局 2 停用装填，无需上一帧信息与时间。
    val union = normal or quick or circle
    val target = row.reload?.takeIf { it > 0 && union.has(PlayerField.RELOAD) }?.let { minOf(1.5f, it / 16f) }
    val reload = target?.let {
        val old = previous?.reload
        if (old != null && old.target == target) old
        else ReloadTransition(old?.at(now) ?: target, target, now)
    }
    */
    return TargetInfo(normal, quick, circle) { show ->
        val lines = buildList {
            if (show.has(PlayerField.PLAYER)) row.name?.singleLine(trim = false)?.let(::add)
            if (show.has(PlayerField.VEHICLE)) row.vehicle?.singleLine(trim = false)?.let(::add)
            if (show.has(PlayerField.DISTANCE) && distance != null) {
                add(distanceText(distance, roundFirst = true))
            }
            val altitude = if (show.has(PlayerField.ALTITUDE)) altitudeText(row.position.y) else null
            val speedText = if (show.has(PlayerField.SPEED) && speed != null) speedLabel(speed) else null
            when {
                altitude != null && speedText != null -> add("$altitude · $speedText")
                altitude != null -> add(altitude)
                speedText != null -> add(speedText)
            }
            if (show.has(PlayerField.CLOSURE) && rate != null) add(speedLabel(rate, closure = true))
        }
        InfoBlock(
            lines = lines,
            heading = if (show.has(PlayerField.HEADING)) row.yaw?.let { ((90.0 - it * 360.0 / 65536.0 + 360.0) % 360.0).toFloat() } else null,
            gun = row.gunDirection?.takeIf { !air && show.has(PlayerField.GUN_HEADING) },
            shield = show.has(PlayerField.PROTECTION) && (row.protect ?: 0) > 0,
            protectionTime = if (show.has(PlayerField.PROTECTION)) row.superTime?.takeIf { it.isFinite() && it > 0f }
                ?.let { fixed(it.toDouble(), 1) }?.takeIf { it != "0.0" }?.let { "${it}s" } else null,
            // reload = if (show.has(PlayerField.RELOAD)) reload else null
        )
    }
}

/** A null result hides the ammunition without changing the caller's identity or direction cache. */
internal fun ammoInfo(row: Munition, me: Entity?, air: Boolean, options: AmmoOptions,
                      force: Boolean = false, knownDistance: Double? = null): TargetInfo? {
    if (!force && !options.draw) return null
    val mine = me?.takeIf { it.state == 0 && it.position.finite }
    val distance = knownDistance ?: if (row.position.finite) mine?.let { distance(it.position, row.position) } else null
    val speed = row.velocity.takeIf { it.finite }?.let(::magnitude)
    val rate = if (air) closure(mine, row.position, row.velocity, distance) else null
    if (!force && (options.speedOn && speed != null && speed < options.minSpeed ||
        options.closureOn && rate != null && rate < options.minClosure ||
        options.distanceOn && distance != null && distance > options.maxDistanceKm * 1000.0)) return null
    return TargetInfo(options.fields.normal.mask(), options.fields.quick.mask(), options.fields.circle.mask()) { show ->
        InfoBlock(buildList {
            if (show.has(AmmoField.MODEL)) row.name?.singleLine(trim = true)?.let(::add)
            if (show.has(AmmoField.DISTANCE) && distance != null) {
                add(distanceText(distance, roundFirst = false))
            }
            if (show.has(AmmoField.ALTITUDE) && row.position.y.isFinite()) add(altitudeText(row.position.y))
            if (show.has(AmmoField.MACH) && speed != null && row.position.y.isFinite()) {
                val tenths = integer(speed / soundSpeed(row.position.y.toDouble()) * 10.0)
                add("${tenths / 10}.${tenths % 10}M")
            }
            if (show.has(AmmoField.CLOSURE) && rate != null) add(speedLabel(rate, closure = true))
        })
    }
}

internal fun ammoHeading(velocity: Vec3, previous: Float?): Float? {
    if (!velocity.finite || hypot(velocity.x.toDouble(), velocity.z.toDouble()) < 1.0) return previous
    return ((Math.toDegrees(atan2(velocity.x.toDouble(), velocity.z.toDouble())) + 360.0) % 360.0).toFloat()
}

private fun magnitude(v: Vec3) = hypot(hypot(v.x.toDouble(), v.y.toDouble()), v.z.toDouble())

internal fun distance(a: Vec3, b: Vec3) = hypot(hypot(b.x.toDouble() - a.x, b.y.toDouble() - a.y), b.z.toDouble() - a.z)

private fun closure(me: Entity?, position: Vec3, velocity: Vec3, distance: Double?): Double? {
    val own = me?.velocity ?: return null
    if (distance == null || distance == 0.0 || !own.finite || !velocity.finite || !position.finite) return null
    return ((position.x.toDouble() - me.position.x) * (own.x.toDouble() - velocity.x) +
        (position.y.toDouble() - me.position.y) * (own.y.toDouble() - velocity.y) +
        (position.z.toDouble() - me.position.z) * (own.z.toDouble() - velocity.z)) / distance
}

/** PC integer() uses round-half-away-from-zero for signed integer quantities. */
private fun integer(value: Double): Long = if (value < 0.0) -(abs(value) + 0.5).toLong() else (value + 0.5).toLong()

// Python's fixed-point formatting rounds the exact binary value, with ties to even.
private fun fixed(value: Double, decimals: Int) = BigDecimal(value).setScale(decimals, RoundingMode.HALF_EVEN).toPlainString()

// Players choose the unit after rounding to metres; ammunition uses the raw distance.
private fun distanceText(metres: Double, roundFirst: Boolean): String {
    val rounded = integer(metres)
    val value = if (roundFirst) rounded.toDouble() else metres
    return if (value < 1000.0) "D:${rounded}m" else "D:${fixed(value / 1000.0, 2)}km"
}

private fun altitudeText(metres: Float) = "H:${integer(metres.toDouble())}m"

// Only map labels use Km/h. Filtering and the Mach calculation still use raw m/s.
private fun speedLabel(metresPerSecond: Double, closure: Boolean = false): String {
    val kmh = integer(metresPerSecond * 3.6)
    val prefix = when {
        !closure -> "V:"
        kmh > 0 -> "C:+"
        else -> "C:"
    }
    return "$prefix${kmh}Km/h"
}

private val lineBreak = Regex("\\r\\n|[\\n\\r\\u000B\\u000C\\u001C-\\u001E\\u0085\\u2028\\u2029]")
private fun String.singleLine(trim: Boolean): String? {
    if (isBlank()) return null
    val text = if (trim) trim() else this
    val withoutLastBreak = text.replace(lineBreak, " ")
    // splitlines() does not create a final empty item for a terminal line break.
    return if (!trim && lineBreak.findAll(text).lastOrNull()?.range?.last == text.lastIndex)
        withoutLastBreak.dropLast(1) else withoutLastBreak
}

/** Same altitude layers and clamping as the PC sound_speed(), with height in metres. */
internal fun soundSpeed(height: Double): Double {
    val h = (height / 1000.0).coerceIn(0.0, 84.852)
    val temperature = when {
        h >= 71.0 -> 214.65 - 2.0 * (h - 71.0)
        h >= 51.0 -> 270.65 - 2.8 * (h - 51.0)
        h >= 47.0 -> 270.65
        h >= 32.0 -> 228.65 + 2.8 * (h - 32.0)
        h >= 20.0 -> 216.65 + (h - 20.0)
        h >= 11.0 -> 216.65
        else -> 288.15 - 6.5 * h
    }
    return sqrt(1.4 * 287.05287 * temperature)
}
