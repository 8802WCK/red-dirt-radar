package com.william.radar.nativeapp

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.*

/** v0.7.2 (William, Nov 21): Sun & Moon card, computed on the phone, offline.
 *  Sun: NOAA solar position (the NOAA Solar Calculator / Meeus low-precision formulas: apparent longitude, corrected
 *  obliquity). Moon: Paul Schlyter's lunar elements with the main perturbation terms (≈ 2 arcmin). Rise/set: altitude
 *  crossings of the standard horizon (sun −0.833° = refraction + semidiameter; civil twilight −6°; moon
 *  0.7275·parallax − 0.5667°, the USNO/Meeus convention), searched in 10-min steps over the LOCAL day (midnight to
 *  midnight in the device zone, so 23- and 25-hour DST days are handled) and refined by bisection to < 1 s.
 *  Checked against USNO (aa.usno.navy.mil rstt/oneday) for Yukon, OK: V072Test asserts sun ≤ 1 min, moon ≤ 1.5 min (r1; 0.7.2: 2 / 5) on 64
 *  days; a line-by-line Python copy of this code measured sun ≤ 0.6 min and moon ≤ 0.9 min (USNO rounds to the minute). */
object SunMoon {
    private fun rad(d: Double) = Math.toRadians(d); private fun deg(r: Double) = Math.toDegrees(r)
    private fun jd(ms: Long) = ms / 86_400_000.0 + 2_440_587.5

    /** Apparent RA/Dec (degrees) and, for the moon, distance in Earth radii; [eclLon]/[eclLat] ecliptic of date. */
    class Pos(val ra: Double, val dec: Double, val distEr: Double, val eclLon: Double, val eclLat: Double)

    fun sun(ms: Long): Pos {
        val t = (jd(ms) - 2_451_545.0) / 36_525.0
        val l0 = (280.46646 + t * (36_000.76983 + t * 0.0003032)).mod(360.0)
        val m = 357.52911 + t * (35_999.05029 - 0.0001537 * t)
        val c = sin(rad(m)) * (1.914602 - t * (0.004817 + 0.000014 * t)) + sin(rad(2 * m)) * (0.019993 - 0.000101 * t) + sin(rad(3 * m)) * 0.000289
        val om = 125.04 - 1_934.136 * t
        val lam = l0 + c - 0.00569 - 0.00478 * sin(rad(om))
        val e0 = 23 + (26 + (21.448 - t * (46.815 + t * (0.00059 - t * 0.001813))) / 60) / 60
        val e = e0 + 0.00256 * cos(rad(om))
        return Pos(deg(atan2(cos(rad(e)) * sin(rad(lam)), cos(rad(lam)))), deg(asin(sin(rad(e)) * sin(rad(lam)))), 23_455.0, lam, 0.0)
    }

