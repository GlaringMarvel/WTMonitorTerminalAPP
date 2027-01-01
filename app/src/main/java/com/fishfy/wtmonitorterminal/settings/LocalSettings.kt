package com.fishfy.wtmonitorterminal.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

private const val MAP_FULLSCREEN = "map_fullscreen"
private const val MAP_PANELS_HIDDEN = "map_panels_hidden"

// Window choices stay on this installation, outside the portable Preferences JSON.
internal data class MapWindowOptions(val fullscreen: Boolean = false, val panelsHidden: Boolean = false)

class LocalSettings(context: Context) {
    private val prefs = context.getSharedPreferences("preferences", Context.MODE_PRIVATE)

    // Kept apart from portable settings. Excluded from backup and device transfer.
    val clientId: String = context.getSharedPreferences("installation", Context.MODE_PRIVATE).let {
        it.getString("cid", null) ?: newClientId().also { id -> it.edit { putString("cid", id) } }
    }

    var repairMessage by mutableStateOf("")
        private set

    var value by mutableStateOf(load())
        private set

    internal var mapWindow by mutableStateOf(prefs.all.let {
        MapWindowOptions(it[MAP_FULLSCREEN] as? Boolean ?: false, it[MAP_PANELS_HIDDEN] as? Boolean ?: false)
    })
        private set

    internal fun setMapFullscreen(enabled: Boolean) {
        if (mapWindow.fullscreen == enabled) return
        prefs.edit { putBoolean(MAP_FULLSCREEN, enabled) }
        mapWindow = mapWindow.copy(fullscreen = enabled)
    }

    internal fun setMapPanelsHidden(hidden: Boolean) {
        if (mapWindow.panelsHidden == hidden) return
        prefs.edit { putBoolean(MAP_PANELS_HIDDEN, hidden) }
        mapWindow = mapWindow.copy(panelsHidden = hidden)
    }

    private fun load(): Preferences {
        val text = prefs.getString("json", null) ?: return Preferences()
        return runCatching { readLocalJson(text) { repairMessage += "$it " }.migrateCamera() }.getOrDefault(Preferences())
    }

    /** False means validation failed. The previous saved and observable values remain intact. */
    fun change(transform: (Preferences) -> Preferences): Boolean = update(false, transform)

    fun reset(section: SettingsSection): Boolean =
        update(section == SettingsSection.MAP || section == SettingsSection.ALL) { it.reset(section) }

    private fun update(resetWindow: Boolean, transform: (Preferences) -> Preferences): Boolean {
        val (next, text) = try {
            val candidate = transform(value).normalized()
            if (candidate == value && !resetWindow) return true
            // Validate and finish serialization before touching saved or observable settings.
            candidate to exportConfig(candidate, ConfigKind.FULL)
        } catch (_: Exception) {
            return false
        }
        // Reset the local keys in the same edit, even if the JSON already has its defaults.
        prefs.edit {
            if (next != value) putString("json", text)
            if (resetWindow) {
                remove(MAP_FULLSCREEN)
                remove(MAP_PANELS_HIDDEN)
            }
        }
        repairMessage = ""
        value = next
        if (resetWindow) mapWindow = MapWindowOptions()
        return true
    }
}
