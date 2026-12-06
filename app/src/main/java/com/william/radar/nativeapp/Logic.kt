package com.william.radar.nativeapp

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.*

data class Site(val id: String, val state: String, val lat: Double, val lon: Double, val name: String)

object Logic {
    /** 0.8.4 (KAMA field bug): the newest radar frame older than this gets a loud on-map note. */
    const val RADAR_OLD_MS = 30 * 60_000L
    /** 0.8.5: the always-visible 2D | 3D control. 3D opens the existing 3D storm view for the current site's newest volume. */
    object Mode3d {
        const val NEEDS_L2 = "3D needs Level II: turn it on in Layers"
        /** Centre of the 3D view: the offered tornado storm, else the last tapped point, else the radar. */
        fun centre(offer: Pair<Double, Double>?, tap: Pair<Double, Double>?, radar: Pair<Double, Double>) = offer ?: tap ?: radar
        /** A short note before 3D opens: null = just open it. With Data Saver on the size is stated first (still only when pressed). */
        fun note(l2On: Boolean, tdwr: Boolean, dataSaver: Boolean): String? = when {
            !l2On -> NEEDS_L2
            dataSaver -> "Data Saver is on: 3D downloads one volume (${if (tdwr) "about 3 MB" else "about 5–15 MB"})"
            else -> null
        }
        fun opens(l2On: Boolean) = l2On
    }
    /** 0.8.4: how long a foreground fresh-fix request may run before it is cancelled (last known fix is the fallback). */
    const val FRESH_FIX_TIMEOUT_MS = 20_000L
    fun staleRadarNote(newestScan: Long?, now: Long): String? {
        if (newestScan == null || newestScan <= 0L) return null
        val age = now - newestScan; if (age <= RADAR_OLD_MS) return null
        return "Radar data is ${if (age < 2 * 3_600_000L) "${age / 60_000L} min" else "${age / 3_600_000L} h"} old"
    }
    const val IEM = "https://mesonet.agron.iastate.edu"
    /** Composite loop offsets in minutes, oldest first (matches IEM n0q -mNNm cache layers, 5-min steps). */
    val FRAME_MINUTES = listOf(30, 25, 20, 15, 10, 5, 0)
    /** v0.3.6 (D3): 200-line in-memory ring buffer of data events (polls, rollovers, retires, backfill bytes, HTTP errors,
     *  loop holes, composite frame choices), time-stamped in CT. The header details show the last lines. */
    class EventLog(val max: Int = 200, private val clock: () -> Long = System::currentTimeMillis) {
        private val q = ArrayDeque<String>()
        private var lastMsg = ""; private var repeats = 0
        /** r2 (Claude #2): the "⏱" milestone lines in their own short list, so a long load cannot scroll them out. */
        private val tq = ArrayDeque<String>()
        @Synchronized fun timing(): List<String> = tq.toList()
        @Synchronized fun add(msg: String) {
            val st = stamp()   // r3 (Claude #6): one time stamp per line (r2 formatted it twice for a ⏱ line)
            if ("⏱" in msg) { tq.addLast("$st $msg"); while (tq.size > TIMING_MAX) tq.removeFirst() }
            if (msg == lastMsg && q.isNotEmpty()) { repeats++; q.removeLast(); q.addLast("$st $msg (×${repeats + 1})"); return }
            lastMsg = msg; repeats = 0; q.addLast("$st $msg"); while (q.size > max) q.removeFirst() }
        /** r3 (Claude #2): a new load starts its own ⏱ list. */
        @Synchronized fun clearTiming() = tq.clear()
        @Synchronized fun lines(): List<String> = q.toList()
        fun last(n: Int) = lines().takeLast(n)
        val size: Int @Synchronized get() = q.size
        /** r2: the Data log view: the milestone lines first, then the last [n] lines not already among them. */
        // r3 (Gemini): one lock for both lists (r2 read them under two, so a line could show twice or not at all)
        @Synchronized fun view(n: Int = 20): List<String> { val t = tq.toList(); return t + q.toList().takeLast(n).filter { it !in t } }
        private fun stamp() = SEC.withZone(CT).format(Instant.ofEpochMilli(clock()))
        private companion object { const val TIMING_MAX = 12; val SEC: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm:ss a 'CT'") }
    }
    // Refresh cadence (ms) — same as WebView app v1.0.2
    const val SITE_MS = 60_000L; const val ALERT_MS = 60_000L; const val COMP_MS = 120_000L; const val SPC_MS = 900_000L

    val NB: Map<String, String> = mapOf("AL" to "MS,TN,GA,FL","AZ" to "CA,NV,UT,NM,CO","AR" to "MO,TN,MS,LA,TX,OK","CA" to "OR,NV,AZ","CO" to "WY,NE,KS,OK,NM,AZ,UT","CT" to "NY,MA,RI","DE" to "MD,PA,NJ","FL" to "AL,GA","GA" to "FL,AL,TN,NC,SC","ID" to "MT,WY,UT,NV,OR,WA","IL" to "WI,IA,MO,KY,IN","IN" to "IL,MI,OH,KY","IA" to "MN,WI,IL,MO,NE,SD","KS" to "NE,MO,OK,CO","KY" to "IN,OH,WV,VA,TN,MO,IL","LA" to "TX,AR,MS","ME" to "NH","MD" to "PA,DE,VA,WV","MA" to "NH,VT,NY,CT,RI","MI" to "WI,IN,OH","MN" to "ND,SD,IA,WI","MS" to "LA,AR,TN,AL","MO" to "IA,IL,KY,TN,AR,OK,KS,NE","MT" to "ID,WY,SD,ND","NE" to "SD,IA,MO,KS,CO,WY","NV" to "CA,OR,ID,UT,AZ","NH" to "VT,ME,MA","NJ" to "NY,PA,DE","NM" to "AZ,UT,CO,OK,TX","NY" to "VT,MA,CT,NJ,PA","NC" to "VA,TN,GA,SC","ND" to "MN,SD,MT","OH" to "MI,IN,KY,WV,PA","OK" to "KS,MO,AR,TX,NM,CO","OR" to "WA,ID,NV,CA","PA" to "NY,NJ,DE,MD,WV,OH","RI" to "CT,MA","SC" to "NC,GA","SD" to "ND,MN,IA,NE,WY,MT","TN" to "KY,VA,NC,GA,AL,MS,AR,MO","TX" to "NM,OK,AR,LA","UT" to "ID,WY,CO,NM,AZ,NV","VT" to "NY,NH,MA","VA" to "MD,WV,KY,TN,NC","WA" to "ID,OR","WV" to "OH,PA,MD,VA,KY","WI" to "MI,MN,IA,IL","WY" to "MT,SD,NE,CO,UT,ID")

    fun alertArea(state: String): String = listOf(state).plus(NB[state]?.split(",") ?: emptyList()).joinToString(",")

