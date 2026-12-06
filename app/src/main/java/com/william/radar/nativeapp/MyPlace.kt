package com.william.radar.nativeapp

/** 0.8.0-beta (C4): "My place": a saved place, the radar to show it with and the map zoom (one tap from the ◎ menu or
 *  Settings › Alerts & Places). The radar is the nearest WSR-88D (Logic.nearest; TDWRs are left to the user). */
object MyPlace {
    /** Town scale: ~25 km across on the phone (0.7.15 "Go" used the same zoom without changing the radar). */
    const val ZOOM = 9.0
    data class Jump(val site: Site, val zoom: Double)
    fun jump(p: AlertWatch.Place, sites: List<Site>): Jump = Jump(Logic.nearest(sites, p.lat, p.lon), ZOOM)
    /** 0.8.1 (Claude r1 M8): a place switches the radar only when it is more than this from the current one. */
    const val SWITCH_KM = 150.0
    /** The radar to switch to for a place tap, or null to keep the current one. Never in an automatic site mode (the
     *  mode picks), never for a place within [SWITCH_KM] of the current radar (a full new loop load for nothing). */
    fun switchTo(p: AlertWatch.Place, cur: Site, nearest: Site, autoMode: Boolean): Site? =
        if (autoMode || nearest.id == cur.id || StormTimer.gcKm(p.lat, p.lon, cur.lat, cur.lon) <= SWITCH_KM) null else nearest
    /** 0.8.0 (C5): Sun & Moon (moon phase, moonrise / moonset, shooting hours) for the picked place, else the 0.7.2 choice. */
    fun sunPlace(selected: AlertWatch.Place?, auto: SunMoon.Place): SunMoon.Place = selected?.let { SunMoon.Place(it.lat, it.lon, it.name) } ?: auto
    /** The place used by the storm timer and the Sun & Moon card: the one picked last (until ◎ is tapped), else a fresh
     *  GPS fix ("you"), else the first saved place (Home). Null = nothing known. */
    fun target(selected: AlertWatch.Place?, gps: Pair<Double, Double>?, places: List<AlertWatch.Place>): Triple<String, Double, Double>? = when {
        selected != null -> Triple(selected.name, selected.lat, selected.lon)
        gps != null -> Triple("your location", gps.first, gps.second)
        places.isNotEmpty() -> Triple(places[0].name, places[0].lat, places[0].lon)
        else -> null
    }
}
