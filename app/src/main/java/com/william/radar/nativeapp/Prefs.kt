package com.william.radar.nativeapp

import androidx.core.content.edit
import android.content.Context
import android.content.SharedPreferences

/** v0.3.8: one place for SharedPreferences and their migrations (PLAN cleanup item). Behavior unchanged from MainActivity. */
object Prefs {
    const val NAME = "radar"
    const val CFGV = 2
    fun get(ctx: Context): SharedPreferences = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun siteProd(p: SharedPreferences): String =
        if (p.getInt("cfgv", 1) < 2) "N0B" else p.getString("siteProd", "N0B")!!

    fun ensureCfgv(p: SharedPreferences) {
        if (p.getInt("cfgv", 1) < CFGV) p.edit { putInt("cfgv", CFGV) }
    }

    /** Dark basemap migration: once at baseMig < 31, later choices remembered. */
    fun basemap(p: SharedPreferences): Basemap =
        if (p.getInt("baseMig", 0) < 31) Basemap.DARK
        else runCatching { Basemap.valueOf(p.getString("base", "DARK")!!) }.getOrDefault(Basemap.DARK)


    /** Track-mode start + one-time migration (Logic.Tracks.migrate). Returns mode to use. */
    fun trackMode(p: SharedPreferences): Int {
        val userSet = p.getBoolean("trackModeUserSet", false)
        val mig = p.getInt("tracksMig", 0)
        val m = Logic.Tracks.startMode(
            if (p.contains("trackMode")) p.getInt("trackMode", Logic.Tracks.SMART) else null,
            userSet,
            if (p.contains("storms")) p.getBoolean("storms", true) else null,
            mig)
        if (mig < Logic.Tracks.MIGRATION) p.edit { if (!userSet) remove("trackMode"); putInt("tracksMig", Logic.Tracks.MIGRATION) }
        return m
    }