    fun distKm(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val r = 6371.0; val p1 = Math.toRadians(la1); val p2 = Math.toRadians(la2)
        val dp = p2 - p1; val dl = Math.toRadians(lo2 - lo1)
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * r * asin(min(1.0, sqrt(a)))
    }
    fun nearest(sites: List<Site>, lat: Double, lon: Double): Site = sites.filter { !tdwr(it) }.minBy { distKm(lat, lon, it.lat, it.lon) }
    /** v0.3.6 (U3) auto-site hysteresis: switch only when another radar is at least AUTO_SITE_MIN_KM and 15 % closer than
     *  the current one, and not more than once every AUTO_SITE_HOLD_MS, so driving between KTLX and KVNX or KFDR does
     *  not flip the site (each flip restarted Level II and a ~15 MB backfill). */
    const val AUTO_SITE_MIN_KM = 10.0; const val AUTO_SITE_FRAC = 0.85; const val AUTO_SITE_HOLD_MS = 10 * 60_000L
    fun autoSite(sites: List<Site>, cur: Site?, lat: Double, lon: Double, lastSwitchMs: Long = 0L, nowMs: Long = Long.MAX_VALUE / 2): Site {
        val n = nearest(sites, lat, lon)
        if (cur == null || tdwr(cur) || n.id == cur.id) return n
        if (nowMs - lastSwitchMs < AUTO_SITE_HOLD_MS) return cur
        val dc = distKm(lat, lon, cur.lat, cur.lon); val dn = distKm(lat, lon, n.lat, n.lon)
        return if (dc - dn >= AUTO_SITE_MIN_KM && dn <= dc * AUTO_SITE_FRAC) n else cur
    }
    /** v0.7.1 (William, Nov 21: GPS picks the nearest radar): a device fix as auto-site sees it. [accM] = reported
     *  horizontal accuracy (null = not reported), [ageMs] = how old the fix is (elapsed-realtime based). */
    data class SiteFix(val lat: Double, val lon: Double, val accM: Float?, val ageMs: Long)
    /** v0.7.1: a fix worse than 5 km (half the 10 km switch margin) or older than 30 min never moves the site. */
    const val AUTO_SITE_MAX_ACC_M = 5_000f; const val AUTO_SITE_MAX_AGE_MS = 30 * 60_000L
    fun fixUsable(f: SiteFix?): Boolean = f != null && (f.accM == null || f.accM <= AUTO_SITE_MAX_ACC_M) && f.ageMs <= AUTO_SITE_MAX_AGE_MS
    /** v0.7.1: the site to show. Auto off, no location permission, no fix, or a poor/stale fix → [cur] (the last used
     *  site, itself restored from prefs at launch: see Prefs.startSite). Tapping "Auto" ([picked]) takes the nearest
     *  NEXRAD at once; later fixes go through [autoSite]'s hysteresis (10 km and 15 % closer, at most once per 10 min).
     *  TDWRs (TOKC) are never auto-picked (see [nearest]); a manually picked TDWR turns Auto off. */
    fun autoSiteFor(sites: List<Site>, auto: Boolean, cur: Site, fix: SiteFix?, lastSwitchMs: Long, nowMs: Long, picked: Boolean = false): Site {
        if (!auto || fix == null || !fixUsable(fix)) return cur
        return if (picked) nearest(sites, fix.lat, fix.lon) else autoSite(sites, cur, fix.lat, fix.lon, lastSwitchMs, nowMs)
    }
    /** 0.7.8 (Scope 2): nearest radar to the map center with border hysteresis (keeps manual & GPS-nearest intact). */
    const val MAP_SITE_MIN_KM = 15.0; const val MAP_SITE_FRAC = 0.85; const val MAP_SITE_HOLD_MS = 5_000L
    fun autoMapSite(sites: List<Site>, cur: Site?, mapLat: Double, mapLon: Double, lastSwitchMs: Long = 0L, nowMs: Long = Long.MAX_VALUE / 2, picked: Boolean = false): Site {
        val n = nearest(sites, mapLat, mapLon)
        if (picked || cur == null || tdwr(cur) || n.id == cur.id) return n
        if (nowMs - lastSwitchMs < MAP_SITE_HOLD_MS) return cur
        val dc = distKm(mapLat, mapLon, cur.lat, cur.lon); val dn = distKm(mapLat, mapLon, n.lat, n.lon)
        return if (dc - dn >= MAP_SITE_MIN_KM && dn <= dc * MAP_SITE_FRAC) n else cur
    }
    /** 0.7.8: suggest a one-tap map-center site switch pill when the map center is clearly closer to another NEXRAD. */
    fun mapNearestCandidate(sites: List<Site>, cur: Site, mapLat: Double, mapLon: Double): Site? {
        val n = nearest(sites, mapLat, mapLon)
        if (n.id == cur.id) return null
        val dc = distKm(mapLat, mapLon, cur.lat, cur.lon)
        if (tdwr(cur) && dc <= 45.0) return null
        val dn = distKm(mapLat, mapLon, n.lat, n.lon)
        return if (dc - dn >= 10.0) n else null
    }
    /** 0.7.8 (Scope 0): header frame (0-based index, total count) aligned to the target total while backfill loads
     *  from newest to oldest so the denominator never fluctuates (6/8 -> 1/9 -> 8/12) while Loading x/14 shows. */
    fun uiHeaderFrame(displayIdx: Int, loadedCount: Int, loadingTarget: Int?): Pair<Int, Int> {
        if (loadedCount <= 0) return 0 to 0
        if (loadingTarget != null && loadedCount >= 2 && loadingTarget > loadedCount) {
            val total = loadingTarget
            val idx = ((total - loadedCount) + displayIdx).coerceIn(0, total - 1)
            return idx to total
        }
        return displayIdx.coerceIn(0, loadedCount - 1) to loadedCount
    }
    /** 0.7.8 (B6): shared header note string for background non-weather filter fill-in. */
    fun filterLoadingNote(done: Int, total: Int) = "Non-weather filter filling in: $done/$total frames"
    /** v0.3.6 tap readout: the value under the finger, then every layer there (deduplicated, top first). */
    fun tapReadout(sample: String?, here: List<String>): String? {
        val h = here.distinct().filter { it.isNotBlank() }
        return when { sample == null && h.isEmpty() -> null; h.isEmpty() -> sample
            else -> listOfNotNull(sample, "Here: " + h.joinToString(" · ")).joinToString("\n") }
    }
    /** v0.6.1 (William's 0.6.0 video: the readout said 5:21 PM while the loop played 4:51 to 5:45): a tap keeps its point
     *  and the Level II value (with its scan time) is sampled from the frame ON SCREEN. [text] samples again only when the
     *  shown frame's key changes (one gate lookup per loop step), never on a crossfade tick or other recomposition. A
     *  storm-track sample and the "Here:" layer list are kept as tapped (they do not change per frame). */
    class Inspect(val lat: Double, val lon: Double, val storm: String?, val here: List<String>) {
        private var key: String? = null; private var cached: String? = null; private var done = false
        /** Level II samples taken (tests). */
        var samples = 0; private set
        fun text(frameKey: String?, sample: (Double, Double) -> String?): String? {
            if (done && frameKey == key) return cached
            key = frameKey; done = true
            val s = storm ?: if (frameKey == null) null else { samples++; sample(lat, lon) }
            cached = tapReadout(s, here); return cached
        }
    }
    /** Saved site id → site; an id missing from sites.json (renamed/removed) falls back to KTLX instead of crashing. */
    fun siteById(sites: List<Site>, id: String?): Site = sites.firstOrNull { it.id == id } ?: sites.firstOrNull { it.id == "TLX" } ?: sites.first()
    /** v0.3.6 (F6): while the Level II loop plays, the IEM composite under it follows the Level II player: the composite
     *  frame nearest the shown scan, or none (hidden) when no frame is within tolMs. Level II pixels < 5 dBZ are
     *  transparent, so 0.3.5's separately-timed composite loop showed echoes from another time in TDWR blanked sectors,
     *  at range edges and in weak echo. Index into FRAME_MINUTES. */
    /** v0.3.8.1: COMP_HOLD_MS also used by compFrameHold / compKeep. The 20-min COMP_AHEAD rule is gone (F6). */
    const val COMP_HOLD_MS = 10 * 60_000L
    fun compFrameFor(compValid: Long, scan: Long, tolMs: Long = 300_000L, minutes: List<Int> = FRAME_MINUTES): Int? {
        fun d(i: Int) = abs(compValid - minutes[i] * 60_000L - scan)
        return minutes.indices.minByOrNull { d(it) }?.takeIf { d(it) <= tolMs }
    }
    /** v0.3.6.1 (must-fix 4): composite frame offsets (minutes, oldest first, 5-min steps) covering a Level II loop that
     *  reaches `backMs` before the composite's valid time, plus one frame of slack: 30 min minimum, 90 max, rounded up
     *  to 15-min buckets so the layer set is not rebuilt every time the loop grows by a frame. 0.3.6 always had 30 min, so
     *  F6 hid the composite on every Level II frame older than ~35 min (the "blink" on the first frames of a 40-min loop). */
    fun compMinutes(backMs: Long): List<Int> {
        val need = ((backMs + 5 * 60_000L - 1) / (5 * 60_000L)).toInt() * 5 + 5
        val m = minOf(90, maxOf(30, ((need + 14) / 15) * 15))
        return (m downTo 0 step 5).toList()
    }
    /** IEM composite tiles `min` minutes before now. The relative "-mNNm" cache layers stop at m55m (m60m → 404), so older
     *  frames use the timestamped archive layer of the same product (ridge::USCOMP-N0Q-yyyyMMddHHmm, UTC, 5-min) from the
     *  composite's valid time; null when that time is unknown. */
    fun compTiles(min: Int, bust: Long, compValid: Long?): String? = when {
        min <= 55 -> compTiles(min, bust)
        compValid == null -> null
        else -> "$IEM/cache/tile.py/1.0.0/ridge::USCOMP-N0Q-" + COMP_TS.format(Instant.ofEpochMilli((compValid - min * 60_000L) / 300_000L * 300_000L)) + "/{z}/{x}/{y}.png"
    }
    /** v0.3.6.2: archive tiles of the composite valid at `t` (UTC, floored to 5 min). They never change, so a layer
     *  keyed by its valid time is kept (tiles loaded) across composite refreshes; see compLayers. */
    fun compArchiveTiles(t: Long): String = "$IEM/cache/tile.py/1.0.0/ridge::USCOMP-N0Q-" + COMP_TS.format(Instant.ofEpochMilli(t / 300_000L * 300_000L)) + "/{z}/{x}/{y}.png"
    data class CompLayer(val id: String, val tiles: String, val minutes: Int)
    /** v0.3.6.3 (review item 3): opacity of composite frames that are preloading (not on screen). See RadarMap.COMP_HIDDEN. */
    const val COMP_HIDDEN = 0.001f
    /** v0.3.6.3 (review item 3): which composite frames (minutes, from `minutes`, same order) get a layer. While the Level II
     *  loop plays: only the frames compFrameFor maps the loop's scans to (at most one per Level II frame, ≤ 9), so the
     *  0.3.6.2 preload (every layer at COMP_HIDDEN: 10–19 layers fetched and kept on the GPU, and 10–19× tiles on every
     *  pan) is limited to frames that will actually be shown; the others are not created, and are removed once no frame
     *  maps to them. Without the Level II loop: the composite's own loop, the last 30 min. With no valid time while
     *  looping: none (syncComp hides the composite then anyway). */
    /** v0.3.7.2: while looping, keep layers for every composite time a Level II scan maps to within COMP_HOLD_MS
     *  (same tolerance as compFrameHold), so a held frame's layer actually exists. No neighbor preload — the old
     *  "next newer" path was all-or-nothing under its cap and often became mapped-only anyway; mapped layers at
     *  COMP_HIDDEN are enough. Without the Level II loop: the composite's own last 30 min. */
    fun compKeep(minutes: List<Int>, compValid: Long?, scans: List<Long>, looping: Boolean): List<Int> {
        if (!looping) return minutes.filter { it <= 30 }
        // v0.3.8: null compValid must not wipe layers (was emptyList → blank composite during a meta glitch)
        if (compValid == null) return minutes.filter { it <= 30 }
        val mapped = scans.mapNotNull {
            compFrameFor(compValid, it, minutes = minutes)
                ?: compFrameFor(compValid, it, tolMs = COMP_HOLD_MS, minutes = minutes)
        }.toSet()
        // while looping keep at least the newest minute so a brief empty map doesn't tear the drawn layer down
        val idx = if (mapped.isEmpty()) setOf(minutes.indexOf(0)).filter { it >= 0 }.toSet() else mapped
        return minutes.filterIndexed { i, _ -> i in idx }
    }
    /** v0.3.7.2: composite index for a Level II scan. Prefer the usual 5-min match; if none, the nearest within
     *  COMP_HOLD_MS (covers IEM compValid trailing the newest scan). Independent of which frame was shown last
     *  (0.3.7.1 keyed the fallback off r.frame, so scrubbing oldest→newest hid the newest composite). */
    fun compFrameHold(compValid: Long?, scan: Long?, minutes: List<Int>, held: Int = -1): Int? {
        if (compValid == null || scan == null || minutes.isEmpty()) return null
        return compFrameFor(compValid, scan, minutes = minutes)
            ?: compFrameFor(compValid, scan, tolMs = COMP_HOLD_MS, minutes = minutes)
    }
    /** v0.3.6.3: opacity of composite layer k when frame `shown` is on screen (-1 = none): the shown frame at `opacity`,
     *  the others at COMP_HIDDEN (they exist only because they will be shown, see compKeep). */
    fun compOpacity(k: Int, shown: Int, opacity: Float): Float = if (k == shown) opacity else COMP_HIDDEN
    /** v0.3.6.3 (review item 4): z3 tile over the central US used to check that the newest timestamped composite exists. */
    fun compProbeTiles(tiles: String): String = tiles.replace("{z}/{x}/{y}", "3/1/3")
    /** v0.3.6.3 (review item 4): use the relative "latest" layer for the newest frame when the timestamped archive tile for
     *  that time failed (IEM answers 503 for a time it does not have yet) or came back empty (≤ EMPTY_TILE bytes, a blank
     *  PNG is 334 bytes) while the relative tile has echoes. Sizes are null for a failed request. */
    const val EMPTY_TILE = 1000
    fun compNewestFallback(archiveBytes: Int?, relativeBytes: Int?): Boolean =
        archiveBytes == null || (archiveBytes <= EMPTY_TILE && (relativeBytes ?: 0) > EMPTY_TILE)

