package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.settings.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Reads the exact release source file. No Android runtime, socket or HTTP client is used. */
class ReleaseExampleTest {
    private val placeholderKey = "0".repeat(32)
    private val exampleLink = LinkConfig("heartbeat.example.invalid", 1000, placeholderKey, false, null)

    private fun exampleText(name: String = "connection.example.json"): String {
        // Gradle's app test task normally starts in app/. Also support the project root.
        val relative = "release-assets/examples/$name"
        val source = listOf(File(relative), File("../$relative")).firstOrNull { it.isFile }
            ?: error("Missing release example: $name")
        return source.inputStream().use { readConfigText(it) }
    }

    @Test fun publishedExampleParsesOnFirstUseWithSafePlaceholdersAndNoGameHost() {
        val text = exampleText()
        val json = JSONObject(text)
        assertEquals(setOf("schemaVersion", "kind", "heartbeat_host", "heartbeat_port",
            "client_key", "auto_connect", "preferred_server"), json.keys().asSequence().toSet())
        assertEquals(2, json.getInt("schemaVersion"))
        assertEquals("connection", json.getString("kind"))
        assertTrue(json.getString("heartbeat_host").endsWith(".invalid"))
        assertEquals(placeholderKey, json.getString("client_key"))
        assertFalse(json.getBoolean("auto_connect"))
        assertTrue(json.isNull("preferred_server"))
        assertFalse(json.has("game_host"))

        val current = Preferences()
        val preview = prepareConfig(text, current)
        assertEquals(ConfigKind.CONNECTION, preview.kind)
        assertEquals(2, preview.sourceVersion)
        assertEquals(current.copy(link = exampleLink), preview.next)
        assertEquals("", preview.next.gameHost)
        assertFalse(preview.next.link!!.autoConnect)
        assertTrue(preview.summary.contains("8111 地址保持不变"))
        assertEquals(Preferences(), current)
    }

    @Test fun publishedExampleOnlyChangesLinkAndPreservesExistingLocalConfiguration() {
        val current = Preferences(
            gameHost = "game.synthetic.invalid",
            link = LinkConfig("old.synthetic.invalid", 2345, "1".repeat(32), true, 7),
            nickname = "合成本人",
            light = true,
            orientation = Orientation.Landscape,
            keepAwake = true,
            mapSource = MapSource.AIR,
            fullMap = false,
            squad = setOf("合成队友"),
            effects = LinkEffects(ghosts = true, airSize = 24),
            display = MapDisplay(autoZoom = false, follow = true, allyTrails = true),
            info = InfoOptions(circleEnabled = true, radiusPercent = 25, collapsed = true),
            mapUpdateUrl = "https://maps.synthetic.invalid/manifest.json"
        )
        val text = exampleText()
        val expected = current.copy(link = exampleLink)
        val preview = prepareConfig(text, current)
        assertEquals(expected, preview.next)
        assertEquals("game.synthetic.invalid", preview.next.gameHost)
        assertTrue(preview.summary.contains("8111 地址保持不变"))
        assertFalse(preview.next.link!!.autoConnect)

        // The distributed example omits game_host, so even explicit opt-in cannot replace it.
        assertEquals(expected, prepareConfig(text, current, useGameHost = true).next)
        assertEquals("old.synthetic.invalid", current.link!!.host)
        assertTrue(current.link.autoConnect)
        assertEquals("合成本人", current.nickname)
    }

    @Test fun publishedFullConfigExampleParsesAsPreferencesDefaultsWithoutPrivateData() {
        val text = exampleText("full-config.example.json")
        val json = JSONObject(text)
        assertEquals(2, json.getInt("schemaVersion"))
        assertEquals("full", json.getString("kind"))
        assertFalse(json.has("heartbeat_host"))
        assertFalse(json.has("client_key"))
        assertFalse(json.has("cid"))
        assertFalse(json.has("session"))

        val preview = prepareConfig(text, Preferences())
        assertEquals(ConfigKind.FULL, preview.kind)
        assertEquals(2, preview.sourceVersion)
        val defaults = Preferences()
        val oldFields = defaults.info.players.let { it.copy(quick = it.quick - PlayerField.GUN_HEADING,
            circle = it.circle - PlayerField.GUN_HEADING) }
        assertEquals(defaults.copy(info = defaults.info.copy(players = oldFields)), preview.next)
        assertEquals("", preview.next.gameHost)
        assertNull(preview.next.link)
        assertEquals("", preview.next.nickname)
        assertTrue(preview.next.squad.isEmpty())

        // Normalize numeric spellings like 1.0 and 1, then compare without object key order.
        val generated = preview.next.legacyJson(2)
        assertEquals(parseConfigRoot(generated), parseConfigRoot(json.toString()))
    }
}
