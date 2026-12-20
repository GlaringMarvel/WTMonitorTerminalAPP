package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import android.graphics.Color
import com.fishfy.wtmonitorterminal.data.game.GameClient
import com.fishfy.wtmonitorterminal.data.game.GameStatus
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Real 8111 polling order, synthetic replies and clock. No sockets or device settings. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31])
class GameMapPollingTest {
    private data class Tick(
        val time: Long, val edge: Int = 100, val generation: Int = 0, val redrawn: Boolean = false,
        val online: Boolean = true, val mission: String = "running", val finalBlow: Boolean = false,
        val imageUnavailable: Boolean = false, val rows: String = "[]", val hud: String = "{}"
    )

    private lateinit var tick: Tick
    private val downloads = mutableListOf<Long>()
    private val hudRequests = mutableListOf<String>()
    private val enemyZone = """{"type":"capture_zone","zone_label":"A","color":"#ff0000","x":0.1,"y":0.2}"""
    private val old by lazy { png(Color.RED) }
    private val fresh by lazy { png(Color.BLUE) }
    private val client = source("game.invalid")

    private fun png(color: Int): ByteArray {
        val image = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        try {
            image.eraseColor(color)
            check(image.compress(Bitmap.CompressFormat.PNG, 100, out))
            return out.toByteArray()
        } finally { image.recycle() }
    }

    private fun source(host: String) = GameClient(host, { tick.time }) { path, _ ->
        when (path.substringBefore('?')) {
            "/state" -> if (tick.online) """{"valid":true}""".toByteArray() else throw IOException()
            "/map_info.json" -> """{"valid":${tick.edge > 0},"map_generation":${tick.generation},"hud_type":1,
                "map_min":[0,0],"map_max":[${tick.edge},100],"grid_zero":[0,100],
                "grid_steps":[10,10],"grid_size":[100,100]}""".toByteArray()
            "/map.img" -> {
                assertEquals("/map.img?gen=${tick.generation}", path)
                downloads += tick.time
                if (tick.imageUnavailable) throw IOException()
                if (tick.redrawn) fresh else old
            }
            "/map_obj.json" -> tick.rows.toByteArray()
            "/mission.json" -> """{"status":"${tick.mission}"}""".toByteArray()
            "/hudmsg" -> {
                hudRequests += path
                if (tick.finalBlow) {
                    """{"events":[{"id":1,"time":42,"msg":"最后一击"}]}""".toByteArray()
                } else tick.hud.toByteArray()
            }
            else -> throw AssertionError(path)
        }
    }

    private fun play(vararg ticks: Tick, source: GameClient = client, nickname: String = ""): List<GameStatus> = runBlocking {
        val reports = mutableListOf<GameStatus>()
        tick = ticks.first()
        withTimeout(5_000) {
            launch {
                source.run({ nickname }) { status ->
                    reports += status
                    if (reports.size == ticks.size) cancel() else tick = ticks[reports.size]
                }
            }.join()
        }
        reports
    }

    @Test fun confirmedOfflineIntervalControlsCursorResetAndHistoryReplay() {
        for (gap in listOf(2_900L, 3_000L)) {
            val at = 2_500 + gap
            val freshBattle = gap == 3_000L
            hudRequests.clear()
            val reports = play(
                Tick(0, hud = """{"events":[{"id":11,"time":10,"msg":"Me (T) 已坠毁"}]}"""),
                Tick(500, online = false), Tick(2_500, online = false),
                Tick(at, rows = "[$enemyZone]", hud = """{"events":[{"id":12,"time":20,"msg":"Me (T) 已坠毁"}]}"""),
                Tick(at + 500, rows = "[$enemyZone]"), source = source("game.invalid"), nickname = "Me"
            )
            assertTrue(reports[1].online)
            assertFalse(reports[2].online)
            assertEquals(0L, reports[2].epoch)
            assertEquals(if (freshBattle) 1L else 0L, reports[3].epoch)
            assertEquals(reports[3].epoch, reports.last().epoch)
            assertEquals("/hudmsg?lastEvt=${if (freshBattle) 0 else 11}&lastDmg=0", hudRequests[1])
            assertEquals("/hudmsg?lastEvt=12&lastDmg=0", hudRequests[2])
            assertEquals(if (freshBattle) emptyList<Long>() else listOf(at), reports[3].deaths.map { it.at })
            assertEquals(if (freshBattle) "预计结束 09:28" else "预计结束 09:25", reports[3].eta)
        }
    }

