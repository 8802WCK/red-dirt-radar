package com.william.radar.nativeapp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** v0.4.3: silent re-post only if this exact message was taken down; VTEC year from end time (see Alerts.vtecOfficeKey). */
object AlertWatch {
    const val MAX_PLACES = 8
    const val MAX_POINTS = 9
    const val QUIET_MS = 15 * 60_000L
    const val STORM_MS = 90_000L
    /** v0.4.4 (BLK-4 / P0-5): StormService polls this soon after it starts, unless a poll just ran (the poll that started it). */
    const val FIRST_POLL_MS = 2_000L
    const val JUST_POLLED_MS = 15_000L
    /** v0.4.4: delay before StormService's first poll. [sinceLastPollMs] < 0 or unknown (no poll yet) → poll in 2 s. */
    fun firstPollDelayMs(sinceLastPollMs: Long): Long =
        if (sinceLastPollMs in 0 until JUST_POLLED_MS) STORM_MS - sinceLastPollMs else FIRST_POLL_MS
    const val STORM_HOLD_MS = 45 * 60_000L
    const val SEEN_KEEP_MS = 24 * 60 * 60_000L
    const val MISS_POLLS = 2
    const val FIX_MAX_AGE_MS = 30 * 60_000L
    val LOUD = setOf("Tornado Warning")
    val ALSO = setOf("Severe Thunderstorm Warning", "Flash Flood Warning")
    val STORM_WATCH = setOf("Tornado Watch")

    data class Place(val id: String, val name: String, val lat: Double, val lon: Double)
    data class Point(val id: String, val name: String, val lat: Double, val lon: Double)
    data class GeoFix(val lat: Double, val lon: Double, val at: Long, val elapsedNanos: Long = 0L)
    data class ThreatTags(
        val tornadoDetection: String? = null,
        val tornadoDamageThreat: String? = null,
        val thunderstormDamageThreat: String? = null,
        val flashFloodDamageThreat: String? = null,
    ) {
        fun isBlank() = tornadoDetection == null && tornadoDamageThreat == null &&
            thunderstormDamageThreat == null && flashFloodDamageThreat == null
    }
    data class Hit(
        val alertId: String, val vtec: String?, val event: String, val headline: String,
        val expiresMs: Long?, val focusLat: Double, val focusLon: Double,
        val placeId: String, val placeName: String, val loud: Boolean,
        val threats: ThreatTags = ThreatTags(),
    )
    data class SeenEntry(
        val id: String, val vtec: String?, val at: Long,
        val threats: ThreatTags = ThreatTags(), val missed: Int = 0, val expiresMs: Long? = null,
        val noticeDown: Boolean = false,
    )
    data class Seen(val entries: List<SeenEntry> = emptyList()) {
        val ids get() = entries.map { it.id }.toSet()
        val vtecs get() = entries.mapNotNull { it.vtec }.toSet()
    }
    data class Scan(val notify: List<Hit>, val stormNear: Boolean, val endedIds: List<String> = emptyList())
    data class Verdict(
        val ring: List<Hit>,
        val refresh: List<Hit>,
        val cancelIds: List<String>,
        val seen: Seen,
        val storm: Boolean,
        val stormUntil: Long,
    )

    private val pollMutex = Mutex()
    suspend fun <T> singleFlight(block: suspend () -> T): T = pollMutex.withLock { block() }

    fun notifyEvents(includeSvrFfw: Boolean) = LOUD + if (includeSvrFfw) ALSO else emptySet()

