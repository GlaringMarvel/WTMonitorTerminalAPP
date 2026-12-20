package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.settings.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProfileTest {
    private val dummy = "Aa019feb".repeat(4)
    private val input get() = JSONObject().apply {
        put("schemaVersion", 1)
        put("kind", "connection")
        put("heartbeat_host", "test.invalid")
        put("heartbeat_port", 1000)
        put("client_key", dummy)
        put("auto_connect", true)
        put("preferred_server", JSONObject.NULL)
    }

    private fun parse(json: JSONObject) = readProfile(json.toString().byteInputStream())

    @Test fun defaultSettingsAreOffline() {
        val p = Preferences()
        assertNull(p.link)
        assertEquals("", p.gameHost)
        assertEquals("", p.nickname)
        assertEquals(Orientation.Portrait, p.orientation)
        assertFalse(p.light || p.keepAwake)
        assertEquals(p, readLocalJson(p.toLocalJson()))
    }

    @Test fun preservesCaseAndHidesSecret() {
        val profile = readProfile(("\uFEFF" + input).toByteArray())
        assertEquals(dummy, profile.link.key)
        assertTrue(profile.link.autoConnect)
        assertNull(profile.link.preferredServer)
        assertNull(profile.gameHost)
        assertFalse(profile.toString().contains(dummy))
    }

    @Test fun mergingDoesNotCopyIdentityOrDisplaySettings() {
        val p = Preferences("computer", nickname = "自己", light = true, orientation = Orientation.Landscape)
        val profile = parse(input.put("preferred_server", 9).put("cid", "not-an-id")
            .put("nickname", "其他人").put("light", false).put("game_host", "192.0.2.9"))
        val next = profile.merge(p, false)
        assertEquals(p.copy(link = profile.link), next)
        assertEquals(9, next.link?.preferredServer)
        assertEquals("192.0.2.9", profile.merge(p, true).gameHost)
        assertEquals("computer", parse(input).merge(p, true).gameHost)
        assertFalse(JSONObject(next.toLocalJson()).has("cid"))
        assertEquals(next, readLocalJson(next.toLocalJson()))
    }

    @Test fun rejectsFullOrDesktopProfileAndNewVersion() {
        val json = input
        json.remove("kind")
        json.remove("schemaVersion")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
        assertThrows(IllegalArgumentException::class.java) { parse(input.put("schemaVersion", 2)) }
        assertThrows(IllegalArgumentException::class.java) { parse(input.put("kind", "full")) }
        assertThrows(IllegalArgumentException::class.java) { readProfile(Preferences().toLocalJson().toByteArray()) }
    }

    @Test fun invalidFieldsNeverBecomeValidConfiguration() {
        for ((field, bad) in listOf("heartbeat_port" to 0, "heartbeat_port" to 65536,
             "heartbeat_port" to "1000", "client_key" to "g".repeat(32), "client_key" to dummy.drop(1),
             "auto_connect" to 1, "game_host" to "127.0.0.1", "preferred_server" to "one",
             "heartbeat_host" to "http://invalid/")) {
            val error = assertThrows(IllegalArgumentException::class.java) { parse(input.put(field, bad)) }
            assertFalse(error.message.orEmpty().contains(dummy))
        }
    }

    @Test fun rejectsOversizedOrUnreadableInput() {
        val tooLong = input.toString() + " ".repeat(MAX_PROFILE_BYTES)
        assertThrows(IllegalArgumentException::class.java) { readProfile(tooLong.byteInputStream()) }
        assertThrows(IllegalArgumentException::class.java) { readProfile(byteArrayOf()) }
        val error = assertThrows(IllegalArgumentException::class.java) { readProfile(("{"+dummy).toByteArray()) }
        assertFalse(error.message.orEmpty().contains(dummy))
    }

    @Test fun hostIsJustAHost() {
        listOf("192.0.2.9", "game-pc", "pc.example.org").forEach { assertTrue(it, isHost(it)) }
        listOf("", "localhost", "127.0.0.1", "0.0.0.0", "192.168.1.256", "192.0.2", "bad host",
            "game:8111", "test/1", "pc..local", "https://game", "-pc").forEach { assertFalse(it, isHost(it)) }
    }

    @Test fun installationIdsAreIndependent() {
        val ids = List(64) { newClientId() }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.all { Regex("[0-9a-f]{32}").matches(it) })
    }

    @Test fun mapPreferencesSurviveWhileRuntimeChoicesRemainOutsideConfiguration() {
        val before = Preferences(nickname = "myself", mapSource = MapSource.AIR, fullMap = false, fixedCrop = true)
        val text = before.toLocalJson()
        assertEquals(before, readLocalJson(text))
        val original = JSONObject(Preferences().toLocalJson()).apply {
            remove("map_source"); remove("full_map"); remove("fixed_crop")
        }
        assertEquals(Preferences(), readLocalJson(original.toString()))
        val profile = parse(input)
        assertEquals(before.copy(link = profile.link), profile.merge(before, false))
        val json = JSONObject(text)
        for (key in listOf("manual_scene", "camera", "cid", "map_library", "snapshot")) assertFalse(json.has(key))
    }
}