    /** v0.3.6.2: the composite layer set, oldest first. With a known valid time every frame is the timestamped archive
     *  layer of its own valid time, id "comp_yyyyMMddHHmm": a new composite (every 5 min) adds one layer and drops the
     *  oldest, every other layer keeps its id, URL and loaded tiles. 0.3.6/0.3.6.1 used the relative "-mNNm?_=bust"
     *  layers, whose URLs all change with each new composite, so every refresh tore down and re-created every layer and
     *  each frame's tiles were fetched again the first time that frame was shown (blank composite frames on that pass,
     *  William's Nov 2 6:47 PM CT video). Without a valid time: the relative layers, keyed by bust. */
    fun compLayers(minutes: List<Int>, bust: Long, compValid: Long?, newestRelative: Boolean = false): List<CompLayer> =
        if (compValid == null) minutes.filter { it <= 55 }.map { m -> CompLayer("comp_m${m}_$bust", compTiles(m, bust), m) }
        else minutes.map { m -> val t = (compValid - m * 60_000L) / 300_000L * 300_000L
            // v0.3.6.3 (item 4): newest frame from the relative layer while its archive tile is missing (compNewestFallback)
            if (m == 0 && newestRelative) CompLayer("comp_m0_$bust", compTiles(0, bust), 0)
            else CompLayer("comp_" + COMP_TS.format(Instant.ofEpochMilli(t)), compArchiveTiles(t), m) }
    /** v0.3.6.2: a Range response as the bytes starting at `from` and the file size. A 206 whose Content-Range does not
     *  start at `from` is an error (0.3.6.1 appended whatever came back, so a misaligned answer would corrupt the file);
     *  a 200 means the server ignored Range and sent the whole file: the part from `from` on is used. */
    fun rangeBody(code: Int, contentRange: String?, body: ByteArray, from: Long): Pair<ByteArray, Long?> {
        if (code == 206) {
            val start = contentRange?.substringAfter("bytes", "")?.trim()?.substringBefore('-')?.toLongOrNull()
            if (start != from) throw java.io.IOException("Range answer starts at ${start ?: "?"} (Content-Range ${contentRange ?: "missing"}), asked $from")
            return body to contentRange.substringAfter('/').toLongOrNull()
        }
        val tot = body.size.toLong()
        return (if (from <= 0L) body else if (from >= tot) ByteArray(0) else body.copyOfRange(from.toInt(), body.size)) to tot
    }
    private val COMP_TS = DateTimeFormatter.ofPattern("yyyyMMddHHmm").withZone(java.time.ZoneOffset.UTC)
    fun compTiles(min: Int, bust: Long) = "$IEM/cache/tile.py/1.0.0/nexrad-n0q-900913" + (if (min > 0) "-m%02dm".format(min) else "") + "/{z}/{x}/{y}.png?_=$bust"
    fun siteTiles(site: String, prod: String, bust: Long) = "$IEM/cache/tile.py/1.0.0/ridge::$site-$prod-0/{z}/{x}/{y}.png?_=$bust"
    fun compMeta() = "$IEM/data/gis/images/4326/USCOMP/n0q_0.json"
    fun siteMeta(site: String, prod: String) = "$IEM/data/gis/images/4326/ridge/$site/${prod}_0.json"
    const val SPC_D1 = "https://www.spc.noaa.gov/products/outlook/day1otlk_cat.lyr.geojson"
    /** v0.3.6.1: actual alerts and updates only (no Cancel messages, no tests/exercises). */
    fun alertsUrl(state: String) = "https://api.weather.gov/alerts/active?area=" + alertArea(state) + "&status=actual&message_type=alert,update"
    /** ISO-8601 time with offset → epoch ms (null if blank/unparsable). */
    fun isoMs(s: String?): Long? = if (s.isNullOrBlank()) null else runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
    /** v0.3.6.1 (must-fix 5): alerts that open the alert sheet on a tap: warnings only (watches, advisories and
     *  statements are listed in the tap / long-press readout instead). */
    fun sheetAlerts(a: List<AlertInfo>): List<AlertInfo> = a.filter { it.event.endsWith("Warning") }
    /** v0.3.8: single alert-live check — delegates to Alerts.live (properties) or the drawn feature's msg/expires. */
    fun alertLive(p: org.json.JSONObject?, now: Long): Boolean {
        if (p == null) return false
        return if (p.has("messageType") || p.has("replacedBy")) Alerts.live(p, now)
        else { if (p.optString("msg").equals("Cancel", true)) return false
            val ex = isoMs(p.optString("expires")); ex == null || ex >= now } }

    private val CT: ZoneId = ZoneId.of("America/Chicago")
    private val HM = DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US)
    /** 4-letter ICAO used by the Level II buckets (KTLX, PHKI, TJUA, PGUA …). */
    fun icao(s: Site): String = if (tdwr(s)) "T" + s.id else when (s.state) { "AK", "HI", "GU" -> "P"; "PR" -> "T"; else -> "K" } + s.id
    /** Terminal Doppler Weather Radar entries in sites.json are named "… TDWR" (Level II from NWS tgftp, no IEM tiles). */
    fun tdwr(s: Site) = s.name.endsWith("TDWR")
    /** v0.3.7: TDWR REF scan mode. LONG_ONLY keeps the ~417 km surveillance cut (#1) — one frame per ~6 min volume,
     *  same range every frame, no 89 km "wedge" flash. ALL keeps every low-tilt sweep (surveillance + Doppler repeats).
     *  Default LONG_ONLY: the mixed loop is honest but hard to read, and was behind William's Nov 2 blank/flash complaints.
     *  v0.3.7.1: filter applies only for REF (VEL/SW tops out ~590 gates / 89 km — they have no long-range cut).
     *  v0.3.7.2: the even grid is built from long-range cuts only; a newest short sweep is appended outside the 0.6-step
     *  spacing rule so the freshest long-range cut is not dropped for the first ~3.5 min of each volume. */
    const val TDWR_SCANS_ALL = 0
    const val TDWR_SCANS_LONG = 1
    fun tdwrLongRange(c: Cut, m: Int = L2.REF): Boolean = c.maxGates[m] >= 1000
    /** One pick shared by the poll (step/span/holes) and renderLoop. */
    data class LoopPick(val frames: List<Triple<String, Volume, Cut>>, val step: Long)
    fun pickLoop(frames: List<Triple<String, Volume, Cut>>, mode: Int, m: Int, tdwr: Boolean, n: Int, loopStep: Long): LoopPick {
        if (frames.isEmpty()) return LoopPick(emptyList(), loopStep)
        if (!tdwr || mode != TDWR_SCANS_LONG || m != L2.REF) {
            val v = Loop.view(frames.map { it.third.t1 }, maxOf(1, n), loopStep)
            return LoopPick(v.idx.map { frames[it] }, v.step)
        }
        val long = frames.filter { tdwrLongRange(it.third, L2.REF) }
        val extra = frames.maxByOrNull { it.third.t1 }?.takeIf { !tdwrLongRange(it.third, L2.REF) }
        if (long.isEmpty()) {
            val src = listOfNotNull(extra).ifEmpty { frames }
            val v = Loop.view(src.map { it.third.t1 }, maxOf(1, n), loopStep)
            return LoopPick(v.idx.map { src[it] }, v.step)
        }
        if (n <= 1) {
            val one = extra ?: long.last()
            val step = if (long.size >= 2) Loop.stepFor(long.map { it.third.t1 }, loopStep) else loopStep
            return LoopPick(listOf(one), step)
        }
        val nLong = n - (if (extra != null) 1 else 0)
        val v = Loop.view(long.map { it.third.t1 }, maxOf(1, nLong), loopStep)
        return LoopPick(v.idx.map { long[it] } + listOfNotNull(extra), v.step)
    }
    fun ct(ms: Long): String = HM.withZone(CT).format(Instant.ofEpochMilli(ms)) + " CT"
    /** 0.8.0 (A2): what the first live frame's time went on after the first chunk: the rest of the poll's pull (wall),
     *  of which chunk GETs (summed, parallel) and decoding, then the draw (wall), of which the non-weather mask. */
    fun firstFrameParts(fetchRestMs: Long?, netMs: Long, decodeMs: Long, maskMs: Double, renderMs: Long): String =
        "⏱ first frame parts: fetch rest ${fetchRestMs?.let { "$it ms" } ?: "n/a"} (GETs $netMs ms, decode $decodeMs ms) · " +
            "render $renderMs ms (mask ${"%.0f".format(java.util.Locale.US, maskMs)} ms)"
    /** 0.8.0 (A3): a poll time for the report: today's as "h:mm a CT", another day's with its date and age, so an old
     *  poll can no longer read as a later time today (the 0.7.15 report printed yesterday's 4:55 PM at 1:50 PM). */
    fun pollStamp(ms: Long, now: Long): String {
        if (ms <= 0L) return "never"
        val d = Instant.ofEpochMilli(ms).atZone(CT).toLocalDate(); val today = Instant.ofEpochMilli(now).atZone(CT).toLocalDate()
        if (d == today && ms <= now) return ct(ms)
        val ago = (now - ms) / 60_000L
        val age = if (ago < 0) "in the future" else if (ago < 120) "$ago min ago" else "${ago / 60} h ago"
        return java.time.format.DateTimeFormatter.ofPattern("MMM d h:mm a", java.util.Locale.US).withZone(CT).format(Instant.ofEpochMilli(ms)) + " CT ($age)"
    }
    /** v0.3.7.2: short-range cue only for REF. TDWR VEL/SRV/SW always have ~89 km gates — do not label them.
     *  NEXRAD: only low tilts (< 1.5°) with rangeKm < 150. */
    fun shortRangeNote(prod: Int, cut: Cut, rangeKm: Double, tdwr: Boolean): String? {
        if (L2.momentOf(prod) != L2.REF) return null
        if (tdwr) return if (!tdwrLongRange(cut, L2.REF) && rangeKm > 0) "short-range scan (${rangeKm.toInt()} km)" else null
        if (cut.el >= 1.5f) return null
        return if (rangeKm > 0 && rangeKm < 150) "short-range scan (${rangeKm.toInt()} km)" else null
    }
    fun shortRangeRingKm(prod: Int, cut: Cut, rangeKm: Double, tdwr: Boolean): Double? =
        shortRangeNote(prod, cut, rangeKm, tdwr)?.let { rangeKm }

