package com.fishfy.wtmonitorterminal.data.game

import com.fishfy.wtmonitorterminal.domain.compatibleName
import com.fishfy.wtmonitorterminal.domain.normalizeName
import org.json.JSONArray
import org.json.JSONObject

/** PC timing: a short request failure is not an offline event; only a later return can start a battle. */
internal class Battle {
    var online = false
        private set
    var epoch = 0L
        private set
    var eventId = 0L
        private set
    var damageId = 0L
        private set
    private var failedAt: Long? = null
    private var offlineAt: Long? = null
    private var invalidAt: Long? = null
    private var valid: Boolean? = null
    private var left = false
    var closed = false
        private set
    private var finished = false
    private var baseline = true
    private var maxTime = 0.0
    private var closedAt: Double? = null
    private val seen = mutableSetOf<Long>()
    private var tickets = TicketEstimate()
    private var evidence = HudEvidence()
    var airborne = false
        private set
    var groundBattle = false
        private set

    private fun newBattle() {
        epoch++
        tickets = TicketEstimate()
        evidence = HudEvidence()
        airborne = false
        groundBattle = false
    }

    fun observe(frame: ObjectFrame) {
        if (closed) return
        val objects = GameObjects(frame)
        objects.airborne?.let { airborne = it }
        if (objects.ground) groundBattle = true
        tickets.observe(objects.control, frame.received)
    }

    fun eta(now: Long): String = if (closed || finished || valid != true) ""
        else tickets.eta(now, evidence.friendlyDeaths, evidence.enemyDeaths)

    fun deaths(now: Long): List<GameDeath> = if (closed) emptyList() else evidence.recent(now)

    fun state(ok: Boolean, now: Long) {
        if (ok) {
            failedAt = null
            if (offlineAt?.let { now - it >= 3000 } == true) {
                newBattle()
                valid = null
                invalidAt = null
                left = false
                closed = false
                finished = false
                baseline = true
                maxTime = 0.0
                closedAt = null
                seen.clear()
                eventId = 0
                damageId = 0
            }
            offlineAt = null
            online = true
        } else if (online) {
            val start = failedAt ?: now.also { failedAt = it }
            if (now - start >= 2000) {
                online = false
                offlineAt = now
            }
        }
    }

    private fun finish() {
        if (closed) return
        newBattle()
        closedAt = maxTime.takeIf { it > 0 }
        maxTime = 0.0
        closed = true
    }

    fun map(ok: Boolean, now: Long, hud: Int? = null) {
        if (ok) {
            if (left) {
                closed = false
                left = false
            }
            if (!closed && hud == 1) groundBattle = true
            invalidAt = null
        } else {
            if (valid == null && maxTime == 0.0 && !closed) {
                // Launching in the hangar is not a battle ending. Re-open on the first valid map.
                closed = true
                left = true
            }
            val since = invalidAt ?: now.also { invalidAt = it }
            if (now - since >= 2000) {
                left = true
                finish()
            }
        }
        valid = ok
    }

    fun mission(status: String) {
        if (status in setOf("success", "fail", "failed") && !finished) {
            finished = true
            finish()
        } else if (status == "running" && finished) {
            finished = false
            if (valid != false) closed = false
        }
    }

    /** Cursors are stream-local, but the IDs and their chronological order are global. */
    private fun readHud(data: Any): List<HudLine> {
        val rows = mutableListOf<HudLine>()
        fun read(items: JSONArray?, previous: Long): Long {
            if (items == null) return previous
            var last = previous
            repeat(items.length()) { i ->
                val row = items.optJSONObject(i) ?: return@repeat
                val id = row.optLong("id", row.optLong("Id", row.optLong("ID")))
                last = maxOf(last, id)
                if (id <= previous || !seen.add(id)) return@repeat
                val t = row.optDouble("time", row.optDouble("Time", row.optDouble("t")))
                val text = row.opt("msg") as? String ?: row.opt("message") as? String
                    ?: row.opt("text") as? String ?: ""
                rows += HudLine(id, t.takeIf { it.isFinite() && it > 0 } ?: 0.0, normalizeName(text))
            }
            return last
        }
        when (data) {
            is JSONArray -> read(data, 0)
            is JSONObject -> {
                val events = data.optJSONArray("events")
                val damage = data.optJSONArray("damage")
                eventId = read(events, eventId)
                damageId = read(damage, damageId)
                if ((events?.length() ?: 0) == 0 && (damage?.length() ?: 0) == 0) {
                    read(data.optJSONArray("messages") ?: data.optJSONArray("msg"), 0)
                }
            }
            else -> throw IllegalArgumentException("Invalid HUD response")
        }
        if (seen.size > 400) seen.retainAll(seen.sortedDescending().take(400).toSet())
        return rows.sortedBy { it.id }
    }

    fun hud(data: Any, nickname: String, now: Long = 0L) {
        val rows = readHud(data)
        val own = normalizeName(nickname)
        var cut = 0
        var changed = false
        var gate = closed
        for ((index, row) in rows.withIndex()) {
            val t = row.time
            val msg = row.text
            val first = "先拔头筹" in msg || "has delivered the first strike" in msg
            val quit = quitPattern.find(msg)
            val selfQuit = quit != null && compatibleName(
                msg.substring(0, quit.range.first).substringBefore('(').trim(), own)
            val ending = selfQuit || endPattern.containsMatchIn(msg)
            val previousEnd = closedAt
            if (gate) {
                val restarted = previousEnd != null && t > 0 && t + 5 < previousEnd
                if (valid == false || !(first || restarted)) {
                    if (t > (previousEnd ?: 0.0)) closedAt = t
                    cut = index + 1
                    continue
                }
                gate = false
                cut = index
            } else if (previousEnd != null && !first && (t == 0.0 || t == previousEnd || ending)) {
                // A running mission may precede the last HUD packets from the previous results screen.
                cut = index + 1
                continue
            }
            closedAt = null
            if (t > 0 && t + 5 < maxTime) {
                changed = true
                maxTime = 0.0
                cut = index
            }
            maxTime = maxOf(maxTime, t)
            if (ending) {
                changed = true
                gate = true
                closedAt = maxTime.takeIf { it > 0 }
                maxTime = 0.0
                cut = index + 1
            }
        }
        // History can supply the clock, sides and ticket losses, never a new boundary or a live death.
        if (!baseline) {
            if (changed) newBattle()
            closed = gate
        }
        if (!closed) evidence.accept(rows.subList(cut, rows.size), own, now, baseline, valid == true)
        baseline = false
    }

    private val quitPattern = Regex("已退出战斗|退出了战斗|已离开战斗|离开了战斗|has (?:left|quit) the battle")
    private val endPattern = Regex("最后一击|最终赢家|完成了一击|最佳小队|has delivered the final blow|has achieved [\"“](final blow|last blow|best squad)")
}
