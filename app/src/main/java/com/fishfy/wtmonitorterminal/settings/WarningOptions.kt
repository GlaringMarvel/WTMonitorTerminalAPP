package com.fishfy.wtmonitorterminal.settings

import org.json.JSONObject

data class AimWarning(
    val enabled: Boolean = false, val ring: Boolean = true,
    val radius: Double = 25.0, val full: Double = 10.0, val vertical: Double = 2.0,
    val minAlpha: Int = 20, val maxAlpha: Int = 90,
    val width: Double = 2.0, val frequency: Double = 1.0
) {
    init {
        require(radius in 0.1..10000.0 && full >= 0 && full < radius) { "起始偏离应在 0.1～10000 m，满强度偏离须非负且更小" }
        require(vertical in 0.1..100.0) { "竖直容差倍率应在 0.1～100" }
        require(minAlpha in 0..100 && maxAlpha in minAlpha..100) { "不透明度应在 0～100%，最低值不能超过最高值" }
        require(width in 0.1..12.0) { "线宽应在 0.1～12 dp" }
        require(frequency in 0.1..5.0) { "频率应在 0.1～5 Hz" }
    }
}

data class ThreatRanges(
    val near: Double = 500.0, val cyan: Double = 750.0, val outer: Double = 1000.0,
    val redKm: Double = 7.0, val orangeKm: Double = 20.0, val yellowKm: Double = 25.0
) {
    init {
        require(near > 0 && near < cyan && cyan < outer && outer <= 500000.0) { "Q 距离须为正数，近区 < 青色节点 < 外圈，最大 500000 m" }
        require(redKm > 0 && redKm < orangeKm && orangeKm < yellowKm && yellowKm <= 500.0) { "弹体距离须为正数，红距 < 橙距 < 黄距，最大 500 km" }
    }
    companion object {
        val GROUND = ThreatRanges(100.0, 150.0, 200.0, 1.4, 4.0, 5.0)
        val AIR = ThreatRanges()
    }
}

data class MissileWarning(
    val enabled: Boolean = false, val lines: Boolean = true, val reticle: Boolean = true,
    val edge: Boolean = true, val outer: Boolean = true, val width: Double = 1.5,
    val ground: ThreatRanges = ThreatRanges.GROUND, val air: ThreatRanges = ThreatRanges.AIR
) {
    init { require(width in 0.1..12.0) { "线宽应在 0.1～12 dp" } }

    fun ranges(type: String?) = when (type) {
        "exp_tank", "exp_heavy_tank", "exp_tank_destroyer", "exp_SPAA" -> ground
        "exp_fighter", "exp_assault", "exp_bomber", "exp_helicopter" -> air
        else -> ThreatRanges.AIR
    }
}

internal fun AimWarning.toJson() = JSONObject()
    .put("enabled", enabled).put("ring", ring).put("radius_m", radius).put("full_m", full)
    .put("vertical", vertical).put("min_alpha", minAlpha).put("max_alpha", maxAlpha)
    .put("width_dp", width).put("frequency_hz", frequency)

private fun ThreatRanges.toJson() = JSONObject()
    .put("near_m", near).put("cyan_m", cyan).put("outer_m", outer)
    .put("red_km", redKm).put("orange_km", orangeKm).put("yellow_km", yellowKm)

internal fun MissileWarning.toJson() = JSONObject()
    .put("enabled", enabled).put("lines", lines).put("reticle", reticle)
    .put("edge", edge).put("outer", outer).put("width_dp", width)
    .put("ground", ground.toJson()).put("air", air.toJson())

private fun ConfigFields.number(key: String) = double(key, 0.0, 0.0..500000.0)

internal fun readAim(root: ConfigObject): AimWarning {
    val f = ConfigFields(root)
    f.checkKeys(setOf("enabled", "ring", "radius_m", "full_m", "vertical", "min_alpha", "max_alpha",
        "width_dp", "frequency_hz"), true)
    return AimWarning(f.boolean("enabled", false), f.boolean("ring", true), f.number("radius_m"),
        f.number("full_m"), f.number("vertical"), f.int("min_alpha", 20), f.int("max_alpha", 90),
        f.number("width_dp"), f.number("frequency_hz"))
}

internal fun readMissiles(root: ConfigObject): MissileWarning {
    val f = ConfigFields(root)
    f.checkKeys(setOf("enabled", "lines", "reticle", "edge", "outer", "width_dp", "ground", "air"), true)
    fun ranges(key: String): ThreatRanges {
        val r = ConfigFields(requireNotNull(f.child(key)))
        r.checkKeys(setOf("near_m", "cyan_m", "outer_m", "red_km", "orange_km", "yellow_km"), true)
        return ThreatRanges(r.number("near_m"), r.number("cyan_m"), r.number("outer_m"),
            r.number("red_km"), r.number("orange_km"), r.number("yellow_km"))
    }
    return MissileWarning(f.boolean("enabled", false), f.boolean("lines", true), f.boolean("reticle", true),
        f.boolean("edge", true), f.boolean("outer", true), f.number("width_dp"), ranges("ground"), ranges("air"))
}
