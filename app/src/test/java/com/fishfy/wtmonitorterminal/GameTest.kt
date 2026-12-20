package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.game.*
import com.fishfy.wtmonitorterminal.data.link.*
import com.fishfy.wtmonitorterminal.domain.identify
import java.io.IOException
import java.net.SocketTimeoutException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GameTest {
    @Test fun timingStartsAfterFailureGraceAndFirstOnlineIsNotABoundary() {
        val b = Battle()
        b.state(false, 1000)
        b.state(true, 5000)
        b.state(false, 5200)
        b.state(false, 7199)
        assertTrue(b.online)
        b.state(false, 7200)
        assertFalse(b.online)
        b.state(true, 10199)
        assertEquals(0L, b.epoch)
        b.state(false, 11000)
        b.state(false, 13000)
        b.state(false, 14000)
        b.state(true, 16000)
        b.state(true, 16200)
        assertEquals(1L, b.epoch)
    }

    @Test fun historyCursorsAndMissionBoundaries() {
        val b = Battle()
        b.map(true, 100)
        b.hud(JSONObject("""{"events":[{"id":2,"time":120,"msg":"最后一击"}],"damage":[{"id":7}]}"""), "")
        assertEquals(2L, b.eventId)
        assertEquals(7L, b.damageId)
        assertEquals(0L, b.epoch)
        assertFalse(b.closed)
        b.hud(JSONObject("""{"events":[{"id":3,"time":1,"msg":"先拔头筹"}]}"""), "")
        b.hud(JSONObject("""{"damage":[{"id":8,"time":42,"msg":"[TAG] Pilot 退出了战斗"}]}"""), "Pilot")
        b.mission("success")
        b.map(false, 3000)
        b.map(false, 5001)
        assertEquals(1L, b.epoch)
        b.map(true, 8100)
        b.mission("running")
        b.hud(JSONObject("""{"events":[{"id":4,"time":100},{"id":5,"time":90}]}"""), "")
        assertEquals(2L, b.epoch)
        b.map(false, 9000)
        b.map(true, 9800)
        assertEquals(2L, b.epoch)
    }

    private val point = Point(0.0, 0.0)
    private val geometry = Geometry(0, 1, point, Point(100.0, 100.0), point, point, point)
    private val enemyZone = """{"type":"capture_zone","zone_label":"A","color":"#ff0000","x":0.1,"y":0.2}"""
    private fun frame(now: Long, rows: String, hud: Int = 1) =
        ObjectFrame(geometry.copy(hud = hud), JSONArray("[$rows]"), now)

    @Test fun hangarAndShortMapSwitchDoNotClearButTwoInvalidSecondsFinishOnce() {
        val b = Battle()
        b.map(false, 0)
        b.hud(JSONArray("""[{"id":1,"time":90,"msg":"最后一击"}]"""), "Me")
        b.map(false, 2_000)
        b.map(true, 3_000, hud = 1)
        assertFalse(b.closed)
        assertEquals(0L, b.epoch)
        // Establish a fresh in-map HUD clock separately from the results left in the hangar.
        b.hud(JSONArray("""[{"id":2,"time":1,"msg":"先拔头筹"}]"""), "Me", 3_000)
        b.hud(JSONArray("""[{"id":3,"time":10,"msg":"Me (T) 已坠毁"}]"""), "Me", 3_400)
        b.map(false, 3_500)
        b.map(false, 5_499)
        b.map(true, 5_500, hud = 0)
        assertEquals(0L, b.epoch)
        assertTrue(b.groundBattle)
        assertEquals("me", b.deaths(5_500).single().name)
        b.map(false, 6_000)
        b.map(false, 8_000)
        assertTrue(b.closed)
        assertEquals(1L, b.epoch)
        b.hud(JSONArray("""[{"id":4,"time":10,"msg":"最佳小队"}]"""), "Me", 8_000)
        b.mission("fail")
        b.map(false, 8_500)
        b.mission("running")
        assertTrue(b.closed)
        b.map(true, 9_000, hud = 0)
        assertFalse(b.closed)
        assertFalse(b.groundBattle)
        assertEquals(1L, b.epoch)
        assertTrue(b.deaths(9_000).isEmpty())
    }

    @Test fun hudClockMustDropByMoreThanFiveSecondsAndOnlyNewSuffixCounts() {
        val b = Battle()
        b.map(true, 0)
        b.hud(JSONArray("""[{"id":1,"time":50,"msg":"Me (T) 已坠毁"}]"""), "Me", 0)
        b.hud(JSONArray("""[{"id":2,"time":45,"msg":"Other (A) 已退出战斗"}]"""), "Me", 500)
        assertEquals(0L, b.epoch)
        b.hud(JSONArray("""[{"id":3,"time":44.9,"msg":"Me (T) 已坠毁"}]"""), "Me", 1_000)
        assertEquals(1L, b.epoch)
        assertFalse(b.closed)
        assertEquals(GameDeath("me", 44.9, 1_000, true), b.deaths(1_000).single())
        b.observe(frame(1_000, enemyZone))
        assertEquals("预计结束 09:28", b.eta(1_000))
    }

    @Test fun replayAndLateDuplicateIdsDoNotFireLiveEventsOrRecloseTheBattle() {
        val b = Battle()
        b.state(true, 0)
        b.map(true, 0)
        b.hud(JSONObject("""{"damage":[{"id":12,"time":200,"msg":"Me (A) has quit the battle"}],
            "events":[{"id":13,"time":2,"msg":"先拔头筹"},{"id":14,"time":4,"msg":"Me (B) 已坠毁"}]}"""), "Me", 500)
        assertFalse(b.closed)
        assertEquals(0L, b.epoch)
        assertTrue(b.deaths(500).isEmpty())
        b.hud(JSONObject("""{"damage":[{"id":14,"time":5,"msg":"最后一击"}],
            "events":[{"id":11,"time":1,"msg":"最后一击"}]}"""), "Me", 1000)
        assertFalse(b.closed)
        assertEquals(14L, b.damageId)
        assertEquals(14L, b.eventId)
        b.hud(JSONArray("""[{"ID":15,"Time":6,"text":"[TAG] Me (B) was killed by Foe (C)"}]"""), "Me", 1500)
        assertEquals(GameDeath("[tag] me", 6.0, 1500, true), b.deaths(1500).single())
        b.state(false, 2000)
        b.state(false, 4000)
        b.state(true, 7000)
        assertEquals(1L, b.epoch)
        assertEquals(0L, b.eventId)
        assertEquals(0L, b.damageId)
        b.map(true, 7000)
        b.hud(JSONObject("""{"events":[{"id":12,"time":200,"msg":"Me (A) has left the battle"}]}"""), "Me", 7000)
        assertEquals(12L, b.eventId)
        assertFalse(b.closed)
        assertEquals(1L, b.epoch)
        assertTrue(b.deaths(7000).isEmpty())
    }

    @Test fun mixedBattlePacketOnlyDeliversTheLastOpenSuffixAndFinishesOnce() {
        val b = Battle()
        b.map(true, 0)
        b.hud(JSONObject(), "Pilot")
        b.hud(JSONObject("""{"events":[{"id":2,"time":105,"msg":"最后一击"},
            {"id":5,"time":3,"msg":"Pilot (P) 已坠毁"}],"damage":[
            {"id":1,"time":100,"msg":"Pilot (A) 已坠毁"},{"id":3,"time":105,"msg":"Pilot (B) 已坠毁"},
            {"id":4,"time":1,"msg":"先拔头筹"}]}"""), "Pilot", 1000)
        assertEquals(1L, b.epoch)
        assertFalse(b.closed)
        assertEquals(GameDeath("pilot", 3.0, 1000, true), b.deaths(1000).single())
        b.hud(JSONObject("""{"messages":[{"Id":6,"t":30,"message":"[TAG] Pilot (A) 已退出战斗"}]}"""), "Pilot", 2000)
        b.mission("failed")
        assertTrue(b.closed)
        assertEquals(2L, b.epoch)
        assertTrue(b.deaths(2000).isEmpty())
        b.mission("running")
        b.hud(JSONObject("""{"msg":[{"id":7,"time":30,"msg":"最佳小队"},{"id":8,"time":30,"msg":"Pilot (P) 已坠毁"}]}"""), "Pilot", 2500)
        assertTrue(b.deaths(2500).isEmpty())
        assertFalse(b.closed)
        b.hud(JSONArray("""[{"id":9,"time":3,"msg":"Pilot (P) 已坠毁"}]"""), "Pilot", 3000)
        assertEquals(2L, b.epoch)
        assertEquals(3000L, b.deaths(3000).single().at)
    }

    @Test fun delayedFriendlyEvidencePreservesOriginalTimeAndDoesNotCountTargetsOrDamage() {
        val b = Battle()
        b.map(true, 0)
        b.hud(JSONObject(), "Me")
        b.observe(frame(1000, enemyZone))
        b.hud(JSONObject("""{"damage":[
            {"id":1,"time":10,"msg":"Foe (F) 击​毁了 Ally (A)","enemy":false},
            {"id":2,"time":10,"msg":"Foe (F) destroyed ALLY (A)"},
            {"id":3,"time":11,"msg":"Foe (F) destroyed AI (Tank)"},
            {"id":4,"time":11,"msg":"Me (B) killed weapons/rocket (ammo)"},
            {"id":5,"time":11,"msg":"Other (Z) has crashed"}]}"""), "Me", 1000)
        assertTrue(b.deaths(1000).isEmpty())
        assertEquals("预计结束 09:32", b.eta(1000))
        b.hud(JSONArray("""[{"Id":6,"Time":12,"message":"Foe (F) 重创了 Me (B)"}]"""), "Me", 1500)
        assertEquals(GameDeath("ally", 10.0, 0, false), b.deaths(1500).single())
        assertEquals("预计结束 09:28", b.eta(1500))
        assertTrue(b.deaths(5001).isEmpty())
        b.hud(JSONArray("""[{"id":7,"time":12,"msg":"Foe (F) attacked Me (B)"}]"""), "Me", 5500)
        assertTrue(b.deaths(5500).isEmpty())
    }

    @Test fun etaRequiresFreshGroundControlAndRejectsConflictingOrMissingZones() {
        val b = Battle()
        b.map(true, 0)
        b.observe(frame(0, enemyZone, hud = 0))
        assertEquals("", b.eta(0))
        val spawn = """{"type":"respawn_base_tank","x":0,"y":0}"""
        b.observe(frame(0, "$spawn,$enemyZone", hud = 0))
        assertTrue(b.groundBattle)
        assertEquals("预计结束 09:32", b.eta(0))
        assertEquals("预计结束 09:30", b.eta(2000))
        assertEquals("", b.eta(2001))
        val blue = enemyZone.replace("#ff0000", "#0033ff")
        b.observe(frame(3000, "$blue,$enemyZone"))
        assertEquals("", b.eta(3000))
        b.observe(frame(3100, blue.replace("\"color\"", "\"blink\":1,\"color\"")))
        assertEquals("", b.eta(3100))
        val second = blue.replace("\"A\"", "\"B\"")
        b.observe(frame(3200, "$blue,$second"))
        assertEquals("", b.eta(3200))
        val three = "$blue,$second,${enemyZone.replace("\"A\"", "\"C\"")},$blue"
        b.observe(frame(3300, three))
        assertEquals("预计结束 10:43", b.eta(3300))
        b.hud(JSONObject(), "Me")
        b.hud(JSONArray("""[{"id":1,"time":20,"msg":"Me (T) shot down Foe (F)"}]"""), "Me", 3300)
        assertEquals("预计结束 10:40", b.eta(3300))
        assertTrue(b.deaths(3300).isEmpty())
        b.observe(frame(3400, enemyZone))
        assertEquals("", b.eta(3400))
        b.observe(frame(3500, three))
        assertTrue(b.eta(3500).isNotEmpty())
        b.mission("success")
        assertEquals("", b.eta(3500))
        assertFalse(b.groundBattle)
        b.mission("running")
        b.observe(frame(4000, enemyZone))
        assertEquals("预计结束 09:32", b.eta(4000))
    }

    @Test fun generationOrGeometryChangesInvalidateTheMap() {
        val raw = JSONObject("""{"valid":true,"grid_steps":[400,400],"grid_zero":[0,1],
          "grid_size":[40,50],"map_min":[-20,0],"map_max":[20,50],"map_generation":3,"hud_type":1}""")
        val first = geometry(raw)
        assertNotEquals(first, geometry(raw.put("hud_type", 0)))
        assertNotEquals(first, geometry(raw.put("hud_type", 1).put("map_generation", 4)))
        assertNull(geometry(raw.put("valid", false)))
    }

    @Test fun permissionCleartextAndNetworkErrorsAreDistinct() {
        assertTrue(gameError(SecurityException()).contains("权限"))
        assertTrue(gameError(IOException("Cleartext HTTP traffic")).contains("明文"))
        assertTrue(gameError(SocketTimeoutException()).contains("超时"))
        assertTrue(gameError(IOException()).contains("不可达"))
    }

    @Test fun exactFriendlyIdentityTakesPrecedenceOverLivingSuffix() {
        val base = Decoder().feed(snap(1))!!.players.single()
        val dead = base.copy(name = "Pi\u200Blot", state = 1)
        val ally = base.copy(name = "[TAG] Pilot", slot = 1)
        val enemy = base.copy(name = "Pilot", enemy = true, slot = 2)
        val me = identify(listOf(ally, enemy, dead), "  pilot  ")
        assertSame(dead, me.me)
        assertEquals("本人已阵亡", me.message)
        assertSame(ally, identify(listOf(ally, enemy), "Pilot").me)
        assertNull(identify(listOf(ally, ally.copy(slot = 3)), "Pilot").me)
        assertNull(identify(listOf(enemy, base, ally.copy(name = "OtherPilot")), "Pilot").me)
        assertNull(identify(listOf(ally), "").me)
    }
}
