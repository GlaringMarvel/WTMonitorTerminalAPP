package com.fishfy.wtmonitorterminal.data.link

import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val HELLO = 1
internal const val WELCOME = 2
internal const val PING = 3
internal const val PONG = 4
internal const val STATS = 5
internal const val CTRL = 6
internal const val FB_ON = 7
internal const val FB_OFF = 8
internal const val BYE = 9
internal const val DHELLO = 16
internal const val DACK = 17
internal const val DSTART = 18
internal const val SNAP = 19
internal const val DBYE = 20
internal const val META = 21

internal const val VERSION_V4 = 4
internal const val SNAP_LAYOUT = 2
internal const val VIEWER_PROTOCOL = "v=$VERSION_V4 snap_layout=$SNAP_LAYOUT"
internal const val INCOMPATIBLE_PROTOCOL = "数据链协议不兼容，需要 v$VERSION_V4 布局 $SNAP_LAYOUT"

// 外层帧 flags：只有 Snapshot(19) 可以置位，payload 为 [u32 LE raw_len][LZ4 裸块]。
internal const val FRAME_FLAG_LZ4 = 0x80

// 观看口观测尾的 confidence_flags。
internal const val CONFIDENCE_STALE = 0x01
internal const val CONFIDENCE_EXTRAPOLATED = 0x02

internal class Refused(val code: Int, val messageType: Int? = null) : IOException(when (code) {
    0 -> "服务器关闭连接"
    1 -> INCOMPATIBLE_PROTOCOL
    2 -> "客户端密钥错误"
    3 -> "会话令牌失效"
    4 -> "数据服务器配额已满"
    5 -> "通信协议错误"
    6 -> "客户端数量已满"
    7 -> "服务器不支持当前请求"
    8 -> "服务器内部错误"
    9 -> "连接空闲超时"
    else -> "服务器错误 $code"
}) {
    val permanent get() = code == 2
}

private val negotiationKeys = setOf("v", "snap_layout", "lz4", "ok", "code")

internal class Packet(val type: Int, val payload: ByteArray, val flags: Int = 0) {
    fun fields(): Map<String, String> = parseFields(negotiating = false)

    fun handshake(requestedLz4: Boolean): Map<String, String> {
        require(type == WELCOME || type == DACK)
        val fields = parseFields(negotiating = true)
        if (type == DACK && fields["ok"] != "1") {
            val code = fields["code"]?.toIntOrNull()
            throw Refused(code?.takeIf { it > 0 && it.toString() == fields["code"] } ?: 5)
        }
        require(fields.getOrDefault("ok", "1") == "1" && fields.getOrDefault("code", "0") == "0")
        if (fields["v"] != VERSION_V4.toString() || fields["snap_layout"] != SNAP_LAYOUT.toString())
            throw Refused(1, type)
        val lz4 = fields["lz4"]
        require(lz4 == null || lz4 == "0" || requestedLz4 && lz4 == "1")
        return fields
    }

    private fun parseFields(negotiating: Boolean): Map<String, String> {
        require(payload.size <= 65536)
        val result = LinkedHashMap<String, String>()
        for (word in payload.decodeToString(throwOnInvalidSequence = true).split(' ')) {
            if (word.isEmpty()) continue
            val i = word.indexOf('=')
            val key = word.substringBefore('=')
            if (negotiating && key in negotiationKeys) {
                // 协商键必须在普通字段的“首次生效”规则折叠重复项之前检查。
                require(i > 0 && i < word.lastIndex && key !in result)
            }
            if (i > 0 && key !in result) result[key] = word.substring(i + 1)
        }
        return result
    }
}

internal fun OutputStream.send(type: Int, text: String = "") {
    val bytes = text.toByteArray()
    require(bytes.size <= 65536)
    write(ByteBuffer.allocate(bytes.size + 6).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(bytes.size + 2).put(type.toByte()).put(0).put(bytes).array())
    flush()
}

