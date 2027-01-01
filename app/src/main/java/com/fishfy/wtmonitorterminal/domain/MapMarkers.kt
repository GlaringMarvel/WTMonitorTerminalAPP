package com.fishfy.wtmonitorterminal.domain

import com.fishfy.wtmonitorterminal.data.link.Entity
import com.fishfy.wtmonitorterminal.data.link.Munition
import com.fishfy.wtmonitorterminal.data.link.Snapshot
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.atan2

internal enum class MarkerKind {
    DOT, PLAYER, SELF, UNIT, AIRCRAFT, FIRE_CONTROL, ROCKET, BOMB,
    SPAWN, CAPTURE, BOMBING, DEFENDING, PILLBOX, SEGMENT, CROSS
}
internal enum class MarkerSide { FRIEND, ENEMY, SELF, AMMO, NEUTRAL }
internal enum class VehicleGlyph {
    SPAA, LIGHT_TANK, TANK, HEAVY_TANK, DESTROYER, IFV,
    BOMBER, ASSAULT, FIGHTER, HELICOPTER, DRONE
}

internal data class MapMarker(
    val point: Uv,
    val kind: MarkerKind,
    val side: MarkerSide,
    val label: String = "",
    val angle: Float? = null,
    val end: Uv? = null,
    val vehicle: VehicleGlyph? = null,
    val link: Boolean = false,
    val marked: Boolean = false,
    val squad: Boolean = false,
    val ghost: Boolean = false,
    val edge: Boolean = false,
    val from: Uv? = null,
    val started: Long = 0L,
    val ghostOpacity: Float = 1f,
    val heading: Float? = null, // 8111 地面单位的方向环，不旋转图标
    val info: TargetInfo? = null,
    val missile: RocketThreat? = null,
    val aimAlpha: Float = 0f,
    val zoneSweep: MarkerSide? = null // 非空只表示争夺扇区的颜色，不表示归属。
) {
    fun positionAt(now: Long): Uv {
        val start = from ?: return point
        if (now <= started) return start
        val elapsed = now - started
        if (elapsed >= 100L) return point
        val t = elapsed / 100.0
        return Uv(start.u + (point.u - start.u) * t, start.v + (point.v - start.v) * t)
    }
}

private fun JSONObject.number(key: String): Double? = when (val value = opt(key)) {
    is Number -> value.toDouble().takeIf { it.isFinite() }
    is String -> value.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
    else -> null
}
private fun JSONObject.token(key: String) = (opt(key) as? String).orEmpty().trim().lowercase()
private fun String.compact() = replace("_", "").replace("-", "")
internal val WorldBounds.valid get() = left.isFinite() && bottom.isFinite() && width.isFinite() &&
    height.isFinite() && width > 0 && height > 0 && (left + width).isFinite() && (bottom + height).isFinite()

internal fun JSONObject.side(): MarkerSide {
    val color = token("color")
    val rgb = if (color.length == 7 && color[0] == '#' && color[1].isDigitOrHexLetter()) {
        color.substring(1).toIntOrNull(16)
    } else null
    val value = rgb ?: run {
        val channels = optJSONArray("color[]") ?: optJSONArray("color") ?: return MarkerSide.NEUTRAL
        var result = 0
        for (i in 0..2) {
            val channel = channels.optDouble(i, Double.NaN)
            if (channel !in 0.0..255.0 || channel % 1.0 != 0.0) return MarkerSide.NEUTRAL
            result = result * 256 + channel.toInt()
        }
        result
    }
    val r = value shr 16
    val g = (value shr 8) and 255
    val b = value and 255
    return when {
        value == 0x39d921 || value == 0x67d756 -> MarkerSide.FRIEND
        r > 150 && g < 80 && b < 80 -> MarkerSide.ENEMY
        b > 150 && r < 80 -> MarkerSide.FRIEND
        r > 200 && g > 150 && b < 80 -> MarkerSide.SELF
        else -> MarkerSide.NEUTRAL
    }
}

private fun Char.isDigitOrHexLetter() = this in '0'..'9' || this in 'a'..'f'

private fun targetKind(value: String): MarkerKind? = when (value.compact()) {
    "bombingpoint" -> MarkerKind.BOMBING
    "defendingpoint" -> MarkerKind.DEFENDING
    "pillbox", "lightpillbox", "heavypillbox" -> MarkerKind.PILLBOX
    else -> null
}

