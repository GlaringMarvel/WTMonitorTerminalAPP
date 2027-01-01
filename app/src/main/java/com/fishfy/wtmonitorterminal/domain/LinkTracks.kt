package com.fishfy.wtmonitorterminal.domain

import com.fishfy.wtmonitorterminal.data.link.Entity
import com.fishfy.wtmonitorterminal.data.link.Munition
import com.fishfy.wtmonitorterminal.data.link.STALE_MS
import com.fishfy.wtmonitorterminal.data.link.Snapshot
import com.fishfy.wtmonitorterminal.data.link.Vec3
import com.fishfy.wtmonitorterminal.settings.InfoOptions
import com.fishfy.wtmonitorterminal.settings.LinkEffects

/** 与目录串行接收每份有效快照；绘制只读发布的结果，不从渲染次数推断存活、消失或时间。 */
internal class LinkTracks {
    // 本人仍属于玩家段。不同段即便数值编号相同也不能继承对方的轨迹、META 或生死状态。
    private data class Key(val part: MarkerKind, val id: Long)
    private data class Cross(val key: Key, val owner: String, val marker: MapMarker, val end: Long)
    private data class Ghost(val marker: MapMarker, val end: Long, var step: Int = 0)

    private var frame: Snapshot? = null
    private var stream = 0L
    private var receivedAt = 0L
    private var epoch = 0L
    private var directoryVersion = -1L
    private var bounds: WorldBounds? = null
    private var full = false
    private var effects = LinkEffects()
    private var options = InfoOptions()
    private var assessment = ThreatAssessment.UNAVAILABLE
    private var expiredFrame: Snapshot? = null
    private var expiredStream = 0L
    private var self: Entity? = null

    fun breakSelfPath() { self = null }

    fun selfPath(frame: Snapshot, stream: Long, bounds: WorldBounds, me: Entity): MapMarker? {
        if (!full || this.frame !== frame || this.stream != stream || this.bounds != bounds ||
            self !== me || me.id == 0L) return null
        return paths[Key(MarkerKind.PLAYER, me.id)]?.takeIf { it.kind == MarkerKind.SELF }
    }

    private var roster = emptyMap<Long, String>()
    private val left = mutableSetOf<String>()
    private var rows = emptyMap<Key, Entity>()
    private var paths = emptyMap<Key, MapMarker>()
    private val last = mutableMapOf<Key, MapMarker>()
    private val ghosts = mutableMapOf<Key, Ghost>()
    private val crosses = mutableListOf<Cross>()
    private var live = emptyList<MapMarker>()

    var markers = emptyList<MapMarker>()
        private set
    var version = 0L
        private set

    /** 切图时由调用方挡住旧帧，等下一份有效数据；本局目录和标记不属于地图。 */
    fun clearView() {
        self = null
        assessment = ThreatAssessment.UNAVAILABLE
        frame = null
        bounds = null
        roster = emptyMap()
        left.clear()
        rows = emptyMap()
        paths = emptyMap()
        last.clear()
        ghosts.clear()
        crosses.clear()
        live = emptyList()
        publish()
    }

    fun boundary() {
        expiredFrame = null
        clearView()
    }

    private fun invalidate(frame: Snapshot, stream: Long): List<MapMarker> {
        expiredFrame = frame
        expiredStream = stream
        if (this.frame != null) clearView()
        return markers
    }

