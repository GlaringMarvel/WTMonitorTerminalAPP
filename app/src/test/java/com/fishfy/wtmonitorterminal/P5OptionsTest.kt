package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.settings.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class P5OptionsTest {
    @Test fun oldPreferencesUseFirstRunFieldAndFilterDefaults() {
        val info = readLocalJson("""{"kind":"full","schemaVersion":1}""").info
        assertEquals(InfoOptions(), info)
        assertFalse(info.circleEnabled || info.hold || info.collapsed)
        assertEquals(15, info.radiusPercent)
        assertEquals(QuickPriority.BALANCED, info.priority)
        assertEquals(9, PlayerField.entries.size)
        assertFalse(PlayerField.entries.any { it.name == "RELOAD" })
        assertEquals(setOf(PlayerField.PLAYER, PlayerField.DISTANCE), info.players.normal)
        assertEquals(PlayerField.entries.toSet(), info.players.quick)
        assertEquals(PlayerField.entries.toSet(), info.players.circle)
        for (ammo in listOf(info.rockets, info.bombs)) {
            assertTrue(ammo.draw)
            assertEquals(18, ammo.iconSize)
            assertEquals(480, ammo.minSpeed)
            assertEquals(340, ammo.minClosure)
            assertEquals(30.0, ammo.maxDistanceKm, 0.0)
            assertEquals(setOf(AmmoField.MODEL, AmmoField.DISTANCE), ammo.fields.normal)
            assertEquals(AmmoField.entries.toSet(), ammo.fields.quick)
            assertEquals(AmmoField.entries.toSet(), ammo.fields.circle)
        }
        assertTrue(info.rockets.run { speedOn && closureOn && distanceOn })
        assertFalse(info.bombs.run { speedOn || closureOn || distanceOn })
    }

    @Test fun separateGroupsAndExplicitEmptySelectionsSurviveSaveAndConnectionImport() {
        val info = InfoOptions(
            players = FieldGroups(emptySet(), setOf(PlayerField.PROTECTION), setOf(PlayerField.HEADING)),
            rockets = AmmoOptions(draw = false, speedOn = false, minSpeed = 0, minClosure = -5000,
                maxDistanceKm = 0.1, fields = FieldGroups(setOf(AmmoField.ALTITUDE), emptySet(), setOf(AmmoField.MACH))),
            bombs = AmmoOptions(minSpeed = 5000, minClosure = 5000, maxDistanceKm = 500.0,
                fields = FieldGroups(setOf(AmmoField.MACH), setOf(AmmoField.MODEL), emptySet())),
            circleEnabled = true, radiusPercent = 50, hold = true, priority = QuickPriority.QUICK, collapsed = true
        )
        val p = Preferences(nickname = "Pilot", squad = setOf("Wing"), info = info)
        assertEquals(p, readLocalJson(p.toLocalJson()))
        val profile = ConnectionProfile(LinkConfig("test.invalid", 1000, "ab".repeat(16), false, null), null)
        assertEquals(p.copy(link = profile.link), profile.merge(p, false))
        val keys = JSONObject(p.toLocalJson()).getJSONObject("info").keys().asSequence().toSet()
        assertEquals(setOf("players", "rockets", "bombs", "circle_enabled", "radius_percent", "hold",
            "priority", "collapsed", "aim_warning", "missile_warning"), keys)
    }

    @Test fun legacyLocalFieldsSkipOnlyRetiredPlayerNamesBeforeTestingForEmptyGroups() {
        val root = JSONObject(Preferences(nickname = "Pilot").legacyJson())
        val info = root.getJSONObject("info")
        val players = info.getJSONObject("players")
        players.put("normal", JSONArray(listOf("PLAYER", "RELOAD", "PROTECTION")))
            .put("quick", JSONArray(listOf("RELOAD"))).put("circle", JSONArray())
        info.getJSONObject("rockets").getJSONObject("fields").put("normal", JSONArray(listOf("RELOAD")))
        val result = readLocalJson(root.toString())
        assertEquals(FieldGroups(setOf(PlayerField.PLAYER, PlayerField.PROTECTION), emptySet(), emptySet()),
            result.info.players)
        assertEquals(InfoOptions().rockets, result.info.rockets)
        assertEquals("Pilot", result.nickname)
        assertFalse(result.toLocalJson().contains("RELOAD"))
        players.put("quick", JSONArray(listOf("RELOAD", "UNKNOWN")))
        players.remove("circle")
        val defaults = readLocalJson(root.toString()).info.players
        assertEquals(InfoOptions().players.quick, defaults.quick)
        assertEquals(InfoOptions().players.circle, defaults.circle)
    }

    @Test fun malformedEntriesDoNotResetOtherGroupsOrImportStringBooleans() {
        val root = JSONObject(Preferences(nickname = "Pilot").legacyJson())
        root.getJSONObject("info").apply {
            put("radius_percent", 4)
            put("priority", "future")
            put("hold", true)
            put("circle_enabled", "true")
            getJSONObject("players").apply {
                put("normal", JSONArray(listOf("ALTITUDE", 1, "ALTITUDE", "UNKNOWN")))
                put("quick", JSONArray(listOf("MODEL", false)))
                put("circle", JSONArray())
            }
            getJSONObject("rockets").apply {
                put("draw", false)
                put("speed_on", "false")
                put("min_speed", 12.5)
                put("min_closure", -5001)
                put("max_distance_km", 2.75)
                getJSONObject("fields").put("normal", "MODEL").put("quick", JSONArray())
            }
            getJSONObject("bombs").apply {
                put("speed_on", true)
                put("min_speed", 4294967296L + 300L)
                put("closure_on", 1)
                put("min_closure", -450)
                put("max_distance_km", "40")
                put("fields", JSONObject.NULL)
            }
        }
        val value = readLocalJson(root.toString())
        val defaults = InfoOptions()
        assertEquals("Pilot", value.nickname)
        assertEquals(defaults.copy(
            players = defaults.players.copy(normal = setOf(PlayerField.ALTITUDE), circle = emptySet()),
            rockets = defaults.rockets.copy(draw = false, maxDistanceKm = 2.75,
                fields = defaults.rockets.fields.copy(quick = emptySet())),
            bombs = defaults.bombs.copy(speedOn = true, minClosure = -450), hold = true
        ), value.info)
    }

    @Test fun invalidNumbersAreRepairedBeforeWritingEvenWhenFiltersAreOff() {
        for (distance in listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, 0.09, 500.01)) {
            val defaults = InfoOptions()
            val p = Preferences(info = defaults.copy(
                radiusPercent = 51,
                rockets = defaults.rockets.copy(minSpeed = -1, minClosure = 5001, maxDistanceKm = distance, iconSize = 5),
                bombs = defaults.bombs.copy(minSpeed = 5001, minClosure = -5001, maxDistanceKm = distance, iconSize = 49)
            ))
            assertEquals(defaults, readLocalJson(p.toLocalJson()).info)
        }
        val lowerBound = InfoOptions(radiusPercent = 5, priority = QuickPriority.MAP)
        assertEquals(lowerBound, readLocalJson(Preferences(info = lowerBound).toLocalJson()).info)
    }

    @Test fun bothVehicleSizesAcceptSixThroughFortyEightDp() {
        for (size in listOf(5, 6, 11, 48, 49)) {
            val effects = LinkEffects(airSize = size, groundSize = size)
            val expected = if (size in 6..48) effects else LinkEffects()
            assertEquals(expected, readLocalJson(Preferences(effects = effects).toLocalJson()).effects)
            val json = JSONObject(Preferences().legacyJson())
            json.getJSONObject("effects").put("air_size", size).put("ground_size", size)
            assertEquals(expected, readLocalJson(json.toString()).effects)
        }
    }
}