    fun moon(ms: Long): Pos {
        val d = jd(ms) - 2_451_543.5
        val n = 125.1228 - 0.0529538083 * d; val i = 5.1454; val w = 318.0634 + 0.1643573223 * d
        val a = 60.2666; val e = 0.054900; val m = (115.3654 + 13.0649929509 * d).mod(360.0)
        var ea = m + deg(e * sin(rad(m)) * (1 + e * cos(rad(m))))
        repeat(5) { ea -= (ea - deg(e * sin(rad(ea))) - m) / (1 - e * cos(rad(ea))) }
        val xv = a * (cos(rad(ea)) - e); val yv = a * sqrt(1 - e * e) * sin(rad(ea))
        val v = deg(atan2(yv, xv)); var r = hypot(xv, yv)
        val xh = r * (cos(rad(n)) * cos(rad(v + w)) - sin(rad(n)) * sin(rad(v + w)) * cos(rad(i)))
        val yh = r * (sin(rad(n)) * cos(rad(v + w)) + cos(rad(n)) * sin(rad(v + w)) * cos(rad(i)))
        val zh = r * sin(rad(v + w)) * sin(rad(i))
        var lon = deg(atan2(yh, xh)); var lat = deg(atan2(zh, hypot(xh, yh)))
        val ms_ = 356.0470 + 0.9856002585 * d; val ws = 282.9404 + 4.70935E-5 * d
        val ls = ms_ + ws; val lm = m + w + n; val dd = lm - ls; val f = lm - n
        fun s(x: Double) = sin(rad(x))
        fun c(x: Double) = cos(rad(x))
        lon += -1.274 * s(m - 2 * dd) + 0.658 * s(2 * dd) - 0.186 * s(ms_) - 0.059 * s(2 * m - 2 * dd) - 0.057 * s(m - 2 * dd + ms_) +
            0.053 * s(m + 2 * dd) + 0.046 * s(2 * dd - ms_) + 0.041 * s(m - ms_) - 0.035 * s(dd) - 0.031 * s(m + ms_) - 0.015 * s(2 * f - 2 * dd) + 0.011 * s(m - 4 * dd)
        lat += -0.173 * s(f - 2 * dd) - 0.055 * s(m - f - 2 * dd) - 0.046 * s(m + f - 2 * dd) + 0.033 * s(f + 2 * dd) + 0.017 * s(2 * m + f)
        r += -0.58 * c(m - 2 * dd) - 0.46 * c(2 * dd)
        val ecl = 23.4393 - 3.563E-7 * d
        val xe = c(lon) * c(lat); val ye = s(lon) * c(lat); val ze = s(lat)
        val yq = ye * c(ecl) - ze * s(ecl); val zq = ye * s(ecl) + ze * c(ecl)
        return Pos(deg(atan2(yq, xe)), deg(atan2(zq, hypot(xe, yq))), r, lon, lat)
    }

    private fun gmst(ms: Long): Double {
        val j = jd(ms); val t = (j - 2_451_545.0) / 36_525.0
        return (280.46061837 + 360.98564736629 * (j - 2_451_545.0) + 0.000387933 * t * t - t * t * t / 38_710_000.0).mod(360.0)
    }
    /** Geocentric altitude (degrees) of [p] at [ms] seen from (lat, lon). */
    fun altitude(p: Pos, ms: Long, lat: Double, lon: Double): Double {
        val h = gmst(ms) + lon - p.ra
        return deg(asin(sin(rad(lat)) * sin(rad(p.dec)) + cos(rad(lat)) * cos(rad(p.dec)) * cos(rad(h))))
    }
    const val SUN_H0 = -0.8333; const val CIVIL_H0 = -6.0
    fun sunAlt(ms: Long, lat: Double, lon: Double) = altitude(sun(ms), ms, lat, lon)
    /** Moon altitude above its rise/set horizon (0 at rise/set). */
    fun moonAboveHorizon(ms: Long, lat: Double, lon: Double): Double {
        val p = moon(ms); return altitude(p, ms, lat, lon) - (0.7275 * deg(asin(1 / p.distEr)) - 0.5667)
    }

