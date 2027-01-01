package com.fishfy.wtmonitorterminal.data.link

import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal object ViewerFixtures {
    fun bytes(name: String) = requireNotNull(javaClass.getResourceAsStream("/frontend-v4/$name")).use { it.readBytes() }
    val index by lazy { JSONObject(bytes("expected.json").decodeToString()) }

    fun replay(name: String, check: (Snapshot, JSONObject) -> Unit) {
        val spec = index.getJSONObject(name)
        assertEquals(SNAP_LAYOUT, spec.getInt("snap_layout"))
        val decoder = Decoder(spec.getBoolean("fallback"), spec.getInt("version"), spec.getBoolean("lz4_negotiated"))
        val frames = spec.getJSONArray("frames")
        val input = DataInputStream(bytes(name).inputStream())
        for (i in 0 until frames.length()) {
            val expected = frames.getJSONObject(i)
            assertEquals(expected.getInt("wire_offset"), spec.getInt("wire_bytes") - input.available())
            val packet = input.receive(META, SNAP)
            assertEquals(expected.getInt("type"), packet.type)
            assertEquals(expected.getInt("wire_bytes"), packet.payload.size + 6)
            assertEquals(expected.getInt("flags"), packet.flags)
            val rawSize = if (packet.flags == FRAME_FLAG_LZ4) decompressLz4Block(packet.payload).size else packet.payload.size
            assertEquals(expected.getInt("raw_payload_bytes"), rawSize)
            val snap = decoder.feed(packet)
            if (packet.type == META) assertNull(snap) else check(requireNotNull(snap), expected)
        }
        assertEquals(-1, input.read())
    }

    fun load(number: String): List<Snapshot> = buildList {
        replay(index.keys().asSequence().single { it.startsWith("$number-") }) { frame, _ -> add(frame) }
    }
}

class FrontendV4FixtureTest {
    private fun JSONObject.vector(key: String): Vec3? = optJSONArray(key)?.let {
        Vec3(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getDouble(2).toFloat())
    }

    @Test fun completeViewerStreamsAndRejectedFrames() {
        val index = ViewerFixtures.index
        assertEquals(31, index.length())
        for (name in index.keys()) {
            val file = index.getJSONObject(name)
            val data = ViewerFixtures.bytes(name)
            assertEquals(name, file.getInt("wire_bytes"), data.size)
            assertEquals(name, file.getString("sha256"), MessageDigest.getInstance("SHA-256")
                .digest(data).joinToString("") { "%02x".format(it) })
            if (file.has("reject")) {
                val decoder = Decoder(fallback = file.optBoolean("fallback"), lz4 = true)
                val input = DataInputStream(data.inputStream())
                if (file.getString("reject") == "version") assertNull(decoder.feed(input.receive(META)))
                val packet = input.receive(SNAP)
                assertThrows(name, IllegalArgumentException::class.java) { decoder.feed(packet) }
                assertEquals(-1, input.read())
                continue
            }
            ViewerFixtures.replay(name) { frame, expected ->
                val header = expected.getJSONObject("header")
                assertEquals(header.getInt("version"), frame.version)
                assertEquals(header.getLong("seq"), frame.seq)
                assertEquals(header.getLong("time_ms").toULong(), frame.tick)
                assertEquals(header.getLong("revision").toULong(), frame.modeVersion)
                assertEquals(header.getInt("mode"), frame.mode)
                assertEquals(header.getInt("snap_flags"), (if (frame.keyframe) 1 else 0) +
                    (if (frame.fallback) 2 else 0) + (if (frame.air) 4 else 0))
                var offset = 33
                fun row(rows: JSONArray, i: Int, size: Int, slot: Int, id: Long, rev: Long,
                        position: Vec3, observers: Int?, confidence: Int?): JSONObject {
                    val obj = rows.getJSONObject(i)
                    assertEquals(offset, obj.getInt("offset"))
                    assertEquals(size, obj.getInt("row_bytes"))
                    offset += size
                    assertEquals(obj.getInt("slot"), slot)
                    assertEquals(obj.getLong("entity_id"), id)
                    assertEquals(obj.getLong("rev"), rev)
                    assertEquals(obj.vector("pos"), position)
                    assertEquals(obj.opt("observer_count") as? Int, observers)
                    assertEquals(obj.opt("confidence_flags") as? Int, confidence)
                    return obj
                }
                val counts = header.getJSONArray("counts")
                assertEquals(List(4) { counts.getInt(it) },
                    listOf(frame.players.size, frame.units.size, frame.rockets.size, frame.bombs.size))
                for ((key, list) in listOf("players" to frame.players, "units" to frame.units)) {
                    val rows = expected.getJSONArray(key)
                    assertEquals(rows.length(), list.size)
                    list.forEachIndexed { i, e ->
                        val size = (if (frame.air) 46 else 34) + (if (e.flags and 0x20 != 0) 12 else 0)
                        val obj = row(rows, i, size, e.slot, e.id, e.revision, e.position, e.observerCount, e.confidenceFlags)
                        val names = obj.optJSONArray("strings")
                        assertEquals(List(3) { names?.getString(it) }, listOf(e.name, e.vehicle, e.type))
                        assertEquals(obj.getInt("enemy") == 1, e.enemy)
                        assertEquals(obj.getInt("state"), e.state)
                        assertEquals(obj.getInt("row_flags"), e.flags)
                        assertEquals(obj.opt("yaw") as? Int, e.yaw)
                        assertEquals(obj.opt("protect") as? Int, e.protect)
                        assertEquals((obj.opt("super_time") as? Number)?.toFloat(), e.superTime)
                        assertEquals(obj.vector("air_vel"), e.velocity)
                        assertEquals(obj.vector("gun_direction"), e.gunDirection)
                    }
                }
                for ((key, list) in listOf("rockets" to frame.rockets, "bombs" to frame.bombs)) {
                    val rows = expected.getJSONArray(key)
                    assertEquals(rows.length(), list.size)
                    list.forEachIndexed { i, m ->
                        val size = (if (key == "rockets") 37 else 36) +
                            (if (m.trackingFlags and 3 != 0) 4 else 0) + (if (m.trackingFlags and 4 != 0) 12 else 0)
                        val obj = row(rows, i, size, m.slot, m.id, m.revision, m.position, m.observerCount, m.confidenceFlags)
                        assertEquals(obj.getJSONArray("strings").getString(0), m.name)
                        assertEquals(obj.vector("vel"), m.velocity)
                        assertEquals(obj.optInt("tracking_flags", 0), m.trackingFlags)
                        assertEquals((obj.opt("target_entity_id") as? Number)?.toLong(), m.targetEntityId)
                        assertEquals(obj.vector("reference_point"), m.referencePoint)
                    }
                }
                assertEquals(expected.getInt("raw_payload_bytes"), offset)
            }
        }
    }

