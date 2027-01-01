package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.settings.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Construct the flat fixture layout used by the v1/v2 migration tests. */
internal fun JSONObject.asLegacy(version: Int = 1): JSONObject = apply {
    put("schemaVersion", version)
    (remove("links") as JSONObject).optJSONObject("hub")?.let { hub ->
        for (key in hub.keys()) put(key, hub.get(key))
    }
    getJSONObject("info").apply {
        remove("aim_warning")
        remove("missile_warning")
    }
}
internal fun Preferences.legacyJson(version: Int = 1) = JSONObject(toLocalJson()).asLegacy(version).toString()

class DualSourceTest {
    private val hub = LinkConfig("hub.invalid", 1000, "ab".repeat(16), true, null)
    private val direct = LinkConfig("direct.invalid", 1001, "cd".repeat(16), false, 2)
    private val both = Preferences(gameHost = "pc.invalid", link = hub, frpLink = direct, nickname = "Pilot",
        info = InfoOptions(aimWarning = AimWarning(enabled = true, vertical = 3.2),
            missileWarning = MissileWarning(enabled = true, lines = false, ground = ThreatRanges.GROUND.copy(near = 70.0))))

    @Test fun selectionSurvivesReconfigurationButIsNotPortable() {
        val r = ConnectionRequests(null)
        r.configure(both, true)
        val game = r.game.value
        val first = r.link.value
        assertTrue(first.enabled)
        assertEquals(LinkSource.HUB, first.source)
        r.configure(both.copy(frpLink = null), true)
        assertSame(first, r.link.value)
        assertFalse(r.switchLink(LinkSource.FRP, both.copy(frpLink = null)))
        assertSame(first, r.link.value)
        assertTrue(r.switchLink(LinkSource.FRP, both))
        val frp = r.link.value
        assertTrue(frp.enabled)
        assertEquals(direct, frp.config)
        r.configure(both.copy(link = null), true)
        assertSame(frp, r.link.value)
        r.retryLink()
        assertEquals(LinkSource.FRP, r.link.value.source)
        r.disconnectLink()
        r.configure(both.copy(nickname = ""), true)
        assertFalse(r.link.value.enabled)
        assertTrue(r.switchLink(LinkSource.HUB, both))
        r.permanentRefusal(first)
        assertTrue(r.link.value.revision > frp.revision)
        assertSame(game, r.game.value)
        assertTrue(r.switchLink(LinkSource.FRP, both.copy(frpLink = hub)))
        assertEquals(LinkSource.FRP, r.link.value.source)
        val cold = ConnectionRequests(null)
        cold.configure(readLocalJson(both.toLocalJson()), true)
        assertEquals(first, cold.link.value)
    }

    @Test fun fullRoundTripAndSingleExportsNeverMixKeys() {
        val text = exportConfig(both, ConfigKind.FULL)
        assertEquals(both, prepareConfig(text, Preferences()).next)
        val clear = exportConfig(both.copy(link = null), ConfigKind.FULL)
        assertEquals(both.copy(link = null), prepareConfig(clear, both).next)
        for (slot in LinkSource.entries) {
            val single = exportConfig(both, ConfigKind.CONNECTION, source = slot)
            assertEquals(if (slot == LinkSource.HUB) 2 else 3, JSONObject(single).getInt("schemaVersion"))
            assertFalse(single.contains(if (slot == LinkSource.HUB) direct.key else hub.key))
            val preview = prepareConfig(single, Preferences())
            assertEquals(Preferences().withConnection(slot, both.connection(slot)), preview.next)
            assertFalse(preview.summary.toString().contains(both.connection(slot)!!.key))
        }
        val frp = exportConfig(both, ConfigKind.CONNECTION, source = LinkSource.FRP)
        for (field in listOf("source", "heartbeat_port", "preferred_server", "client_key")) {
            val bad = JSONObject(frp).apply { remove(field) }
            assertThrows(IllegalArgumentException::class.java) { prepareConfig(bad.toString(), both) }
        }
        for (version in 1..2) {
            val old = both.legacyJson(version)
            val migrated = both.copy(info = InfoOptions())
            assertEquals(migrated.copy(frpLink = null), readLocalJson(old))
            assertEquals(migrated, prepareConfig(old, both).next)
        }
        val partial = """{"schemaVersion":2,"kind":"connection","heartbeat_port":2222}"""
        assertEquals(both.copy(link = hub.copy(port = 2222)), prepareConfig(partial, both).next)
        assertThrows(IllegalArgumentException::class.java) { prepareConfig(partial, both.copy(link = null)) }
    }

    @Test fun isolateDamagedLocalGroupsButRejectBadImports() {
        val root = JSONObject(both.toLocalJson())
        root.getJSONObject("links").getJSONObject("frp").put("heartbeat_port", 0)
        root.getJSONObject("info").getJSONObject("missile_warning").getJSONObject("air").put("outer_m", 1)
        val issues = mutableListOf<String>()
        val saved = readLocalJson(root.toString()) { issues.add(it) }
        assertEquals(2, issues.size)
        assertEquals(both.copy(frpLink = null, info = both.info.copy(missileWarning = MissileWarning())), saved)
        assertThrows(IllegalArgumentException::class.java) { prepareConfig(root.toString(), both) }
        assertEquals(both.copy(gameHost = "", link = null, frpLink = null), both.reset(SettingsSection.CONNECTION))
    }
}