    /** Sign changes of [f] in [from, to): (time, rising). */
    fun crossings(from: Long, to: Long, step: Long = 600_000L, f: (Long) -> Double): List<Pair<Long, Boolean>> {
        val out = ArrayList<Pair<Long, Boolean>>(); var t = from; var fa = f(t)
        while (t < to) {
            val t2 = minOf(t + step, to); val fb = f(t2)
            if ((fa < 0) != (fb < 0)) {
                var lo = t; var hi = t2; val flo = fa < 0
                while (hi - lo > 500) { val mid = (lo + hi) / 2; if ((f(mid) < 0) == flo) lo = mid else hi = mid }
                out += (lo + hi) / 2 to (fa < 0)
            }
            t = t2; fa = fb
        }
        return out
    }
    private fun dayBounds(date: LocalDate, zone: ZoneId) =
        date.atStartOfDay(zone).toInstant().toEpochMilli() to date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    /** Times are epoch ms (null = no such event that local day). [upAllDay]/[downAllDay] only when there is no rise and no set. */
    data class SunDay(val firstLight: Long?, val rise: Long?, val transit: Long?, val set: Long?, val lastLight: Long?, val upAllDay: Boolean, val downAllDay: Boolean) {
        /** Sun above the horizon that day (ms), from the PRINTED rise and set (r1, Claude #1) so the card's printed
         *  sunset − sunrise equals the printed daylight. */
        val daylightMs: Long get() = when { rise != null && set != null && set > rise -> setMin(set) - riseMin(rise); upAllDay -> 86_400_000L; else -> 0L }
        /** r2 (Claude r1 review #1): sunrise / sunset as the card prints them, whole minutes ([riseMin] / [setMin]). */
        val riseShown: Long? get() = rise?.let(::riseMin)
        val setShown: Long? get() = set?.let(::setMin)
    }
    fun sunDay(date: LocalDate, zone: ZoneId, lat: Double, lon: Double): SunDay {
        val (a, b) = dayBounds(date, zone)
        val rs = crossings(a, b) { sunAlt(it, lat, lon) - SUN_H0 }
        val tw = crossings(a, b) { sunAlt(it, lat, lon) - CIVIL_H0 }
        val noonAlt = sunAlt((a + b) / 2, lat, lon)
        val transit = crossings(a, b, 600_000L) { t -> val p = sun(t); ((gmst(t) + lon - p.ra + 540).mod(360.0)) - 180 }.firstOrNull { it.second }?.first
        return SunDay(tw.firstOrNull { it.second }?.first, rs.firstOrNull { it.second }?.first, transit, rs.firstOrNull { !it.second }?.first,
            tw.firstOrNull { !it.second }?.first, rs.isEmpty() && noonAlt > SUN_H0, rs.isEmpty() && noonAlt <= SUN_H0)
    }

    data class MoonDay(val rise: Long?, val set: Long?, val illum: Double, val waxing: Boolean, val phase: String)
    /** Fraction illuminated of the moon at [ms] (0..1) and whether it is waxing. */
    fun illumination(ms: Long): Pair<Double, Boolean> {
        val m = moon(ms); val s = sun(ms)
        val el = acos(cos(rad(m.eclLon - s.eclLon)) * cos(rad(m.eclLat)))
        return (1 - cos(el)) / 2 to ((m.eclLon - s.eclLon).mod(360.0) < 180.0)
    }
    private fun elong(ms: Long): Double { val m = moon(ms); val s = sun(ms); return (m.eclLon - s.eclLon).mod(360.0) }
    /** Phase name for the local day: a principal phase when its moment falls inside the day, else crescent/gibbous by
     *  the illumination at local noon (almanac convention). */
    fun phaseName(a: Long, b: Long): String {
        val e0 = elong(a); val e1 = elong(b)
        for ((tgt, nm) in listOf(0.0 to "New Moon", 90.0 to "First Quarter", 180.0 to "Full Moon", 270.0 to "Last Quarter"))
            if ((e0 - tgt).mod(360.0) > (e1 - tgt).mod(360.0)) return nm
        val (il, wax) = illumination((a + b) / 2)
        return (if (wax) "Waxing " else "Waning ") + if (il < 0.5) "Crescent" else "Gibbous"
    }
    fun moonDay(date: LocalDate, zone: ZoneId, lat: Double, lon: Double): MoonDay {
        val (a, b) = dayBounds(date, zone)
        val c = crossings(a, b) { moonAboveHorizon(it, lat, lon) }
        val (il, wax) = illumination((a + b) / 2)
        return MoonDay(c.firstOrNull { it.second }?.first, c.firstOrNull { !it.second }?.first, il, wax, phaseName(a, b))
    }

