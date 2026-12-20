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
internal const val VERSION = 2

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

internal class Packet(val type: Int, val payload: ByteArray) {
    fun fields(): Map<String, String> {
        require(payload.size <= 65536)
        return buildMap {
            for (word in payload.decodeToString(throwOnInvalidSequence = true).split(Regex("\\s+"))) {
                val i = word.indexOf('=')
                if (i > 0) put(word.substring(0, i), word.substring(i + 1))
            }
        }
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
        readUnsignedByte()
        val msg = Packet(type, ByteArray(size - 2).also { readFully(it) })
        onBytes(size + 4)
        if (type == BYE || type == DBYE) throw Refused(msg.fields()["code"]?.toInt() ?: 0)
        if (type in allowed) return msg
        require(type !in 1..9 && type !in 16..21)
    }
}

data class Vec3(val x: Float, val y: Float, val z: Float) {
    val finite get() = x.isFinite() && y.isFinite() && z.isFinite()
}

data class Entity(
    val slot: Int, val id: Long, val revision: Long, val enemy: Boolean, val state: Int,
    val flags: Int, val position: Vec3, val yaw: Int?, val velocity: Vec3?,
    val reload: Int?, val protect: Int?, val superTime: Float?,
    val name: String?, val vehicle: String?, val type: String?
)

data class Munition(
    val slot: Int, val id: Long, val revision: Long, val position: Vec3, val velocity: Vec3, val name: String?
)

data class Snapshot(
    val seq: Long, val tick: ULong, val mode: Int, val modeVersion: ULong,
    val air: Boolean, val fallback: Boolean, val keyframe: Boolean,
    val players: List<Entity>, val units: List<Entity>, val rockets: List<Munition>, val bombs: List<Munition>
)

private fun ByteBuffer.u8() = get().toInt() and 255
private fun ByteBuffer.u16() = short.toInt() and 65535
private fun ByteBuffer.u32() = int.toLong() and 0xffffffffL
private fun ByteBuffer.vec() = Vec3(float, float, float)
private val limits = intArrayOf(64, 768, 1024, 1024)

internal class Decoder(private val fallback: Boolean = false) {
    private data class Names(val rev: Long, val values: List<String>)
    private val meta = mutableMapOf<Int, Names>()

    fun feed(packet: Packet): Snapshot? {
        val input = ByteBuffer.wrap(packet.payload).order(ByteOrder.LITTLE_ENDIAN)
        if (packet.type == META) {
            mergeMeta(input)
            return null
        }
        require(packet.type == SNAP)
        return snapshot(input)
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
        if (b.u8() != VERSION) throw Refused(1)
        val flags = b.u8()
        val air = flags and 4 != 0
        require((flags and 2 != 0) == fallback)
        val seq = b.u32()
        val tick = b.long.toULong()
        val mode = b.u8()
        val version = b.long.toULong()
        val counts = IntArray(4) { b.u16() }
        require(counts.indices.all { counts[it] <= limits[it] })
        require(!fallback || counts.sum() == counts[0])
        val size = (counts[0] + counts[1]) * (if (air) 45 else 33) + (counts[2] + counts[3]) * 34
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
                if (pos.finite) add(Entity(slot, id, rev, enemy, state, valid, pos,
                    yaw.takeIf { valid and 4 != 0 }, velocity?.takeIf { valid and 1 != 0 && it.finite },
                    reload.takeIf { valid and 8 != 0 }, protect.takeIf { valid and 16 != 0 },
                    time.takeIf { valid and 2 != 0 && it.isFinite() },
                    names?.get(0), names?.get(1), names?.get(2)))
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
                if (pos.finite && velocity.finite) add(Munition(slot, id, rev, pos, velocity, name))
            }
        }
        return Snapshot(seq, tick, mode, version, air, fallback, flags and 1 != 0,
            entities(0), entities(1), ammo(2), ammo(3))
    }
}
