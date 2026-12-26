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

// 下游协议版本：v2 为旧版；v3 在每条记录末尾追加 observer_count/confidence_flags，
// 并可协商 LZ4 块压缩。Hub 同时接受 v2/v3；客户端优先 v3，旧 Hub 拒绝时回退 v2。
internal const val VERSION_V2 = 2
internal const val VERSION_V3 = 3
internal const val VERSION = VERSION_V3

// 外层帧 flags：只有 Snapshot(19) 可以置位，payload 为 [u32 LE raw_len][LZ4 裸块]。
internal const val FRAME_FLAG_LZ4 = 0x80

// v3 记录末尾 confidence_flags 的位定义。
internal const val CONFIDENCE_STALE = 0x01
internal const val CONFIDENCE_EXTRAPOLATED = 0x02

internal class Refused(val code: Int) : IOException(when (code) {
    0 -> "服务器关闭连接"
    1 -> "协议版本不兼容"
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
    val permanent get() = code == 1 || code == 2
}

internal class Packet(val type: Int, val payload: ByteArray, val flags: Int = 0) {
    fun fields(): Map<String, String> {
        require(payload.size <= 65536)
        val result = LinkedHashMap<String, String>()
        for (word in payload.decodeToString(throwOnInvalidSequence = true).split(' ')) {
            if (word.isEmpty()) continue
            val i = word.indexOf('=')
            if (i > 0) {
                val key = word.substring(0, i)
                // 与 Hub ParseKV 一致：只按字面空格切分，跳过连续空格，同名键首次出现者生效。
                if (key !in result) result[key] = word.substring(i + 1)
            }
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
        if (type == BYE || type == DBYE) throw Refused(msg.fields()["code"]?.toInt() ?: 0)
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
    require(payload.size >= 4) { "LZ4 数据不足" }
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
    val reload: Int?, val protect: Int?, val superTime: Float?,
    val name: String?, val vehicle: String?, val type: String?,
    // 仅 v3 记录末尾携带；v2 无此字段时为 null。
    val observerCount: Int? = null, val confidenceFlags: Int? = null
)

data class Munition(
    val slot: Int, val id: Long, val revision: Long, val position: Vec3, val velocity: Vec3, val name: String?,
    val observerCount: Int? = null, val confidenceFlags: Int? = null
)

data class Snapshot(
    val seq: Long, val tick: ULong, val mode: Int, val modeVersion: ULong,
    val air: Boolean, val fallback: Boolean, val keyframe: Boolean,
    val players: List<Entity>, val units: List<Entity>, val rockets: List<Munition>, val bombs: List<Munition>,
    val version: Int = 2
)

private fun ByteBuffer.u8() = get().toInt() and 255
private fun ByteBuffer.u16() = short.toInt() and 65535
private fun ByteBuffer.u32() = int.toLong() and 0xffffffffL
private fun ByteBuffer.vec() = Vec3(float, float, float)
private val limits = intArrayOf(64, 768, 1024, 1024)

/**
 * @param fallback 降级流（仅玩家段，SNAP flags 必须带 0x02）
 * @param version 协商得到的下游协议版本（2/3）；0 表示接受任一受支持版本（测试便利，生产必须显式传入）
 */
internal class Decoder(private val fallback: Boolean = false, private val version: Int = 0) {
    private data class Names(val rev: Long, val values: List<String>)
    private val meta = mutableMapOf<Int, Names>()

    init {
        require(version == 0 || version == VERSION_V2 || version == VERSION_V3)
    }

    fun feed(packet: Packet): Snapshot? {
        if (packet.type == META) {
            require(packet.flags == 0) { "META 不支持压缩标志" }
            mergeMeta(ByteBuffer.wrap(packet.payload).order(ByteOrder.LITTLE_ENDIAN))
            return null
        }
        require(packet.type == SNAP)
        require(packet.flags and FRAME_FLAG_LZ4.inv() == 0) { "SNAP 帧标志错误" }
        // 必须每帧按帧头 flags dynamic 决定是否解压，不能假设 v3 每帧都压缩。
        val payload = if (packet.flags and FRAME_FLAG_LZ4 != 0) decompressLz4Block(packet.payload) else packet.payload
        return snapshot(ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN))
    }

    private fun key(section: Int, slot: Int): Int {
        require(section in 0..3 && slot < limits[section] && (!fallback || section == 0))
        return section * 1024 + slot
    }

    private fun mergeMeta(b: ByteBuffer) {
        val count = b.u16()
        require(count <= limits.sum())
        val changes = mutableMapOf<Int, Names>()
        repeat(count) {
            val section = b.u8()
            val k = key(section, b.u16())
            val revision = b.u32()
            val n = b.u8()
            require(n == if (section < 2) 3 else 1)
            val names = List(n) { String(ByteArray(b.u8()).also { b.get(it) }, Charsets.UTF_8) }
            changes[k] = Names(revision, names)
        }
        require(!b.hasRemaining())
        meta.putAll(changes)
    }

    private fun snapshot(b: ByteBuffer): Snapshot {
        require(b.remaining() >= 33 && b.u16() == 0x5744)
        val snapshotVersion = b.u8()
        if ((snapshotVersion != VERSION_V2 && snapshotVersion != VERSION_V3) ||
            (version != 0 && snapshotVersion != version)) throw Refused(1)
        val flags = b.u8()
        val air = flags and 4 != 0
        require((flags and 2 != 0) == fallback)
        val seq = b.u32()
        val tick = b.long.toULong()
        val mode = b.u8()
        val modeVersion = b.long.toULong()
        val counts = IntArray(4) { b.u16() }
        require(counts.indices.all { counts[it] <= limits[it] })
        require(!fallback || counts.sum() == counts[0])
        val v3 = snapshotVersion == VERSION_V3
        val entityBytes = (if (air) 45 else 33) + (if (v3) 2 else 0)
        val ammoBytes = 34 + (if (v3) 2 else 0)
        val size = (counts[0] + counts[1]) * entityBytes + (counts[2] + counts[3]) * ammoBytes
        require(b.remaining() == size)

        fun entities(section: Int) = buildList {
            repeat(counts[section]) {
                val slot = b.u16()
                val id = b.u32()
                val rev = b.u32()
                val names = meta[key(section, slot)]?.takeIf { it.rev == rev }?.values
                val enemy = b.u8() != 0
                val state = b.u8()
                val reload = b.u8()
                val protect = b.u8()
                val valid = b.u8()
                val time = b.float
                val pos = b.vec()
                val yaw = b.u16()
                val velocity = if (air) b.vec() else null
                val observer = if (v3) b.u8() else null
                val confidence = if (v3) b.u8() else null
                if (pos.finite) add(Entity(slot, id, rev, enemy, state, valid, pos,
                    yaw.takeIf { valid and 4 != 0 }, velocity?.takeIf { valid and 1 != 0 && it.finite },
                    reload.takeIf { valid and 8 != 0 }, protect.takeIf { valid and 16 != 0 },
                    time.takeIf { valid and 2 != 0 && it.isFinite() },
                    names?.get(0), names?.get(1), names?.get(2), observer, confidence))
            }
        }
        fun ammo(section: Int) = buildList {
            repeat(counts[section]) {
                val slot = b.u16()
                val id = b.u32()
                val rev = b.u32()
                val name = meta[key(section, slot)]?.takeIf { it.rev == rev }?.values?.first()
                val pos = b.vec()
                val velocity = b.vec()
                val observer = if (v3) b.u8() else null
                val confidence = if (v3) b.u8() else null
                if (pos.finite && velocity.finite) add(Munition(slot, id, rev, pos, velocity, name,
                    observer, confidence))
            }
        }
        return Snapshot(seq, tick, mode, modeVersion, air, fallback, flags and 1 != 0,
            entities(0), entities(1), ammo(2), ammo(3), snapshotVersion)
    }
}
