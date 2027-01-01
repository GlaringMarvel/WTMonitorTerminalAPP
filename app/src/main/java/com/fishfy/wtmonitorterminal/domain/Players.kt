package com.fishfy.wtmonitorterminal.domain

import com.fishfy.wtmonitorterminal.data.link.Entity
import com.fishfy.wtmonitorterminal.data.link.STALE_MS
import com.fishfy.wtmonitorterminal.data.link.Snapshot
import com.fishfy.wtmonitorterminal.data.link.sameLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private val invisible = Regex("[\u200B-\u200F\u2060\uFEFF\u00AD]")
private val spaces = Regex("[\\s\\p{Z}]+")
private val word = Regex("[a-zA-Z0-9一-鿿]")

fun normalizeName(name: String) = name.replace(invisible, "").trim().replace(spaces, " ").lowercase()

private fun suffix(long: String, short: String) = long.length > short.length && long.endsWith(short) &&
    !word.matches(long[long.length - short.length - 1].toString())

fun compatibleName(a: String, b: String) = a.isNotEmpty() && b.isNotEmpty() &&
    (a == b || suffix(a, b) || suffix(b, a))

data class Identity(val me: Entity?, val message: String)
fun identify(players: List<Entity>, nickname: String): Identity {
    val key = normalizeName(nickname)
    if (key.isBlank()) return Identity(null, "未设置本人昵称")
    val friends = players.filter { !it.enemy && !it.name.isNullOrBlank() }
    val matches = friends.filter { normalizeName(it.name!!) == key }.ifEmpty {
        friends.filter { compatibleName(normalizeName(it.name!!), key) }
    }
    return when (matches.size) {
        0 -> Identity(null, "当前未匹配到本人")
        1 -> Identity(matches.single(), if (matches.single().state == 0) "已识别本人" else "本人已阵亡")
        else -> Identity(null, "昵称匹配存在歧义")
    }
}

internal fun Snapshot.sameFeed(other: Snapshot) = sameLayout(other)

/** 仅作菜单的引用凭证；即使同一编号和昵称离场后立即重现，也会换一份。 */
internal class PlayerTarget

internal data class PlayerRow(
    val id: Long, val enemy: Boolean, val name: String, val vehicle: String,
    val dead: Boolean, val mine: Boolean, val locked: Boolean, val squad: Boolean, val marked: Boolean,
    val self: Boolean = mine, val nameKey: String = normalizeName(name),
    val target: PlayerTarget = PlayerTarget()
) {
    val canMark get() = id != 0L && !locked
    val canSquad get() = !enemy && !locked && nameKey.isNotEmpty()
}

internal fun List<PlayerRow>.filterPlayers(query: String, hideDead: Boolean): List<PlayerRow> {
    val term = normalizeName(query)
    // 只对筛选结果做稳定排序。目录本身须与 frame.players 保持逐项对应。
    return filter { (!hideDead || !it.dead) &&
        (term.isEmpty() || term in it.nameKey || term in normalizeName(it.vehicle)) }
        .sortedBy { it.dead }
}

/** 移除旧配置中大小写、空格等不同的同一昵称；没有可见玩家时也可管理。 */
internal fun Set<String>.withoutSquadName(name: String): Set<String> {
    val key = normalizeName(name)
    return filterTo(linkedSetOf()) { normalizeName(it) != key }
}

/** 本局名单只读快照的玩家段，不依赖地图。rows 和 frame.players 一一对应，含无编号、无 META 的行。 */
internal class PlayerDirectory {
    var frame: Snapshot? = null
        private set
    var stream = 0L
        private set
    var receivedAt = 0L
        private set
    var epoch = 0L
        private set
    private val revisions = MutableStateFlow(0L)
    val changes: StateFlow<Long> = revisions.asStateFlow()
    var version = 0L
        private set(value) {
            field = value
            revisions.value = value
        }
    var stale = false
        private set
    var rows: List<PlayerRow> = emptyList()
        private set
    var identity = identify(emptyList(), "")
        private set

    private val marks = mutableSetOf<Long>()
    val hasMarks get() = marks.isNotEmpty()
    private var nickname = ""
    private var squad = emptySet<String>()