    // ---------- v0.7.3 (William's Stratford, TX field test, Nov 22; prove-072-field/DIAG.md) ----------
    /** v0.7.4 (Claude 0.7.3 review): 0.7.3 used L2.VCP_TRUST (0.5°), wide enough to print a neighbouring tilt's angle;
     *  a commanded angle more than 0.25° (half the closest VCP spacing) from the measured mean is not this cut's. */
    const val EL_LABEL_TOL = 0.25f
    /** v0.7.3 (DIAG Q1): the elevation printed in the header and the feed chip. The VCP commanded angle (Message 5) when
     *  the volume has one and it agrees with the measured mean within [EL_LABEL_TOL] (0.7.3: L2.VCP_TRUST); else the measured mean (0.3.x–0.7.2
     *  always printed the measured mean). KAMA's 0.48° cut measured 0.440° and 0.483° on successive volumes (Nov 22), so
     *  the same tilt printed "0.4°" on some frames and "0.5°" on others. */
    fun elLabel(commanded: Float?, measured: Float): String {
        val e = if (commanded != null && abs(commanded - measured) <= EL_LABEL_TOL) commanded else measured
        return "%.1f°".format(java.util.Locale.US, e)
    }
    /** v0.7.4: the tilt chip shown selected: the chip nearest the saved tilt, within 0.12° (a 0.7.3 setting saved from
     *  a measured chip, e.g. 0.4°, selects the commanded 0.5° chip); none when no chip is that close. */
    fun selectedTilt(cur: Float, tilts: List<Float>): Float? = tilts.minByOrNull { abs(it - cur) }?.takeIf { abs(it - cur) <= 0.12f }
    /** Level II counts as fresh (IEM single-site tiles on standby, composite hidden) while its newest scan is younger. */
    const val L2_FRESH_MS = 15 * 60_000L
    fun l2Fresh(l2On: Boolean, newestScan: Long?, now: Long): Boolean = l2On && newestScan != null && now - newestScan < L2_FRESH_MS
    /** v0.7.3 (DIAG Q2): the IEM national composite is not drawn while fresh Level II is on screen. Its mosaic is built in
     *  blocks per radar, so a neighbouring radar's unfiltered clear-air returns showed as a blocky grey staircase next to
     *  the Level II echoes (KAMA / KFDX, Nov 22). Clipping the composite to the Level II coverage disk is not possible with
     *  MapLibre raster layers (no mask / clip for rasters), so the whole composite steps aside (William: fallback allowed);
     *  it comes back by itself when Level II is off or goes stale. */
    fun compVisible(showComp: Boolean, l2Fresh: Boolean): Boolean = showComp && !l2Fresh
    /** v0.7.4 (Claude 0.7.3 review): the composite steps aside only where it drew the staircase: clear-air VCPs
     *  ([CLEAR_AIR_VCPS]); in precipitation VCPs its mosaic matches the echoes and it stays, and it is never hidden under
     *  a TDWR (TOKC: the composite carries the NEXRADs around the short TDWR disk). */
    fun compVisible(showComp: Boolean, l2Fresh: Boolean, vcp: Int?, tdwr: Boolean): Boolean =
        showComp && !(l2Fresh && !tdwr && vcp != null && vcp in CLEAR_AIR_VCPS)
    /** v0.7.4 (Claude 0.7.3 review): Level II freshness for the composite only. On the archive fallback a file lands one
     *  scan or more after the chunks would have, so the composite gets one more scan interval ([gridStepMs]) of grace
     *  before Level II counts as stale (it came back between two archive files and blinked). Site tiles keep [l2Fresh]. */
    fun compL2Fresh(l2On: Boolean, newestScan: Long?, now: Long, archive: Boolean, gridStepMs: Long): Boolean =
        l2On && newestScan != null && now - newestScan < L2_FRESH_MS + (if (archive) gridStepMs else 0L)
    /** v0.7.3 (DIAG Q3): NEXRAD clear-air VCPs (~7–10 min volumes). 34 = the long-pulse clear-air VCP of RPG Build 23
     *  (replaces 31; KAMA ran it in the Nov 22 field test, the Message 31 header says 34); 32 kept for older data. */
    val CLEAR_AIR_VCPS = setOf(31, 32, 34, 35)
    /** v0.7.3 (DIAG Q3): tiny header hint when the shown volume is clear-air, so a ~9-min loop step is not read as a bug.
     *  The minutes come from the loop's grid step (Loop.stepFor widens 4.5 min to the radar's real interval). */
    fun clearAirHint(vcp: Int, gridStepMs: Long): String? {
        if (vcp !in CLEAR_AIR_VCPS) return null
        return if (gridStepMs > Loop.STEP_MS) "clear-air · ~${(gridStepMs / 60_000.0).roundToInt()} min scans" else "clear-air scans"
    }
    private val DHM = DateTimeFormatter.ofPattern("MMM d h:mm a", java.util.Locale.US)
    private val HM_COMPACT = DateTimeFormatter.ofPattern("h:mma", java.util.Locale.US)
    private val EHM_COMPACT = DateTimeFormatter.ofPattern("EEE h:mma", java.util.Locale.US)
    private val MDHM_COMPACT = DateTimeFormatter.ofPattern("M/d h:mma", java.util.Locale.US)
    /** Time with the date when it is not within the last 12 h (stale products). */
    fun ctDay(ms: Long, now: Long = System.currentTimeMillis()): String = if (kotlin.math.abs(now - ms) < 12 * 3_600_000L) ct(ms) else DHM.withZone(CT).format(Instant.ofEpochMilli(ms)) + " CT"
    /** 0.7.6-r2: compact front-bar time without " CT" (dropdown states "All times CT"): "7:00a", "Mon 9:12p", or "11/22 9:12p". */
    fun ctCompact(ms: Long, now: Long = System.currentTimeMillis()): String {
        val age = kotlin.math.abs(now - ms)
        val fmt = when {
            age < 12 * 3_600_000L -> HM_COMPACT
            age < 6 * 86_400_000L -> EHM_COMPACT
            else -> MDHM_COMPACT
        }
        return fmt.withZone(CT).format(Instant.ofEpochMilli(ms))
            .replace("AM", "a").replace("PM", "p").replace("am", "a").replace("pm", "p")
    }
    /** v0.7.4 (William's 0.7.3 field video, KAMA Nov 23): the header's age text. Always the age of the frame on screen
     *  ("5 min old"); when an older frame is on screen ([newest] non-null) also the newest scan's time and age as a
     *  second item ("· newest 9:12 PM (5 min old)"). 0.7.3 said "5 min old" on the newest frame but "newest 9:12 PM
     *  (5 min)" on older ones, i.e. the age of a frame that was not on screen. */
    fun frameAgeLine(frame: Long, newest: Long?, now: Long): Pair<String, String?> =
        (age(frame, now) + " old") to newest?.let { "· newest ${ct(it).removeSuffix(" CT")} (${age(it, now)} old)" }
    fun age(ms: Long, now: Long = System.currentTimeMillis()): String {
        val m = ((now - ms) / 60000).coerceAtLeast(0)
        return if (m < 60) "$m min" else "${m / 60} h ${m % 60} min"
    }
    fun ageColor(ms: Long, limitMin: Int, now: Long = System.currentTimeMillis()): Int = when {
        (now - ms) / 60000 <= limitMin -> 0; (now - ms) / 60000 <= limitMin * 3 -> 1; else -> 2 }
    /** 0.7.6: header dot status. Preserves [health], and guarantees >15 min (L2_FRESH_MS) turns amber (1) or >30 min turns red (2). */
    fun headerHealth(health: Int, latestTime: Long?, now: Long): Int {
        if (latestTime == null) return health
        val age = now - latestTime
        return when {
            age > 2 * L2_FRESH_MS -> maxOf(health, 2)
            age > L2_FRESH_MS -> maxOf(health, 1)
            else -> health
        }
    }
    /** 0.7.6: spoken summary for TalkBack on the collapsed header (keeps age, newest scan, and loop/stale info off the front line). */
    fun headerContentDescription(s: HeaderState): String = buildString {
        append(s.site).append(", ").append(s.product)
        if (s.frameTime != null) {
            append(", ").append(ctDay(s.frameTime, s.now))
            if (s.frameCount > 1) append(", frame ${s.frameIdx + 1} of ${s.frameCount}")
            val latest = s.latestTime == null || s.frameTime == s.latestTime
            val (ageTxt, newestTxt) = frameAgeLine(s.frameTime, if (latest) null else s.latestTime, s.now)
            append(", ").append(ageTxt)
            if (newestTxt != null) append(", ").append(newestTxt.removePrefix("· "))
        } else {
            append(", waiting for data")
        }
        s.loading?.let { ld -> append(", loading ${minOf(ld.first, ld.second)} of ${ld.second}") }
        val radarTime = s.latestTime ?: s.frameTime
        if (radarTime != null && s.now - radarTime > L2_FRESH_MS) append(", stale data")
        for (w in s.warnings) append(", ").append(warnPill(w)).append(" here")
        if (s.tvs > 0) append(", TVS ${s.tvs}")
        if (s.meso > 0) append(", mesocyclone ${s.meso}")
    }
    /** 0.7.6 (Claude r3 #13): decode clear-air flag from the displayed frame's signature so the legend matches the map. */
    fun sigClearAir(sig: String): Boolean = "/ca=1" in sig
    fun sigNonWeather(sig: String): Boolean = "/nw=1" in sig

    /** NWS-style hazard colors. */
    fun alertColor(event: String): String = when (event) {
        "Tornado Warning" -> "#FF0000"; "Severe Thunderstorm Warning" -> "#FFA500"; "Flash Flood Warning" -> "#8B0000"
        "Tornado Watch" -> "#FFFF00"; "Severe Thunderstorm Watch" -> "#DB7093"; "Flood Warning" -> "#00FF00"
        "Flash Flood Watch" -> "#2E8B57"; "Special Weather Statement" -> "#FFE4B5"; "Red Flag Warning" -> "#FF1493"
        "Fire Weather Watch" -> "#FFDEAD"; "Winter Storm Warning" -> "#FF69B4"; "High Wind Warning" -> "#DAA520"
        "Wind Advisory" -> "#D2B48C"; "Dense Fog Advisory" -> "#708090"; else -> "#C0C0C0" }
    /** Draw priority (higher paints on top): TOR > SVR > FFW > other warnings > watches > advisories > statements/other. */
    fun alertZ(event: String): Int = when {
        event == "Tornado Warning" -> 6; event == "Severe Thunderstorm Warning" -> 5; event == "Flash Flood Warning" -> 4
        event.endsWith("Warning") -> 3; event.endsWith("Watch") -> 2; event.endsWith("Advisory") -> 1; else -> 0 }
    fun alertRank(event: String): Int = when (event) {
        "Tornado Warning" -> 0; "Severe Thunderstorm Warning" -> 1; "Flash Flood Warning" -> 2; "Tornado Watch" -> 3
        "Severe Thunderstorm Watch" -> 4; else -> 9 }

    private val SPC_ORDER = listOf("TSTM", "MRGL", "SLGT", "ENH", "MDT", "HIGH")
    fun spcMax(json: String): String = Regex("\"LABEL\"\\s*:\\s*\"(\\w+)\"").findAll(json).map { it.groupValues[1] }
        .maxByOrNull { SPC_ORDER.indexOf(it) } ?: "none"
    fun parseSites(json: String): List<Site> {
        val out = ArrayList<Site>(); val re = Regex("\\[\"(\\w+)\",\"(\\w*)\",(-?[\\d.]+),(-?[\\d.]+),\"([^\"]*)\"]")
        re.findAll(json).forEach { m -> val g = m.groupValues; out += Site(g[1], g[2], g[3].toDouble(), g[4].toDouble(), g[5]) }
        return out
    }
    /** IEM meta "valid":"2026-10-31T19:05:00Z" */
    fun parseValid(json: String): Long? = Regex("\"valid\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1)?.let {
        runCatching { Instant.parse(if (it.endsWith("Z") || it.contains("+")) it else it + "Z").toEpochMilli() }.getOrNull() }

    // ---------- v0.3.1 header health + "warning for my area" ----------
    /** One data feed shown in the header. okMin = expected max age while healthy; radar = the radar image itself. */
    data class Feed(val name: String, val t: Long?, val okMin: Int, val radar: Boolean = false, val failed: Boolean = false)
    /** 0 green (everything fresh), 1 yellow (some feed stale/missing/failed, radar OK), 2 red (radar stale > 2× its limit, or failed). */
    fun health(feeds: List<Feed>, now: Long = System.currentTimeMillis()): Int {
        var h = 0
        for (f in feeds) {
            val ageMin = f.t?.let { (now - it) / 60_000.0 }
            if (f.radar) {
                if (f.failed || (ageMin != null && ageMin > 2.0 * f.okMin)) return 2
                if (ageMin == null || ageMin > f.okMin) h = 1
            } else if (f.failed || ageMin == null || ageMin > f.okMin) h = maxOf(h, 1)
        }
        return h
    }
    /** Radar freshness limit from the site's own scan cadence: one missed scan + 4 min delivery slack, never under 6 min. */
    fun radarOkMin(frameTimes: List<Long>): Int {
        val gaps = frameTimes.sorted().zipWithNext { a, b -> (b - a) / 60_000.0 }.filter { it > 0.5 }.sorted()
        val cad = if (gaps.isEmpty()) 6.0 else gaps[gaps.size / 2]
        return maxOf(6, (cad + 4.0).roundToInt())
    }
    const val APP_NAME = "Red Dirt Radar"
    fun about(version: String) = "$APP_NAME $version · built for William in Yukon, OK. Public NOAA/NWS data only: NEXRAD and TDWR Level II/III, " +
        "NWS alerts, SPC outlooks, IEM mirrors of NOAA radar, Open-Meteo GFS winds. Not an official warning source: follow NWS warnings and local officials."
    /** Header text while the loop is still downloading, e.g. "loading 3/10…". */
    fun loadingText(l: Pair<Int, Int>) = "loading ${minOf(l.first, l.second)}/${l.second}…"
    /** Median spacing of loop frames in minutes (null if < 2 frames). */
    fun cadenceMin(frameTimes: List<Long>): Double? {
        val gaps = frameTimes.sorted().zipWithNext { a, b -> (b - a) / 60_000.0 }.sorted()
        return if (gaps.isEmpty()) null else gaps[gaps.size / 2]
    }

