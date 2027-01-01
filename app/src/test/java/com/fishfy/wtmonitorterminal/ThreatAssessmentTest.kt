package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.link.*
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.*
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class ThreatAssessmentTest {
    private val standard = InfoOptions(missileWarning = MissileWarning(ground = ThreatRanges.AIR))
    private val ground = ThreatRanges(5.0, 10.0, 15.0, 3.0, 5.0, 7.0)
    private val custom = InfoOptions(missileWarning = MissileWarning(enabled = true, ground = ground))

    @Test fun handoffW1KeepsPersonalRelationAndGeometryIndependent() {
        fun replay(qOnly: Boolean = false, edit: ByteBuffer.() -> Unit = {}): ThreatAssessment {
            val input = DataInputStream(ViewerFixtures.bytes("21-w1-v4.bin").inputStream())
            val decoder = Decoder()
            decoder.feed(input.receive(META))
            val wire = input.readBytes()
            assertEquals(126, wire.size)
            val bytes = if (qOnly) wire.copyOfRange(0, 110) + wire.copyOfRange(114, wire.size) else wire
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (qOnly) buf.putInt(0, 118).put(109, 4)
            buf.edit()
            val frame = decoder.feed(DataInputStream(bytes.inputStream()).receive(SNAP))!!
            val me = identify(frame.players, "Pilot").me
            assertEquals(8L, me?.id)
            return assessThreats(frame, me, custom)
        }
        val first = replay()
        assertEquals(1, first.lockCount)
        assertEquals(ThreatLevel.CONFIRMED, first.rockets.single().level)
        val released = replay { put(109, 6) }
        assertEquals(0, released.lockCount)
        assertEquals(ThreatLevel.RELEASED, released.rockets.single().level)
        assertEquals(5.0, released.rockets.single().deviation)
        for (geometry in listOf(replay(qOnly = true), replay { putInt(110, 99) })) {
            assertEquals(0, geometry.lockCount)
            assertEquals(ThreatLevel.NEAR_Q, geometry.rockets.single().level)
            assertEquals(0xFF4040, geometry.rockets.single().color)
        }
        val relationOnly = replay { putFloat(114, Float.NaN) }
        assertEquals(1, relationOnly.lockCount)
        assertNull(relationOnly.rockets.single().deviation)
        assertThrows(IllegalArgumentException::class.java) { replay { put(52, 0x1E) } }
    }

    @Test fun currentVehicleSelectsThreeDimensionalThresholdsRegardlessOfRowLayout() {
        val w1 = ViewerFixtures.load("21").single()
        assertEquals(ThreatRanges(100.0, 150.0, 200.0, 1.4, 4.0, 5.0), MissileWarning().ground)
        val air = ThreatRanges(500.0, 750.0, 1000.0, 7.0, 20.0, 25.0)
        assertEquals(air, MissileWarning().air)
        val landTypes = listOf("exp_tank", "exp_heavy_tank", "exp_tank_destroyer", "exp_SPAA")
        val airTypes = listOf("exp_fighter", "exp_assault", "exp_bomber", "exp_helicopter", "", null, "unknown")
        for (type in landTypes + airTypes) {
            val ranges = if (type in landTypes) ground else air
            val me = w1.players.single().copy(type = type)
            fun at(e: Double, km: Double, relation: Int = 0): RocketThreat {
                val rocket = w1.rockets.single().copy(
                    position = Vec3(0f, (km * 1000).toFloat(), 0f), referencePoint = Vec3(0f, 0f, e.toFloat()),
                    trackingFlags = 4 or relation, targetEntityId = if (relation == 0) null else me.id)
                val frame = w1.copy(air = type in landTypes, players = listOf(me), rockets = listOf(rocket))
                val result = assessThreats(frame, me, custom)
                assertEquals(type, if (relation == 1) 1 else 0, result.lockCount)
                return result.rockets.single()
            }
            with(ranges) {
                assertEquals(ThreatLevel.NEAR_Q, at(near, redKm).level)
                assertEquals(0xFF4040, at(near, redKm).color)
                assertEquals(0xFF9E30, at(near, orangeKm).color)
                assertEquals(0xFFFF00, at(near, yellowKm).color)
                assertEquals(0xFFFF00, at(near, yellowKm + 1).color)
                assertEquals(ThreatLevel.OUTER_Q, at(near + .01, redKm).level)
                assertEquals(0x00FFFF, at(cyan, redKm).color)
                assertEquals(0x50A0FF, at(outer, redKm).color)
                assertEquals(ThreatLevel.NONE, at(outer + .01, redKm).level)
                assertEquals(0xFF4040, at(outer + 1, yellowKm, 1).color)
                assertEquals(0xFF9E30, at(outer + 1, yellowKm, 2).color)
            }
        }
    }

    @Test fun everySuggestedViewMatchesBeforeAnyUiFiltering() {
        for (name in ViewerFixtures.index.keys()) {
            if (ViewerFixtures.index.getJSONObject(name).has("reject")) continue
            ViewerFixtures.replay(name) { frame, data ->
                val views = data.getJSONArray("suggested_views")
                for (i in 0 until views.length()) {
                    val view = views.getJSONObject(i)
                    val me = identify(frame.players, view.getString("nick")).me
                    val result = assessThreats(frame, me, standard)
                    val liveId = me?.takeIf { it.state == 0 && it.position.finite && it.id != 0L }?.id
                    assertEquals(name, if (view.isNull("me_id")) null else view.getLong("me_id"), liveId)
                    assertEquals(name, if (view.isNull("lock_count")) null else view.getInt("lock_count"), result.lockCount)
                    val rockets = view.getJSONArray("rockets")
                    assertEquals(name, rockets.length(), result.rockets.size)
                    result.rockets.forEachIndexed { index, threat ->
                        val expected = rockets.getJSONObject(index)
                        assertEquals(name, expected.getLong("rocket_id"), frame.rockets[index].id)
                        assertEquals(name, expected.getString("level"), threat.level.name.lowercase())
                        val color = expected.optJSONArray("rgb")?.let {
                            (it.getInt(0) shl 16) or (it.getInt(1) shl 8) or it.getInt(2)
                        }
                        assertEquals(name, color, threat.color)
                        assertEquals(name, expected.getDouble("d_m"), threat.distance, .000001)
                        if (expected.isNull("e_m")) assertNull(threat.deviation)
                        else assertEquals(name, expected.getDouble("e_m"), threat.deviation!!, .000001)
                    }
                    val guns = view.getJSONArray("guns")
                    for (j in 0 until guns.length()) {
                        val expected = guns.getJSONObject(j)
                        val index = frame.players.indexOfFirst { it.id == expected.getLong("entity_id") }
                        val gun = result.guns[index]
                        assertEquals(name, expected.getDouble("strength"), gun?.strength ?: 0.0, .000001)
                        if (expected.isNull("rho")) assertNull(gun)
                        else assertEquals(name, expected.getDouble("rho"), gun!!.offset / 10, .000001)
                    }
                }
            }
        }
    }

    @Test fun sameFrameGroundOverridesOnlyThreeAndDoesNotChangeCount() {
        val f = ViewerFixtures.load("11").single()
        val p = PlayerDirectory()
        val me = f.players.first { it.id == 1L }
        p.accept(f, 1, 100, me.name!!, emptySet())
        val options = InfoOptions(rockets = AmmoOptions(draw = false,
            fields = FieldGroups(setOf(AmmoField.DISTANCE), emptySet(), emptySet())),
            missileWarning = MissileWarning(enabled = true, lines = false, reticle = false, edge = false))
        val tracks = LinkTracks()
        fun visible(info: InfoOptions): List<MapMarker> {
            val assessment = assessThreats(f, p.identity.me, info)
            assertEquals(2, assessment.lockCount)
            return tracks.observe(f, 1, 101, WorldBounds(-50000.0, -50000.0, 100000.0, 100000.0),
                false, LinkEffects(), p, options = info, threats = assessment).filter { it.kind == MarkerKind.ROCKET }
        }
        val ground = visible(options)
        assertEquals(listOf(ThreatLevel.CONFIRMED, ThreatLevel.RELEASED, ThreatLevel.CONFIRMED),
            ground.map { it.missile!!.level })
        assertTrue(ground.all { it.info!!.select(false, false).lines.isNotEmpty() && it.info.select(true, true).lines.isEmpty() })
        assertTrue(visible(options.copy(missileWarning = MissileWarning())).isEmpty())
        val all = visible(options.copy(missileWarning = options.missileWarning.copy(ground = ThreatRanges.AIR)))
        assertEquals(5, all.size)
        assertEquals(ThreatStroke.DASHED, all[2].missile!!.stroke)
        assertTrue(tracks.tick(3100).isEmpty())
    }

    @Test fun deathAmbiguityAndConflictingReferencesCannotProduceLocks() {
        val f = ViewerFixtures.load("11").single()
        val me = f.players.first { it.id == 1L }
        val first = f.rockets[1]
        fun count(frame: Snapshot) = assessThreats(frame, me, standard).lockCount
        assertNull(count(f.copy(units = listOf(me.copy(state = 1, position = Vec3(Float.NaN, 0f, 0f))))))
        val dead = me.copy(state = 1)
        assertSame(dead, identify(listOf(dead), dead.name!!).me)
        assertNull(assessThreats(f.copy(players = listOf(dead)), dead, standard).lockCount)
        assertNull(count(f.copy(fallback = true)))
        assertNull(count(f.copy(version = 3)))
        assertEquals(1, count(f.copy(rockets = listOf(first, first.copy(slot = 9)))))
        assertEquals(0, count(f.copy(rockets = listOf(first, first.copy(slot = 9, targetEntityId = 2L)))))
        assertEquals(1, count(f.copy(rockets = listOf(first.copy(velocity = Vec3(Float.NaN, 0f, 0f))))))
        assertEquals(0, count(f.copy(rockets = emptyList())))
    }

    @Test fun gunPointerIndependentOfIdentityAndAimToggle() {
        val f = ViewerFixtures.load("15").single()
        val enemy = f.players.first { it.id == 4L }
        val groups = FieldGroups(setOf(PlayerField.GUN_HEADING), emptySet(), setOf(PlayerField.HEADING))
        val block = playerInfo(enemy, null, false, groups)!!
        assertEquals(enemy.gunDirection, block.select(false, false).gun)
        assertNull(block.select(false, false).heading)
        assertNull(block.select(true, false).gun)
        assertNull(block.select(true, true).gun)
        val result = assessThreats(f, f.players.first { it.id == 1L }, standard)
        assertEquals(.55f, result.guns[f.players.indexOf(enemy)]!!.alpha, .00001f)
    }
}