    fun observe(
        frame: Snapshot, stream: Long, now: Long, bounds: WorldBounds, full: Boolean,
        effects: LinkEffects, directory: PlayerDirectory, stale: Boolean = false,
        options: InfoOptions = this.options, threats: ThreatAssessment = ThreatAssessment.UNAVAILABLE
    ): List<MapMarker> {
        val synced = directory.frame === frame && directory.stream == stream
        val rejected = expiredFrame
        if (stale || synced && (directory.stale || now - directory.receivedAt !in 0L until STALE_MS) ||
            rejected != null && expiredStream == stream && rejected.sameFeed(frame) && rejected.seq == frame.seq)
            return invalidate(frame, stream)
        expiredFrame = null
        if (this.frame != null && (frame.seq != this.frame?.seq && now - receivedAt >= STALE_MS)) clearView()
        if (!bounds.valid || this.bounds != bounds || epoch != directory.epoch ||
            this.frame?.let { stream != this.stream || !frame.sameFeed(it) || frame.seq < it.seq } == true) clearView()
        if (!bounds.valid) return markers

        val before = this.frame
        val fresh = before == null || frame.seq != before.seq
        if (!fresh && now - receivedAt !in 0L until STALE_MS) return invalidate(frame, stream)
        val modeSwitch = this.full != full
        val version = if (synced) directory.version else -1L
        if (!fresh && !modeSwitch && assessment === threats && this.effects == effects && this.options == options && directoryVersion == version) {
            return tick(now)
        }

        expire(now)
        val time = if (!fresh) receivedAt else if (synced) directory.receivedAt else now
        val events = fresh && before != null && !modeSwitch
        val continuous = events && time - receivedAt in 0L..2000L
        // 同一帧切换绘制方式或纯图标效果时，复用信息块，不重排文字。
        val sameFrame = !fresh && before === frame && version == directoryVersion
        val reusePlayers = sameFrame && this.options.players == options.players
        val reuseRockets = sameFrame && this.options.rockets == options.rockets &&
            this.options.missileWarning.enabled == options.missileWarning.enabled && assessment === threats
        assessment = threats
        val reuseBombs = sameFrame && this.options.bombs == options.bombs
        val existing = paths
        if (modeSwitch) paths = emptyMap()
        if (frame.fallback) {
            last.clear()
            ghosts.clear()
        }
        if (!effects.ghosts || this.effects.persistentGhosts != effects.persistentGhosts) ghosts.clear()
        if (fresh) updateRoster(frame.players)
        crosses.removeAll { c ->
            val enabled = if (c.marker.side == MarkerSide.ENEMY) effects.enemyCross else full && effects.allyCross
            !enabled || c.owner in left || when (c.key.part) {
                MarkerKind.PLAYER -> c.key.id !in roster || c.owner.isNotEmpty() && roster[c.key.id] != c.owner
                else -> frame.fallback
            }
        }

        this.effects = effects
        this.options = options
        // 8111 模式也用同一份玩家帧算距离，绝不混用另一数据源的位置。
        val me = if (synced) directory.identity.me?.takeIf { it.state == 0 } else null
        val nextRows = HashMap<Key, Entity>()
        val nextPaths = HashMap<Key, MapMarker>()
        val output = ArrayList<MapMarker>(frame.players.size + frame.units.size + frame.rockets.size + frame.bombs.size)

        fun track(key: Key?, marker: MapMarker, visible: Boolean = true) {
            val path = paths[key]?.takeIf { previous ->
                if (marker.kind != MarkerKind.SELF) previous.kind != MarkerKind.SELF
                else previous.kind == MarkerKind.SELF && self != null && me != null &&
                    self?.id == me.id && self?.name == me.name &&
                    (!fresh || previous.point.inside) && time - receivedAt in 0L until STALE_MS
            }
            // 同帧改昵称、标记、设置时只换外观，不重启过渡。
            val start = if (fresh) path?.positionAt(time) else path?.from
            val dot = if (start == null || start == marker.point) marker else marker.copy(from = start, started = time)
            if (key != null) nextPaths[key] = dot
            if (visible) output.add(dot)
        }

        fun entity(raw: Entity, part: MarkerKind, info: PlayerRow? = null, aim: GunAim? = null) {
            if (!full && !raw.enemy) return
            val key = if (raw.id == 0L) null else Key(part, raw.id)
            val old = rows[key]
            // 同一版 META 短暂缺失只补图标资料，不补玩家目录、文字或跨流的状态。
            val row = if (old != null && old.revision == raw.revision && raw.type.isNullOrEmpty()) {
                raw.copy(name = raw.name.orEmpty().ifEmpty { old.name },
                    vehicle = raw.vehicle.orEmpty().ifEmpty { old.vehicle }, type = old.type)
            } else raw
            if (part == MarkerKind.UNIT && row.name in left) return
            val point = bounds.project(row.position)
            val dot = row.linkMarker(point, part, info, arrows = effects.edgeArrows, raw = raw)
            if (dot != null) {
                val previous = existing[key]
                val angle = dot.angle ?: if (dot.kind == MarkerKind.SELF && previous?.kind == MarkerKind.SELF)
                    previous.angle else null
                val details = when {
                    !raw.enemy -> null
                    reusePlayers && previous?.info != null -> previous.info
                    else -> playerInfo(raw, me, frame.air, options.players)
                }
                val alpha = if (options.aimWarning.enabled) aim?.alpha ?: 0f else 0f
                track(key, if (details == null && angle == dot.angle && alpha == 0f) dot
                    else dot.copy(angle = angle, info = details, aimAlpha = alpha))
            }
            if (key == null) return
            nextRows[key] = row
            if (continuous && old != null && old.state == 0 && row.state != 0) {
                death(key, old, row, point, bounds, time)
            }
            if (!frame.fallback && row.enemy && row.state == 0) {
                if (dot != null) {
                    ghosts.remove(key)
                    if (point.inside) last[key] = dot
                } else if (events && effects.ghosts && key !in ghosts) {
                    val cached = last[key] ?: return
                    val end = if (effects.persistentGhosts) Long.MAX_VALUE else time + effects.ghostSeconds * 1000L
                    ghosts[key] = Ghost(cached.copy(label = "", edge = false, marked = false, ghost = true), end)
                }
            } else {
                ghosts.remove(key)
                last.remove(key)
            }
        }

        fun ammo(row: Munition, part: MarkerKind, threat: RocketThreat? = null) {
            if (!row.position.finite) return
            val point = bounds.project(row.position)
            if (!point.u.isFinite() || !point.v.isFinite()) return
            val key = if (row.id == 0L) null else Key(part, row.id)
            val previous = existing[key]
            val heading = ammoHeading(row.velocity, previous?.angle)
            val rocket = part == MarkerKind.ROCKET
            val warning = threat?.takeIf { options.missileWarning.enabled && it.level != ThreatLevel.NONE &&
                (it.strong || options.missileWarning.outer && options.missileWarning.lines) }
            val reuse = if (rocket) reuseRockets else reuseBombs
            val details = if (reuse && previous != null) previous.info
                else ammoInfo(row, me, frame.air, if (rocket) options.rockets else options.bombs,
                    force = warning?.strong == true, knownDistance = threat?.distance)
            // 隐藏不截断轨迹，重新显示时从当前位置接续。零号不进入 paths。
            track(key, MapMarker(point, part, MarkerSide.AMMO, angle = heading, link = true,
                info = details, missile = warning), visible = details != null)
        }

        frame.players.forEachIndexed { i, row ->
            entity(row, MarkerKind.PLAYER, if (full && synced) directory.rows[i] else null, threats.guns.getOrNull(i))
        }
        if (!frame.fallback) {
            frame.units.forEach { entity(it, MarkerKind.UNIT) }
            frame.rockets.forEachIndexed { i, row -> ammo(row, MarkerKind.ROCKET, threats.rockets.getOrNull(i)) }
            frame.bombs.forEach { ammo(it, MarkerKind.BOMB) }
        }
        // 空快照会自然收掉所有路径、可画缓存和残影；无新帧只走 tick。
        ghosts.keys.retainAll(nextRows.keys)
        last.keys.retainAll(nextRows.keys)
        if (events) ghosts.values.forEach { if (it.step < 20) it.step++ }
        this.frame = frame
        self = me?.takeIf { full && it.hasLivePosition }
        this.stream = stream
        this.receivedAt = time
        this.epoch = directory.epoch
        this.directoryVersion = version
        this.bounds = bounds
        this.full = full
        rows = nextRows
        paths = nextPaths
        live = output
        expire(now)
        return publish()
    }