    /** Active NWS *warnings* (not watches/advisories) whose polygon contains the point, most severe first. */
    fun warningsAt(geojson: String?, lat: Double, lon: Double, now: Long = System.currentTimeMillis()): List<String> {
        if (geojson == null) return emptyList()
        val feats = runCatching { org.json.JSONObject(geojson).getJSONArray("features") }.getOrNull() ?: return emptyList()
        val out = LinkedHashSet<String>()
        for (i in 0 until feats.length()) {
            val f = feats.optJSONObject(i) ?: continue
            val ev = f.optJSONObject("properties")?.optString("event") ?: continue
            if (!ev.endsWith("Warning") || ev in out || !alertLive(f.optJSONObject("properties"), now)) continue
            val g = f.optJSONObject("geometry") ?: continue
            if (geomContains(g, lat, lon)) out += ev
        }
        return out.sortedBy { alertRank(it) }
    }
    const val EDGE_EPS = 1e-7
    /** 0.8.0 (C1): is (x, y) on segment a–b (within [EDGE_EPS], degrees)? */
    fun onSegment(ax: Double, ay: Double, bx: Double, by: Double, x: Double, y: Double): Boolean {
        val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
        val t = if (l2 == 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0.0, 1.0)
        val px = ax + t * dx - x; val py = ay + t * dy - y
        return px * px + py * py <= EDGE_EPS * EDGE_EPS
    }
    fun geomContains(g: org.json.JSONObject, lat: Double, lon: Double): Boolean {
        val c = g.optJSONArray("coordinates")
        return when (g.optString("type")) {
            "Polygon" -> c != null && polyContains(c, lat, lon)
            "MultiPolygon" -> c != null && (0 until c.length()).any { polyContains(c.getJSONArray(it), lat, lon) }
            "GeometryCollection" -> g.optJSONArray("geometries")?.let { gs -> (0 until gs.length()).any { geomContains(gs.getJSONObject(it), lat, lon) } } ?: false
            else -> false
        }
    }
    /** Even-odd ray casting over all rings (outer + holes) of one GeoJSON polygon ([lon, lat] pairs).
     *  0.8.0 (C1, life safety): a point ON any ring edge or vertex (within [EDGE_EPS] degrees, ~1 cm) counts as inside;
     *  0.7.15 left the edge to the ray test, so a place exactly on a warning's edge could fall either way. */
    internal fun polyContains(rings: org.json.JSONArray, lat: Double, lon: Double): Boolean {
        // 0.8.1 (Gemini M3): a malformed ring or point is skipped (opt*), not thrown: 0.8.0 threw out of scanPoint and
        // the poll dropped every warning for that place
        val rs = (0 until rings.length()).mapNotNull { r -> rings.optJSONArray(r)?.let { ring ->
            (0 until ring.length()).mapNotNull { i -> ring.optJSONArray(i)?.let { p -> val x = p.optDouble(0, Double.NaN); val y = p.optDouble(1, Double.NaN)
                if (x.isNaN() || y.isNaN()) null else x to y } }.takeIf { it.size >= 3 } } }
        for (ring in rs) { val n = ring.size
            for (i in 0 until n) { val a = ring[i]; val b = ring[(i + 1) % n]
                if (onSegment(a.first, a.second, b.first, b.second, lon, lat)) return true } }
        var inside = false
        for (ring in rs) {
            val n = ring.size; var j = n - 1
            for (i in 0 until n) {
                val (xi, yi) = ring[i]; val (xj, yj) = ring[j]
                if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
                j = i
            }
        }
        return inside
    }
    /** Short pill text for a warning event. */
    fun warnPill(ev: String): String = when (ev) {
        "Tornado Warning" -> "TORNADO WARNING"; "Severe Thunderstorm Warning" -> "SEVERE T-STORM WARNING"; "Flash Flood Warning" -> "FLASH FLOOD WARNING"
        else -> ev.uppercase() }
    /** Loop explanation for the header details: how many scans, which times (CT), and the site's real cadence. */
    fun loopNote(times: List<Long>, icao: String, tilt: Float, tdwr: Boolean): String? {
        if (times.size < 2) return null
        val span = ((times.last() - times.first()) / 60_000.0).roundToInt(); val cad = cadenceMin(times)
        return "Loop: ${times.size} scans, ${ct(times.first()).removeSuffix(" CT")} to ${ct(times.last())} ($span min). " +
            (cad?.let { "$icao is sending a new ${"%.1f".format(java.util.Locale.US, tilt)}° scan about every ${if (it < 1.5) "minute" else "${it.roundToInt()} min"}" +
                (if (tdwr && it >= 4) " (TDWR clear-air/monitor mode; it speeds up to ~1 min when storms are near)." else ".") } ?: "")
    }
    /** TDWR delivery note for the header details (latency measured by the app, or why it is unknown). */
    fun tdwrNote(icao: String, scan: Long, latencyMs: Long?): String = "TDWR $icao: scan ended ${ct(scan)}. " +
        (latencyMs?.let { "It reached the phone ${(it / 1000).coerceAtLeast(0)} s after the scan ended (±10 s poll)." }
            ?: "Delivery delay unknown: the sweep was already complete when first downloaded (NWS tgftp is typically 1–4 min).") +
        " Velocity reaches 88 km only."
    /** Level II loop → GPU slot assignment (v0.3.2). A frame keeps its slot while it stays in the loop; only frames new
     *  to the loop are uploaded (into a freed slot when there is one); slots of frames that left and were not reused are
     *  removed. Pure function so the "no uploads while stepping" rule is unit-tested. */
    
    /** v0.3.8.1: pure composite readiness / deferred-layer lifecycle (unit-tested; RadarMap applies the style ops). */
    object CompGate {
        const val READY_MS = 3_000L
        data class State(
            val shownId: String? = null,
            val gateId: String? = null,
            val gateUntil: Long = 0L,
            val deferred: Set<String> = emptySet(),
            val createdAt: Map<String, Long> = emptyMap(),
            val looping: Boolean = false,
        )
        /** Record when a layer was first created (replaceRaster). */
        fun created(st: State, id: String, now: Long): State =
            if (id in st.createdAt) st else st.copy(createdAt = st.createdAt + (id to now))
        /** Whether the new layer is cold enough that a gate helps (created < READY_MS ago). Never while looping. */
        fun shouldGate(st: State, newId: String, now: Long): Boolean {
            if (st.looping) return false
            val t0 = st.createdAt[newId] ?: return false
            return now - t0 < READY_MS
        }
        data class Show(val state: State, val full: Set<String>, val hidden: Set<String>)
        fun show(st: State, newId: String?, now: Long, keepIds: Set<String>): Show {
            if (newId == null) return hide(st).let { Show(it.first, emptySet(), it.second) }
            val prev = st.shownId
            var gateId = st.gateId; var gateUntil = st.gateUntil; var deferred = st.deferred
            if (prev != null && prev != newId && shouldGate(st, newId, now)) {
                gateId = prev; gateUntil = now + READY_MS; deferred = deferred + prev
            } else {
                // no gate: previous drops immediately
                if (gateId != null && gateId != newId) deferred = deferred + gateId
                gateId = null; gateUntil = 0L
                if (prev != null && prev != newId && prev !in keepIds) deferred = deferred + prev
            }
            val full = setOfNotNull(newId, gateId)
            val hidden = (keepIds + deferred) - full
            return Show(st.copy(shownId = newId, gateId = gateId, gateUntil = gateUntil, deferred = deferred), full, hidden)
        }
        /** v0.3.6.3 item 6 / v0.4.4: after setComposite rebuilds its layers: while the Level II loop plays keep the frame
         *  that is shown (index of [shownId], -1 if gone) and do NOT show the newest (syncComp picks the frame); otherwise
         *  show the newest. Returns (frame index, call showFrame). */
        fun afterSet(looping: Boolean, ids: List<String>, shownId: String?): Pair<Int, Boolean> =
            if (looping) (ids.indexOf(shownId).takeIf { it >= 0 } ?: -1) to false else (ids.size - 1).coerceAtLeast(0) to true
        /** v0.4.4 (timers): tick() only does work while a gate is set, so the UI ticks every 250 ms only then. */
        fun needsTick(st: State): Boolean = st.gateId != null
        data class Tick(val state: State, val remove: Set<String>, val hide: Set<String>)
        fun tick(st: State, now: Long, keepIds: Set<String>): Tick {
            val g = st.gateId ?: return Tick(st, emptySet(), emptySet())
            if (now < st.gateUntil) return Tick(st, emptySet(), emptySet())
            var deferred = st.deferred - g
            val remove = if (g !in keepIds && g != st.shownId) setOf(g) else emptySet()
            if (remove.isNotEmpty()) deferred = deferred - g
            val hide = if (g !in remove && g != st.shownId) setOf(g) else emptySet()
            return Tick(st.copy(gateId = null, gateUntil = 0L, deferred = deferred, createdAt = st.createdAt - remove), remove, hide)
        }
        /** Full clear: hideComposite / setComposite(on=false). */
        fun hide(st: State): Pair<State, Set<String>> {
            val remove = st.deferred + setOfNotNull(st.gateId) + setOfNotNull(st.shownId)
            return State(looping = st.looping, createdAt = st.createdAt - remove) to remove
        }
        /** After setComposite keep-set change: pin drawn ids that left the keep set; drop expired deferred. */
        fun afterKeep(st: State, keepIds: Set<String>, on: Boolean): Pair<State, Set<String>> {
            if (!on) return hide(st.copy(looping = st.looping))
            val pin = setOfNotNull(st.shownId, st.gateId).filter { it !in keepIds }.toSet()
            val deferred = (st.deferred + pin).filter { it in pin || it == st.gateId || it == st.shownId }.toSet()
            // drop deferred that are neither pinned nor gated
            val drop = st.deferred.filter { it !in deferred && it !in keepIds }.toSet()
            return st.copy(deferred = deferred - drop, createdAt = st.createdAt - drop) to drop
        }
        fun setLooping(st: State, looping: Boolean) = st.copy(looping = looping)
    }

