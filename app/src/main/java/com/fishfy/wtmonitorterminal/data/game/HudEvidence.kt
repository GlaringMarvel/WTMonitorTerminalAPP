package com.fishfy.wtmonitorterminal.data.game

import com.fishfy.wtmonitorterminal.domain.compatibleName
import kotlin.math.roundToLong

/** A confirmed local/friendly victim. [matchTime] is HUD seconds, [at] is monotonic milliseconds. */
data class GameDeath(val name: String, val matchTime: Double, val at: Long, val self: Boolean)

internal data class HudLine(val id: Long, val time: Double, val text: String)

// Real damage rows have empty mode and enemy=false regardless of side. Only player-vs-player
// combat supplies opposite-side edges; a damage verb alone never establishes a death.
private val combat = Regex(
    "(击落|击毁|击沉|击杀|消灭)了?|重创了?|致命攻击|引燃了|击伤了|攻击了|" +
        " (?:(?:has been|was) )?(?:(shot down|destroyed|killed|sunk)|" +
        "critically damaged|severely damaged|set afire|set on fire|damaged)( by)? "
)
private val crash = Regex("(?:已坠毁| has crashed)[。.！!]?\\z")

// Player operands are 'nickname (vehicle)'. A bare mission target, AI or ammunition is not a player.
private fun player(text: String): String? {
    val start = text.indexOf('(')
    val end = text.lastIndexOf(')')
    if (start < 1 || end <= start + 1) return null
    val name = text.substring(0, start).trim()
    val vehicle = text.substring(start + 1, end).trim()
    if (name.isEmpty() || vehicle.isEmpty() || name.startsWith("weapons/") || vehicle.startsWith("weapons/") ||
        name == "ai" || name == "[ai]" || name == "ai$vehicle" || name == "ai $vehicle") return null
    return name
}

/** Only the connected component anchored at the configured nickname has a known side. */
internal class HudEvidence {
    private val opponents = mutableMapOf<String, MutableSet<String>>()
    // Keep identities for per-match deduplication/late attribution, never replay history as live.
    private val deaths = mutableMapOf<Pair<String, Double>, Long?>()
    private var events = emptyList<GameDeath>()
    private var nickname = ""
    var friendlyDeaths = 0
        private set
    var enemyDeaths = 0
        private set

    fun recent(now: Long) = events.filter { now - it.at in 0L..5_000L }

    fun accept(rows: List<HudLine>, own: String, now: Long, history: Boolean, active: Boolean) {
        if (rows.isEmpty() && nickname == own) return
        nickname = own
        val latest = rows.maxOfOrNull { it.time } ?: 0.0
        for (row in rows) {
            val text = row.text
            val verb = combat.find(text)
            val victim = if (verb == null) {
                val crashed = crash.find(text) ?: continue
                player(text.substring(0, crashed.range.first)) ?: continue
            } else {
                val before = text.substring(0, verb.range.first)
                val after = text.substring(verb.range.last + 1)
                if (before.isBlank() || after.isBlank()) continue
                val passive = verb.groups[3] != null
                val actor = player(if (passive) after else before)
                val target = player(if (passive) before else after) ?: continue
                if (actor != null && actor != target) {
                    opponents.getOrPut(actor) { mutableSetOf() }.add(target)
                    opponents.getOrPut(target) { mutableSetOf() }.add(actor)
                }
                if (verb.groups[1] == null && verb.groups[2] == null) continue
                target
            }
            if (!active || row.time <= 0.0) continue
            val key = victim to row.time
            if (key in deaths) continue
            if (victim !in opponents) opponents[victim] = mutableSetOf()
            val age = ((latest - row.time) * 1000).roundToLong()
            deaths[key] = if (history || age > 5_000) null else now - age
        }

        // HUD history and live messages can name the same pilot with and without a squadron tag.
        // Like the PC roster, seed every spelling before resolving either side of a combat edge.
        val friendly = mutableMapOf<String, Boolean>()
        val queue = ArrayDeque<String>()
        for (name in opponents.keys) {
            if (!compatibleName(name, own)) continue
            friendly[name] = true
            queue.add(name)
        }
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            for (other in opponents.getValue(current)) {
                if (other in friendly) continue
                friendly[other] = !friendly.getValue(current)
                queue.add(other)
            }
        }
        friendlyDeaths = 0
        enemyDeaths = 0
        events = buildList {
            for ((key, at) in deaths) {
                val (name, time) = key
                when (friendly[name]) {
                    true -> {
                        friendlyDeaths++
                        if (at != null && now - at in 0L..5_000L) add(GameDeath(name, time, at, compatibleName(name, own)))
                    }
                    false -> enemyDeaths++
                    null -> Unit
                }
            }
        }
    }
}