    /** received 是读包时刻，now 是处理时刻。排队和重复上报都不能给数据续期。 */
    fun accept(frame: Snapshot?, stream: Long, now: Long, nickname: String, squad: Set<String>,
               received: Long = now): Snapshot? {
        val old = this.frame
        val newFeed = frame != null && (old == null || this.stream != stream || !frame.sameFeed(old))
        val fresh = frame != null && (newFeed || frame.seq != old?.seq)
        val rollback = frame != null && old != null && frame.seq < old.seq
        val resetTargets = newFeed || rollback || stale || received - receivedAt >= STALE_MS
        if (fresh) {
            if (rollback || old != null && newFeed) {
                epoch++
                marks.clear()
            }
            if (marks.isNotEmpty()) marks.retainAll(frame.players.mapTo(mutableSetOf()) { it.id })
            this.frame = frame
            this.stream = stream
            receivedAt = received
            stale = false
        }
        tick(now)
        if (fresh || this.nickname != nickname || this.squad != squad) {
            this.nickname = nickname
            this.squad = squad
            rebuild(resetTargets)
        }
        return this.frame
    }

    fun tick(now: Long) {
        if (now - receivedAt !in 0L until STALE_MS) expire()
    }

    fun expire() {
        if (frame != null && !stale) {
            stale = true
            rebuild(resetTargets = true)
        }
    }

    fun setMark(id: Long, on: Boolean): Boolean {
        if (stale || rows.singleOrNull { it.id == id }?.canMark != true) return false
        val changed = if (on) marks.add(id) else marks.remove(id)
        if (changed) rebuild()
        return changed
    }

    // 菜单点击时再查当前目录，不能依赖 Compose 已经看到了中间的空帧或换局。
    private fun current(target: PlayerTarget) = if (stale) null else rows.firstOrNull { it.target === target }

    fun setMark(target: PlayerTarget, on: Boolean): Boolean {
        val row = current(target) ?: return false
        return row.canMark && setMark(row.id, on)
    }

    fun squadAfter(target: PlayerTarget, on: Boolean): Set<String>? {
        val row = current(target) ?: return null
        if (!row.canSquad || row.squad == on) return null
        return if (on) squad + row.name.trim() else squad.withoutSquadName(row.name)
    }

    fun clearMarks() {
        if (marks.isEmpty()) return
        marks.clear()
        rebuild()
    }

    fun clearMarks(expectedEpoch: Long): Boolean {
        if (expectedEpoch != epoch || !hasMarks || stale) return false
        clearMarks()
        return true
    }

    fun boundary() {
        epoch++
        marks.clear()
        frame = null
        receivedAt = 0L
        stale = false
        rebuild()
    }

    private fun rebuild(resetTargets: Boolean = false) {
        val players = frame?.players.orEmpty()
        identity = if (stale) Identity(null, "末帧只读") else identify(players, nickname)
        val self = normalizeName(nickname)
        val saved = squad.mapTo(mutableSetOf(), ::normalizeName)
        // 不按槽位、型号和存活状态寻址。0 号仅允许操作同名友军的名单项，不追踪实体。
        val previous = if (resetTargets) emptyMap() else rows.associateBy { it.id to it.nameKey }
        rows = players.map { row ->
            val name = row.name.orEmpty()
            val key = normalizeName(name)
            val own = row === identity.me
            // 重名歧义时也锁定整串命中的友军；阵亡后继续锁定本人，但不显示本人的实时三角。
            val locked = !row.enemy && (own || self.isNotEmpty() && key == self)
            val before = previous[row.id to key]
            PlayerRow(row.id, row.enemy, name, row.vehicle.orEmpty(), row.state != 0,
                mine = own && row.state == 0, locked = locked,
                squad = !row.enemy && !locked && key.isNotEmpty() && key in saved,
                marked = !locked && row.id in marks, self = own, nameKey = key,
                target = if (before != null && before.enemy == row.enemy && before.locked == locked)
                    before.target else PlayerTarget())
        }
        version++
    }
}