    @Test fun historyThenLiveFinishAndSameMapReopenPublishOnlyCurrentBattleEvidence() {
        val plane = """[$enemyZone,{"type":"aircraft","icon":"Player","x":0.4,"y":0.5}]"""
        val reports = play(
            Tick(0, rows = plane, hud = """{"events":[{"id":8,"time":120,"msg":"最后一击"}],
                "damage":[{"id":9,"time":1,"msg":"先拔头筹"},{"id":10,"time":5,"msg":"Me (T) 已坠毁"}]}"""),
            Tick(500, rows = plane, hud = """{"damage":[{"id":11,"time":8,"msg":"Me (T) 已坠毁"}]}"""),
            Tick(1_000, rows = plane, hud = """{"events":[{"id":12,"time":100,"msg":"最后一击"}]}"""),
            Tick(1_500, rows = plane, hud = """{"events":[{"id":13,"time":100,"msg":"最佳小队"}]}"""),
            Tick(2_000, mission = "success", rows = plane),
            Tick(3_000, rows = plane, hud = """{"events":[{"id":14,"time":100,"msg":"最佳小队"}]}"""),
            Tick(3_500, rows = "[$enemyZone]"), nickname = "Me"
        )
        assertEquals(listOf(0L, 0L, 1L, 1L, 1L, 1L, 1L), reports.map { it.epoch })
        assertEquals(listOf(false, false, true, true, true, false, false), reports.map { it.battleClosed })
        assertTrue(reports.first().deaths.isEmpty())
        assertEquals("预计结束 09:28", reports.first().eta)
        assertTrue(reports[1].airborne && reports[1].groundBattle)
        assertEquals(500L, reports[1].deaths.single().at)
        assertTrue(reports.subList(2, 6).all { it.eta.isEmpty() && it.deaths.isEmpty() && !it.airborne })
        assertNull(reports[2].objects)
        assertNull(reports[5].objects)
        assertEquals(reports.first().info, reports.last().objects!!.info)
        assertEquals("预计结束 09:32", reports.last().eta)
        assertTrue(reports.last().deaths.isEmpty())
    }

    @Test fun longOutageCannotTurnAPendingCorrectionIntoATrustedNewMap() {
        val reports = play(Tick(0), Tick(500, edge = 101), Tick(1000, online = false),
            Tick(3000, online = false), Tick(6000, edge = 101), Tick(10000, edge = 101),
            Tick(13000, edge = 101, redrawn = true))
        assertTrue(reports[0].map!!.geometryTrusted)
        assertFalse(reports[1].map!!.geometryTrusted)
        assertFalse(reports[3].online)
        assertEquals(1L, reports[4].epoch)
        assertFalse(reports[4].map!!.geometryTrusted)
        assertFalse(reports[5].map!!.geometryTrusted)
        assertTrue(reports.last().map!!.geometryTrusted)
        assertEquals(Color.BLUE, reports.last().map!!.image.getPixel(0, 0))
    }

    @Test fun aFreshImageAndObjectsOnTheFirstReconnectTickAreNotDiscarded() {
        val returned = play(Tick(0), Tick(500, online = false), Tick(2500, online = false),
            Tick(5500, edge = 800, redrawn = true)).last()
        assertEquals(1L, returned.epoch)
        assertTrue(returned.map!!.geometryTrusted)
        assertEquals(returned.info, returned.objects!!.info)
        assertEquals(listOf(0L, 5500L), downloads)
    }

    @Test fun missionOnTheCorrectionTickCannotCommitOldPixelsBeforeClosing() {
        val reports = play(Tick(0), Tick(500, edge = 101), Tick(2500, edge = 101, mission = "success"),
            Tick(3000, edge = 101, mission = "success"), Tick(7000, edge = 101, mission = "success"))
        assertEquals(1L, reports[2].epoch)
        assertNull(reports[2].map)
        assertFalse(reports.last().map!!.geometryTrusted)
    }