    /** v0.7.4 (moon tab): the next moment after [from] the moon reaches elongation [targetDeg] (0 = new, 90 = first
     *  quarter, 180 = full, 270 = last quarter), same Schlyter positions; 6-hour steps, then bisection to < 1 min.
     *  Checked against USNO "closestphase" times in V074Test. */
    fun nextPhase(from: Long, targetDeg: Double): Long {
        fun off(t: Long) = (elong(t) - targetDeg + 540.0).mod(360.0) - 180.0   // −180..180, rises through 0 at the phase
        val step = 6 * 3_600_000L; var a = from; var fa = off(a)
        var b = a + step
        while (b - from <= 32L * 86_400_000L) { val fb = off(b)
            if (fa < 0 && fb >= 0 && fb - fa < 90) { var lo = a; var hi = b
                while (hi - lo > 30_000L) { val mid = (lo + hi) / 2; if (off(mid) < 0) lo = mid else hi = mid }
                return hi }
            a = b; fa = fb; b += step }
        return b
    }
    /** v0.7.4 (moon tab): the moon is above the horizon at [ms] (same test as moonrise / moonset). */
    fun moonUp(ms: Long, lat: Double, lon: Double): Boolean = moonAboveHorizon(ms, lat, lon) > 0
    // ---------------------------------------------------------------- hunting
    /** Oklahoma (ODWC big game, checked Nov 21 2026): one-half hour before official sunrise to one-half hour after
     *  official sunset. Null when the sun does not both rise and set that day. */
    const val SHOOT_MARGIN_MS = 30 * 60_000L
    const val OUTSIDE_SHOOTING = "outside shooting hrs"
    /** r2 (Claude r1 review #1): the PRINTED sunrise − 30 min to the PRINTED sunset + 30 min, so the card's window always
     *  agrees with its own Sunrise / Sunset lines (r1 rounded the raw ±30 min instants inward, which disagreed with the
     *  printed sunrise/sunset on about half the days). Never earlier or later than USNO's official minutes ± 30 on the
     *  64 reference days, because near a half minute the printed times round toward the shorter window (below). */
    fun shootingHours(d: SunDay): Pair<Long, Long>? = if (d.rise != null && d.set != null) riseMin(d.rise) - SHOOT_MARGIN_MS to setMin(d.set) + SHOOT_MARGIN_MS else null
    /** The model is within ~5 s of the exact USNO instant, so within [GUARD_MS] of a half minute it cannot tell which way
     *  USNO's table rounds. There, sunrise rounds UP and sunset DOWN (the shorter legal window); elsewhere both round to
     *  the nearest minute, as USNO prints. */
    const val GUARD_MS = 6_000L
    private fun nearHalfMinute(ms: Long) = abs(Math.floorMod(ms, 60_000L) - 30_000L) <= GUARD_MS
    fun riseMin(ms: Long): Long = if (nearHalfMinute(ms)) ceilMin(ms) else roundMin(ms)
    fun setMin(ms: Long): Long = if (nearHalfMinute(ms)) floorMin(ms) else roundMin(ms)
    fun floorMin(ms: Long): Long = Math.floorDiv(ms, 60_000L) * 60_000L
    fun ceilMin(ms: Long): Long = -Math.floorDiv(-ms, 60_000L) * 60_000L
    /** Nearest whole minute (half a minute rounds up), as the USNO tables print. */
    fun roundMin(ms: Long): Long = floorMin(ms + 30_000L)
    /** Whether [ms] falls inside that local day's legal shooting hours (ends inclusive); null when unknown. */
    fun inShootingHours(ms: Long, zone: ZoneId, lat: Double, lon: Double): Boolean? {
        val date = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val h = shootingHours(sunDay(date, zone, lat, lon)) ?: return null
        return ms in h.first..h.second
    }

    /** v0.7.3 (DIAG Q4): the amber note shows only this close to a legal-hours edge (William, Nov 22: at midnight the
     *  note was on all night and was clutter). */
    const val NOTE_WINDOW_MS = 2 * 3_600_000L
    /** v0.7.3: whether the slider hour [ms] gets the amber "outside shooting hrs" note: outside legal shooting hours AND
     *  at most [NOTE_WINDOW_MS] before a window opens (dawn) or after one closes (dusk). The windows of the day before,
     *  the day and the day after are all checked, so the edges near midnight are right. False when unknown (no sunrise or
     *  sunset). The window is the same one the card prints (shootingHours: printed sunrise − 30 / sunset + 30). */
    fun outsideNearEdge(ms: Long, zone: ZoneId, lat: Double, lon: Double): Boolean {
        val d = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val ws = listOf(d.minusDays(1), d, d.plusDays(1)).mapNotNull { shootingHours(sunDay(it, zone, lat, lon)) }
        if (ws.isEmpty() || ws.any { ms in it.first..it.second }) return false
        return ws.any { (a, b) -> (ms < a && a - ms <= NOTE_WINDOW_MS) || (ms > b && ms - b <= NOTE_WINDOW_MS) }
    }

