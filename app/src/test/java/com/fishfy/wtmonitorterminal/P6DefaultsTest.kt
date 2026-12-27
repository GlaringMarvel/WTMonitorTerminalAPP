package com.fishfy.wtmonitorterminal

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.fishfy.wtmonitorterminal.settings.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class P6DefaultsTest {
    private lateinit var base: Context

    @Before fun cleanSyntheticStorage() {
        base = RuntimeEnvironment.getApplication()
        listOf("p6-a-preferences", "p6-a-installation", "p6-b-preferences", "p6-b-installation").forEach {
            base.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private fun installation(prefix: String): Context = object : ContextWrapper(base) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            base.getSharedPreferences("$prefix-$name", mode)
    }

    @Test fun cleanInstallUsesDocumentedDefaultsWithoutAnyConnectionOrIdentity() {
        val local = LocalSettings(installation("p6-a"))
        assertEquals(MapWindowOptions(), local.mapWindow)
        val p = local.value
        assertEquals(Preferences(), p)
        assertEquals("", p.gameHost)
        assertNull(p.link)
        assertEquals("", p.nickname)
        assertTrue(p.squad.isEmpty())
        assertFalse(p.light || p.followSystemTheme || p.keepAwake)
        assertEquals(Orientation.Portrait, p.orientation)
        assertEquals(MapSource.AUTO, p.mapSource)
        assertTrue(p.fullMap)
        assertFalse(p.fixedCrop)
        assertEquals("", p.mapUpdateUrl)
        val display = p.display
        assertFalse(display.follow || display.allyTrails || display.allyDeaths || display.directions)
        assertTrue(display.autoZoom && display.edgePan && display.showEta && display.warning && display.selfTrail && display.shotDown)
        assertEquals(1.0, display.followZoom, 0.0)
        assertEquals(80, display.fill)
        assertEquals(10, display.warningPercent)
        val effects = p.effects
        assertFalse(effects.edgeArrows || effects.enemyCross || effects.allyCross || effects.ghosts || effects.persistentGhosts)
        assertEquals(listOf(120, 120, 30, 18, 24, 50, 20), listOf(effects.enemySeconds, effects.allySeconds,
            effects.ghostSeconds, effects.airSize, effects.groundSize, effects.airOpacity, effects.groundOpacity))
        val info = p.info
        assertEquals(setOf(PlayerField.PLAYER, PlayerField.DISTANCE), info.players.normal)
        assertEquals(PlayerField.entries.toSet(), info.players.quick)
        assertEquals(PlayerField.entries.toSet(), info.players.circle)
        assertFalse(info.circleEnabled || info.hold || info.collapsed)
        assertEquals(15, info.radiusPercent)
        assertEquals(QuickPriority.BALANCED, info.priority)
        assertTrue(info.rockets.draw && info.bombs.draw)
        assertTrue(info.rockets.speedOn && info.rockets.closureOn && info.rockets.distanceOn)
        assertFalse(info.bombs.speedOn || info.bombs.closureOn || info.bombs.distanceOn)
        for (ammo in listOf(info.rockets, info.bombs)) {
            assertEquals(480, ammo.minSpeed)
            assertEquals(340, ammo.minClosure)
            assertEquals(30.0, ammo.maxDistanceKm, 0.0)
            assertEquals(setOf(AmmoField.MODEL, AmmoField.DISTANCE), ammo.fields.normal)
            assertEquals(AmmoField.entries.toSet(), ammo.fields.quick)
            assertEquals(AmmoField.entries.toSet(), ammo.fields.circle)
        }
        assertTrue(Regex("[0-9a-f]{32}").matches(local.clientId))
        assertNull(base.getSharedPreferences("p6-a-preferences", Context.MODE_PRIVATE).getString("json", null))
    }

    @Test fun windowChoicesPersistIndependentlyWithoutEditingPortableSettings() {
        val context = installation("p6-a")
        val storage = context.getSharedPreferences("preferences", Context.MODE_PRIVATE)
        val local = LocalSettings(context)
        for (fullscreen in listOf(true, false)) {
            local.setMapFullscreen(fullscreen)
            for (hidden in listOf(true, false)) {
                local.setMapPanelsHidden(hidden)
                assertEquals(MapWindowOptions(fullscreen, hidden), LocalSettings(context).mapWindow)
            }
        }
        assertFalse(storage.contains("json"))
        storage.edit().putString("map_fullscreen", "true").putBoolean("map_panels_hidden", true).commit()
        assertEquals(MapWindowOptions(false, true), LocalSettings(context).mapWindow)
        storage.edit().putBoolean("map_fullscreen", true).putInt("map_panels_hidden", 1).commit()
        assertEquals(MapWindowOptions(true, false), LocalSettings(context).mapWindow)
    }

    @Test fun onlyMapAndAllResetsClearWindowChoicesEvenWithDefaultJson() {
        val context = installation("p6-a")
        val local = LocalSettings(context)
        for (section in SettingsSection.entries) {
            local.setMapFullscreen(true)
            local.setMapPanelsHidden(true)
            assertTrue(local.reset(section))
            val keep = section != SettingsSection.MAP && section != SettingsSection.ALL
            assertEquals(section.name, MapWindowOptions(keep, keep), local.mapWindow)
            assertEquals(local.mapWindow, LocalSettings(context).mapWindow)
        }
    }

    @Test fun failedMapResetKeepsWindowAndLegacySettingsTogether() {
        val context = installation("p6-a")
        // The legacy reader accepts hosts which cannot be exported by the current validator.
        val legacy = Preferences(gameHost = "invalid host", fullMap = false).toLocalJson()
        val storage = context.getSharedPreferences("preferences", Context.MODE_PRIVATE)
        storage.edit().putString("json", legacy).commit()
        val local = LocalSettings(context)
        local.setMapFullscreen(true)
        local.setMapPanelsHidden(true)
        assertFalse(local.reset(SettingsSection.MAP))
        assertFalse(local.value.fullMap)
        assertEquals(legacy, storage.getString("json", null))
        assertEquals(MapWindowOptions(true, true), local.mapWindow)
        assertEquals(local.mapWindow, LocalSettings(context).mapWindow)
    }

    @Test fun reopenAndDeviceTransferKeepSettingsAndInstallationIdsIndependent() {
        val a = installation("p6-a")
        val b = installation("p6-b")
        val first = LocalSettings(a)
        val second = LocalSettings(b)
        assertNotEquals(first.clientId, second.clientId)
        val source = Preferences(gameHost = "192.0.2.44", link = LinkConfig("relay.test.invalid", 4412, "AF".repeat(16), true, 0),
            nickname = "合成昵称", squad = setOf("合成队友"), followSystemTheme = true,
            mapUpdateUrl = "http://127.0.0.1:41327/maps.json", info = InfoOptions(hold = true, radiusPercent = 50),
            effects = LinkEffects(airSize = 6, groundSize = 6))
        first.change { source }
        first.setMapFullscreen(true)
        second.setMapPanelsHidden(true)
        val reopened = LocalSettings(a)
        assertEquals(source, reopened.value)
        assertEquals(first.clientId, reopened.clientId)
        val backup = exportConfig(reopened.value, ConfigKind.FULL)
        assertFalse(backup.contains("map_fullscreen") || backup.contains("map_panels_hidden"))
        assertFalse(backup.contains(first.clientId))
        assertFalse(backup.contains(second.clientId))
        second.change { prepareConfig(backup, it).next }
        assertEquals(source, LocalSettings(b).value)
        assertEquals(MapWindowOptions(false, true), LocalSettings(b).mapWindow)
        assertEquals(second.clientId, LocalSettings(b).clientId)
        first.reset(SettingsSection.ALL)
        assertEquals(MapWindowOptions(), LocalSettings(a).mapWindow)
        assertEquals(Preferences(), LocalSettings(a).value)
        assertEquals(first.clientId, LocalSettings(a).clientId)
        assertEquals(source, LocalSettings(b).value)
    }

    @Test fun invalidEditAndFailedImportKeepLastValidSettingsAndSavedText() {
        val context = installation("p6-a")
        val local = LocalSettings(context)
        local.change { it.copy(nickname = "合成有效用户", gameHost = "192.0.2.21") }
        val before = local.value
        val saved = base.getSharedPreferences("p6-a-preferences", Context.MODE_PRIVATE)
        val beforeText = saved.getString("json", null)
        assertFalse(local.change { it.copy(mapUpdateUrl = "https://user:secret@example.invalid/") })
        assertFalse(local.change { prepareConfig("""{"schemaVersion":99,"kind":"full"}""", it).next })
        assertFalse(local.change { it.copy(nickname = "合成".repeat(MAX_CONFIG_BYTES)) })
        assertFalse(local.change { it.copy(squad = setOf("x".repeat(MAX_CONFIG_BYTES))) })
        assertTrue(local.change { it })
        assertEquals(before, local.value)
        assertEquals(beforeText, saved.getString("json", null))
        assertEquals(before, LocalSettings(context).value)
    }

    @Test fun v1SavedPreferencesMigrateAtNextSaveAndKeepInstallationAndP5Values() {
        val context = installation("p6-a")
        val old = Preferences(gameHost = "192.0.2.55", nickname = "合成旧用户", light = true,
            info = InfoOptions(players = FieldGroups(emptySet(), setOf(PlayerField.SPEED), emptySet()), hold = true),
            effects = LinkEffects(airSize = 6, groundSize = 11))
        base.getSharedPreferences("p6-a-preferences", Context.MODE_PRIVATE).edit().putString("json", old.toLocalJson()).commit()
        val local = LocalSettings(context)
        assertEquals(old, local.value)
        val id = local.clientId
        local.change { it.copy(keepAwake = true) }
        val text = base.getSharedPreferences("p6-a-preferences", Context.MODE_PRIVATE).getString("json", null)!!
        assertEquals(2, org.json.JSONObject(text).getInt("schemaVersion"))
        assertEquals(old.copy(keepAwake = true), LocalSettings(context).value)
        assertEquals(id, LocalSettings(context).clientId)
        local.change { it.copy(followSystemTheme = true) }
        assertTrue(local.value.followSystemTheme)
        assertFalse(local.value.light)
        assertEquals(local.value, LocalSettings(context).value)
    }

    @Test fun legacyCameraKeepsEffectiveFollowAndCanBeSavedAndReopenedAsV2() {
        val context = installation("p6-a")
        val old = Preferences(nickname = "合成旧设置", fixedCrop = true,
            display = MapDisplay(follow = true, autoZoom = true, followZoom = 3.0))
        base.getSharedPreferences("p6-a-preferences", Context.MODE_PRIVATE).edit().putString("json", old.toLocalJson()).commit()
        val local = LocalSettings(context)
        val expected = old.copy(fixedCrop = false, display = old.display.copy(autoZoom = false))
        assertEquals(expected, local.value)
        assertTrue(local.change { it.copy(keepAwake = true) })
        assertEquals(expected.copy(keepAwake = true), LocalSettings(context).value)
    }

    @Test fun invalidOptionalLegacyServerIsDroppedWithoutDiscardingConnectionOrPersonalSettings() {
        val context = installation("p6-a")
        val expected = Preferences(gameHost = "192.0.2.66", nickname = "合成旧设置",
            link = LinkConfig("relay.test.invalid", 4417, "AB".repeat(16), true, null),
            squad = setOf("合成队友"), effects = LinkEffects(airSize = 6))
        for (bad in listOf(-1, -99, "old-invalid", 1.5)) {
            val old = org.json.JSONObject(expected.toLocalJson()).put("preferred_server", bad).toString()
            base.getSharedPreferences("p6-a-preferences", Context.MODE_PRIVATE).edit().putString("json", old).commit()
            assertEquals(expected, LocalSettings(context).value)
        }
    }
}