// A timeout with a partial frame terminates this socket. Never resume from a partial header.
internal fun DataInputStream.receive(vararg allowed: Int, onBytes: (Int) -> Unit = {}): Packet {
    while (true) {
        val size = Integer.reverseBytes(readInt())
        require(size in 2..262144)
        val type = readUnsignedByte()
        val flags = readUnsignedByte()
        val msg = Packet(type, ByteArray(size - 2).also { readFully(it) }, flags)
        onBytes(size + 4)
        require(type == SNAP || flags == 0) { "非快照消息标志错误" }
        if (type == BYE || type == DBYE) throw Refused(msg.fields()["code"]?.toInt() ?: 0, type)
        if (type in allowed) return msg
        require(type !in 1..9 && type !in 16..21)
    }
}

private const val HEX = "0123456789ABCDEF"

/**
 * Hello/Stats 的 nick 字段编码。Hub 用 Go url.PathUnescape 解码：
 * 空格编码为 %20，字面 + 原样保留（PathUnescape 不把 + 当空格），其余按 RFC 3986 百分号编码。
 */
internal fun encodeNick(nick: String): String {
    val out = StringBuilder()
    for (byte in nick.toByteArray(Charsets.UTF_8)) {
        val value = byte.toInt() and 0xFF
        val ch = value.toChar()
        if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
            ch == '-' || ch == '.' || ch == '_' || ch == '~' || ch == '+') {
            out.append(ch)
        } else {
            out.append('%').append(HEX[value ushr 4]).append(HEX[value and 15])
        }
    }
    return out.toString()
}

/**
 * 解压 Hub 的 LZ4 块封装：u32 LE raw_len + 裸 LZ4 block（不是 LZ4 Frame）。
 * 解压前先校验 raw_len 在 1..262144 内，防解压炸弹；最后核对输出长度。
 */
