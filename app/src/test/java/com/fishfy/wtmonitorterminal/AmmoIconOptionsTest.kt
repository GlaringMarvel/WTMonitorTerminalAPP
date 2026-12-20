package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.settings.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AmmoIconOptionsTest {
    private val defaults = InfoOptions()
    private val configured = Preferences(nickname = "合成昵称", info = defaults.copy(
        rockets = defaults.rockets.copy(draw = false, iconSize = 6, speedOn = false, minSpeed = 900),
        bombs = defaults.bombs.copy(iconSize = 48, closureOn = true, minClosure = -10)
    ))

    private fun full(version: Int) = JSONObject(if (version == 1) configured.toLocalJson()
        else exportConfig(configured, ConfigKind.FULL))

    @Test fun bothBoundsRoundTripAndMissingSizesUseDefaultsInLegacyAndCurrentBackups() {
        for (version in listOf(1, 2)) {
            val root = full(version)
            val info = root.getJSONObject("info")
            assertEquals(6, info.getJSONObject("rockets").getInt("icon_size"))
            assertEquals(48, info.getJSONObject("bombs").getInt("icon_size"))
            assertEquals(configured, readLocalJson(root.toString()))
            assertEquals(configured, prepareConfig(root.toString(), Preferences()).next)

            info.getJSONObject("rockets").remove("icon_size")
            info.getJSONObject("bombs").remove("icon_size")
            val expected = configured.copy(info = configured.info.copy(
                rockets = configured.info.rockets.copy(iconSize = 18),
                bombs = configured.info.bombs.copy(iconSize = 18)))
            assertEquals(expected, readLocalJson(root.toString()))
            assertEquals(expected, prepareConfig(root.toString(), configured).next)
        }
    }

    @Test fun invalidSizeRepairsOnlyItsLocalValueAndFailsImportEvenWhenDrawingIsDisabled() {
        for (version in listOf(1, 2)) for (key in listOf("rockets", "bombs")) {
            val root = full(version)
            root.getJSONObject("info").getJSONObject(key).put("icon_size", "BAD_SIZE")
            val info = configured.info
            val expected = configured.copy(info = if (key == "rockets") info.copy(rockets = info.rockets.copy(iconSize = 18))
                else info.copy(bombs = info.bombs.copy(iconSize = 18)))
            // Substitute raw tokens so JSON writers cannot convert 9.0 or 2e1 to integer literals.
            for (bad in listOf("5", "49", "4294967302", "9.0", "9.5", "2e1", "\"24\"", "false", "null")) {
                val text = root.toString().replace("\"BAD_SIZE\"", bad)
                assertEquals("v$version $key $bad", expected, readLocalJson(text))
                val error = assertThrows(IllegalArgumentException::class.java) { prepareConfig(text, configured) }
                assertTrue(error.message.orEmpty().contains("icon_size"))
            }
        }
    }

    @Test fun v2StillRejectsMissingRequiredOrUnknownAmmoFieldsAndInvalidExports() {
        val root = full(2)
        val rockets = root.getJSONObject("info").getJSONObject("rockets")
        rockets.remove("icon_size")
        rockets.put("not_supported", 24)
        assertThrows(IllegalArgumentException::class.java) { prepareConfig(root.toString(), configured) }
        rockets.remove("not_supported")
        rockets.remove("draw")
        assertThrows(IllegalArgumentException::class.java) { prepareConfig(root.toString(), configured) }
        assertThrows(IllegalArgumentException::class.java) { readLocalJson(root.toString()) }

        val bad = configured.copy(info = configured.info.copy(rockets = configured.info.rockets.copy(iconSize = 49)))
        assertThrows(IllegalArgumentException::class.java) { exportConfig(bad, ConfigKind.FULL) }
    }

    @Test fun sectionResetsPreserveSizesAndAllRestoresBothDefaults() {
        val filters = configured.reset(SettingsSection.AMMO_FILTERS)
        assertEquals(configured.copy(info = defaults.copy(
            rockets = defaults.rockets.copy(draw = false, iconSize = 6),
            bombs = defaults.bombs.copy(iconSize = 48))), filters)
        for (section in SettingsSection.entries - SettingsSection.ALL) {
            val info = configured.reset(section).info
            assertEquals(6, info.rockets.iconSize)
            assertEquals(48, info.bombs.iconSize)
        }
        val reset = configured.reset(SettingsSection.ALL).info
        assertEquals(18, reset.rockets.iconSize)
        assertEquals(18, reset.bombs.iconSize)
    }
}
