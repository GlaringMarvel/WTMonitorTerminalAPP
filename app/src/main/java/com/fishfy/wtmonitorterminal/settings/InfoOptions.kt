package com.fishfy.wtmonitorterminal.settings

import org.json.JSONArray
import org.json.JSONObject

enum class PlayerField(val caption: String) {
    PLAYER("玩家 ID"), VEHICLE("载具型号"), DISTANCE("与本人距离"), ALTITUDE("高度"),
    HEADING("载具朝向"), RELOAD("装填时间"), PROTECTION("无敌保护"), SPEED("速度"), CLOSURE("接近率")
}

enum class AmmoField(val caption: String) {
    MODEL("型号"), DISTANCE("距离"), ALTITUDE("高度"), MACH("马赫速度"), CLOSURE("接近率")
}

enum class QuickPriority(val caption: String) {
    MAP("地图优先"), BALANCED("均衡"), QUICK("快捷优先")
}

data class FieldGroups<T>(val normal: Set<T>, val quick: Set<T>, val circle: Set<T>)

data class AmmoOptions(
    val draw: Boolean = true,
    val speedOn: Boolean = true,
    val closureOn: Boolean = true,
    val distanceOn: Boolean = true,
    val minSpeed: Int = 480,
    val minClosure: Int = 340,
    val maxDistanceKm: Double = 30.0,
    val fields: FieldGroups<AmmoField> = FieldGroups(
        setOf(AmmoField.MODEL, AmmoField.DISTANCE), AmmoField.entries.toSet(), AmmoField.entries.toSet()
    ),
    val iconSize: Int = DEFAULT_ICON_SIZE
) {
    companion object {
        const val DEFAULT_ICON_SIZE = 18
        val ICON_SIZE_RANGE = VEHICLE_SIZE_RANGE
        val SPEED_RANGE = 0..5000
        val CLOSURE_RANGE = -5000..5000
        val DISTANCE_KM_RANGE = 0.1..500.0
    }

    fun normalized() = copy(
        iconSize = iconSize.takeIf { it in ICON_SIZE_RANGE } ?: DEFAULT_ICON_SIZE,
        minSpeed = minSpeed.takeIf { it in SPEED_RANGE } ?: 480,
        minClosure = minClosure.takeIf { it in CLOSURE_RANGE } ?: 340,
        maxDistanceKm = maxDistanceKm.takeIf { it.isFinite() && it in DISTANCE_KM_RANGE } ?: 30.0
    )
}

/** Only preferences are portable. The current press, toggle state and circle center are not. */
data class InfoOptions(
    val players: FieldGroups<PlayerField> = FieldGroups(
        setOf(PlayerField.PLAYER, PlayerField.DISTANCE), PlayerField.entries.toSet(), PlayerField.entries.toSet()
    ),
    val rockets: AmmoOptions = AmmoOptions(),
    val bombs: AmmoOptions = AmmoOptions(speedOn = false, closureOn = false, distanceOn = false),
    val circleEnabled: Boolean = false,
    val radiusPercent: Int = 15,
    val hold: Boolean = false,
    val priority: QuickPriority = QuickPriority.BALANCED,
    val collapsed: Boolean = false
) {
    companion object {
        val RADIUS_RANGE = 5..50
    }

    fun normalized() = copy(
        rockets = rockets.normalized(),
        bombs = bombs.normalized(),
        radiusPercent = radiusPercent.takeIf { it in RADIUS_RANGE } ?: 15
    )
}

internal fun InfoOptions.toJson() = JSONObject().apply {
    put("players", players.toJson())
    put("rockets", rockets.toJson())
    put("bombs", bombs.toJson())
    put("circle_enabled", circleEnabled)
    put("radius_percent", radiusPercent)
    put("hold", hold)
    put("priority", priority.name)
    put("collapsed", collapsed)
}

private fun AmmoOptions.toJson() = JSONObject().apply {
    put("draw", draw)
    put("icon_size", iconSize)
    put("speed_on", speedOn)
    put("closure_on", closureOn)
    put("distance_on", distanceOn)
    put("min_speed", minSpeed)
    put("min_closure", minClosure)
    put("max_distance_km", maxDistanceKm)
    put("fields", fields.toJson())
}

private fun <T : Enum<T>> FieldGroups<T>.toJson() = JSONObject().apply {
    put("normal", JSONArray(normal.map { it.name }))
    put("quick", JSONArray(quick.map { it.name }))
    put("circle", JSONArray(circle.map { it.name }))
}

internal fun readInfoOptions(json: JSONObject?): InfoOptions {
    val defaults = InfoOptions()
    if (json == null) return defaults
    return InfoOptions(
        players = json.readGroups("players", defaults.players, PlayerField.entries),
        rockets = json.readAmmo("rockets", defaults.rockets),
        bombs = json.readAmmo("bombs", defaults.bombs),
        circleEnabled = json.booleanOr("circle_enabled", defaults.circleEnabled),
        radiusPercent = json.intOr("radius_percent", defaults.radiusPercent),
        hold = json.booleanOr("hold", defaults.hold),
        priority = QuickPriority.entries.firstOrNull { it.name == json.opt("priority") } ?: defaults.priority,
        collapsed = json.booleanOr("collapsed", defaults.collapsed)
    ).normalized()
}

private fun JSONObject.readAmmo(key: String, defaults: AmmoOptions): AmmoOptions {
    val ammo = optJSONObject(key) ?: return defaults
    return AmmoOptions(
        draw = ammo.booleanOr("draw", defaults.draw),
        iconSize = ammo.opt("icon_size") as? Int ?: defaults.iconSize,
        speedOn = ammo.booleanOr("speed_on", defaults.speedOn),
        closureOn = ammo.booleanOr("closure_on", defaults.closureOn),
        distanceOn = ammo.booleanOr("distance_on", defaults.distanceOn),
        minSpeed = ammo.intOr("min_speed", defaults.minSpeed),
        minClosure = ammo.intOr("min_closure", defaults.minClosure),
        maxDistanceKm = ammo.doubleOr("max_distance_km", defaults.maxDistanceKm),
        fields = ammo.readGroups("fields", defaults.fields, AmmoField.entries)
    )
}

private fun <T : Enum<T>> JSONObject.readGroups(
    key: String, defaults: FieldGroups<T>, entries: List<T>
): FieldGroups<T> {
    val groups = optJSONObject(key) ?: return defaults
    fun read(name: String, fallback: Set<T>): Set<T> {
        val array = groups.optJSONArray(name) ?: return fallback
        // [] explicitly requests icon-only display. A nonempty but unreadable array does not.
        if (array.length() == 0) return emptySet()
        val fields = buildSet<T> {
            for (i in 0 until array.length()) {
                val value = array.opt(i) as? String ?: continue
                entries.firstOrNull { it.name == value }?.let(::add)
            }
        }
        return fields.ifEmpty { fallback }
    }
    return FieldGroups(read("normal", defaults.normal), read("quick", defaults.quick), read("circle", defaults.circle))
}