    private fun updateRoster(players: List<Entity>) {
        val current = HashMap<Long, String>()
        left.addAll(roster.values)
        left.remove("")
        for (row in players) {
            val name = row.name.orEmpty().ifEmpty { roster[row.id].orEmpty() }
            if (row.id != 0L) current[row.id] = name
            left.remove(name)
        }
        roster = current
    }

    private fun death(key: Key, old: Entity, row: Entity, point: Uv, bounds: WorldBounds, time: Long) {
        if (old.enemy != row.enemy || old.glyph(key.part == MarkerKind.UNIT) == null) return
        if (if (row.enemy) !effects.enemyCross else !effects.allyCross) return
        fun changed(a: String?, b: String?) = !a.isNullOrEmpty() && !b.isNullOrEmpty() && a != b
        if (changed(old.name, row.name) || changed(old.vehicle, row.vehicle)) return
        val xy = if (point.u.isFinite() && point.v.isFinite()) point else bounds.project(old.position)
        if (!xy.inside) return
        val side = if (row.enemy) MarkerSide.ENEMY else MarkerSide.FRIEND
        val seconds = if (row.enemy) effects.enemySeconds else effects.allySeconds
        crosses += Cross(key, row.name.orEmpty().ifEmpty { old.name.orEmpty() },
            MapMarker(xy, MarkerKind.CROSS, side, link = true), time + seconds * 1000L)
    }

    /** 没有新帧也会超时；过期后即使连接标签恢复，也必须等新快照才能恢复文字和箭头。 */
    fun tick(now: Long, stale: Boolean = false): List<MapMarker> {
        val current = frame ?: return markers
        if (stale || now - receivedAt !in 0L until STALE_MS) return invalidate(current, stream)
        return if (expire(now)) publish() else markers
    }

    private fun expire(now: Long): Boolean {
        val changed = crosses.removeAll { it.end <= now }
        return ghosts.entries.removeAll { (key, g) ->
            if (g.end > now) false else {
                last.remove(key) // 到期后连续无效帧不可用旧位置重新生成
                true
            }
        } || changed
    }

    private fun publish(): List<MapMarker> {
        markers = if (ghosts.isEmpty() && crosses.isEmpty()) live else buildList {
            ghosts.values.forEach { add(it.marker.copy(ghostOpacity = 1f - .75f * it.step / 20f)) }
            crosses.forEach { add(it.marker) }
            addAll(live)
        }
        version++
        return markers
    }

    private fun WorldBounds.project(point: Vec3) = project(point.x.toDouble(), point.z.toDouble())
}
