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
    seq: Int, flags: Int = 0, rev: Int = 1, valid: Int = 0x17, extra: Boolean = false,
    observers: Int = 2, confidence: Int = 1, protect: Int = 0, superTime: Float = 0f
): Packet {
    val b = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
    b.putShort(0x5744).put(VERSION_V4.toByte()).put(flags.toByte()).putInt(seq).putLong(-1).put(0).putLong(0)
    b.putShort(1)
    repeat(3) { b.putShort(if (extra) 1 else 0) }
    repeat(if (extra) 2 else 1) {
        b.putShort(0).putInt(-2).putInt(rev)
        b.put(0).put(0).put(protect.toByte()).put(valid.toByte()) // enemy, state, protect, row_flags
        b.putFloat(superTime).putFloat(1f).putFloat(2f).putFloat(3f).putShort(0)
        if (flags and 4 != 0) b.putFloat(0f).putFloat(4f).putFloat(5f)
        b.put(observers.toByte()).put(confidence.toByte())
    }
    if (extra) repeat(2) { section ->
        b.putShort(0).putInt(4).putInt(rev); repeat(6) { b.putFloat(it.toFloat()) }
        b.put(observers.toByte()).put(confidence.toByte())
        if (section == 0) b.put(0)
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
    // Write all four sections independently of the decoder to test row boundaries and capacity.
    private fun wirePage(players: Int, units: Int, guns: Int, tracking: List<Int>, bombs: Int,
                         air: Boolean = false, fallback: Boolean = false): ByteArray {
        val b = ByteBuffer.allocate(131072).order(ByteOrder.LITTLE_ENDIAN)
        val flags = (if (air) 4 else 0) or (if (fallback) 2 else 1)
        b.position(4)
        b.put(19).put(0).putShort(0x5744).put(4).put(flags.toByte()).putInt(7).putLong(1).put(0).putLong(1L shl 32)
        for (count in listOf(players, units, tracking.size, bombs)) b.putShort(count.toShort())
        fun vec(x: Float = 0f) { b.putFloat(x).putFloat(0f).putFloat(0f) }
        repeat(players + units) { i ->
            val gun = i < guns
            b.putShort((if (i < players) i else i - players).toShort()).putInt(i + 1).putInt(-1)
            b.put(1).put(0).put(1).put(if (gun) 0x37 else 0x17)
            b.putFloat(.5f)
            vec()
            b.putShort(0)
            if (air) vec(4f)
            b.put(1).put(0)
            if (gun) vec(1f)
        }
        fun ammo(slot: Int) {
            b.putShort(slot.toShort()).putInt(10000 + slot).putInt(1)
            vec(10f)
            vec(-1f)
            b.put(1).put(0)
        }
        tracking.forEachIndexed { i, bits ->
            ammo(i)
            b.put(bits.toByte())
            if (bits and 3 != 0) b.putInt(1)
            if (bits and 4 != 0) vec(5f)
        }
        repeat(bombs, ::ammo)
        b.putInt(0, b.position() - 4)
        return b.array().copyOf(b.position())
    }

    @Test fun variableTrackingTailsAndMaximumPagesEndExactlyAtTheWireBoundary() {
        fun decode(bytes: ByteArray, fallback: Boolean = false): Snapshot {
            val stream = DataInputStream(bytes.inputStream())
            val frame = Decoder(fallback).feed(stream.receive(SNAP))!!
            assertEquals(-1, stream.read())
            assertEquals(1uL shl 32, frame.modeVersion)
            return frame
        }
        val mixed = wirePage(2, 1, 1, listOf(0, 1, 4, 6), 1)
        assertEquals(369, mixed.size)
        val frame = decode(mixed)
        assertEquals(listOf(0, 1, 4, 6), frame.rockets.map { it.trackingFlags })
        assertEquals(listOf(null, 1L, null, 1L), frame.rockets.map { it.targetEntityId })
        assertEquals(listOf(null, null, 5f, 5f), frame.rockets.map { it.referencePoint?.x })
        assertEquals(1, frame.players.count { it.gunDirection != null })
        assertEquals(1, frame.units.size)
        assertEquals(1, frame.bombs.size)
        assertEquals(listOf(2, 5), decode(wirePage(1, 0, 0, listOf(2, 5), 0)).rockets.map { it.trackingFlags })
        for (bits in listOf(3, 7, 8)) {
            assertThrows(IllegalArgumentException::class.java) { decode(wirePage(1, 0, 0, listOf(bits), 0)) }
        }
        for (air in listOf(false, true)) {
            val full = wirePage(64, 768, if (air) 0 else 64, List(1024) { 5 }, 1024, air)
            assertEquals(if (air) 129447 else 120231, full.size)
            val maximum = decode(full)
            assertEquals(64, maximum.players.size)
            assertEquals(768, maximum.units.size)
            assertEquals(1024, maximum.rockets.count { it.targetEntityId == 1L && it.referencePoint?.x == 5f })
            assertEquals(1023, maximum.bombs.last().slot)
            val reduced = wirePage(64, 0, 0, emptyList(), 0, air, fallback = true)
            assertEquals(if (air) 2983 else 2215, reduced.size)
            assertEquals(64, decode(reduced, fallback = true).players.size)
        }
    }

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

    @Test fun metadataIsTransactionalRevisionScopedAndStagedBeforeKeyframes() {
        val decoder = Decoder()
        assertNull(decoder.feed(snap(4))!!.players.single().name)
        decoder.feed(meta("联队 测试"))
        val bad = Packet(META, meta("wrong").payload + 0.toByte())
        assertThrows(IllegalArgumentException::class.java) { decoder.feed(bad) }
        assertNull(decoder.feed(snap(5, flags = 1))!!.players.single().name)
        decoder.feed(meta("联队 测试"))
        assertEquals("联队 测试", decoder.feed(snap(5, flags = 1))!!.players.single().name)
        assertNull(decoder.feed(snap(6, rev = 2))!!.players.single().name)
        decoder.feed(meta("更新", 2))
        assertEquals("更新", decoder.feed(snap(7, rev = 2))!!.players.single().name)
        assertNull(decoder.feed(snap(8, flags = 1, rev = 2))!!.players.single().name)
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
        assertEquals(0f, row.superTime)
        assertEquals(0, row.protect)
        assertNull(d.feed(snap(2, 1))!!.players.single().velocity)
        val unknown = d.feed(snap(1, 4, valid = 0))!!.players.single()
        assertNull(unknown.yaw)
        assertNull(unknown.velocity)
        assertNull(unknown.superTime)
        assertNull(unknown.protect)
    }

    @Test fun protectionTimeFlagsAndRevisionsRemainIndependentWithoutPadding() {
        val decoder = Decoder()
        decoder.feed(meta("max", rev = -1))
        val raw = snap(1, rev = -1, valid = 0x12, protect = 7, superTime = 1.25f)
        assertEquals(33 + 34, raw.payload.size)
        val row = decoder.feed(raw)!!.players.single()
        assertEquals(0xffffffffL, row.revision)
        assertEquals("max", row.name)
        assertEquals(7, row.protect)
        assertEquals(1.25f, row.superTime)
        assertNull(row.yaw)
        decoder.feed(meta("zero", rev = 0))
        val timeOnly = decoder.feed(snap(2, rev = 0, valid = 2, protect = 9, superTime = 2.5f))!!.players.single()
        assertEquals("zero", timeOnly.name)
        assertNull(timeOnly.protect)
        assertEquals(2.5f, timeOnly.superTime)
        val shield = decoder.feed(snap(3, valid = 0x10, protect = 0, superTime = 1f))!!.players.single()
        assertEquals(0, shield.protect)
        assertNull(shield.superTime)
        assertNull(decoder.feed(snap(4, superTime = Float.NaN))!!.players.single().superTime)
        for (invalid in listOf(0x08, 0x18, 0x38, 0x40, 0x80)) {
            assertThrows(IllegalArgumentException::class.java) { decoder.feed(snap(1, valid = invalid)) }
        }
        val payload = raw.payload
        for (bad in listOf(payload.copyOf(payload.size - 1), payload + 0.toByte(),
            payload.copyOfRange(0, 45) + 0.toByte() + payload.copyOfRange(45, payload.size))) {
            assertThrows(IllegalArgumentException::class.java) { decoder.feed(Packet(SNAP, bad)) }
        }
    }

    @Test fun handshakeValidatesExactTokensBeforeFoldingOrdinaryExtensions() {
        fun response(type: Int, text: String, request: Boolean = true) =
            Packet(type, text.toByteArray()).handshake(request)
        for (type in listOf(WELCOME, DACK)) {
            val prefix = if (type == DACK) "ok=1 " else ""
            val good = prefix + "snap_layout=2  v=4"
            assertEquals("first", response(type, "$good ext=first ext=second nick=")["ext"])
            assertEquals("0", response(type, "$good lz4=0", false)["lz4"])
            assertEquals("1", response(type, "$good lz4=1")["lz4"])
            assertThrows(IllegalArgumentException::class.java) { response(type, "$good lz4=1", false) }
            for (bad in listOf("v=4", "snap_layout=2", "v=3 snap_layout=2", "v=2 snap_layout=2",
                "v=04 snap_layout=2", "v=4 snap_layout=02", "v=4 snap_layout=1", "snap_v=4 snap_layout=2")) {
                assertEquals(1, assertThrows(Refused::class.java) { response(type, prefix + bad) }.code)
            }
            for (suffix in listOf("v=4", "v=3", "v", "v=", "snap_layout=2", "snap_layout=1",
                "snap_layout=", "snap_layout", "lz4", "lz4=", "lz4=01", "lz4=2", "lz4=1 lz4=1",
                "lz4=0 lz4=1", "code=0 code=0", "code=", "code=00", "code=4", "ok=1 ok=1")) {
                assertThrows(suffix, IllegalArgumentException::class.java) { response(type, "$good $suffix") }
            }
        }
        for (ok in listOf("", "ok=0", "ok=01")) {
            assertThrows(Refused::class.java) { response(DACK, "$ok v=4 snap_layout=2") }
        }
        assertEquals(4, assertThrows(Refused::class.java) { response(DACK, "ok=0 code=4") }.code)
    }

    @Test fun rejectsCrossedStreamsVersionAndBadCounts() {
        val d = Decoder(fallback = true)
        assertTrue(d.feed(snap(1, 2))!!.fallback)
        assertThrows(IllegalArgumentException::class.java) { d.feed(snap(2)) }
        assertThrows(IllegalArgumentException::class.java) { d.feed(meta("ammo", section = 2)) }
        assertThrows(IllegalArgumentException::class.java) { d.feed(snap(2, 2, extra = true)) }
        assertThrows(IllegalArgumentException::class.java) { d.feed(snap(2, 2).also { it.payload[25] = 65 }) }
        assertThrows(IllegalArgumentException::class.java) { d.feed(Packet(SNAP, snap(1, 2).payload.copyOf(48))) }
        assertThrows(IllegalArgumentException::class.java) { d.feed(snap(2, 2).also { it.payload[2] = 3 }) }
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

    @Test fun layoutTwoHasObservationsOnAllRowsAndRejectsOlderVersions() {
        val decoder = Decoder()
        decoder.feed(meta("v4", section = 2))
        val frame = decoder.feed(snap(9, 5, extra = true, observers = 7, confidence = 3))!!
        assertEquals(4, frame.version)
        val row = frame.players.single()
        assertEquals(7, row.observerCount)
        assertEquals(3, row.confidenceFlags)
        assertEquals("v4", frame.rockets.single().name)
        assertEquals(7, frame.rockets.single().observerCount)
        assertEquals(3, frame.rockets.single().confidenceFlags)
        assertEquals(7, frame.units.single().observerCount)
        assertEquals(3, frame.bombs.single().confidenceFlags)

        for (v in listOf(0, 2, 3, 5)) {
            assertThrows(IllegalArgumentException::class.java) { Decoder(version = v) }
            assertThrows(IllegalArgumentException::class.java) {
                decoder.feed(snap(1).also { it.payload[2] = v.toByte() })
            }
        }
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

        val decoder = Decoder(lz4 = true)
        val raw = snap(3, observers = 4, confidence = 2)
        val compressed = decoder.feed(Packet(SNAP, lz4Literal(raw.payload), FRAME_FLAG_LZ4))!!
        assertEquals(4, compressed.version)
        assertEquals(4, compressed.players.single().observerCount)
        assertEquals(2, compressed.players.single().confidenceFlags)
        // 下一帧不压缩也必须照常解析：不能因为协商了 lz4 就假定每帧压缩。
        val plain = decoder.feed(snap(4, confidence = 0))!!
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
        val d = Decoder()
        assertThrows(IllegalArgumentException::class.java) { d.feed(Packet(SNAP, snap(1).payload, 1)) }
        assertThrows(IllegalArgumentException::class.java) {
            Decoder(lz4 = true).feed(Packet(SNAP, lz4Literal(snap(1).payload), 0x81))
        }
        for (block in listOf(byteArrayOf(1, 0, 0, 0), byteArrayOf(5, 0, 0, 0, 0, 0, 0),
            byteArrayOf(2, 0, 0, 0, 0x10, 1), byteArrayOf(1, 0, 0, 0, 0x20, 1, 2))) {
            assertThrows(IllegalArgumentException::class.java) { decompressLz4Block(block) }
        }
        assertThrows(IllegalArgumentException::class.java) { d.feed(Packet(META, byteArrayOf(0, 0), FRAME_FLAG_LZ4)) }
        assertThrows(IllegalArgumentException::class.java) {
            d.feed(Packet(META, byteArrayOf(0, 0, 0)))
        }
        // 声明 2 条玩家记录却只给 1 条：长度必须严格一致。
        val badCount = snap(1).payload.copyOf()
        badCount[25] = 2
        assertThrows(IllegalArgumentException::class.java) { d.feed(Packet(SNAP, badCount)) }
    }

    @Test fun airFallbackIsPlayersOnlyAndDecodesWhenCompressed() {
        val d = Decoder(fallback = true, lz4 = true)
        val raw = snap(1, flags = 7, observers = 5, confidence = 1)
        val compressed = d.feed(Packet(SNAP, lz4Literal(raw.payload), FRAME_FLAG_LZ4))!!
        assertEquals(33 + 46, raw.payload.size)
        assertTrue(compressed.air)
        assertTrue(compressed.fallback)
        assertTrue(compressed.keyframe)
        assertEquals(5, compressed.players.single().observerCount)
        assertThrows(IllegalArgumentException::class.java) { d.feed(snap(2, flags = 3, extra = true)) }
    }

    @Test fun badCompressedSnapCannotCommitItsStagedNamesOrDamageThePreviousRoom() {
        val decoder = Decoder(version = 4, lz4 = true)
        decoder.feed(meta("first"))
        decoder.feed(snap(1, flags = 1))
        val badName = meta("x").payload.apply { this[11] = 0xff.toByte() }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) { decoder.feed(Packet(META, badName)) }
        decoder.feed(meta("staged"))
        assertThrows(IllegalArgumentException::class.java) {
            decoder.feed(Packet(SNAP, byteArrayOf(1, 0, 0, 0), FRAME_FLAG_LZ4))
        }
        assertEquals("first", decoder.feed(snap(2))!!.players.single().name)
        val unitGun = snap(3, extra = true).also { it.payload[33 + 34 + 13] = 32 }
        for (bad in listOf(unitGun, snap(3, flags = 4, valid = 32),
            snap(3, flags = 2, valid = 32))) {
            val dec = if (bad.payload[3].toInt() == 2) Decoder(true, 4) else decoder
            assertThrows(IllegalArgumentException::class.java) { dec.feed(bad) }
        }
    }
}
