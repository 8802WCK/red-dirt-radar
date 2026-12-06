package com.william.radar.nativeapp

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 0.8.0-beta (C2): storm timer: when a tracked NWS storm cell (Level III STI) should reach a place, from its
 *  straight-line forecast positions (the same 15-minute ticks the map draws). Honest by design: PLAN.md records that the
 *  80 % ETA cone covered only 53–70 % of cases in cross-validation, so the line always says "rough", and it says
 *  "unknown" when there are no fresh tracks or a nearby cell has no motion yet. Nothing is downloaded for it. */
object StormTimer {
    /** The cell's centre passing within this distance of the place counts as "reaching" it (a cell core is ~5–10 km). */
    const val REACH_KM = 6.0
    const val RAIN_DBZ = 40; const val HEAVY_DBZ = 50
    /** A cell this close with no motion yet (NEW cell) makes the answer "unknown" rather than "nothing coming". */
    const val NEW_NEAR_KM = 30.0
    /** 0.8.3: the words of a NEW cell (no track yet) sitting on the place; the widget tells it from a tracked ETA by this. */
    const val NO_TRACK_TXT = "new cell with no track yet"
    const val STEP_MIN = 15.0
    data class Cell(val id: String, val path: List<Pair<Double, Double>>, val dbz: Int?)
    enum class Kind { ETA, UNKNOWN, NONE }
    /** 0.8.1: [etaMs] = absolute time of the ETA (the widget builds its wording from it at draw time); [head] = the
     *  "Heavy rain at Yukon" part of an ETA line. */
    data class Verdict(val kind: Kind, val text: String, val minutes: Int? = null, val cellId: String? = null,
                       val etaMs: Long? = null, val head: String = "")
    /** 0.8.1 (Claude r1 H1 / Gemini H1): beyond this from the tracks' radar the timer says "unknown", not "nothing coming". */
    const val RADAR_REACH_KM = 180.0
    /** Great-circle distance (km). */
    fun gcKm(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val p1 = Math.toRadians(la1); val p2 = Math.toRadians(la2); val dp = p2 - p1; val dl = Math.toRadians(lo2 - lo1)
        val a = kotlin.math.sin(dp / 2).let { it * it } + cos(p1) * cos(p2) * kotlin.math.sin(dl / 2).let { it * it }
        return 2 * 6371.0 * kotlin.math.asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    fun cellsOf(p: L3.Product): List<Cell> = p.tracks.map { t -> Cell(t.id, (listOf(t.pos) + t.fc).map { p.ll(it) }, t.dbz) }

    private fun xy(lat0: Double, lon0: Double, ll: Pair<Double, Double>) =
        (ll.second - lon0) * 111.32 * cos(Math.toRadians(lat0)) to (ll.first - lat0) * 110.57
    /** Minutes after the path's first point when it is first within [r] km of (lat0, lon0) AT OR AFTER [fromMin]
     *  (0.8.1, Claude r1 H2 / Gemini H2: [fromMin] = the product's age; a cell that was within reach only before it has
     *  passed and is no hit, so it can no longer hide an incoming one); null = no hit (or the path ends before [fromMin]). */
    fun firstWithin(path: List<Pair<Double, Double>>, lat0: Double, lon0: Double, r: Double = REACH_KM, stepMin: Double = STEP_MIN, fromMin: Double = 0.0): Double? {
        if (path.isEmpty()) return null
        if (fromMin < 0.0) return firstWithin(path, lat0, lon0, r, stepMin, 0.0)   // 0.8.2 (Gemini r2 L4)
        val p = path.map { xy(lat0, lon0, it) }
        if (fromMin > (p.size - 1) * stepMin) return null
        val j = if (p.size == 1) 0 else minOf(p.size - 2, (fromMin / stepMin).toInt())
        val fj = if (p.size == 1) 0.0 else ((fromMin - j * stepMin) / stepMin).coerceIn(0.0, 1.0)
        val at = if (p.size == 1) p[0] else (p[j].first + (p[j + 1].first - p[j].first) * fj) to (p[j].second + (p[j + 1].second - p[j].second) * fj)
        if (hypot(at.first, at.second) <= r) return fromMin          // inside the circle now
        for (i in j until p.size - 1) {
            val (x0, y0) = p[i]; val dx = p[i + 1].first - x0; val dy = p[i + 1].second - y0
            val a = dx * dx + dy * dy; if (a == 0.0) continue
            val b = 2 * (x0 * dx + y0 * dy); val c = x0 * x0 + y0 * y0 - r * r
            val disc = b * b - 4 * a * c; if (disc < 0) continue
            val t = (-b - sqrt(disc)) / (2 * a)                       // entry root
            if (t >= (if (i == j) fj else 0.0) && t <= 1.0) return (i + t) * stepMin
        }
        return null
    }
    fun distKm(path: List<Pair<Double, Double>>, lat0: Double, lon0: Double): Double = path.firstOrNull()?.let { val (x, y) = xy(lat0, lon0, it); hypot(x, y) } ?: Double.MAX_VALUE
    private fun what(dbz: Int?) = when { dbz == null -> "a storm"; dbz >= HEAVY_DBZ -> "heavy rain"; else -> "rain" }
    private fun mins(m: Double): Int = if (m < 10) m.roundToInt() else (m / 5).roundToInt() * 5

    /** [volTimeMs] null = no fresh STI product (download failed or older than the storm-track stale limit). */
    /** [radar] = the tracks' radar (id, lat, lon); null = not known (no range check, as 0.8.0). */
    fun verdict(place: String, lat: Double, lon: Double, cells: List<Cell>, volTimeMs: Long?, now: Long, radar: Triple<String, Double, Double>? = null): Verdict {
        if (volTimeMs == null) return Verdict(Kind.UNKNOWN, "Storm timer for $place: unknown (no fresh NWS storm tracks)")
        if (radar != null) { val d = gcKm(lat, lon, radar.second, radar.third)
            if (d > RADAR_REACH_KM) return Verdict(Kind.UNKNOWN, "Storm timer for $place: unknown (tracks are for ${radar.first}, ${(d * 0.621371).roundToInt()} mi away)") }
        val ageMin = (now - volTimeMs).coerceAtLeast(0L) / 60_000.0
        val used = cells.filter { it.dbz == null || it.dbz >= RAIN_DBZ }   // 0.8.2 (Claude r2 S3): the horizon counts only these
        val hits = used.mapNotNull { c -> firstWithin(c.path, lat, lon, fromMin = ageMin)?.let { c to it } }   // minutes after the product time
        val best = hits.minByOrNull { it.second }
        // 0.8.3 (Claude r3 H1): a NEW cell (no track yet) on the place is worked out BEFORE the best hit and wins over any hit more than 2 min away
        val newNear = cells.filter { it.path.size < 2 && (it.dbz == null || it.dbz >= RAIN_DBZ) }.minByOrNull { distKm(it.path, lat, lon) }
            ?.takeIf { distKm(it.path, lat, lon) <= NEW_NEAR_KM }
        val newOn = newNear?.takeIf { distKm(it.path, lat, lon) <= REACH_KM }
        if (newOn != null && (best == null || best.second - ageMin > 2.0)) { val head = "${what(newOn.dbz).replaceFirstChar { it.uppercase() }} at $place"
            return Verdict(Kind.ETA, "$head now or within minutes (storm ${newOn.id}, $NO_TRACK_TXT, rough)", 0, newOn.id, volTimeMs, head) }
        if (best != null) {
            val (c, h) = best; val m = h - ageMin
            val whenTxt = if (m <= 2.0) "now or within minutes" else "in ~${mins(m)} min"
            val head = "${what(c.dbz).replaceFirstChar { it.uppercase() }} at $place"
            return Verdict(Kind.ETA, "$head $whenTxt (storm ${c.id}, NWS straight-line track, rough)", maxOf(0, m.roundToInt()), c.id, if (m <= 0.0) volTimeMs else volTimeMs + (h * 60_000).toLong(), head)   // 0.8.2: etaMs is fixed by the volume; 0.8.3 (r3 M1): a cell already over the place = the volume time (h moves with now)
        }
        // 0.8.2 (Claude r2 S1): a new cell on the place is "now" (above, 0.8.3: before the best hit); further away it is "unknown"
        if (newNear != null) return Verdict(Kind.UNKNOWN, "Storm timer for $place: unknown (storm ${newNear.id}, ${(distKm(newNear.path, lat, lon) * 0.621).roundToInt()} mi away, has no track yet)", cellId = newNear.id)
        // 0.8.1 (Claude r1 H2 / Gemini): the horizon is counted from now (the product's age taken off), 5-min steps
        val steps = ((used.maxOfOrNull { it.path.size } ?: 1) - 1).coerceAtLeast(0)   // 0.8.2 (S3): only the cells the check above uses
        val horizon = ((steps * STEP_MIN - ageMin).coerceAtLeast(0.0) / 5).toInt() * 5
        // 0.8.2: etaMs = the absolute end of the tracked window (the widget words it "through ~h:mm"), fixed by the volume
        return if (horizon > 0) Verdict(Kind.NONE, "No tracked storm headed for $place in the next ~$horizon min", etaMs = volTimeMs + (steps * STEP_MIN * 60_000).toLong(), head = "No tracked storm headed for $place")
        else Verdict(Kind.NONE, "No tracked storms near $place")
    }
}
