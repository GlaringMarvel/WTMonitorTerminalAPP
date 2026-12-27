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

internal fun snap(
    seq: Int, flags: Int = 1, rev: Int = 1, valid: Int = 31, extra: Boolean = false,
    version: Int = 2, observers: Int = 2, confidence: Int = 1
): Packet {
    val b = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
    b.putShort(0x5744).put(version.toByte()).put(flags.toByte()).putInt(seq).putLong(-1).put(0).putLong(0)
    b.putShort(1)
    repeat(3) { b.putShort(if (extra) 1 else 0) }
    repeat(if (extra) 2 else 1) {
        b.putShort(0).putInt(-2).putInt(rev).put(0).put(0).put(0).put(0).put(valid.toByte())
        b.putFloat(0f).putFloat(1f).putFloat(2f).putFloat(3f).putShort(0)
        if (flags and 4 != 0) b.putFloat(0f).putFloat(4f).putFloat(5f)
        if (version == VERSION_V3) b.put(observers.toByte()).put(confidence.toByte())
    }
    if (extra) repeat(2) {
        b.putShort(0).putInt(4).putInt(rev); repeat(6) { b.putFloat(it.toFloat()) }
        if (version == VERSION_V3) b.put(observers.toByte()).put(confidence.toByte())
    }
    return Packet(SNAP, b.array().copyOf(b.position()))
}

