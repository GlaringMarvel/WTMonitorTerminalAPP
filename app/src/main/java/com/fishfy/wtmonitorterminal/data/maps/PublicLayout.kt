package com.fishfy.wtmonitorterminal.data.maps

import com.fishfy.wtmonitorterminal.domain.MapMarker
import com.fishfy.wtmonitorterminal.domain.MarkerKind
import com.fishfy.wtmonitorterminal.domain.MarkerSide
import com.fishfy.wtmonitorterminal.domain.Uv
import com.fishfy.wtmonitorterminal.domain.side
import org.json.JSONArray
import org.json.JSONObject

/** A validated crop rectangle in image UV coordinates, ordered left, top, right, bottom. */
data class PublicLayoutBounds(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double
)

/** Parsed points and optional crop bounds for one public mission layout. */
class PublicLayout internal constructor(
    val id: String,
    val title: String,
    val bounds: PublicLayoutBounds?,
    internal val markers: List<MapMarker>
) {
    /** Replace only 8111 static markers represented by this layout. */
    internal fun replace(markers: List<MapMarker>): List<MapMarker> {
        val categories = this.markers.mapNotNullTo(mutableSetOf()) { it.kind.staticCategory() }
        if (categories.isEmpty()) return markers
        return buildList {
            markers.filterTo(this) { it.kind == MarkerKind.SEGMENT || it.kind.staticCategory() !in categories }
            addAll(this@PublicLayout.markers)
        }
    }
}

private enum class StaticCategory { SPAWN, CAPTURE, BOMBING, DEFENDING }

private fun MarkerKind.staticCategory(): StaticCategory? = when (this) {
    MarkerKind.SPAWN -> StaticCategory.SPAWN
    MarkerKind.CAPTURE -> StaticCategory.CAPTURE
    MarkerKind.BOMBING -> StaticCategory.BOMBING
    MarkerKind.DEFENDING -> StaticCategory.DEFENDING
    else -> null
}

/** Parse the public_layouts field from an installed map's meta.json. */
internal fun readPublicLayouts(meta: JSONObject): List<PublicLayout> {
    val layouts = meta.optJSONArray("public_layouts") ?: return emptyList()
    return buildList {
        for (index in 0 until layouts.length()) {
            val row = layouts.optJSONObject(index) ?: continue
            val id = row.string("id")?.trim().orEmpty()
            val title = row.string("name")?.trim().orEmpty().ifBlank { id }
            if (id.isBlank() || title.isBlank()) continue
            val bounds = row.optJSONArray("crop_bounds")?.toBounds()
            val markers = row.optJSONArray("objects")?.toLayoutMarkers().orEmpty()
            if (bounds != null || markers.isNotEmpty()) add(PublicLayout(id, title, bounds, markers))
        }
    }
}

private fun JSONArray.toBounds(): PublicLayoutBounds? {
    if (length() != 4) return null
    val values = (0 until length()).map { index ->
        (opt(index) as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: return null
    }
    val (left, top, right, bottom) = values
    if (!values.all { it.isFinite() } || left < 0.0 || top < 0.0 ||
        right > 1.0 || bottom > 1.0 || left >= right || top >= bottom) return null
    return PublicLayoutBounds(left, top, right, bottom)
}

private fun JSONArray.toLayoutMarkers(): List<MapMarker> = buildList {
    for (index in 0 until length()) {
        val row = optJSONObject(index) ?: continue
        val x = row.number("x") ?: continue
        val y = row.number("y") ?: continue
        if (x !in 0.0..1.0 || y !in 0.0..1.0) continue
        val kind = row.string("type")?.trim()?.lowercase().orEmpty()
        val icon = row.string("icon")?.trim()?.lowercase().orEmpty()
        val markerKind = when {
            kind == "capture_zone" || icon == "capture_zone" -> MarkerKind.CAPTURE
            kind.startsWith("respawn_base") || icon.startsWith("respawn_base") -> MarkerKind.SPAWN
            kind == "bombing_point" || icon == "bombing_point" -> MarkerKind.BOMBING
            kind == "defending_point" || icon == "defending_point" -> MarkerKind.DEFENDING
            else -> continue
        }
        val side = when (markerKind) {
            MarkerKind.CAPTURE -> MarkerSide.NEUTRAL
            MarkerKind.BOMBING -> MarkerSide.ENEMY
            MarkerKind.DEFENDING -> MarkerSide.FRIEND
            MarkerKind.SPAWN -> row.side()
            else -> MarkerSide.NEUTRAL
        }
        val label = if (markerKind == MarkerKind.CAPTURE) {
            row.string("zone_label")?.trim().orEmpty().ifBlank {
                row.number("zone_id")?.toInt()?.takeIf { it in 0..25 }?.let { ('A' + it).toString() }.orEmpty()
            }
        } else ""
        add(MapMarker(Uv(x, y), markerKind, side, label))
    }
}

private fun JSONObject.string(key: String): String? = opt(key) as? String

private fun JSONObject.number(key: String): Double? = when (val value = opt(key)) {
    is Number -> value.toDouble().takeIf { it.isFinite() }
    is String -> value.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
    else -> null
}
