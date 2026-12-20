package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.settings.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MapOptionsTest {
    @Test fun oldFullJsonUsesMapDefaults() {
        val old = JSONObject(Preferences().toLocalJson()).apply {
            remove("squad"); remove("effects"); remove("display")
        }
        val p = readLocalJson(old.toString())
        assertEquals(emptySet<String>(), p.squad)
        assertEquals(LinkEffects(), p.effects)
        assertEquals(MapDisplay(), p.display)
    }

    @Test fun mapOptionsRoundTripAsNestedPortableFields() {
        val p = Preferences(
            squad = setOf("Alpha", "Bravo"),
            effects = LinkEffects(edgeArrows = true, enemyCross = true, allyCross = true,
                ghosts = true, persistentGhosts = true, enemySeconds = 900, allySeconds = 600,
                ghostSeconds = 300, airSize = 36, groundSize = 42, airOpacity = 15, groundOpacity = 75),
            display = MapDisplay(follow = true, autoZoom = false, edgePan = false, showEta = false,
                warning = false, selfTrail = false, allyTrails = true, allyDeaths = true,
                shotDown = false, directions = true, followZoom = 4.5, fill = 95, warningPercent = 33)
        )
        assertEquals(p, readLocalJson(p.toLocalJson()))
        val json = JSONObject(p.toLocalJson())
        assertTrue(json.getJSONObject("display").getBoolean("follow"))
        assertEquals(2, json.getJSONArray("squad").length())
        assertFalse(json.has("cid"))
    }

    @Test fun outOfRangeAndWrongTypesFallBackToDefaults() {
        val json = JSONObject(Preferences().toLocalJson())
            .getJSONObject("display").apply {
                put("fill", 101)
                put("follow_zoom", "9")
                put("warning_percent", -1)
                put("warning", "false")
            }
        val effects = JSONObject(Preferences().toLocalJson()).getJSONObject("effects").apply {
            put("enemy_seconds", 1)
            put("air_size", 32.5)
            put("ground_opacity", 250)
            put("ally_seconds", 4294967296L + 300L)
        }
        val root = JSONObject(Preferences().toLocalJson()).apply {
            put("display", json)
            put("effects", effects)
        }
        val p = readLocalJson(root.toString())
        assertEquals(80, p.display.fill)
        assertEquals(1.0, p.display.followZoom, 0.0)
        assertEquals(10, p.display.warningPercent)
        assertTrue(p.display.warning)
        assertEquals(120, p.effects.enemySeconds)
        assertEquals(120, p.effects.allySeconds)
        assertEquals(18, p.effects.airSize)
        assertEquals(20, p.effects.groundOpacity)
    }

    @Test fun squadTrimsStringsAndDropsInvalidEntries() {
        val root = JSONObject(Preferences().toLocalJson()).apply {
            put("squad", org.json.JSONArray(listOf(" Alpha ", "", 7, "Bravo", "Alpha")))
        }
        assertEquals(setOf("Alpha", "Bravo"), readLocalJson(root.toString()).squad)
    }

    @Test fun savingNormalizesInvalidValuesBeforeSerializing() {
        for (zoom in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, .5, 11.0)) {
            val value = Preferences(squad = setOf(" Alpha ", "", "Alpha"),
                effects = LinkEffects(airSize = -1, airOpacity = 101),
                display = MapDisplay(followZoom = zoom, fill = 0, warningPercent = 51))
            val p = readLocalJson(value.toLocalJson())
            assertEquals(setOf("Alpha"), p.squad)
            assertEquals(LinkEffects(), p.effects)
            assertEquals(MapDisplay(), p.display)
        }
    }

    @Test fun connectionImportPreservesMapAndSquadPreferences() {
        val value = Preferences(gameHost = "192.0.2.9", nickname = "Myself", mapSource = MapSource.AIR,
            fullMap = false, fixedCrop = true, squad = setOf("Alpha"),
            effects = LinkEffects(ghosts = true, airSize = 30),
            display = MapDisplay(allyTrails = true, followZoom = 2.5))
        val profile = ConnectionProfile(LinkConfig("test.invalid", 1000, "ab".repeat(16), false, 7), "192.0.2.8")
        assertEquals(value.copy(link = profile.link), profile.merge(value, false))
        assertEquals(value.copy(link = profile.link, gameHost = "192.0.2.8"), profile.merge(value, true))
    }

    @Test fun serializingExistingCameraPreferencesKeepsChoices() {
        val value = Preferences(fixedCrop = true, display = MapDisplay(follow = true, autoZoom = true))
        assertEquals(value, readLocalJson(value.toLocalJson()))
    }
}
