package com.fishfy.wtmonitorterminal.data.game

import com.fishfy.wtmonitorterminal.domain.MarkerSide
import com.fishfy.wtmonitorterminal.domain.side
import java.util.Locale
import kotlin.math.ceil

private const val FRESHNESS = 2_000L
private const val BLEED = 28.0
private const val LOSS = 100

internal data class Control(val count: Int, val friendly: Int, val enemy: Int)

/** Read the local vehicle and zones in a single pass; never infer flight from /state.valid. */
internal class GameObjects(frame: ObjectFrame) {
    var airborne: Boolean? = null
        private set
    var ground = frame.info.hud == 1
        private set
    val control: Control?

    init {
        val zones = mutableMapOf<Any, MarkerSide>()
        var conflict = false
        val rows = frame.rows
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val type = (row.opt("type") as? String).orEmpty().trim().lowercase()
            val icon = (row.opt("icon") as? String).orEmpty().trim().lowercase()
            val zone = type == "capture_zone" || icon == "capture_zone"
            if (!zone && icon != "player" && type != "respawn_base_tank") continue
            val x = row.optDouble("x")
            val y = row.optDouble("y")
            val point = x.isFinite() && y.isFinite()
            val segment = if (point) null else listOf("sx", "sy", "ex", "ey").map { row.optDouble(it) }
            if (!point && (segment == null || segment.any { !it.isFinite() })) continue
            if (type == "respawn_base_tank") ground = true
            if (icon == "player" && point && type.isNotEmpty() && type != "unknown" && airborne == null) {
                airborne = type == "aircraft"
            }
            if (!zone) continue
            val label = (row.opt("zone_label") as? String).orEmpty().trim().uppercase()
            val key: Any = label.takeIf { it.isNotEmpty() } ?: row.optInt("zone_id", -1).takeIf { it != -1 }
                ?: segment ?: (x to y)
            val side = if (row.optDouble("blink", 0.0) != 0.0) MarkerSide.NEUTRAL
                else row.side().let { if (it == MarkerSide.SELF) MarkerSide.FRIEND else it }
            val previous = zones.put(key, side)
            if (previous != null && previous != side) conflict = true
        }
        control = if (ground && !conflict && (zones.size == 1 || zones.size == 3)) {
            Control(zones.size, zones.values.count { it == MarkerSide.FRIEND }, zones.values.count { it == MarkerSide.ENEMY })
        } else null
    }
}

/** Mid-battle joins start at the first usable observation; a rejected frame never refreshes the timer. */
internal class TicketEstimate {
    private var points: Control? = null
    private var lastFrame = 0L
    private var usable = false
    private var losing: Int? = null
    private val bleedMillis = LongArray(2)

    fun observe(next: Control?, now: Long) {
        val previous = points
        usable = false
        if (next == null || next.count < (previous?.count ?: 0)) return
        if (previous != null && now < lastFrame) return
        losing?.let { team ->
            val dt = now - lastFrame
            val unchanged = previous != null && next.friendly == previous.friendly && next.enemy == previous.enemy
            bleedMillis[team] += if (unchanged) dt else minOf(dt, FRESHNESS)
        }
        points = next
        lastFrame = now
        usable = true
        losing = when {
            next.friendly < next.enemy -> 0
            next.enemy < next.friendly -> 1
            else -> null
        }
    }

    fun eta(now: Long, friendlyDeaths: Int, enemyDeaths: Int): String {
        val team = losing ?: return ""
        val elapsed = now - lastFrame
        if (!usable || elapsed !in 0L..FRESHNESS) return ""
        val initial = if (points?.count == 1) 16_000 else 18_000
        val deaths = if (team == 0) friendlyDeaths else enemyDeaths
        val seconds = ceil((initial - deaths * LOSS) / BLEED - (bleedMillis[team] + elapsed) / 1000.0)
            .toInt().coerceAtLeast(0)
        return String.format(Locale.ROOT, "预计结束 %02d:%02d", seconds / 60, seconds % 60)
    }
}