    /** v0.4.0: saved places and background-alert prefs. */
    // 0.8.1 (Claude r1 Low): reading places no longer writes; the one-time seed runs in RadarApp.onCreate
    fun places(p: SharedPreferences): List<AlertWatch.Place> = AlertWatch.parsePlaces(p.getString("places", null))
    /** 0.8.0 (C1): once only: with no saved place, [AlertWatch.DEFAULT_PLACES] are saved (removing them later sticks). */
    fun seedPlaces(p: SharedPreferences) {
        if (p.getBoolean("placesSeeded080", false)) return
        val cur = AlertWatch.parsePlaces(p.getString("places", null))
        p.edit { if (cur.isEmpty()) putString("places", AlertWatch.placesJson(AlertWatch.DEFAULT_PLACES)); putBoolean("placesSeeded080", true) }
    }
    fun setPlaces(p: SharedPreferences, list: List<AlertWatch.Place>) {
        p.edit { putString("places", AlertWatch.placesJson(list)) }
    }
    /** v0.7.1: Auto (nearest) site, on by default (as since 0.3.6). */
    fun autoSite(p: SharedPreferences) = p.getBoolean("autoSite", true)
    /** 0.7.8: optional auto-nearest-to-map-center mode (mutually exclusive with GPS autoSite). */
    fun autoMapSite(p: SharedPreferences) = p.getBoolean("autoMapSite", false)
    fun setSiteAutoMode(p: SharedPreferences, gps: Boolean, map: Boolean) { p.edit { putBoolean("autoSite", gps); putBoolean("autoMapSite", map) } }
    /** v0.7.1: the site at launch: the last used site, else the last manually picked site, else KTLX. */
    fun startSite(p: SharedPreferences, sites: List<Site>): Site =
        listOf(p.getString("site", null), p.getString("manualSite", null)).firstNotNullOfOrNull { id -> sites.firstOrNull { it.id == id } }
            ?: Logic.siteById(sites, "TLX")
    fun setManualSite(p: SharedPreferences, id: String) { p.edit { putString("manualSite", id) } }
    fun warnAlertsOn(p: SharedPreferences) = p.getBoolean("warnAlerts", true)
    fun includeSvrFfw(p: SharedPreferences) = p.getBoolean("warnSvrFfw", true)
    fun seen(p: SharedPreferences) = AlertWatch.parseSeen(p.getString("warnSeen", null))
    fun setSeen(p: SharedPreferences, s: AlertWatch.Seen) { p.edit { putString("warnSeen", AlertWatch.seenJson(s)) } }
    fun stormUntil(p: SharedPreferences) = p.getLong("warnStormUntil", 0L)
    fun setStormUntil(p: SharedPreferences, t: Long) { p.edit { putLong("warnStormUntil", t) } }
    /** v0.4.5 (parked item "setSeen before notify"): seen list, storm hold and poll time in ONE synchronous commit, so they
     *  are on disk before a notice is posted. Returns false if the write failed. The KTX edit(commit = true) form drops
     *  that Boolean, hence the plain editor here (UseKtx suppressed on purpose). */
    @android.annotation.SuppressLint("UseKtx")
    fun commitPoll(p: SharedPreferences, s: AlertWatch.Seen, stormUntil: Long, now: Long): Boolean =
        p.edit().putString("warnSeen", AlertWatch.seenJson(s)).putLong("warnStormUntil", stormUntil).putLong("warnLastPollAt", now).commit()
    fun lastFix(p: SharedPreferences): AlertWatch.GeoFix? {
        if (!p.contains("lastLat") || !p.contains("lastLon")) return null
        val at = p.getLong("lastFixAt", 0L)
        val elapsed = p.getLong("lastFixElapsed", 0L)
        return AlertWatch.GeoFix(p.getFloat("lastLat", 0f).toDouble(), p.getFloat("lastLon", 0f).toDouble(), at, elapsed)
    }
    /** v0.7.4: [accM] = the fix's accuracy radius (m), stored so a rough fix is not reused as a place later
     *  (SunMoon.place); null = unknown (removed). */
    fun setLastFix(p: SharedPreferences, lat: Double, lon: Double, at: Long = System.currentTimeMillis(), elapsedNanos: Long = 0L, accM: Float? = null) {
        // r1 (Claude nit): a fix rougher than SunMoon.APPROX_MAX_ACC_M never replaces a stored fix within it (a cell-tower
        // fix overwrote yesterday's GPS fix and moved the Sun & Moon card to the radar site)
        if (!SunMoon.shouldStoreFix(accM, if (lastFix(p) != null) lastFixAcc(p) else null, lastFix(p) != null)) return
        p.edit { putFloat("lastLat", lat.toFloat()); putFloat("lastLon", lon.toFloat()); putLong("lastFixAt", at); putLong("lastFixElapsed", elapsedNanos)
            if (accM != null) putFloat("lastFixAcc", accM) else remove("lastFixAcc") }
    }
    /** v0.7.4: the stored fix's accuracy (m); null for a fix stored by 0.7.3 or earlier, or without one. */
    fun lastFixAcc(p: SharedPreferences): Float? = if (p.contains("lastFixAcc")) p.getFloat("lastFixAcc", 0f) else null
    fun stormBlocked(p: SharedPreferences) = p.getBoolean("warnStormBlocked", false)
    fun setStormBlocked(p: SharedPreferences, blocked: Boolean) {
        p.edit { putBoolean("warnStormBlocked", blocked) }
    }
    /** v0.4.4 (BLK-4): why the last storm-mode start failed ("" = no failure recorded), shown in Layers and the report. */
    fun stormStartError(p: SharedPreferences): String = p.getString("warnStormStartError", "") ?: ""
    fun setStormStartError(p: SharedPreferences, why: String) { p.edit { putString("warnStormStartError", why) } }
    /** v0.4.4 (BLK-4): wall time of the last alert poll that reached NWS (0 = never). StormService uses it for its first poll. */
    fun lastPollAt(p: SharedPreferences): Long = p.getLong("warnLastPollAt", 0L)
    fun setLastPollAt(p: SharedPreferences, t: Long) { p.edit { putLong("warnLastPollAt", t) } }
    /** 0.8.0 (A3): every background poll attempt (lastPollAt is only a poll that reached NWS) and what it did. */
    /** 0.8.0 (C4): the place picked last from My places ("" = none). */
    fun selPlace(p: SharedPreferences): String = p.getString("selPlace", "") ?: ""
    fun setSelPlace(p: SharedPreferences, id: String) { p.edit { putString("selPlace", id) } }
    /** 0.8.0 (C5): hunting stands. */
    fun stands(p: SharedPreferences): List<Stands.Stand> = Stands.parse(p.getString("stands", null))
    fun setStands(p: SharedPreferences, l: List<Stands.Stand>) { p.edit { putString("stands", Stands.json(l)) } }
    /** 0.8.0 (B3): Settings sections left open (default: Radar & Loop, as 0.7.15 opened it). */
    fun openSections(p: SharedPreferences): Set<String> = p.getString("secOpen", null)?.split(',')?.filter { it.isNotBlank() }?.toSet() ?: setOf("radar")
    fun setOpenSections(p: SharedPreferences, s: Set<String>) { p.edit { putString("secOpen", s.sorted().joinToString(",")) } }
    fun lastTryAt(p: SharedPreferences): Long = p.getLong("warnLastTryAt", 0L)
    fun lastTryNote(p: SharedPreferences): String = p.getString("warnLastTryNote", "") ?: ""
    fun setLastTry(p: SharedPreferences, t: Long, note: String) { p.edit { putLong("warnLastTryAt", t); putString("warnLastTryNote", note) } }
    /** v0.4.4: interference filter (Layers → Advanced). Default on. */
    fun spikeFilter(p: SharedPreferences) = p.getBoolean("spikeFilter", true)
    /** v0.4.5: Layers → Advanced → "GPU check" (default OFF): probe the GPU once for 0.5's smoothed renderer. */
    fun gpuCheck(p: SharedPreferences) = p.getBoolean("gpuCheck", false)
    /** v0.5.0: Smooth (true, default) or Classic radar look. Since 0.5.0 r2 Smooth does not depend on the GPU check
     *  (RenderMode.decide takes only this choice and the session fallback). */
    fun smoothRadar(p: SharedPreferences) = p.getBoolean("smoothRadar", true)
    /** r2 (William's RadarScope side-by-side): radar opacity on the light maps defaults to 0.9 (0.3.x–0.7.4: 0.75; the
     *  dark map was and stays 1.0). 0.7.4 wrote the 0.75 default back on every start, so an untouched 0.75 is moved to
     *  0.9 once; a value the user set with the slider ("opUser") is kept. */
    const val OP_LIGHT = 0.9f
    fun opacityLight(p: SharedPreferences): Float {
        val v = p.getFloat("op", OP_LIGHT)
        return if (!p.getBoolean("opUser", false) && v == 0.75f) OP_LIGHT else v }
    fun opacityDark(p: SharedPreferences): Float = p.getFloat("opDark", 1f)
    /** v0.6.0: Smooth draws soft (RadarScope-like) echo edges (true, default) or 0.5.0's exact Classic pixel set. */
    fun softEdges(p: SharedPreferences) = p.getBoolean("softEdges", true)
    /** v0.6.0 BETA switches, off by default: Windy layers (HRRR) and its field (index into Windy.Field), cross-section tool. */
    fun windyBeta(p: SharedPreferences) = p.getBoolean("windyBeta", false)
    fun windyField(p: SharedPreferences) = p.getInt("windyField", 0)
    fun xsBeta(p: SharedPreferences) = p.getBoolean("xsBeta", false)
    /** v0.4.4: loop crossfade ON by default (William: "smooth like you had it"). 0.3.3–0.4.3 saved l2Fade=false on every
     *  launch, so the new default is applied once (fadeMig < 44); a choice made after that is kept. */
    const val FADE_MIG = 44
    fun loopFade(p: SharedPreferences): Boolean {
        if (p.getInt("fadeMig", 0) < FADE_MIG) { p.edit { putBoolean("l2Fade", true); putInt("fadeMig", FADE_MIG) }; return true }
        return p.getBoolean("l2Fade", true)
    }
    /** v0.4.4: the battery / Do Not Disturb setup card was dismissed. */
    fun setupCardDone(p: SharedPreferences) = p.getBoolean("setupCardDone", false)
    fun setSetupCardDone(p: SharedPreferences, v: Boolean = true) { p.edit { putBoolean("setupCardDone", v) } }
    /** v0.4.5: the startup POST_NOTIFICATIONS prompt was shown once (Logic.askNotifyAtStart). */
    fun notifyAsked(p: SharedPreferences) = p.getBoolean("notifyAsked", false)
    fun setNotifyAsked(p: SharedPreferences) { p.edit { putBoolean("notifyAsked", true) } }
    fun batteryPrompted(p: SharedPreferences) = p.getBoolean("warnBatteryPrompted", false)
    fun setBatteryPrompted(p: SharedPreferences, v: Boolean = true) {
        p.edit { putBoolean("warnBatteryPrompted", v) }
    }
    /** 0.7.5: show Level II REF below 15 dBZ (clear-air / biological). Default off. */
    fun showClearAir(p: SharedPreferences) = p.getBoolean("showClearAir", false)
    fun setShowClearAir(p: SharedPreferences, v: Boolean) { p.edit { putBoolean("showClearAir", v) } }
    /** 0.7.5-r2: the last non-Off loop length, so turning Off back on restores what the user picked, not 14. */
    fun loopLast(p: SharedPreferences): Int {
        val n = LoopLen.normalize(p.getInt("l2LoopLast", p.getInt("l2Loop", LoopLen.DEFAULT)))
        return if (n <= 1) LoopLen.DEFAULT else n
    }
    /** 0.7.6: mask non-weather echoes (birds/bugs/clutter where CC < 0.90) on Level II REF. Default ON. */
    fun hideNonWeather(p: SharedPreferences) = p.getBoolean("hideNonWeather", true)
    fun setHideNonWeather(p: SharedPreferences, v: Boolean) { p.edit { putBoolean("hideNonWeather", v) } }
}