    /** v0.6.0 (cross-section beta): the ✂ tap state machine: 0 = off, 1 = waiting for A, 2 = waiting for B. [next] is
     *  the state after a map tap: 1 → 2 (A set), 2 → 0 (B set, section starts); −1 = not picking (a normal tap readout). */
    object XsPick { fun next(state: Int): Int = when (state) { 1 -> 2; 2 -> 0; else -> -1 } }
    object L2Slots {
        data class Plan(val slots: List<String?>, val upload: List<Pair<Int, Int>>, val free: List<Int>)
        fun plan(cur: List<String?>, want: List<String>): Plan {
            val w = want.toSet(); val slots = cur.map { if (it != null && it in w) it else null }.toMutableList()
            val have = slots.filterNotNull().toSet(); val upload = ArrayList<Pair<Int, Int>>()
            val wasUsed = cur.map { it != null }
            want.forEachIndexed { fi, k -> if (k !in have) {
                var s = slots.indexOfFirst { it == null }; if (s < 0) { slots += null; s = slots.size - 1 }
                slots[s] = k; upload += s to fi } }
            val free = slots.indices.filter { slots[it] == null && wasUsed.getOrElse(it) { false } }
            while (slots.isNotEmpty() && slots.last() == null) slots.removeAt(slots.size - 1)
            return Plan(slots, upload, free)
        }
        /** v0.6.0 (pan/zoom smoothness while looping): which slots' opacity must change when the shown key goes from
         *  [prev] to [next]: only those two (0.5.0 set all slots × 9 layers on every frame step). [force] = after an
         *  upload or an opacity change: every slot. Returns (slot, visible). */
        fun opacityPlan(slots: List<String?>, prev: String?, next: String?, force: Boolean): List<Pair<Int, Boolean>> =
            slots.indices.filter { k -> val sk = slots[k]; force || (prev != next && sk != null && (sk == prev || sk == next)) }
                .map { k -> k to (slots[k] != null && slots[k] == next) }
    }
    /** v0.3.3 loop pacing (William's side-by-side with RadarScope, Nov 2 2026: our loop "moves so fast" — TOKC frames were
     *  ~1 min apart then ~4.4 min apart, 650 ms/step, and the loop could restart without holding the newest frame). */
    /** v0.3.4 storm-track declutter (RadarScope-like). Smart = forecast tracks only for the few cells that matter;
     *  everything else is a small dot at zoom ≥ DETAIL_ZOOM. TVS/ETVS and mesocyclone markers are always drawn while
     *  tracks are on. */
    object Tracks {
        const val OFF = 0; const val SMART = 1; const val ALL = 2
        val MODES = listOf("Off", "Smart", "All")
        const val MAX_SIG = 5; const val NEAR_KM = 40.0; const val DBZ_SIG = 55; const val ASSOC_KM = 6.0
        /** A cell near you only counts when it is a real storm core (≥ 45 dBZ): a 38 dBZ shower 10 mi away is not worth a track. */
        const val NEAR_DBZ = 45
        /** Below this zoom only significant cells are drawn; labels for the other cells only from LABEL_ZOOM. */
        const val DETAIL_ZOOM = 8f; const val LABEL_ZOOM = 9.5f
        fun next(mode: Int) = (mode + 1) % 3
        /** v0.7.3 (DIAG Q4): the map's "Tracks: …" pill only when tracks are on and no loop is playing (it sat over the
         *  echoes all through the loop). Tracks stay switchable in Layers at all times. */
        fun pillVisible(mode: Int, loopPlaying: Boolean): Boolean = mode != OFF && !loopPlaying
        /** First-run / upgrade default: Smart, unless the user had turned v0.3.3 storm tracks off (then Off).
         *  A saved choice (from the map chip or Layers) always wins. */
        fun initialMode(saved: Int?, oldStormsOn: Boolean?): Int = saved?.takeIf { it in 0..2 } ?: if (oldStormsOn == false) OFF else SMART
        /** v0.3.6 (review item 7): 0.3.4/0.3.5 wrote "trackMode" on every launch, so a saved value is not proof of a
         *  choice. Only a value written by the chip / Layers (flag "trackModeUserSet") counts; otherwise Smart, or Off for
         *  a 0.3.3 user who had switched storm tracks off. */
        fun startMode(saved: Int?, userSet: Boolean, oldStormsOn: Boolean?, migVersion: Int = 0): Int = initialMode(migrate(saved, userSet, migVersion), oldStormsOn)
        /** v0.3.6 (F7) one-time migration: before migration 36, a saved mode without the user-set flag is ignored (null →
         *  initialMode picks Smart, or Off for a 0.3.3 "storms off" user). After it, whatever is saved counts. */
        const val MIGRATION = 36
        fun migrate(savedMode: Int?, userSet: Boolean, migVersion: Int): Int? = if (migVersion < MIGRATION && !userSet) null else savedMode
        /** Short confirmation shown when the map chip changes the mode. */
        fun toast(mode: Int) = when (mode) { OFF -> "Storm tracks off"; SMART -> "Storm tracks: Smart (up to $MAX_SIG cells that matter)"
            else -> "Storm tracks: All (every cell when zoomed in)" }
        /** tvs: 2 = TVS, 1 = ETVS, 0 = none; mesoRank: MDA strength rank (0 = none). */
        data class Cell(val id: String, val lat: Double, val lon: Double, val dbz: Int?, val tvs: Int, val mesoRank: Int,
                        val distKm: Double?, val warning: String?)
        /** Why a cell matters (empty = not significant). */
        fun reasons(c: Cell): List<String> = buildList {
            if (c.tvs == 2) add("TVS"); if (c.tvs == 1) add("ETVS")
            if (c.mesoRank > 0) add("meso SR ${c.mesoRank}")
            if (c.warning != null) add("in ${c.warning}")
            if (c.dbz != null && c.dbz >= DBZ_SIG) add("${c.dbz} dBZ")
            if (near(c)) add("${(c.distKm!! * 0.621).roundToInt()} mi from you")
        }
        fun near(c: Cell) = c.distKm != null && c.distKm <= NEAR_KM && (c.dbz == null || c.dbz >= NEAR_DBZ)
        fun score(c: Cell): Double {
            if (reasons(c).isEmpty()) return 0.0
            var s = 0.0
            if (c.tvs == 2) s += 1000 else if (c.tvs == 1) s += 800
            if (c.mesoRank > 0) s += 400 + 20 * c.mesoRank
            if (c.warning != null) s += if (c.warning.startsWith("Tornado")) 300 else 200
            if (c.dbz != null && c.dbz >= DBZ_SIG) s += 100 + 5 * (c.dbz - DBZ_SIG)
            if (near(c)) s += 150 * (1 - c.distKm!! / NEAR_KM) + 50
            return s
        }
        /** Ids of the significant cells, most significant first, at most `max`. */
        /** v0.3.6 (U2) hysteresis: a cell tracked last time (`keep`) keeps its track while it ranks in the top KEEP_RANK and
         *  scores at least KEEP_FRAC of the max-th pick, so a cell near the cut-off does not gain and lose its line on every
         *  STI update. Never more than `max` tracks. `Smart` adds the "drop after 2 consecutive misses" rule. */
        const val KEEP_RANK = 7; const val KEEP_FRAC = 0.5; const val KEEP_MISSES = 2
        fun pick(cells: List<Cell>, max: Int = MAX_SIG, keep: Set<String> = emptySet()): List<String> {
            val ranked = cells.map { it to score(it) }.filter { it.second > 0 }.sortedWith(compareByDescending<Pair<Cell, Double>> { it.second }.thenBy { it.first.id })
            val cut = ranked.getOrNull(max - 1)?.second ?: 0.0
            val kept = ranked.take(KEEP_RANK).filter { it.first.id in keep && it.second >= KEEP_FRAC * cut }.map { it.first.id }
            return (kept + ranked.map { it.first.id }).distinct().take(max)
        }
        /** Stateful Smart picker: a tracked cell is dropped only after it misses the pick KEEP_MISSES updates in a row. */
        class Smart { private val last = LinkedHashSet<String>(); private val misses = HashMap<String, Int>()
            fun update(cells: List<Cell>, max: Int = MAX_SIG): List<String> {
                val p = pick(cells, max, last); val now = p.toMutableList()
                for (id in last) if (id !in p) { val m = (misses[id] ?: 0) + 1; misses[id] = m
                    if (m < KEEP_MISSES && cells.any { it.id == id && score(it) > 0 }) {
                        // tolerated miss: keep it, in place of the newest entrant if the list is full
                        if (now.size < max) now += id else now.indexOfLast { it !in last }.takeIf { it >= 0 }?.let { now[it] = id } } }
                for (id in p) misses.remove(id); misses.keys.retainAll(now.toSet())
                last.clear(); last += now; return now }
            fun reset() { last.clear(); misses.clear() } }
        /** Strength rank number from the MD table's "5L" / "7" style. */
        fun rank(sr: String?): Int = sr?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 0
        /** Build cells from the NWS products: TVS / meso tied to a cell by the product's storm id, else nearest cell
         *  within ASSOC_KM; warning = the most severe Tornado / Severe Thunderstorm warning polygon holding the cell. */
        fun cells(sti: L3.Product, tvs: L3.Product?, md: L3.Product?, meLat: Double?, meLon: Double?, warnings: List<Pair<String, org.json.JSONObject>>): List<Cell> {
            val pos = sti.tracks.associate { it.id to sti.ll(it.pos) }
            fun owner(p: L3.Product, f: L3.Feature): String? {
                f.stormId?.let { if (it in pos) return it }
                val (la, lo) = p.ll(f.pos)
                return pos.entries.map { it.key to distKm(la, lo, it.value.first, it.value.second) }.filter { it.second <= ASSOC_KM }.minByOrNull { it.second }?.first
            }
            val tv = HashMap<String, Int>(); tvs?.features?.forEach { f -> owner(tvs, f)?.let { id -> tv[id] = maxOf(tv[id] ?: 0, if (f.kind == "TVS") 2 else 1) } }
            val me = HashMap<String, Int>(); md?.features?.filter { it.kind == "MDA" || it.kind == "MDA elev" }?.forEach { f ->
                owner(md, f)?.let { id -> me[id] = maxOf(me[id] ?: 0, maxOf(5, rank(f.sr))) } }
            return sti.tracks.map { t -> val (la, lo) = pos.getValue(t.id)
                Cell(t.id, la, lo, t.dbz, tv[t.id] ?: 0, me[t.id] ?: 0, if (meLat != null && meLon != null) distKm(meLat, meLon, la, lo) else null,
                    warnings.filter { geomContains(it.second, la, lo) }.minByOrNull { alertRank(it.first) }?.first) }
        }
        /** Tornado / Severe Thunderstorm warning polygons from the NWS alerts GeoJSON. */
        fun stormWarnings(geojson: String?, now: Long = System.currentTimeMillis()): List<Pair<String, org.json.JSONObject>> {
            val feats = runCatching { org.json.JSONObject(geojson ?: return emptyList()).getJSONArray("features") }.getOrNull() ?: return emptyList()
            return (0 until feats.length()).mapNotNull { i -> val f = feats.optJSONObject(i) ?: return@mapNotNull null
                val ev = f.optJSONObject("properties")?.optString("event") ?: return@mapNotNull null
                if (ev != "Tornado Warning" && ev != "Severe Thunderstorm Warning") return@mapNotNull null
                if (!alertLive(f.optJSONObject("properties"), now)) return@mapNotNull null
                f.optJSONObject("geometry")?.let { ev to it } }
        }
    }

    /** v0.4.4 (BLK-4): the one-time tornado-alert setup card shows while warning alerts are on, it was not dismissed, and
     *  either the battery exemption or the tornado channel's Do Not Disturb override is missing. */
    fun setupCardShown(warnOn: Boolean, dismissed: Boolean, batteryExempt: Boolean, dndOverride: Boolean): Boolean =
        warnOn && !dismissed && !(batteryExempt && dndOverride)

    /** v0.4.4-r2 (MF-2): the Layers line for a storm-mode start failure, shown whenever one was recorded (not only while
     *  "blocked", which resuming with the battery exemption clears). null = nothing to show. */
    fun stormStartNotice(err: String): String? = if (err.isEmpty()) null else "Last start failure: $err"

    /** v0.4.5 (parked item): ask for POST_NOTIFICATIONS once at startup (after the location prompt) on Android 13+ when
     *  warning alerts are on and the permission is missing. Before 0.4.5 it was asked only when the alerts switch was
     *  flipped, so a fresh install with alerts on by default could stay silent. */
    fun askNotifyAtStart(sdk: Int, warnOn: Boolean, canNotify: Boolean, alreadyAsked: Boolean): Boolean =
        sdk >= 33 && warnOn && !canNotify && !alreadyAsked

    /** v0.4.4 (gap "timers"): the screen's two UI timers run only when they have work. */
    object Timers {
        const val GATE_TICK_MS = 250L
        const val CLOCK_MS = 15_000L
        /** 250 ms composite-gate tick: only while a gated layer waits to drop (RadarMap.gatePending). */
        fun gateTick(gatePending: Boolean): Boolean = gatePending
        /** 15 s clock (header ages, composite gate safety tick): only while the screen is resumed. */
        fun clock(resumed: Boolean): Boolean = resumed
    }