private fun groundGlyph(icon: String): VehicleGlyph? = when (icon.compact()) {
    "spaa", "sam", "airdefence" -> VehicleGlyph.SPAA
    "lighttank" -> VehicleGlyph.LIGHT_TANK
    "mediumtank" -> VehicleGlyph.TANK
    "heavytank" -> VehicleGlyph.HEAVY_TANK
    "tankdestroyer", "artillery" -> VehicleGlyph.DESTROYER
    "ifv" -> VehicleGlyph.IFV
    else -> null
}

private fun JSONObject.heading(source: WorldBounds, target: WorldBounds, crossMap: Boolean): Float? {
    val vector = Uv(number("dx") ?: 0.0, number("dy") ?: 0.0)
    val direction = if (crossMap) source.direction(vector, target) else vector
    if (direction.u == 0.0 && direction.v == 0.0) return null
    return ((Math.toDegrees(atan2(direction.u, -direction.v)) + 360.0) % 360.0).toFloat()
}

/** 8111 的 x/y 是原图 UV。完全数据链模式只放行明确的静态类别，未知点也视为动态单位。 */
internal fun gameMarkers(
    rows: JSONArray, source: WorldBounds, target: WorldBounds, crossMap: Boolean, full: Boolean
): List<MapMarker> = buildList {
    if (crossMap && (!source.valid || !target.valid)) return@buildList
    addAll(targetSegments(rows, source, target, crossMap))
    for (index in 0 until rows.length()) {
        val row = rows.optJSONObject(index) ?: continue
        val xy = Uv(row.number("x") ?: continue, row.number("y") ?: continue)
        val point = if (crossMap) source.reproject(xy, target) else xy
        if (!point.inside) continue
        val type = row.token("type")
        val icon = row.token("icon")
        val static = when {
            type == "capture_zone" || icon == "capture_zone" -> MarkerKind.CAPTURE
            type.startsWith("respawn_base") || icon.startsWith("respawn_base") -> MarkerKind.SPAWN
            type == "player" || icon == "player" -> null
            else -> targetKind(type) ?: targetKind(icon)
        }
        if (full && static == null) continue
        val kind = static ?: when {
            type == "player" || icon == "player" -> MarkerKind.SELF
            type == "point_of_interest" || icon == "point_of_interest" -> MarkerKind.FIRE_CONTROL
            type == "ground_model" -> MarkerKind.UNIT
            type == "aircraft" || icon == "aircraft" -> MarkerKind.AIRCRAFT
            else -> MarkerKind.DOT
        }
        val contested = kind == MarkerKind.CAPTURE && (row.number("blink") ?: 0.0) != 0.0
        val tint = when (kind) {
            MarkerKind.SELF -> MarkerSide.SELF
            MarkerKind.BOMBING, MarkerKind.FIRE_CONTROL -> MarkerSide.ENEMY
            MarkerKind.DEFENDING -> MarkerSide.FRIEND
            MarkerKind.CAPTURE -> row.side().let { if (it == MarkerSide.SELF) MarkerSide.FRIEND else it }
            else -> row.side()
        }
        val label = when (kind) {
            MarkerKind.CAPTURE -> (row.opt("zone_label") as? String).orEmpty().trim().ifBlank {
                row.optInt("zone_id", -1).takeIf { it in 0..25 }?.let { ('A' + it).toString() }.orEmpty()
            }
            else -> ""
        }
        val angle = when (kind) {
            MarkerKind.SELF, MarkerKind.AIRCRAFT -> row.heading(source, target, crossMap)
            else -> null
        }
        val glyph = if (kind == MarkerKind.UNIT) groundGlyph(icon) else null
        add(MapMarker(point, kind, if (contested) MarkerSide.NEUTRAL else tint, label, angle, vehicle = glyph,
            zoneSweep = if (contested) tint else null,
            heading = if (kind == MarkerKind.UNIT) row.heading(source, target, crossMap) else null))
    }
}

/** PC 的 _seg_points 直接将端点乘图像宽高，不是世界 X/Z。线段只属于原图，不能借给配对图。 */
internal fun targetSegments(
    rows: JSONArray, source: WorldBounds, target: WorldBounds, crossMap: Boolean = false
): List<MapMarker> {
    if (crossMap) return emptyList()
    return buildList {
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            if (!row.has("sx") || row.number("x") != null && row.number("y") != null) continue
            if (row.token("type") == "capture_zone" || row.token("icon") == "capture_zone") continue
            val start = Uv(row.number("sx") ?: continue, row.number("sy") ?: continue)
            val end = Uv(row.number("ex") ?: continue, row.number("ey") ?: continue)
            if (intersectsMap(start, end)) add(MapMarker(start, MarkerKind.SEGMENT, row.side(), end = end))
        }
    }
}

