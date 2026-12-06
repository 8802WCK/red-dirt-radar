package com.william.radar.nativeapp

import kotlin.math.*

/** v0.6.0 (3D BETA, off by default): vertical cross-section of one Level II volume along a line A → B.
 *  For every column (point on the line) and row (height above the radar), the value comes from the tilts whose beams
 *  pass nearest that height there (4/3-earth beam height, L2.Geo): linear between the two tilts that bracket the height
 *  when both have data and lie within [MAX_GAP_M] of each other, else the nearest tilt if the point is inside its beam
 *  (half of [BEAM_DEG]). Above the top tilt / below the lowest beam / in the cone of silence: empty, as on a real
 *  section. Colours from the same tables as the map. Velocity is the raw (not dealiased) VEL; two tilts more than
 *  half the Nyquist apart are not interpolated (no blending across a fold). Pure Kotlin, unit-tested on synthetic and
 *  real KTLX volumes. A 3D volume view (isosurfaces, GL) is deferred. */
object XSection {
    const val TOP_KM = 15.0
    const val BEAM_DEG = 1.0
    const val MAX_GAP_M = 3_000.0   // VCP 12 upper tilts are ~1.1–1.4° apart: ≤ 3 km up to ~130 km

    class Result(val w: Int, val h: Int, val px: IntArray, val lengthKm: Double, val topKm: Double, val tilts: List<Float>, val scan: Long, val prod: Int, val drawn: Int)

    /** Tilts usable for a section: complete, kept, with the moment; one cut per elevation (0.1°): the one with the most
     *  gates (long-range surveillance cut over the Doppler repeat), then the latest. */
    fun tilts(v: Volume, m: Int): List<Cut> = v.cuts.values.filter { it.complete && it.kept && it.has(m) && it.radials.size >= 100 }
        .groupBy { (it.el * 10).roundToInt() }.values.map { g -> g.maxWith(compareBy<Cut>({ it.maxGates[m] }, { it.t1 })) }.sortedBy { it.el }

    private class Sample(val v: Float, val folded: Boolean)

    fun compute(v: Volume, prod: Int, aLat: Double, aLon: Double, bLat: Double, bLon: Double, w: Int = 320, h: Int = 160, topKm: Double = TOP_KM): Result? {
        val m = L2.momentOf(prod); val table = L2.TABLES[if (prod == L2.P_SRV) L2.VEL else prod]
        val cuts = tilts(v, m); if (cuts.isEmpty() || v.lat.isNaN()) return null
        val ais = cuts.map { L2.azIndex(it) }
        val lenM = L2.Geo.inverse(aLat, aLon, bLat, bLon)[0]
        val px = IntArray(w * h); var drawn = 0
        val hb = DoubleArray(cuts.size); val half = DoubleArray(cuts.size); val sm = arrayOfNulls<Sample>(cuts.size)
        val frame = L2.Geo.Frame(v.lat, v.lon)
        // r2 (Claude minor): each tilt's own Nyquist; a pair uses the smaller one (was: the first tilt's, once per column)
        val nyqs = FloatArray(cuts.size) { k -> cuts[k].radials.firstOrNull { it.nyq > 0 }?.nyq ?: 0f }
        for (x in 0 until w) {
            val f = (x + 0.5) / w
            val sa = frame.inverse(aLat + (bLat - aLat) * f, aLon + (bLon - aLon) * f); val s = sa[0]; val az = sa[1]
            for ((k, c) in cuts.withIndex()) {
                val el = c.el.toDouble(); val r = L2.Geo.slant(s, el)
                hb[k] = L2.Geo.height(r, el); half[k] = r * tan(Math.toRadians(BEAM_DEG / 2))
                sm[k] = null
                val ri = ais[k][L2.azBin(az)]; if (ri < 0) continue
                val mo = c.radials[ri].moms.getOrNull(m) ?: continue
                val g = ((r - mo.first) / mo.gs + 0.5).toInt(); if (g !in 0 until mo.ng) continue
                val raw = mo.raw(g)
                sm[k] = when { raw == 1 && m == L2.VEL -> Sample(Float.NaN, true); raw < 2 -> null
                    else -> { val d = table.toDisplay(mo.value(raw)); if (L2.colorOf(table, d) == 0) null else Sample(mo.value(raw), false) } }
            }
            for (y in 0 until h) {
                val z = topKm * 1000.0 * (h - y - 0.5) / h
                var lo = -1; var hi = -1
                for (k in cuts.indices) { if (hb[k] <= z) lo = k else if (hi < 0) hi = k }
                val a = if (lo >= 0) sm[lo] else null; val b = if (hi >= 0) sm[hi] else null
                var col = 0
                if (a != null && b != null && !a.folded && !b.folded && hb[hi] - hb[lo] <= MAX_GAP_M &&
                    !(m == L2.VEL && minOf(nyqs[lo], nyqs[hi]).let { nq -> nq > 0 && abs(a.v - b.v) > nq / 2 })) {
                    val t = (z - hb[lo]) / (hb[hi] - hb[lo])
                    col = L2.colorOf(table, table.toDisplay((a.v + (b.v - a.v) * t).toFloat()))
                } else {
                    val near = listOf(lo, hi).filter { it >= 0 }.minByOrNull { abs(z - hb[it]) }
                    if (near != null && abs(z - hb[near]) <= half[near]) sm[near]?.let { sp ->
                        col = if (sp.folded) L2.FOLDED else L2.colorOf(table, table.toDisplay(sp.v)) }
                }
                if (col != 0) { px[y * w + x] = col; drawn++ }
            }
        }
        return Result(w, h, px, lenM / 1000.0, topKm, cuts.map { it.el }, cuts.maxOf { it.t1 }, prod, drawn)
    }
}