    /** 0.8.0 (C1): saved once on first run when no place is saved (0.7.15 reports: "places=none"), so home is watched
     *  even when the phone gives no background location. Coordinates are the city centres (Yukon, OK; Oklahoma City). */
    val DEFAULT_PLACES = listOf(Place("home", "Home (Yukon)", 35.5067, -97.7625), Place("okc", "OKC", 35.4676, -97.5164))
    /** 0.8.0 (A3/C1): how old a stored fix may be and still be checked (as "Last known location") when no fresh one exists. */
    const val STALE_FIX_MAX_MS = 6 * 3_600_000L   // 0.8.1 (Claude r1 D3): was 24 h; the fix's age is in the place name
    /** 0.8.0 (A3/C1): the background poll's points. A fresh fix is "My location"; without one, a stored fix up to
     *  [STALE_FIX_MAX_MS] old is checked as "Last known location" (0.7.15 checked nothing: with no saved place the poll
     *  returned before asking NWS, wrote no poll time, and the report showed the last real poll, a day old). */
    fun pollPoints(fresh: Pair<Double, Double>?, stored: GeoFix?, places: List<Place>, now: Long): List<Point> = when {
        fresh != null -> points(fresh, places)
        stored != null && stored.at > 0L && now - stored.at in 0..STALE_FIX_MAX_MS -> points(stored.lat to stored.lon, places, "Last known location (${ageText(now - stored.at)})")
        else -> points(null, places)
    }
    fun points(gps: Pair<Double, Double>?, places: List<Place>, gpsName: String = "My location"): List<Point> {
        val out = ArrayList<Point>()
        if (gps != null) out += Point("gps", gpsName, gps.first, gps.second)
        for (p in places) out += Point(p.id, p.name, p.lat, p.lon)
        return out.take(MAX_POINTS)
    }

    fun fixIsFresh(at: Long, now: Long, maxAgeMs: Long = FIX_MAX_AGE_MS): Boolean =
        at > 0L && now - at <= maxAgeMs

    /** States to query (map path still uses this). Background alerts use pointUrl, not area. */
    fun areaParam(points: List<Point>, sites: List<Site>): String {
        val states = points.map { Logic.nearest(sites, it.lat, it.lon).state }.distinct()
        return states.flatMap { Logic.alertArea(it).split(",") }.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")
    }
    fun alertsUrl(area: String) =
        "https://api.weather.gov/alerts/active?area=$area&status=actual&message_type=alert,update"
    /** 0.8.1 (Gemini M4): the lastTry note after a poll: null = every point answered (the "asked NWS for" note stands). */
    fun tryNote(asked: List<String>, failed: List<String>): String? = when {
        failed.isEmpty() -> null
        failed.size >= asked.size -> null   // all failed: the caller's "failed: NWS not reached" note
        else -> "asked NWS for ${asked.joinToString()}; failed for ${failed.joinToString()}"
    }
    /** 0.8.1: "12 min ago" / "3 h ago" (the notification names the last-known fix with its age). */
    fun ageText(ms: Long): String = if (ms < 3_600_000L) "${maxOf(0L, ms / 60_000L)} min ago" else "${ms / 3_600_000L} h ago"
    /** 0.8.1 (Claude r1 M5): the point exactly as sent to NWS (5 decimals); scanPoint re-checks this same point. */
    fun sentPoint(lat: Double, lon: Double): Pair<Double, Double> =
        String.format(java.util.Locale.US, "%.5f", lat).toDouble() to String.format(java.util.Locale.US, "%.5f", lon).toDouble()
    fun pointUrl(lat: Double, lon: Double): String {
        val p = String.format(java.util.Locale.US, "%.5f,%.5f", lat, lon)
        return "https://api.weather.gov/alerts/active?point=$p&status=actual&message_type=alert,update"
    }