    object Loop {
        /** v0.7.4: the scrubber's "how far behind the newest" text: "newest", "−45 min", "−5 h 12 min" (long loops). */
        /** r1 (Claude 0.7.4 review A): the scrubber's yellow text: the frame's time (with the date once it is ≥ 12 h old,
         *  [ctDay]) and how far behind the newest it is. */
        fun scrubLabel(scan: Long?, backMs: Long, now: Long): String = " ${scan?.let { ctDay(it, now).removeSuffix(" CT") } ?: ""} " + backLabel(backMs)
        /** r1 (second 0.7.4 review, MEDIUM 4): the header note when the heap budget shortened a long loop; null = not shortened. */
        fun cappedNote(held: Int, asked: Int): String? = if (held in 1 until asked) "Loop shortened to $held of $asked frames: the older frames' images would not fit this phone's memory." else null
        /** 0.7.10: header/settings note when upstream only has fewer scans than asked in this loop window. */
        fun availableNote(loaded: Int, asked: Int): String? = if (asked > 1 && loaded in 1 until asked) "Only $loaded of $asked scans available upstream in this loop window (radar gap or recent restart)." else null
        fun backLabel(backMs: Long): String { val m = (backMs / 60_000.0).roundToInt()
            return when { m <= 0 -> "newest"; m < 60 -> "−$m min"; else -> "−${m / 60} h ${m % 60} min" } }
        const val STEP_MS = 270_000L            // even grid, 4.5 min (RadarScope plays KTLX ~4.5 min apart)
        const val RAPID_STEP_MS = 120_000L      // TDWR "rapid" option, 2 min
        // r2 (William's RadarScope side-by-side, Nov 24): newest held 1.5 s (0.6.0–0.7.4: 3 s; 0.3.7–0.5.0: 2 s)
        const val DWELL_MS = 1500L
        // r2: no extra hold on the oldest frame (0.3.3–0.7.4: 800 ms, 2.7× a 300 ms frame: read as a stall)
        const val FIRST_MS = 0L
        const val FADE_MS = 400L                // v0.6.0 (0.3.3–0.5.0: 250 ms)
        /** Slow / Normal / Fast, ms per frame. v0.6.0: 1.5 / 1.0 / 0.6 s (0.3.3–0.5.0: 0.9 / 0.5 / 0.3 s, "loads too fast").
         *  The saved choice is the index, so a saved Normal becomes 1.0 s with no migration.
         *  r2 (William's RadarScope side-by-side, Nov 24: "so much smoother"; RadarScope steps every ~0.3–0.5 s): Slow 600 /
         *  Normal 300 / Fast 180 ms (0.6.0–0.7.4: 1.5 / 1.0 / 0.6 s). Saved index kept: a saved Normal plays at 300 ms. */
        val SPEEDS = listOf("Slow" to 600L, "Normal" to 300L, "Fast" to 180L)
        fun speedMs(i: Int) = SPEEDS[i.coerceIn(0, SPEEDS.size - 1)].second
        /** v0.7.4 (long loops): ms per frame for an [n]-frame loop. Up to [LONG_FROM] frames the chosen speed as before;
         *  longer loops step faster so one pass takes about as long as a [LONG_FROM]-frame loop.
         *  r3 (Claude r2 M1, Gemini r2 #5): the floor scales with the chosen speed, so Slow > Normal > Fast at every loop
         *  length (r2's flat 100 ms floor made all three chips 100 ms at 200 frames): floor = [MIN_FRAME_MS] × speed /
         *  Normal, never under [FAST_FLOOR_MS]. 200 frames: Slow 200 / Normal 100 / Fast 80 ms; 100: 200 / 100 / 80;
         *  50: 300 / 150 / 90. Fast is held at 80 ms (Claude's formula gives 60) until setImage is measured on the Pixel. */
        /** 0.8.0-beta (B1): zoomed in to [ZOOM_HOLD_FROM]+ (town / county scale, each frame covers more of the screen and
         *  the eye needs longer per frame) every frame is held [ZOOM_HOLD_PCT] % as long; with Light data also on, a further
         *  [LIGHT_HOLD_PCT] % (fewer redraws on a slow or metered link). Zoomed out: the chosen speed, as 0.7.15. */
        // 0.8.1 (Claude r1 M6 / Gemini D1): from town zoom (9, a place jump) only, and Light data on its own: ×1.5 alone,
        // ×1.25 zoomed in alone, both stack (0.8.0: from zoom 6, and Light only when zoomed in)
        const val ZOOM_HOLD_FROM = 9.0; const val ZOOM_HOLD_PCT = 125L; const val LIGHT_HOLD_PCT = 150L
        fun holdFor(speedMs: Long, zoom: Double?, light: Boolean): Long {
            var ms = speedMs
            if (zoom != null && zoom >= ZOOM_HOLD_FROM) ms = ms * ZOOM_HOLD_PCT / 100
            if (light) ms = ms * LIGHT_HOLD_PCT / 100
            return ms
        }
        fun frameMsFor(n: Int, speedMs: Long): Long = if (n <= LONG_FROM) speedMs
            else maxOf(FAST_FLOOR_MS, MIN_FRAME_MS * speedMs / SPEEDS[1].second, speedMs * LONG_FROM / n)
        const val LONG_FROM = 25
        /** The floor at Normal (200 frames at Normal: 100 ms a frame, a ~21.5 s pass with the 1.5 s hold). */
        const val MIN_FRAME_MS = 100L
        /** r3: no speed steps faster than this on a long loop (archive setImage not yet measured on the phone). */
        const val FAST_FLOOR_MS = 80L

        /** Grid step actually used: the requested step, or the radar's typical scan interval if that is coarser
         *  (clear-air VCPs, TDWR monitor mode), so a 10-frame loop still has 10 frames. */
        fun stepFor(times: List<Long>, stepMs: Long): Long {
            val g = times.sorted().zipWithNext { a, b -> b - a }.filter { it > 30_000 }.sorted()
            val med = if (g.isEmpty()) 0L else g[g.size / 2]
            if (med in 1..stepMs / 2) {
                // fast scanner (TDWR ~1 min): use a whole number of scan intervals, rounded to 15 s, so the grid does not
                // alias against the scans (4.5 min on 1-min data alternates 4- and 5-min gaps)
                val k = max(1L, Math.round(stepMs.toDouble() / med)); return max(15_000L, Math.round(k * med / 15_000.0) * 15_000L)
            }
            return maxOf(stepMs, (med * 0.98).toLong())
        }

        /** Choose up to n scans (indices into `times`, ascending) on an even time grid ending at the newest scan.
         *  The newest scan is always shown. Grid points sit on whole multiples of the step (wall clock), so the older
         *  frames do not change every time a new sweep arrives (no re-render/re-upload churn on 1-min TDWR data).
         *  Each grid point takes the nearest unused scan within ±step/2; a grid point with no scan near it is left out
         *  (a real data gap) rather than filled with a duplicate; frames are never closer than 0.6 step. */
        /** v0.3.6 (review item 4): how far back backfill must reach for an n-frame loop on the grid `pickEven` uses:
         *  (n − 1) grid steps plus half a step of slack. 0.3.5 used (n − 1) × loopStep (40.5 min for 10 frames at 4.5 min),
         *  which is short whenever stepFor is coarser than the loop step (TOKC monitor mode ≈ 5.9 min → a 53-min loop). */
        fun backfillSpan(n: Int, gridStep: Long): Long = (n - 1).coerceAtLeast(0) * gridStep + gridStep / 2
        /** v0.3.6.1 (must-fix 3): is the interval a→b a gap? Interior intervals: > 1.5 grid steps. The newest interval
         *  (ending at the newest frame, which is always shown and sits off-grid by up to a step) only at > 2.0 steps, so a
         *  scan that is merely early or late on the grid no longer draws a gap mark at the right end of the slider. */
        fun isGap(a: Long, b: Long, stepMs: Long, newest: Boolean): Boolean = b - a > (if (newest) stepMs * 2 else stepMs * 3 / 2)
        private fun gapPairs(picked: List<Long>, stepMs: Long): List<Pair<Long, Long>> { val t = picked.sorted()
            return t.indices.drop(1).filter { isGap(t[it - 1], t[it], stepMs, it == t.size - 1) }.map { t[it - 1] to t[it] } }
        /** v0.3.6 (F8): holes (gaps per isGap) between picked loop frames that lie before the live pair (the live
         *  pair fills its own gaps on the next poll). */
        /** 0.8.5 (site switch): a result of the old site (generation changed, or its frames belong to another site) must
         *  never be published, drawn or saved into the new site's loop. */
        fun staleSite(genAtStart: Int, genNow: Int, frameIcao: String, currentIcao: String) = genAtStart != genNow || frameIcao != currentIcao
        fun <T> forSite(items: List<T>, icao: String, siteOf: (T) -> String): List<T> = items.filter { siteOf(it) == icao }
        fun holes(picked: List<Long>, stepMs: Long, liveOldest: Long, all: List<Long> = emptyList()): List<Pair<Long, Long>> =
            gapPairs(picked, stepMs).filter { (a, b) -> b <= liveOldest && !thinned(a, b, stepMs, all) }
        /** 0.8.4: a gap made by deliberate thinning, not missing data: a held scan lies inside it and it is no wider than
         *  the step plus the radar's scan interval (4:30 step on a ~3.5 min VCP → 7–8 min). Backfill cannot fill it, so it
         *  is never retried or re-downloaded. */
        fun thinned(a: Long, b: Long, stepMs: Long, all: List<Long>): Boolean {
            if (all.none { it > a && it < b }) return false
            val d = all.sorted().zipWithNext { x, y -> y - x }.filter { it > 0 }.sorted()
            return d.isNotEmpty() && b - a <= stepMs + d[d.size / 2]
        }
        /** v0.3.6 (U4): every gap between picked frames (slider gap marks, header line). */
        fun gaps(picked: List<Long>, stepMs: Long): List<Pair<Long, Long>> = gapPairs(picked, stepMs)
        /** U4: slider positions (0..1) of gap marks: midway between the two frames of each gap, by index. */
        fun gapMarks(picked: List<Long>, stepMs: Long): List<Float> { val t = picked.sorted(); if (t.size < 2) return emptyList()
            return t.indices.drop(1).filter { isGap(t[it - 1], t[it], stepMs, it == t.size - 1) }.map { (it - 0.5f) / (t.size - 1) } }
        /** v0.3.6.1: what the header says about a gap: RETRYING only while it is a hole that backfill is still retrying,
         *  GAVE_UP after the retries, WAITING for a gap that touches the live pair (filled by the next poll, not retried). */
        enum class GapState { RETRYING, GAVE_UP, WAITING }
        fun gapState(gap: Pair<Long, Long>, holes: List<Pair<Long, Long>>, gaveUp: Boolean): GapState =
            if (gap !in holes) GapState.WAITING else if (gaveUp) GapState.GAVE_UP else GapState.RETRYING
        /** F8/U4 header line: "Loop gap 1:51–2:01 PM CT (retrying)", "(no data upstream)" once the retries gave up,
         *  or no suffix for a gap the next poll fills. */
        fun gapNote(from: Long, to: Long, state: GapState): String {
            val f = ct(from).removeSuffix(" CT"); val t = ct(to)
            val f2 = if (f.takeLast(2) == t.removeSuffix(" CT").takeLast(2)) f.dropLast(3) else f
            return "Loop gap $f2–$t" + when (state) { GapState.RETRYING -> " (retrying)"; GapState.GAVE_UP -> " (no data upstream)"; GapState.WAITING -> "" } }
        fun gapNote(from: Long, to: Long, gaveUp: Boolean): String = gapNote(from, to, if (gaveUp) GapState.GAVE_UP else GapState.RETRYING)
        /** v0.3.6 (F8): retry policy for a loop hole: at most one backfill retry per MIN_GAP_MS, at most MAX_TRIES per hole. */
        class HoleRetry(val minGapMs: Long = 60_000L, val maxTries: Int = 5) {
            private var lastTry = Long.MIN_VALUE / 2; private val tries = HashMap<Long, Int>()
            fun shouldTry(hole: Pair<Long, Long>, now: Long): Boolean {
                if (now - lastTry < minGapMs || (tries[hole.first] ?: 0) >= maxTries) return false
                lastTry = now; tries.merge(hole.first, 1, Int::plus); return true }
            fun tries(hole: Pair<Long, Long>) = tries[hole.first] ?: 0
            fun gaveUp(hole: Pair<Long, Long>) = tries(hole) >= maxTries
            fun reset() { tries.clear(); lastTry = Long.MIN_VALUE / 2 } }
        /** v0.3.6.3 (review item 5): the loop as shown, from ONE computation: the picked scans (indices into `times`) and
         *  the grid step pickEven used for them. RadarVm publishes both together with l2Frames; 0.3.6.2 updated l2Frames on
         *  every renderLoop (also from backfill's onFile and onL2Uploaded) but loopGridStep only at the end of a poll, from
         *  a frame list taken before backfill, so the slider's gap marks could use a step from another frame list. */
        data class View(val idx: List<Int>, val step: Long)
        fun view(times: List<Long>, n: Int, stepMs: Long): View = View(pickEven(times, n, stepMs), if (times.isEmpty()) stepMs else stepFor(times, stepMs))
        /** v0.3.6.3 (review item 5): one Data-log line whenever the loop's gap list or grid step changes (also the first
         *  time), with the picked scan times, so red slider marks can be explained from a screenshot of the log. Gaps that
         *  touch the live pair are included (0.3.6.2 logged only holes being retried). */
        class GapWatch {
            private var last: Pair<Long, List<Pair<Long, Long>>>? = null
            fun line(picked: List<Long>, step: Long, gaps: List<Pair<Long, Long>>, live: (Pair<Long, Long>) -> Boolean = { false }): String? {
                val k = step to gaps; if (k == last) return null; last = k
                fun hm(t: Long) = ct(t).removeSuffix(" CT").removeSuffix(" AM").removeSuffix(" PM")
                val g = if (gaps.isEmpty()) "none" else gaps.joinToString(", ") { "${hm(it.first)}–${hm(it.second)}" + if (live(it)) " (live pair)" else "" }
                return "loop: gaps $g; step ${step / 60_000}:%02d; ${picked.size} frames ${picked.sorted().joinToString(" ") { hm(it) }}".format(step / 1000 % 60)
            }
            fun reset() { last = null }
        }
        /** 0.7.11: the radar scans more slowly than [stepMs] asks (stepFor's 0.98 × median branch), so each scan is a frame. */
        fun sparse(times: List<Long>, stepMs: Long): Boolean {
            val g = times.sorted().zipWithNext { a, b -> b - a }.filter { it > 30_000 }.sorted()
            return g.isNotEmpty() && (g[g.size / 2] * 0.98).toLong() > stepMs
        }
        fun pickEven(times: List<Long>, n: Int, stepMs: Long): List<Int> {
            if (times.isEmpty()) return emptyList()
            val order = times.indices.sortedBy { times[it] }
            val newest = order.last(); if (n <= 1) return listOf(newest)
            val step = stepFor(times, stepMs)
            val out = arrayListOf(newest); var prevT = times[newest]
            // 0.7.11 (William's 0.7.10 KTLX video: 21 asked, 20 shown, 6:10–8:21 with no hole): when the radar scans more
            // slowly than the asked step (clear air / VCP 35, ~6.9 min > 4.5 min) stepFor widens the grid to 0.98 × the
            // median gap, so every scan is meant to be a frame. The wall-clock grid below drifts 2 % a slot against those
            // scans and, depending on where the epoch grid falls, one slot lands between two scans and is skipped (no
            // retry past k == 0): the loop came back one frame short, oldest scan missing (~40 % of 21-frame clear-air
            // loops in a simulation). Here: walk back from the newest and take every scan at least 0.6 step older than
            // the one before (same near-duplicate rule as the grid), until n.
            if (sparse(times, stepMs)) {
                for (i in order.asReversed().drop(1)) {
                    if (out.size >= n) break
                    if (times[i] > prevT - (step * 3) / 5) continue
                    out += i; prevT = times[i]
                }
                return out.sortedBy { times[it] }
            }
            val anchor = Math.floorDiv(times[newest] - step / 2, step) * step
            fun nearest(target: Long, before: Long): Pair<Int, Long> {
                var best = -1; var bd = Long.MAX_VALUE
                for (i in order) { val t = times[i]
                    if (t > before - (step * 3) / 5) continue
                    val d = kotlin.math.abs(t - target); if (d < bd) { bd = d; best = i } }
                return best to bd
            }
            for (k in 0 until n - 1) {
                val target = anchor - k * step
                var (best, bd) = nearest(target, prevT)
                // v0.3.8.1: empty-slot retry only for the slot next to newest (k==0) — avoids re-render churn (V033)
                if ((best < 0 || bd > step / 2) && k == 0) {
                    val retry = nearest(prevT - step, prevT); best = retry.first; bd = retry.second
                }
                if (best < 0 || bd > step / 2) continue
                out += best; prevT = times[best]
            }
            return out.sortedBy { times[it] }
        }