internal fun decompressLz4Block(payload: ByteArray): ByteArray {
    require(payload.size > 4) { "LZ4 数据不足" }
    val raw = (ByteBuffer.wrap(payload, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL)
    require(raw in 1..262144L) { "LZ4 解压长度错误" }
    val size = raw.toInt()
    val dst = ByteArray(size)
    var sp = 4
    var dp = 0
    val end = payload.size

    while (sp < end) {
        val token = payload[sp++].toInt() and 0xFF
        var literal = token ushr 4

        if (literal == 15) {
            while (true) {
                require(sp < end) { "LZ4 字面量长度截断" }
                val extra = payload[sp++].toInt() and 0xFF
                literal += extra
                require(literal <= size - dp) { "LZ4 输出超限" }
                if (extra != 255) break
            }
        }

        require(literal <= end - sp && literal <= size - dp) { "LZ4 字面量截断" }
        System.arraycopy(payload, sp, dst, dp, literal)
        sp += literal
        dp += literal

        if (sp >= end) break
        require(sp + 2 <= end) { "LZ4 偏移截断" }
        val offset = (payload[sp].toInt() and 0xFF) or ((payload[sp + 1].toInt() and 0xFF) shl 8)
        sp += 2
        require(offset in 1..dp) { "LZ4 匹配偏移错误" }

        var match = (token and 0x0F) + 4
        if (token and 0x0F == 15) {
            while (true) {
                require(sp < end) { "LZ4 匹配长度截断" }
                val extra = payload[sp++].toInt() and 0xFF
                match += extra
                require(match <= size - dp) { "LZ4 输出超限" }
                if (extra != 255) break
            }
        }

        require(match <= size - dp) { "LZ4 输出超限" }
        var from = dp - offset
        while (match > 0) {
            dst[dp++] = dst[from++]
            match--
        }
    }

    require(dp == size) { "LZ4 解压长度不一致" }
    return dst
}

data class Vec3(val x: Float, val y: Float, val z: Float) {
    val finite get() = x.isFinite() && y.isFinite() && z.isFinite()
}

data class Entity(
    val slot: Int, val id: Long, val revision: Long, val enemy: Boolean, val state: Int,
    val flags: Int, val position: Vec3, val yaw: Int?, val velocity: Vec3?,
    // val reload: Int?,  // 布局 2 停用装填，不占字节。
    val protect: Int?, val superTime: Float?,
    val name: String?, val vehicle: String?, val type: String?,
    val observerCount: Int? = null, val confidenceFlags: Int? = null,
    val gunDirection: Vec3? = null
)

data class Munition(
    val slot: Int, val id: Long, val revision: Long, val position: Vec3, val velocity: Vec3, val name: String?,
    val observerCount: Int? = null, val confidenceFlags: Int? = null,
    val trackingFlags: Int = 0, val targetEntityId: Long? = null, val referencePoint: Vec3? = null
)

data class Snapshot(
    val seq: Long, val tick: ULong, val mode: Int, val modeVersion: ULong,
    val air: Boolean, val fallback: Boolean, val keyframe: Boolean,
    val players: List<Entity>, val units: List<Entity>, val rockets: List<Munition>, val bombs: List<Munition>,
    val version: Int = VERSION_V4
)

private fun ByteBuffer.u8() = get().toInt() and 255
private fun ByteBuffer.u16() = short.toInt() and 65535
private fun ByteBuffer.u32() = int.toLong() and 0xffffffffL
private fun ByteBuffer.vec() = Vec3(float, float, float)
private val limits = intArrayOf(64, 768, 1024, 1024)

internal fun Snapshot.sameLayout(other: Snapshot) = mode == other.mode && modeVersion == other.modeVersion &&
    fallback == other.fallback && version == other.version && air == other.air

internal fun Vec3.unitDirection() = finite && kotlin.math.abs(kotlin.math.hypot(
    kotlin.math.hypot(x.toDouble(), y.toDouble()), z.toDouble()) - 1.0) <= 0.001

/** Every nonzero occurrence participates, even a dead row or one with an invalid position. */
internal fun targetIndex(players: List<Entity>, units: List<Entity>): Map<Long, Entity?> {
    val index = HashMap<Long, Entity?>(players.size + units.size)
    fun add(row: Entity) {
        if (row.id != 0L) index[row.id] = row.takeIf { it.id !in index && it.state == 0 && it.position.finite }
    }
    players.forEach(::add)
    units.forEach(::add)
    return index
}

/** One instance per data socket or fallback subscription, after layout 2 negotiation. */
internal class Decoder(
    private val fallback: Boolean = false,
    private val version: Int = VERSION_V4,
    private val lz4: Boolean = false
) {
    private data class Names(val rev: Long, val values: List<String>)
    private val meta = mutableMapOf<Int, Names>()
    private val pending = mutableMapOf<Int, Names>()

    init {
        require(version == VERSION_V4)
    }

    fun feed(packet: Packet): Snapshot? {
        return try {
            if (packet.type == META) {
                require(packet.flags == 0) { "META 标志错误" }
                mergeMeta(ByteBuffer.wrap(packet.payload).order(ByteOrder.LITTLE_ENDIAN))
                return null
            }
            require(packet.type == SNAP)
            require(packet.flags == 0 || lz4 && packet.flags == FRAME_FLAG_LZ4) { "SNAP 压缩未协商或标志错误" }
            val payload = if (packet.flags == 0) packet.payload else decompressLz4Block(packet.payload)
            snapshot(ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN))
        } catch (e: Exception) {
            pending.clear()
            throw e
        }
    }

    private fun key(section: Int, slot: Int): Int {
        require(section in 0..3 && slot < limits[section] && (!fallback || section == 0))
        return section * 1024 + slot
    }

    private fun mergeMeta(b: ByteBuffer) {
        require(b.remaining() >= 2)
        val count = b.u16()
        require(count <= limits.sum())
        val changes = mutableMapOf<Int, Names>()
        repeat(count) {
            require(b.remaining() >= 8)
            val section = b.u8()
            val k = key(section, b.u16())
            val revision = b.u32()
            val n = b.u8()
            require(n == if (section < 2) 3 else 1)
            val names = List(n) {
                require(b.hasRemaining())
                val size = b.u8()
                require(b.remaining() >= size)
                ByteArray(size).also { b.get(it) }.decodeToString(throwOnInvalidSequence = true)
            }
            changes[k] = Names(revision, names)
        }
        require(!b.hasRemaining())
        pending.putAll(changes)
    }

    private fun snapshot(b: ByteBuffer): Snapshot {
        require(b.remaining() >= 33 && b.u16() == 0x5744)
        val v = b.u8()
        require(v == version) { "快照与协商版本不符" }
        val flags = b.u8()
        val air = flags and 4 != 0
        val keyframe = flags and 1 != 0
        require(flags and 7 == flags && (flags and 2 != 0) == fallback)
        val seq = b.u32()
        val tick = b.long.toULong()
        val mode = b.u8()
        val modeVersion = b.long.toULong()
        val counts = IntArray(4) { b.u16() }
        require(counts.indices.all { counts[it] <= limits[it] })
        require(!fallback || counts.sum() == counts[0])
        // 固定行含两个观测字节。方向、目标和 Q 按各行标志追加，火箭始终有跟踪位。
        val entityBytes = if (air) 46 else 34
        val ammoBytes = 36
        val minimum = (counts[0] + counts[1]) * entityBytes +
            counts[2] * (ammoBytes + 1) + counts[3] * ammoBytes
        require(b.remaining() >= minimum)

        // A keyframe replaces the room. Its own META was received before it.
        val replacement = if (keyframe && !fallback) mutableMapOf<Int, Names>() else null
        fun names(section: Int, slot: Int, rev: Long): List<String>? {
            val k = key(section, slot)
            val entry = pending[k] ?: if (replacement == null) meta[k] else null
            if (entry == null || entry.rev != rev) return null
            replacement?.put(k, entry)
            return entry.values
        }

        fun entities(section: Int) = buildList {
            val seen = BooleanArray(limits[section])
            repeat(counts[section]) {
                require(b.remaining() >= entityBytes)
                val slot = b.u16()
                require(slot < seen.size && !seen[slot])
                seen[slot] = true
                val id = b.u32()
                val rev = b.u32()
                val fields = names(section, slot, rev)
                val enemy = b.u8().also { require(it <= 1) } == 1
                val state = b.u8()
                // val reload = b.u8()  // 布局 2 停用，state 后紧跟 protect。
                val protect = b.u8()
                val valid = b.u8()
                val allowed = if (!fallback && !air && section == 0) 0x37 else 0x17
                require(valid and allowed == valid)
                val time = b.float
                val pos = b.vec()
                val yaw = b.u16()
                val velocity = if (air) b.vec() else null
                val observer = b.u8()
                val confidence = b.u8()
                val direction = if (valid and 32 != 0) {
                    require(b.remaining() >= 12)
                    b.vec().takeIf { enemy && state == 0 && id != 0L && pos.finite && it.unitDirection() }
                } else null
                add(Entity(slot, id, rev, enemy, state, valid, pos,
                    yaw = yaw.takeIf { valid and 4 != 0 },
                    velocity = velocity?.takeIf { valid and 1 != 0 && it.finite },
                    // reload = reload.takeIf { valid and 8 != 0 },  // 布局 2 禁用 0x08。
                    protect = protect.takeIf { valid and 0x10 != 0 },
                    superTime = time.takeIf { valid and 2 != 0 && it.isFinite() },
                    name = fields?.get(0), vehicle = fields?.get(1), type = fields?.get(2),
                    observerCount = observer, confidenceFlags = confidence, gunDirection = direction))
            }
        }
        val players = entities(0)
        val units = entities(1)
        val targets = if (counts[2] > 0) targetIndex(players, units) else emptyMap()
        fun ammo(section: Int) = buildList {
            val seen = BooleanArray(limits[section])
            val rocket = section == 2
            repeat(counts[section]) {
                require(b.remaining() >= ammoBytes + if (rocket) 1 else 0)
                val slot = b.u16()
                require(slot < seen.size && !seen[slot])
                seen[slot] = true
                val id = b.u32()
                val rev = b.u32()
                val name = names(section, slot, rev)?.first()
                val pos = b.vec()
                val velocity = b.vec()
                val observer = b.u8()
                val confidence = b.u8()
                val tracking = if (rocket) b.u8() else 0
                require(tracking <= 6 && tracking and 3 != 3)
                val target = if (tracking and 3 != 0) {
                    require(b.remaining() >= 4)
                    b.u32().takeIf { id != 0L && targets[it] != null }
                } else null
                val q = if (tracking and 4 != 0) {
                    require(b.remaining() >= 12)
                    b.vec().takeIf { it.finite }
                } else null
                if (pos.finite)
                    add(Munition(slot, id, rev, pos, velocity, name, observer, confidence, tracking, target, q))
            }
        }
        val frame = Snapshot(seq, tick, mode, modeVersion, air, fallback, keyframe,
            players, units, ammo(2), ammo(3), v)
        require(!b.hasRemaining())
        if (replacement != null) meta.clear()
        meta.putAll(replacement ?: pending)
        pending.clear()
        return frame
    }
}