/** 测试用：仅字面量的合法 LZ4 block（含 4B LE raw_len 前缀）。 */
internal fun lz4Literal(raw: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    if (raw.size < 15) out.write(raw.size shl 4) else {
        out.write(0xF0)
        var remaining = raw.size - 15
        while (remaining >= 255) { out.write(255); remaining -= 255 }
        out.write(remaining)
    }
    out.write(raw)
    val block = out.toByteArray()
    return ByteBuffer.allocate(block.size + 4).order(ByteOrder.LITTLE_ENDIAN).putInt(raw.size).put(block).array()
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
        val d = Decoder(true, VERSION_V2)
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

    @Test fun textFieldsUseFirstValueAndNickUsesPathPercentEncoding() {
        val fields = Packet(PONG, "v=3  v=2 key=abc cid=x=y z=4\t5".toByteArray()).fields()
        assertEquals("3", fields["v"])
        assertEquals("abc", fields["key"])
        assertEquals("x=y", fields["cid"])
        assertEquals("4\t5", fields["z"])
        assertEquals("Test%20Pilot+1", encodeNick("Test Pilot+1"))
        assertEquals("%E7%8E%A9%E5%AE%B6", encodeNick("玩家"))
        assertEquals("a%2Fb%3Fc", encodeNick("a/b?c"))
    }

    @Test fun statsDistinguishesClearingNickFromOmittingIt() {
        val out = ByteArrayOutputStream()
        out.send(STATS, "nick=${encodeNick("")}")
        out.send(STATS)
        val input = DataInputStream(out.toByteArray().inputStream())
        val clear = input.receive(STATS)
        assertArrayEquals("nick=".toByteArray(), clear.payload)
        assertEquals(mapOf("nick" to ""), clear.fields())
        assertFalse(input.receive(STATS).fields().containsKey("nick"))
    }

    @Test fun v3RowsAppendObserverAndConfidenceForV3Only() {
        val decoder = Decoder(version = VERSION_V3)
        decoder.feed(meta("v3", section = 2))
        val frame = decoder.feed(snap(9, 5, extra = true, version = 3, observers = 7, confidence = 3))!!
        assertEquals(3, frame.version)
        val row = frame.players.single()
        assertEquals(7, row.observerCount)
        assertEquals(3, row.confidenceFlags)
        assertEquals("v3", frame.rockets.single().name)
        assertEquals(7, frame.rockets.single().observerCount)
        assertEquals(3, frame.rockets.single().confidenceFlags)
        assertEquals(7, frame.units.single().observerCount)
        assertEquals(3, frame.bombs.single().confidenceFlags)

        // v2 不追加这两字节，解析结果必须为 null。
        val v2 = Decoder(version = VERSION_V2).feed(snap(1))!!.players.single()
        assertNull(v2.observerCount)
        assertNull(v2.confidenceFlags)

        // 协商 v2 的连接收到 v3 帧（或反之）应报 BadVersion。
        val ex = assertThrows(Refused::class.java) { Decoder(version = VERSION_V2).feed(snap(1, version = 3)) }
        assertEquals(1, ex.code)
        val other = assertThrows(Refused::class.java) { Decoder(version = VERSION_V3).feed(snap(1)) }
        assertEquals(1, other.code)
    }

    @Test fun lz4CompressedFrameIsDecodedPerFrameFlag() {
        val compiled = byteArrayOf(
            0xFF.toByte(), 0x08, 0x70, 0x6C, 0x61, 0x79, 0x65, 0x72, 0x2D, 0x30, 0x31, 0x20, 0x70, 0x6F,
            0x73, 0x3D, 0x31, 0x30, 0x2C, 0x32, 0x30, 0x2C, 0x33, 0x30, 0x3B, 0x17, 0x00, 0x32, 0x2F,
            0x61, 0x62, 0x02, 0x00, 0x66, 0x50, 0x62, 0x61, 0x62, 0x61, 0x62,
        )
        val rawFixture = ("player-01 pos=10,20,30;".repeat(4) + "ab".repeat(64)).toByteArray()
        val wrapped = ByteBuffer.allocate(compiled.size + 4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(rawFixture.size).put(compiled).array()
        assertArrayEquals(rawFixture, decompressLz4Block(wrapped))

        val decoder = Decoder(version = VERSION_V3)
        val raw = snap(3, version = 3, observers = 4, confidence = 2)
        val compressed = decoder.feed(Packet(SNAP, lz4Literal(raw.payload), FRAME_FLAG_LZ4))!!
        assertEquals(3, compressed.version)
        assertEquals(4, compressed.players.single().observerCount)
        assertEquals(2, compressed.players.single().confidenceFlags)
        // 下一帧不压缩也必须照常解析：不能因为协商了 lz4 就假定每帧压缩。
        val plain = decoder.feed(snap(4, version = 3, confidence = 0))!!
        assertEquals(0, plain.players.single().confidenceFlags)
    }

    @Test fun lz4BoundsAndInvalidFlagsAreRejected() {
        for (raw in listOf(0, -1, 262145)) {
            val bad = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).putInt(raw).put(0).array()
            assertThrows(IllegalArgumentException::class.java) { decompressLz4Block(bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { decompressLz4Block(byteArrayOf(1, 0, 0)) }
        val payload = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).putInt(100).put(0).array()
        assertThrows(IllegalArgumentException::class.java) { decompressLz4Block(payload) }
        val d = Decoder(version = VERSION_V3)
        assertThrows(IllegalArgumentException::class.java) { d.feed(Packet(SNAP, snap(1, version = 3).payload, 1)) }
        assertThrows(IllegalArgumentException::class.java) { d.feed(Packet(META, byteArrayOf(0, 0), FRAME_FLAG_LZ4)) }
        assertThrows(IllegalArgumentException::class.java) {
            d.feed(Packet(META, byteArrayOf(0, 0, 0)))
        }
        // v3 声明 2 条玩家记录却只给 1 条：长度必须严格一致。
        val badCount = snap(1, version = 3).payload.copyOf()
        badCount[25] = 2
        assertThrows(IllegalArgumentException::class.java) { d.feed(Packet(SNAP, badCount)) }
    }

    @Test fun v3FallbackIsPlayersOnlyAndDecodesWhenCompressed() {
        val d = Decoder(true, VERSION_V3)
        val raw = snap(1, flags = 3, version = 3, observers = 5, confidence = 1)
        val compressed = d.feed(Packet(SNAP, lz4Literal(raw.payload), FRAME_FLAG_LZ4))!!
        assertTrue(compressed.fallback)
        assertTrue(compressed.keyframe)
        assertEquals(5, compressed.players.single().observerCount)
        assertThrows(IllegalArgumentException::class.java) { d.feed(snap(2, flags = 3, extra = true, version = 3)) }
    }
}