        /** Display time of each frame (ms), oldest → newest. Even grid → every middle frame gets `frameMs`; with
         *  proportional pacing a frame before a longer/shorter real gap is shown longer/shorter (clamped 0.75–1.5×),
         *  so data gaps read as gaps. The oldest frame is held at least FIRST_MS, the newest DWELL_MS. */
        fun schedule(times: List<Long>, frameMs: Long, stepMs: Long, proportional: Boolean = true,
                     dwellMs: Long = DWELL_MS, firstMs: Long = FIRST_MS): List<Long> {
            if (times.isEmpty()) return emptyList(); if (times.size == 1) return listOf(dwellMs)
            // reference = the loop's own typical spacing (median gap), so an even loop plays at exactly frameMs whatever
            // grid step was used (TOKC snaps 4.5 → 4–5 min); only real data holes / short gaps stretch or shrink
            val g = times.zipWithNext { a, b -> b - a }.filter { it > 30_000 }.sorted()
            val step = if (g.isEmpty()) stepMs else g[g.size / 2]
            return times.indices.map { i -> when (i) {
                times.size - 1 -> maxOf(dwellMs, frameMs)
                else -> {
                    val f = if (proportional) ((times[i + 1] - times[i]).toDouble() / step).coerceIn(0.75, 1.5) else 1.0
                    val ms = (frameMs * f).toLong()
                    if (i == 0) maxOf(firstMs, ms) else ms }
            } }
        }
        /** Crossfade length for a frame time (never more than half the frame), 0 = hard cut. */
        fun fadeMs(on: Boolean, frameMs: Long) = if (on) minOf(FADE_MS, frameMs / 2) else 0L
        /** v0.6.0: crossfade without the brightness dip: the incoming frame fades in over [fadeMs] at once, the outgoing
         *  one starts fading out half way through, so at no moment are both under ~75 %. (duration, delay) pairs. */
        data class FadePlan(val inMs: Long, val inDelay: Long, val outMs: Long, val outDelay: Long)
        fun fadePlan(fadeMs: Long) = FadePlan(fadeMs, 0L, fadeMs, fadeMs / 2)
        /** 0.7.11 (William's 0.7.10 video-1201c): back to the 0.6.0–0.7.4 rule: the player holds the newest frame until
         *  the loop has finished loading. 0.7.5–0.7.10 played as soon as two frames existed; newest-first backfill then
         *  prepended older frames under the running player, so every pass wrapped to a different start (7:26p 13/21, then
         *  7:05p 10/21), the header slot never agreed with "Loading 9/21 · playing", and with no newest-frame hold during
         *  the load the loop looked frantic. */
        fun playerIdle(hasLoop: Boolean, loading: Boolean = false) = !hasLoop || loading
        /** 0.7.13 (William, r3 video 12/02: a 21-frame loop sat ~12.6 s on a near-blank newest frame): the loop starts once
         *  this many frames (the detail tier) are loaded; older frames keep filling in behind it. Never 2 (0.7.10 bug). */
        val PLAY_PREFIX_FRAMES = LoopTiers.DETAIL
        /** Frames needed before an [n]-frame loop may play while it is still loading. */
        fun playPrefix(n: Int) = minOf(PLAY_PREFIX_FRAMES, n).coerceAtLeast(2)
        /** 0.7.13: the player's hold flag (MainActivity passes this as [LoopPlayerEffect]'s `loading`): hold on the newest
         *  frame only while a load is running AND fewer than [playPrefix] frames are loaded. Frames only grow during a
         *  load, so once the prefix is met a later load (span change, hole retry) never parks the player again. */
        fun loadHold(loading: Pair<Int, Int>?, loaded: Int) = loading != null && loaded < playPrefix(loading.second)
        /** 0.7.13-r2 (Claude F5): every MainActivity loop decision derived from the hold, in one tested place.
         *  [hold] = player parked on newest; [activePlay] = map ahead-decode / active play; [loopPlaying] = the Level II
         *  part of the tracks-pill "loop playing" (MainActivity ORs in the composite loop); [filling] = the loop plays
         *  while older frames are still loading (pinned pass start, "Adding older frames" row). */
        data class LoopUi(val hold: Boolean, val activePlay: Boolean, val loopPlaying: Boolean, val filling: Boolean)
        fun loopUi(l2On: Boolean, playing: Boolean, loading: Pair<Int, Int>?, frames: Int): LoopUi {
            val hold = l2On && loadHold(loading, frames)
            return LoopUi(hold, playing && !hold, playing && l2On && frames >= 2 && !hold, l2On && loading != null && !hold)
        }
        /** 0.7.5-r2: when backfill prepends older frames, keep [idx] on [shownScan] so the map does not jump backward
         *  between player ticks. [idx] < 0 (newest) is unchanged. */
        fun holdScan(idx: Int, shownScan: Long?, times: List<Long>): Int {
            if (idx < 0 || times.isEmpty()) return idx
            val i = follow(shownScan, times)
            return if (i >= 0) i else idx
        }
        /** 0.7.5-r2: park the player while the screen is not resumed; do not treat this as idle (which resets the index). */
        fun playerPark(hasLoop: Boolean, resumed: Boolean) = hasLoop && !resumed
        /** 0.7.5-r2: no 1.5 s newest hold while the loop is still loading. */
        fun dwellMsFor(loading: Boolean) = if (loading) 0L else DWELL_MS
        /** 0.7.5-r3 (Claude N2): Locale.US, so a comma-decimal phone still reads "1.5 s". */
        fun dwellHeading() = String.format(java.util.Locale.US, "Loop speed (newest frame held %.1f s)", DWELL_MS / 1000.0)
        /** r2 (William's 0.7.4 KAMA video): the frame the screen asks the map for: the player's index, else (−1 = idle,
         *  loading, or a list that shrank under it) the newest. Never null while there is a frame (V074r2Test). */
        fun <T> wantedFrame(frames: List<T>, idx: Int): T? = if (idx in frames.indices) frames[idx] else frames.lastOrNull()
        /** r2 (RadarScope pacing): the frame after the player's one (wrapping), decoded ahead while the current one shows;
         *  null when the player is idle (−1) or paused. */
        fun <T> aheadFrame(frames: List<T>, idx: Int, playing: Boolean): T? = if (!playing || idx !in frames.indices || frames.size < 2) null else frames[(idx + 1) % frames.size]
        /** v0.6.0: smooth scrubbing: the thumb moves continuously; the frame is the nearest index. */
        fun scrubIndex(v: Float, size: Int): Int = if (size <= 0) -1 else kotlin.math.round(v).toInt().coerceIn(0, size - 1)
        /** Where the player should be after the frame list changed: the frame with the same scan time, else the
         *  newest frame not newer than it, else the first. Keeps the loop from jumping (v0.3.2 reset to 1/N when the
         *  list size changed while the newest frame was showing, which cut the dwell short). */
        fun follow(oldScan: Long?, times: List<Long>): Int {
            if (times.isEmpty()) return -1; if (oldScan == null) return times.size - 1
            val i = times.indexOf(oldScan); if (i >= 0) return i
            return times.indices.lastOrNull { times[it] <= oldScan } ?: 0
        }
    }
}