    @Test fun optionalTailsFailIndependentlyAndLeaveLaterRowsAligned() {
        val input = DataInputStream(ViewerFixtures.bytes("01-ground-v4.bin").inputStream())
        input.receive(META)
        val raw = input.receive(SNAP).payload
        val compressed = DataInputStream(ViewerFixtures.bytes("02-ground-v4-lz4.bin").inputStream())
        compressed.receive(META)
        val packed = compressed.receive(SNAP)
        assertEquals(251, raw.size)
        assertArrayEquals(raw, decompressLz4Block(packed.payload))
        assertThrows(IllegalArgumentException::class.java) { Decoder(version = 4).feed(packed) }
        // Fixture 01 has entities at 33/67, first gun at 101, R0 at 113, target at 150 and Q at 154.
        fun changed(edit: ByteBuffer.() -> Unit): Snapshot {
            val buf = ByteBuffer.wrap(raw.clone()).order(ByteOrder.LITTLE_ENDIAN).apply(edit)
            return Decoder(version = 4).feed(Packet(SNAP, buf.array()))!!
        }
        for (invalid in listOf(changed { put(33 + 11, 2) }, changed { putInt(67 + 2, 1) },
            changed { putInt(67 + 2, 1); putFloat(67 + 18, Float.NaN) },
            changed { putInt(67 + 2, 1); put(67 + 11, 2) },
            changed { putFloat(33 + 18, Float.NaN) }, changed { putInt(150, 0) },
            changed { putInt(150, 99) }, changed { putInt(113 + 2, 0) })) {
            assertNull(invalid.rockets.first().targetEntityId)
            assertNotNull(invalid.rockets.first().referencePoint)
            assertEquals(2, invalid.rockets.size)
        }
        val broken = changed { putFloat(101, 8f); putFloat(154, Float.NEGATIVE_INFINITY) }
        assertNull(broken.players[1].gunDirection)
        assertNull(broken.rockets.first().referencePoint)
        assertEquals(1L, broken.rockets.first().targetEntityId)
        assertNotNull(broken.rockets[1].referencePoint)
        assertEquals(1, broken.bombs.size)
        for (bad in listOf(raw.copyOf(153), raw.copyOf(165), raw.clone().apply { this[0] = 0 },
            raw.clone().apply { this[3] = 9 }, raw.clone().apply { this[46] = 64 })) {
            assertThrows(IllegalArgumentException::class.java) { Decoder(version = 4).feed(Packet(SNAP, bad)) }
        }
    }

    @Test fun handoffFramesMatchTheUncompressedLayoutAndRequireTheirOwnChannel() {
        fun data(name: String): Packet {
            val input = DataInputStream(ViewerFixtures.bytes(name).inputStream())
            input.receive(META)
            return input.receive(SNAP)
        }
        val d1 = data("17-d1-v4.bin")
        val z1 = data("18-z1-v4.bin")
        assertEquals(168, d1.payload.size)
        assertArrayEquals(d1.payload, decompressLz4Block(z1.payload))
        assertEquals(ViewerFixtures.load("17"), ViewerFixtures.load("18"))
        assertThrows(IllegalArgumentException::class.java) { Decoder().feed(z1) }
        val f1 = DataInputStream(ViewerFixtures.bytes("19-f1-v4.bin").inputStream()).receive(SNAP)
        assertThrows(IllegalArgumentException::class.java) { Decoder().feed(f1) }
        assertNull(Decoder(fallback = true).feed(f1)!!.players.single().name)
        val d2 = ViewerFixtures.load("20").single()
        assertEquals(Vec3(4f, 5f, 6f), d2.players.single().velocity)
        assertNull(d2.players.single().gunDirection)
    }
}