    fun parsePlaces(json: String?): List<Place> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val a = JSONArray(json)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val name = o.optString("name").trim()
                val lat = o.optDouble("lat", Double.NaN); val lon = o.optDouble("lon", Double.NaN)
                val id = o.optString("id").ifBlank { "p$i" }
                if (name.isEmpty() || lat.isNaN() || lon.isNaN()) null else Place(id, name, lat, lon)
            }
        }.getOrDefault(emptyList())
    }
    fun placesJson(places: List<Place>): String {
        val a = JSONArray()
        for (p in places) a.put(JSONObject().put("id", p.id).put("name", p.name).put("lat", p.lat).put("lon", p.lon))
        return a.toString()
    }
    fun addPlace(places: List<Place>, name: String, lat: Double, lon: Double, id: String, nowUnused: Long = 0L): List<Place>? {
        if (places.size >= MAX_PLACES) return null
        val n = name.trim().ifBlank { nextName(places) }
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return places + Place(id, n, lat, lon)
    }
    fun removePlace(places: List<Place>, id: String) = places.filter { it.id != id }
    fun nextName(places: List<Place>): String {
        val used = places.map { it.name.lowercase() }.toSet()
        // 0.8.1 (Claude r1 Low): "Home (Yukon)" counts as Home
        fun taken(s: String) = used.any { it == s.lowercase() || it.startsWith(s.lowercase() + " (") }
        for (s in listOf("Home", "Work", "Family")) if (!taken(s)) return s
        var i = 2; while ("Place $i".lowercase() in used) i++; return "Place $i"
    }

    fun parseThreats(o: JSONObject?): ThreatTags {
        if (o == null) return ThreatTags()
        fun s(k: String) = o.optString(k).ifBlank { null }
        return ThreatTags(s("tornadoDetection"), s("tornadoDamageThreat"), s("thunderstormDamageThreat"), s("flashFloodDamageThreat"))
    }
    fun threatsOf(p: JSONObject): ThreatTags {
        val par = p.optJSONObject("parameters") ?: return ThreatTags()
        fun first(key: String): String? {
            val a = par.optJSONArray(key) ?: return par.optString(key).ifBlank { null }
            return a.optString(0).ifBlank { null }
        }
        return ThreatTags(first("tornadoDetection"), first("tornadoDamageThreat"), first("thunderstormDamageThreat"), first("flashFloodDamageThreat"))
    }
    fun parseSeen(json: String?): Seen {
        if (json.isNullOrBlank()) return Seen()
        return runCatching {
            val a = JSONArray(json)
            Seen((0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id"); if (id.isBlank()) null
                else SeenEntry(
                    id, o.optString("vtec").ifBlank { null }, o.optLong("at", 0L),
                    parseThreats(o.optJSONObject("threats")), o.optInt("missed", 0),
                    o.optLong("expires", 0L).takeIf { it > 0L },
                    o.optBoolean("noticeDown", false),
                )
            })
        }.getOrDefault(Seen())
    }
    fun seenJson(s: Seen): String {
        val a = JSONArray()
        for (e in s.entries) {
            val o = JSONObject().put("id", e.id).put("at", e.at).put("missed", e.missed).put("noticeDown", e.noticeDown)
            if (e.vtec != null) o.put("vtec", e.vtec)
            if (e.expiresMs != null) o.put("expires", e.expiresMs)
            if (!e.threats.isBlank()) {
                val t = JSONObject()
                e.threats.tornadoDetection?.let { t.put("tornadoDetection", it) }
                e.threats.tornadoDamageThreat?.let { t.put("tornadoDamageThreat", it) }
                e.threats.thunderstormDamageThreat?.let { t.put("thunderstormDamageThreat", it) }
                e.threats.flashFloodDamageThreat?.let { t.put("flashFloodDamageThreat", it) }
                o.put("threats", t)
            }
            a.put(o)
        }
        return a.toString()
    }

    private fun detectionRank(v: String?): Int = when (v?.trim()?.uppercase()) {
        "OBSERVED" -> 2
        "RADAR INDICATED" -> 1
        "POSSIBLE" -> 0
        else -> 0
    }
    private fun damageRank(v: String?): Int = when (v?.trim()?.uppercase()) {
        "CATASTROPHIC", "DESTRUCTIVE" -> 2
        "CONSIDERABLE" -> 1
        else -> 0
    }
    fun threatEscalated(prev: ThreatTags, next: ThreatTags): Boolean =
        detectionRank(next.tornadoDetection) > detectionRank(prev.tornadoDetection) ||
            damageRank(next.tornadoDamageThreat) > damageRank(prev.tornadoDamageThreat) ||
            damageRank(next.thunderstormDamageThreat) > damageRank(prev.thunderstormDamageThreat) ||
            damageRank(next.flashFloodDamageThreat) > damageRank(prev.flashFloodDamageThreat)

    fun highestThreats(entries: List<SeenEntry>): ThreatTags {
        val tags = entries.map { it.threats }
        fun pick(sel: (ThreatTags) -> String?, rank: (String?) -> Int): String? {
            val best = tags.maxByOrNull { rank(sel(it)) } ?: return null
            return sel(best)
        }
        return ThreatTags(
            pick({ it.tornadoDetection }, ::detectionRank),
            pick({ it.tornadoDamageThreat }, ::damageRank),
            pick({ it.thunderstormDamageThreat }, ::damageRank),
            pick({ it.flashFloodDamageThreat }, ::damageRank),
        )
    }

    /** Tornado Warnings are always loud. A Flash Flood Emergency (CATASTROPHIC) also uses the loud channel — a changeable judgment call. SVR and ordinary FFW stay on the warnings channel. */
    fun loudFor(event: String, threats: ThreatTags): Boolean {
        if (event in LOUD) return true
        if (event == "Flash Flood Warning" && damageRank(threats.flashFloodDamageThreat) >= 2) return true
        return false
    }

    fun fixAgeMs(fixElapsedNanos: Long, nowElapsedNanos: Long): Long =
        if (fixElapsedNanos <= 0L) Long.MAX_VALUE else (nowElapsedNanos - fixElapsedNanos) / 1_000_000L
    fun fixIsFreshAge(ageMs: Long, maxAgeMs: Long = FIX_MAX_AGE_MS): Boolean =
        ageMs >= 0L && ageMs <= maxAgeMs

    fun featureId(f: JSONObject): String {
        val p = f.optJSONObject("properties") ?: return f.optString("id")
        return p.optString("id").ifBlank { f.optString("id") }
    }
    fun geomCentroid(g: JSONObject): Pair<Double, Double>? {
        val acc = DoubleArray(3) // lon sum, lat sum, n
        fun addRing(ring: JSONArray) {
            val n = maxOf(0, ring.length() - 1)
            for (i in 0 until n) {
                val pt = ring.optJSONArray(i) ?: continue
                acc[0] += pt.optDouble(0); acc[1] += pt.optDouble(1); acc[2] += 1
            }
        }
        fun walk(g0: JSONObject) {
            val c = g0.optJSONArray("coordinates") ?: return
            when (g0.optString("type")) {
                "Polygon" -> if (c.length() > 0) addRing(c.getJSONArray(0))
                "MultiPolygon" -> for (i in 0 until c.length()) {
                    val poly = c.optJSONArray(i) ?: continue
                    if (poly.length() > 0) addRing(poly.getJSONArray(0))
                }
                "GeometryCollection" -> g0.optJSONArray("geometries")?.let { gs ->
                    for (i in 0 until gs.length()) gs.optJSONObject(i)?.let { walk(it) }
                }
            }
        }
        walk(g); if (acc[2] <= 0) return null
        return acc[1] / acc[2] to acc[0] / acc[2] // lat, lon
    }

    private fun hitFor(f: JSONObject, p: JSONObject, ev: String, pt: Point, g: JSONObject?): Hit? {
        val id = featureId(f).ifBlank { return null }
        val vtec = Alerts.vtecOfficeKey(p)
        val headline = p.optString("headline").ifBlank { ev }
        val exp = Logic.isoMs(p.optString("expires"))
        val mid = g?.let { geomCentroid(it) }
        val foc = mid ?: (pt.lat to pt.lon)
        val threats = threatsOf(p)
        return Hit(id, vtec, ev, headline, exp, foc.first, foc.second, pt.id, pt.name, loudFor(ev, threats), threats)
    }

    /** Polygon-only match used by unit tests and any leftover area path. Features with no geometry are skipped here. */
    fun scan(features: List<JSONObject>, points: List<Point>, now: Long, events: Set<String>): Scan {
        if (points.isEmpty()) return Scan(emptyList(), false)
        val notify = ArrayList<Hit>()
        var stormNear = false
        val ended = LinkedHashSet<String>()
        for (f in features) {
            val p = f.optJSONObject("properties") ?: continue
            val ev = p.optString("event")
            val g = f.optJSONObject("geometry") ?: continue
            val here = points.filter { Logic.geomContains(g, it.lat, it.lon) }
            if (here.isEmpty()) continue
            if (!Alerts.live(p, now)) { ended += featureId(f); continue }
            if (ev in STORM_WATCH || ev in events) stormNear = true
            if (ev !in events) continue
            for (pt in here) hitFor(f, p, ev, pt, g)?.let { notify += it }
        }
        return mergeNotify(notify, stormNear, ended.toList())
    }

    /** One point from `/alerts/active?point=`: geometry null still counts (watches and zone-only warnings). */
    fun scanPoint(features: List<JSONObject>, point: Point, now: Long, events: Set<String>): Scan {
        val sent = sentPoint(point.lat, point.lon)
        val notify = ArrayList<Hit>()
        var stormNear = false
        val ended = LinkedHashSet<String>()
        for (f in features) {
            val p = f.optJSONObject("properties") ?: continue
            val ev = p.optString("event")
            val g = f.optJSONObject("geometry")
            if (g != null && !Logic.geomContains(g, sent.first, sent.second)) continue
            if (!Alerts.live(p, now)) { ended += featureId(f); continue }
            if (ev in STORM_WATCH || ev in events) stormNear = true
            if (ev !in events) continue
            hitFor(f, p, ev, point, g)?.let { notify += it }
        }
        return Scan(notify.sortedBy { Logic.alertRank(it.event) }, stormNear, ended.toList())
    }

    fun mergeScans(parts: List<Scan>): Scan {
        val notify = ArrayList<Hit>()
        var storm = false
        val ended = LinkedHashSet<String>()
        for (s in parts) { notify += s.notify; storm = storm || s.stormNear; ended += s.endedIds }
        return mergeNotify(notify, storm, ended.toList())
    }

    private fun mergeNotify(notify: List<Hit>, stormNear: Boolean, endedIds: List<String>): Scan {
        val byId = LinkedHashMap<String, Hit>()
        for (h in notify.sortedWith(compareBy({ if (it.placeId == "gps") 1 else 0 }, { it.placeName }))) {
            if (h.alertId !in byId) byId[h.alertId] = h
        }
        return Scan(byId.values.sortedBy { Logic.alertRank(it.event) }, stormNear, endedIds)
    }

    /**
     * @param complete false means a failed or partial fetch: do not treat missing alerts as gone,
     * and do not cancel notifications for absence.
     */
    fun decide(scan: Scan, prev: Seen, now: Long, stormUntil: Long, complete: Boolean = true): Verdict {
        val fresh = prev.entries.filter { now - it.at <= SEEN_KEEP_MS }
        val ring = ArrayList<Hit>(); val refresh = ArrayList<Hit>()
        val cancel = LinkedHashSet<String>()

        fun poolFor(h: Hit) = fresh.filter { it.id == h.alertId || (h.vtec != null && it.vtec == h.vtec) }

        for (h in scan.notify) {
            val pool = poolFor(h)
            val announced = if (pool.isEmpty()) null else highestThreats(pool)
            val up = announced != null && threatEscalated(announced, h.threats)
            when {
                announced == null -> ring += h.copy(loud = loudFor(h.event, h.threats))
                up -> {
                    ring += h.copy(loud = loudFor(h.event, h.threats))
                    pool.filter { it.id != h.alertId }.forEach { cancel += it.id }
                }
                pool.any { it.id == h.alertId && it.noticeDown } -> refresh += h   // v0.4.3: only this message, not an older VTEC sibling
                pool.any { it.id == h.alertId } -> { /* same message, no escalate */ }
                else -> {
                    refresh += h
                    pool.filter { it.id != h.alertId }.forEach { cancel += it.id }
                }
            }
        }
        for (id in scan.endedIds) cancel += id

        val activeIds = scan.notify.map { it.alertId }.toSet()
        val keep = LinkedHashMap<String, SeenEntry>()
        for (e in fresh) keep[e.id] = e

        if (complete) {
            for (e in fresh) {
                if (e.id in activeIds) continue
                if (e.id in scan.endedIds || (e.expiresMs != null && e.expiresMs < now)) {
                    cancel += e.id
                    keep[e.id] = e.copy(noticeDown = true)
                    continue
                }
                if (e.id in cancel) { keep[e.id] = e.copy(noticeDown = true); continue }
                val missed = e.missed + 1
                val down = missed >= MISS_POLLS
                keep[e.id] = e.copy(missed = missed, noticeDown = e.noticeDown || down)
                if (down) cancel += e.id
            }
        }

        for (h in scan.notify) {
            keep[h.alertId] = SeenEntry(h.alertId, h.vtec, now, h.threats, missed = 0, expiresMs = h.expiresMs, noticeDown = false)
        }

        val newUntil = if (scan.stormNear) now + STORM_HOLD_MS else stormUntil
        val storm = scan.stormNear || now < stormUntil
        return Verdict(ring, refresh, cancel.toList(), Seen(keep.values.toList()), storm, newUntil)
    }

    /** Header k/N must use the frame the map is actually showing, so the yellow time and the counter stay together. */
    fun uiFrameIndex(keys: List<String>, shownKey: String?, wantedIdx: Int): Int {
        val i = shownKey?.let { keys.indexOf(it) } ?: -1
        if (i >= 0) return i
        if (wantedIdx in keys.indices) return wantedIdx
        return (keys.size - 1).coerceAtLeast(0)
    }
}