/** v0.6.0: the newest complete volume for a cross-section (all tilts; the live loop keeps only the shown tilt). NEXRAD:
 *  the newest Archive II object of today (or yesterday, just after 00 UTC) in the Unidata archive; TDWR: the newest
 *  complete file on NWS tgftp (the last one listed may still be growing, so the one before it). User-started only. */
object XVolume {
    private val KEY = Regex("<Key>([^<]+)</Key>")
    fun newestArchiveKey(listing: String): String? = KEY.findAll(listing).map { it.groupValues[1] }.filter { Regex("_V0\\d$").containsMatchIn(it) }.maxOrNull()
    fun newestCompleteTgftp(names: List<String>): String? = names.sorted().let { if (it.size >= 2) it[it.size - 2] else null }
    fun archivePrefix(icao: String, dayMs: Long): String {
        val d = java.time.Instant.ofEpochMilli(dayMs).atZone(java.time.ZoneOffset.UTC)
        return "%04d/%02d/%02d/%s/".format(java.util.Locale.US, d.year, d.monthValue, d.dayOfMonth, icao)
    }
    suspend fun fetch(icao: String, tdwr: Boolean, text: suspend (String) -> String = { Net.get(it, "text/plain") },
                      bytes: suspend (String) -> ByteArray = { Net.bytes(it) }, now: Long = System.currentTimeMillis(),
                      io: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO): Pair<String, Volume> {
        // v0.6.0-r1: listing and download on [io]; the parse (CPU) stays on the caller's dispatcher (Default)
        val list: suspend (String) -> String = { u -> kotlinx.coroutines.withContext(io) { text(u) } }
        val url = if (tdwr) {
            val name = newestCompleteTgftp(L2Live.parseDirList(list("${L2Live.TGFTP}$icao/dir.list")).map { it.first }) ?: throw IllegalStateException("no complete TDWR file listed")
            "${L2Live.TGFTP}$icao/$name"
        } else {
            val key = listOf(now, now - 86_400_000L).firstNotNullOfOrNull { d -> newestArchiveKey(list("${L2Live.ARCHIVE}?list-type=2&prefix=${archivePrefix(icao, d)}")) }
                ?: throw IllegalStateException("no archive volume listed")
            L2Live.ARCHIVE + key
        }
        val raw = kotlinx.coroutines.withContext(io) { bytes(url) }
        val p = L2.Parser(); p.feed(raw); return url to p.vol
    }
}