    @Test fun lingeringResultsCannotSpendTheGuardForTheNextMap() {
        val reports = play(Tick(0), Tick(1000, mission = "success"), Tick(1500, mission = "success"),
            Tick(2500, mission = "success"), Tick(5500, mission = "success"), Tick(6000, edge = 0),
            Tick(8000, edge = 0), Tick(8500, edge = 101), Tick(12500, edge = 101),
            Tick(15500, edge = 101, redrawn = true))
        assertTrue(reports[4].map!!.geometryTrusted)
        assertTrue(reports[4].battleClosed)
        assertNull(reports[6].map)
        assertEquals(1L, reports[8].epoch)
        assertFalse(reports[8].battleClosed)
        assertFalse(reports[8].map!!.geometryTrusted)
        assertTrue(reports.last().map!!.geometryTrusted)
    }

    @Test fun interruptedGeometryCannotSpendInvalidTimeOnAMinorCorrection() {
        val reports = play(Tick(0), Tick(500, edge = 101), Tick(1500, edge = 0),
            Tick(2500, edge = 101), Tick(3500, edge = 101), Tick(6500, edge = 101))
        assertNull(reports[2].info)
        assertEquals(0L, reports[3].epoch)
        assertFalse(reports[3].map!!.geometryTrusted)
        assertFalse(reports[4].map!!.geometryTrusted)
        assertTrue(reports.last().map!!.geometryTrusted)
    }

    @Test fun validMapFollowingAnInitiallyEmptyScreenIsNotBlocked() {
        val reports = play(Tick(0, edge = 0), Tick(500, edge = 0), Tick(1000), Tick(2000))
        assertNull(reports[0].map)
        assertTrue(reports[2].map!!.geometryTrusted)
        assertSame(reports[2].map, reports.last().map)
        assertEquals(listOf(1000L), downloads)
    }

    @Test fun unchangedOrFailedOptionalRecheckKeepsPublishedImageAndStopsDownloading() {
        for (fail in listOf(false, true)) {
            val source = source("game.invalid")
            downloads.clear()
            play(Tick(0), source = source)
            val reports = play(Tick(1000), Tick(2000), Tick(5000), Tick(9500),
                Tick(10000, imageUnavailable = fail), Tick(15000), Tick(30000), source = source)
            val confirmed = requireNotNull(reports[2].map)
            assertTrue(confirmed.geometryTrusted)
            assertSame(confirmed, reports.last().map)
            assertEquals(Color.RED, confirmed.image.getPixel(0, 0))
            assertEquals("", reports.last().problem)
            assertEquals(listOf(0L, 1000L, 2000L, 5000L, 10000L), downloads)
        }
    }

    @Test fun hudEndAllowsAnotherGenerationOnTheSameMapButChecksForLateRedrawOnce() {
        val reports = play(Tick(0), Tick(1000, finalBlow = true), Tick(1500), Tick(2500), Tick(5500),
            Tick(6000, edge = 0), Tick(8000, edge = 0), Tick(8500, generation = 2),
            Tick(9500, generation = 2), Tick(12500, generation = 2),
            Tick(13500, generation = 2, redrawn = true), Tick(17500, generation = 2, redrawn = true),
            Tick(30000, generation = 2, redrawn = true))
        assertEquals(1L, reports[1].epoch)
        assertFalse(reports[7].map!!.geometryTrusted)
        assertTrue(reports[9].map!!.geometryTrusted)
        assertSame(reports[9].map, reports[10].map)
        assertEquals(Color.BLUE, reports[11].map!!.image.getPixel(0, 0))
        assertSame(reports[11].map, reports.last().map)
        assertEquals(listOf(8500L, 9500L, 12500L, 17500L), downloads.filter { it >= 8500L })
    }

    @Test fun restartingTheSameSourceKeepsTheFingerprintButAnotherPcStartsClean() {
        assertTrue(play(Tick(0)).single().map!!.geometryTrusted)
        val retry = play(Tick(1000, edge = 101), Tick(5000, edge = 101))
        assertTrue(retry.all { it.map?.geometryTrusted == false })
        val other = play(Tick(6000, edge = 101), source = source("second.invalid"))
        assertTrue(other.single().map!!.geometryTrusted)
    }
}
