package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.game.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TicketEstimateTest {
    @Test fun singleZoneStartsAtObservationAndOnlyChargesTheLosingSide() {
        val tickets = TicketEstimate()
        assertEquals("", tickets.eta(90_000, 0, 0))
        tickets.observe(Control(1, 0, 1), 90_000)
        assertEquals("预计结束 09:32", tickets.eta(90_000, 0, 5))
        assertEquals("预计结束 09:28", tickets.eta(90_000, 1, 5))
        assertEquals("预计结束 09:26", tickets.eta(92_000, 1, 5))
        assertEquals("", tickets.eta(92_001, 1, 5))
        tickets.observe(Control(1, 0, 1), 93_000)
        assertEquals("预计结束 00:00", tickets.eta(93_000, 160, 0))
    }

    @Test fun threeZonesRememberEachSidesBleedAndCapUnknownTimeWhenControlChanges() {
        val tickets = TicketEstimate()
        val enemyAhead = Control(3, 1, 2)
        val friendlyAhead = Control(3, 2, 1)
        tickets.observe(enemyAhead, 1_000)
        assertEquals("预计结束 10:43", tickets.eta(1_000, 0, 2))
        tickets.observe(enemyAhead, 11_000)
        assertEquals("预计结束 10:33", tickets.eta(11_000, 0, 2))
        tickets.observe(friendlyAhead, 30_000)
        assertEquals("预计结束 10:36", tickets.eta(30_000, 0, 2))
        // The 19 s gap with a different owner costs at most 2 s on the previous side.
        tickets.observe(enemyAhead, 31_000)
        assertEquals("预计结束 10:31", tickets.eta(31_000, 0, 2))
        tickets.observe(Control(3, 1, 1), 32_000)
        assertEquals("", tickets.eta(32_000, 0, 2))
        tickets.observe(friendlyAhead, 60_000)
        assertEquals("预计结束 10:35", tickets.eta(60_000, 0, 2))
    }

    @Test fun missingAndPartialFramesHideEtaWithoutForgettingThreeZoneHistory() {
        val tickets = TicketEstimate()
        val full = Control(3, 1, 2)
        tickets.observe(full, 1_000)
        tickets.observe(null, 1_500)
        assertEquals("", tickets.eta(1_500, 0, 0))
        tickets.observe(Control(1, 0, 1), 2_000)
        assertEquals("", tickets.eta(2_000, 0, 0))
        tickets.observe(full, 3_000)
        assertEquals("预计结束 10:41", tickets.eta(3_000, 0, 0))
    }

    @Test fun onlyUnambiguousGroundFramesWithOneOrThreeDistinctZonesQualify() {
        val zero = Point(0.0, 0.0)
        val geometry = Geometry(1, 1, zero, Point(100.0, 100.0), zero, zero, zero)
        fun control(vararg rows: String, hud: Int = 1) = GameObjects(ObjectFrame(
            geometry.copy(hud = hud), JSONArray(rows.joinToString(prefix = "[", postfix = "]")), 0
        )).control
        fun zone(id: Int, color: String = "#ff0000") =
            """{"icon":"capture_zone","zone_id":$id,"color":"$color","x":0.1,"y":0.2}"""
        val a = zone(1)
        val b = zone(2, "#0033ff")
        val c = zone(3)
        assertNull(control())
        assertNull(control(a, hud = 0))
        assertNull(control(a, b))
        assertNull(control(a, b, c, zone(4)))
        assertNull(control(a, zone(1, "#0033ff")))
        assertEquals(Control(1, 0, 1), control(a, a))
        assertEquals(Control(3, 1, 2), control(a, b, c, a))
    }
}