// 两端都在图外的跑道也可能穿过底图。检查两个轴的可见参数区间，实际裁切交给画布。
private fun intersectsMap(start: Uv, end: Uv): Boolean {
    if (start.inside || end.inside) return true
    var first = 0.0
    var last = 1.0
    fun overlaps(origin: Double, delta: Double): Boolean {
        if (delta == 0.0) return origin in 0.0..1.0
        if (!delta.isFinite()) return false
        val a = -origin / delta
        val b = (1.0 - origin) / delta
        first = maxOf(first, minOf(a, b))
        last = minOf(last, maxOf(a, b))
        return first <= last
    }
    return overlaps(start.u, end.u - start.u) && overlaps(start.v, end.v - start.v)
}

// 对齐 PC map_tracks.TYPES；只有独立载具段、无玩家昵称的 exp_fighter 才是无人机。
internal fun Entity.glyph(unit: Boolean): VehicleGlyph? = when (type) {
    "exp_SPAA" -> VehicleGlyph.SPAA
    "exp_tank" -> VehicleGlyph.TANK
    "exp_heavy_tank" -> VehicleGlyph.HEAVY_TANK
    "exp_tank_destroyer" -> VehicleGlyph.DESTROYER
    "exp_bomber" -> VehicleGlyph.BOMBER
    "exp_assault" -> VehicleGlyph.ASSAULT
    "exp_fighter" -> if (unit && name.isNullOrEmpty()) VehicleGlyph.DRONE else VehicleGlyph.FIGHTER
    "exp_helicopter" -> VehicleGlyph.HELICOPTER
    else -> null
}

internal val Entity.hasLivePosition: Boolean get() = state == 0 && position.finite &&
    (abs(position.x) >= .01f || abs(position.y) >= .01f || abs(position.z) >= .01f)

/** 实时图标与最后有效位置共用这一处数据判定；图外坐标留给画布算箭头。 */
internal fun Entity.linkMarker(
    point: Uv, kind: MarkerKind, info: PlayerRow? = null, own: Boolean = info?.mine == true,
    stale: Boolean = false, arrows: Boolean = false, raw: Entity = this
): MapMarker? {
    if (!hasLivePosition || !point.u.isFinite() || !point.v.isFinite()) return null
    val glyph = if (own) null else (glyph(kind == MarkerKind.UNIT) ?: return null)
    val angle = if (own || glyph == VehicleGlyph.DRONE) {
        yaw?.let { ((450.0 - it * 360.0 / 65536.0) % 360.0).toFloat() }
    } else null
    val side = if (own) MarkerSide.SELF else if (enemy) MarkerSide.ENEMY else MarkerSide.FRIEND
    val label = if (stale || !enemy) "" else raw.name.orEmpty().ifBlank { raw.vehicle.orEmpty() }
    return MapMarker(point, if (own) MarkerKind.SELF else kind, side, label, angle, vehicle = glyph,
        link = true, marked = info?.marked == true, squad = info?.squad == true, edge = arrows && enemy && !stale)
}

internal fun linkMarkers(
    snapshot: Snapshot, bounds: WorldBounds, nickname: String, full: Boolean, stale: Boolean
): List<MapMarker> {
    if (stale || !bounds.valid) return emptyList()
    val otherCount = if (snapshot.fallback) 0 else snapshot.units.size + snapshot.rockets.size + snapshot.bombs.size
    val output = ArrayList<MapMarker>(snapshot.players.size + otherCount)
    // 先在同帧完整友军玩家中判定唯一性，再检查生存，不能让另一名相似昵称的玩家顶替阵亡本人。
    val me = if (full) identify(snapshot.players, nickname).me else null
    fun entity(row: Entity, kind: MarkerKind) {
        if (!full && !row.enemy) return
        val pos = row.position
        val point = bounds.project(pos.x.toDouble(), pos.z.toDouble())
        if (!point.inside) return
        row.linkMarker(point, kind, own = kind == MarkerKind.PLAYER && row === me, stale = stale)?.let(output::add)
    }
    snapshot.players.forEach { entity(it, MarkerKind.PLAYER) }
    if (snapshot.fallback) return output
    snapshot.units.forEach { entity(it, MarkerKind.UNIT) }
    fun ammo(row: Munition, kind: MarkerKind) {
        val pos = row.position
        if (!pos.finite) return
        val point = bounds.project(pos.x.toDouble(), pos.z.toDouble())
        if (point.inside) output.add(MapMarker(point, kind, MarkerSide.AMMO, link = true))
    }
    snapshot.rockets.forEach { ammo(it, MarkerKind.ROCKET) }
    snapshot.bombs.forEach { ammo(it, MarkerKind.BOMB) }
    return output
}
