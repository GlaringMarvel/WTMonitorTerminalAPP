package com.fishfy.wtmonitorterminal.data.link

import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

internal fun meta(name: String, rev: Int = 1, section: Int = 0): Packet {
    val buf = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
    val fields = if (section < 2) listOf(name, "test-plane", "fighter") else listOf(name)
    buf.putShort(1).put(section.toByte()).putShort(0).putInt(rev).put(fields.size.toByte())
    for (field in fields) buf.put(field.toByteArray().size.toByte()).put(field.toByteArray())
    return Packet(META, buf.array().copyOf(buf.position()))
}

internal fun snap(seq: Int, flags: Int = 1, rev: Int = 1, valid: Int = 31, extra: Boolean = false): Packet {
    val b = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
    b.putShort(0x5744).put(2).put(flags.toByte()).putInt(seq).putLong(-1).put(0).putLong(0)
    b.putShort(1)
    repeat(3) { b.putShort(if (extra) 1 else 0) }
    repeat(if (extra) 2 else 1) {
        b.putShort(0).putInt(-2).putInt(rev).put(0).put(0).put(0).put(0).put(valid.toByte())
        b.putFloat(0f).putFloat(1f).putFloat(2f).putFloat(3f).putShort(0)
        if (flags and 4 != 0) b.putFloat(0f).putFloat(4f).putFloat(5f)
    }
    if (extra) repeat(2) { b.putShort(0).putInt(4).putInt(rev); repeat(6) { b.putFloat(it.toFloat()) } }
    return Packet(SNAP, b.array().copyOf(b.position()))
}

class ProtocolTest {
    @Test fun splitFramesUnknownTypeAndAdjacentMessages() {
        val out = ByteArrayOutputStream()
        out.send(55)
        out.send(PONG, "t0=123")
        out.send(CTRL, "cmd=token tok=ab==")
        val input = DataInputStream(object : ByteArrayInputStream(out.toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(1, len))
        })
        var total = 0
        assertEquals("123", input.receive(PONG) { total += it }.fields()["t0"])
        assertEquals("ab==", input.receive(CTRL) { total += it }.fields()["tok"])
        assertEquals(out.size(), total)
    }

    @Test fun rejectsLengthsChannelsAndTruncatedData() {
        for (n in listOf(-1, 0, 1, 262145)) {
            val bytes = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()
            assertThrows(IllegalArgumentException::class.java) { DataInputStream(bytes.inputStream()).receive(PONG) }
        }
        val out = ByteArrayOutputStream()
        out.send(PONG, "t0=5")
        assertThrows(IllegalArgumentException::class.java) { DataInputStream(out.toByteArray().inputStream()).receive(META) }
        assertThrows(EOFException::class.java) { DataInputStream(out.toByteArray().copyOf(8).inputStream()).receive(PONG) }
    }

    @Test fun metadataIsTransactionalRevisionScopedAndNotClearedByKeyframes() {
        val decoder = Decoder()
        assertNull(decoder.feed(snap(4))!!.players.single().name)
        decoder.feed(meta("联队 测试"))
        val bad = Packet(META, meta("wrong").payload + 0.toByte())
        assertThrows(IllegalArgumentException::class.java) { decoder.feed(bad) }
        assertEquals("联队 测试", decoder.feed(snap(5))!!.players.single().name)
        assertNull(decoder.feed(snap(6, rev = 2))!!.players.single().name)
        decoder.feed(meta("更新", 2))
        assertEquals("更新", decoder.feed(snap(7, rev = 2))!!.players.single().name)
    }

    @Test fun fullAirGroundAndUnsignedFields() {
        val d = Decoder()
        d.feed(meta("test", section = 2))
        val frame = d.feed(snap(-1, 5, extra = true))!!
        assertEquals(0xffffffffL, frame.seq)
        assertEquals(ULong.MAX_VALUE, frame.tick)
        assertEquals("test", frame.rockets.single().name)
        assertEquals(5f, frame.bombs.single().velocity.z)
        assertEquals(4f, frame.units.single().velocity?.y)
        val row = frame.players.single()
        assertEquals(0xfffffffeL, row.id)
        assertEquals(0, row.yaw)
        assertEquals(0, row.reload)
        assertEquals(0f, row.superTime)
        assertEquals(0, row.protect)
        assertNull(d.feed(snap(2, 1))!!.players.single().velocity)
        val unknown = d.feed(snap(1, 4, valid = 0))!!.players.single()
        assertNull(unknown.yaw)
        assertNull(unknown.velocity)
        assertNull(unknown.superTime)
        assertNull(unknown.protect)
        assertNull(unknown.reload)
    }

    @Test fun rejectsCrossedStreamsVersionAndBadCounts() {
        val d = Decoder(true)
        assertTrue(d.feed(snap(1, 2))!!.fallback)
        assertThrows(IllegalArgumentException::class.java) { d.feed(snap(2)) }
        assertThrows(IllegalArgumentException::class.java) { d.feed(meta("ammo", section = 2)) }
        assertThrows(IllegalArgumentException::class.java) { d.feed(snap(2, 2, extra = true)) }
        assertThrows(IllegalArgumentException::class.java) { d.feed(snap(2, 2).also { it.payload[25] = 65 }) }
        assertThrows(IllegalArgumentException::class.java) { d.feed(Packet(SNAP, snap(1, 2).payload.copyOf(48))) }
        val ex = assertThrows(Refused::class.java) { d.feed(snap(2, 2).also { it.payload[2] = 3 }) }
        assertEquals(1, ex.code)
        assertTrue(ex.permanent)
    }
}
