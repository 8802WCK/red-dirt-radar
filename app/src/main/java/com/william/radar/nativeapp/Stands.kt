package com.william.radar.nativeapp

import org.json.JSONArray
import org.json.JSONObject

/** 0.8.0-beta (C5): saved hunting stands, drawn on the map as small markers with their names (zoomed in). Kept on the
 *  phone only (Prefs "stands"); never sent anywhere. Added at the map centre from Settings › Alerts & Places. */
object Stands {
    const val MAX = 30
    /** Stand names show from this zoom (the dots from zoom 7). */
    const val LABEL_ZOOM = 10f
    const val GO_ZOOM = 14.0
    data class Stand(val id: String, val name: String, val lat: Double, val lon: Double)
    fun parse(s: String?): List<Stand> = runCatching { val a = JSONArray(s ?: return emptyList())
        (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { o ->
            val lat = o.optDouble("lat", Double.NaN); val lon = o.optDouble("lon", Double.NaN)
            if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) null
            else Stand(o.optString("id"), o.optString("name").ifBlank { "Stand" }, lat, lon) } } }.getOrDefault(emptyList())
    fun json(list: List<Stand>): String = JSONArray().apply { for (s in list) put(JSONObject().put("id", s.id).put("name", s.name).put("lat", s.lat).put("lon", s.lon)) }.toString()
    fun nextName(list: List<Stand>): String { var n = list.size + 1; while (list.any { it.name == "Stand $n" }) n++; return "Stand $n" }
    /** Null when full or the point is not a real coordinate. */
    fun add(list: List<Stand>, name: String, lat: Double, lon: Double, id: String): List<Stand>? =
        if (list.size >= MAX || lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) null
        else list + Stand(id, name.trim().ifEmpty { nextName(list) }.take(40), lat, lon)
    fun remove(list: List<Stand>, id: String) = list.filter { it.id != id }
    /** GeoJSON for the map's "stands" source ([lon, lat] points, name property). */
    fun geojson(list: List<Stand>): String = JSONObject().put("type", "FeatureCollection").put("features", JSONArray().apply {
        for (s in list) put(JSONObject().put("type", "Feature").put("properties", JSONObject().put("name", s.name))
            .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(s.lon).put(s.lat)))) }).toString()
}

/** 0.8.0-beta (B3): the Alerts & Places section's inputs in one value (SettingsSheetContent had 7 place parameters). */
@androidx.compose.runtime.Stable
data class PlacesUi(
    val places: List<AlertWatch.Place>, val onGoPlace: (AlertWatch.Place) -> Unit, val onRemovePlace: (AlertWatch.Place) -> Unit,
    val placeName: String, val onPlaceName: (String) -> Unit, val onSaveMapCenter: () -> Unit, val onSaveMyLocation: () -> Unit,
    val stands: List<Stands.Stand> = emptyList(), val onGoStand: (Stands.Stand) -> Unit = {}, val onRemoveStand: (Stands.Stand) -> Unit = {},
    val onAddStand: (String) -> Unit = {},
)
