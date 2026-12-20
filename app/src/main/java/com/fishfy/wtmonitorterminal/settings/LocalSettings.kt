package com.fishfy.wtmonitorterminal.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

class LocalSettings(context: Context) {
    private val prefs = context.getSharedPreferences("preferences", Context.MODE_PRIVATE)

    // Kept apart from portable settings. Excluded from backup and device transfer.
    val clientId: String = context.getSharedPreferences("installation", Context.MODE_PRIVATE).let {
        it.getString("cid", null) ?: newClientId().also { id -> it.edit { putString("cid", id) } }
    }

    var value by mutableStateOf(load())
        private set

    private fun load(): Preferences {
        val text = prefs.getString("json", null) ?: return Preferences()
        return runCatching { readLocalJson(text).migrateCamera() }.getOrDefault(Preferences())
    }

    /** False means validation failed. The previous saved and observable values remain intact. */
    fun change(transform: (Preferences) -> Preferences): Boolean {
        val (next, text) = try {
            val candidate = transform(value).normalized()
            if (candidate == value) return true
            // Validate and finish serialization before touching saved or observable settings.
            candidate to exportConfig(candidate, ConfigKind.FULL)
        } catch (_: Exception) {
            return false
        }
        prefs.edit { putString("json", text) }
        value = next
        return true
    }
}