    // ---------------------------------------------------------------- where
    /** Where the card is computed: a usable GPS fix (0.7.1 filter), else the last stored fix, else the current site
     *  (itself the last used / manual site, Prefs.startSite). */
    data class Place(val lat: Double, val lon: Double, val label: String)
    /** r1 (Claude minor): "last known location" only when the card really uses an old position. 0.7.2 labelled any
     *  rough fix that way, though the stored "last fix" was that same rough fix. Now: a usable fix → "your location";
     *  a fresh (≤ 30 min) but rough fix → "your approximate location" (20 km moves sun times < 1 min); a stale fix,
     *  else the stored fix → "last known location"; else the current site. */
    fun place(fix: Logic.SiteFix?, lastFix: Pair<Double, Double>?, site: Site, lastAccM: Float? = null): Place = when {
        fix != null && Logic.fixUsable(fix) -> Place(fix.lat, fix.lon, LBL_HERE)
        // v0.7.4 (Claude 0.7.3 review, deferred item): a fix rougher than APPROX_MAX_ACC_M is not "your approximate
        // location" (a 100 km cell-tower fix moves sun times several minutes); it, and a stored fix that rough, fall
        // through to the next choice, finally the radar site
        fix != null && roughOk(fix.accM) && fix.ageMs <= Logic.AUTO_SITE_MAX_AGE_MS -> Place(fix.lat, fix.lon, LBL_APPROX)
        fix != null && roughOk(fix.accM) -> Place(fix.lat, fix.lon, LBL_LAST)
        lastFix != null && roughOk(lastAccM) -> Place(lastFix.first, lastFix.second, LBL_LAST)
        else -> Place(site.lat, site.lon, "${Logic.icao(site)} radar site")
    }
    /** v0.7.4: the roughest fix the card uses as a place (25 km moves sunrise / sunset ~1 min at Texas latitudes). */
    const val APPROX_MAX_ACC_M = 25_000f
    /** Accuracy unknown (null: no radius reported, or a fix stored by 0.7.3) counts as usable, as before. */
    fun roughOk(accM: Float?): Boolean = accM == null || accM <= APPROX_MAX_ACC_M
    /** r1 (Claude nit): store a new fix as the "last fix" unless it is rougher than [APPROX_MAX_ACC_M] and the stored one
     *  ([hasStored]) is within it (accuracy unknown counts as within, as in [roughOk]). */
    fun shouldStoreFix(newAccM: Float?, storedAccM: Float?, hasStored: Boolean): Boolean =
        roughOk(newAccM) || !hasStored || !roughOk(storedAccM)
    const val LBL_HERE = "your location"; const val LBL_APPROX = "your approximate location"; const val LBL_LAST = "last known location"

    /** Dial angle (0° = midnight at the top, clockwise) of [ms] in [zone]. */
    fun dialDeg(ms: Long, zone: ZoneId): Float {
        val t = Instant.ofEpochMilli(ms).atZone(zone); return ((t.hour * 3600 + t.minute * 60 + t.second) / 86_400f) * 360f
    }
    /** "7:13 AM" in [zone], rounded to the nearest minute (r1, Claude MUST 1: 0.7.2 truncated); "—" for null. */
    fun hm(ms: Long?, zone: ZoneId): String = ms?.let { java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US).format(Instant.ofEpochMilli(roundMin(it)).atZone(zone)) } ?: "—"
    /** v0.7.4: "Nov 28, 4:12 PM" (next full / new moon), rounded to the minute like [hm]. */
    fun dayHm(ms: Long, zone: ZoneId): String = java.time.format.DateTimeFormatter.ofPattern("MMM d, h:mm a", java.util.Locale.US).format(Instant.ofEpochMilli(roundMin(ms)).atZone(zone))
    /** Daylight as "Xh Ym", rounded to the nearest minute (r1). */
    fun dur(ms: Long): String { val m = (ms + 30_000L) / 60_000L; return "${m / 60}h ${m % 60}m" }
}
