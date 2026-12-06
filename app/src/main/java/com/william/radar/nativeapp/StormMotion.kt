package com.william.radar.nativeapp

import org.json.JSONObject
import kotlin.math.*

/** Storm motion for SRV: Bunkers et al. (2000) right mover, the "ID method":
 *    mean wind  = 0–6 km AGL mean wind (non-pressure-weighted, as in the paper; SHARPpy's non_parcel_bunkers_motion)
 *    shear      = (5.5–6 km mean wind) − (0–0.5 km mean wind)
 *    right mover = mean + 7.5 m/s perpendicular to the right of the shear vector.
 *  Layers are integrated in height above ground with linear interpolation between levels (pressure-weighted variant,
 *  identical to MetPy's bunkers_storm_motion, kept for verification).
 *  v0.3.2 (review finding 3): v0.3.1 averaged six pressure levels 925–400 hPa with equal weight, ignored the surface
 *  and terrain height, and took the shear as mean(500,400) − 925 hPa. Input is GFS from Open-Meteo (keyless, NOAA model):
 *  10 m wind + surface pressure + 1000–300 hPa winds with geopotential heights, converted to height AGL. */
object StormMotion {
    val LEVELS = intArrayOf(1000, 975, 950, 925, 900, 850, 800, 700, 600, 500, 400, 300)
    const val DEV = 7.5
    fun url(lat: Double, lon: Double) = "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f&hourly=%s&wind_speed_unit=ms&models=gfs_seamless&forecast_hours=3&past_hours=2&timezone=GMT"
        .format(java.util.Locale.US, lat, lon, (listOf("wind_speed_10m", "wind_direction_10m", "surface_pressure") +
            LEVELS.flatMap { listOf("wind_speed_${it}hPa", "wind_direction_${it}hPa", "geopotential_height_${it}hPa") }).joinToString(","))

    /** A wind profile, bottom → top: height above ground (m), pressure (hPa, optional), u/v (m/s). */
    class Profile(val z: DoubleArray, val p: DoubleArray?, val u: DoubleArray, val v: DoubleArray) {
        init { require(z.size >= 2 && u.size == z.size && v.size == z.size && (p == null || p.size == z.size)) { "need ≥ 2 levels" }
            for (i in 1 until z.size) require(z[i] > z[i - 1]) { "heights must increase" } }
        companion object {
            fun fromDirSpeed(z: DoubleArray, p: DoubleArray?, spd: DoubleArray, dirFrom: DoubleArray) = Profile(z, p,
                DoubleArray(z.size) { -spd[it] * sin(Math.toRadians(dirFrom[it])) }, DoubleArray(z.size) { -spd[it] * cos(Math.toRadians(dirFrom[it])) })
        }
    }

    /** Mean (u, v) over [bot, top] m AGL. Non-pressure-weighted: ∫u dz / Δz with u linear in z.
     *  Pressure-weighted (needs p): ∫u dp / Δp, bounds found as MetPy does (p linear in z, then u linear in ln p). */
    fun layerMean(pr: Profile, bot: Double, top: Double, pressureWeighted: Boolean = false): Pair<Double, Double> {
        require(top > bot && bot >= pr.z.first() - 1e-9 && top <= pr.z.last() + 1e-9) { "layer $bot–$top m outside profile ${pr.z.first()}–${pr.z.last()} m" }
        val pw = pressureWeighted && pr.p != null
        fun interp(zq: Double): DoubleArray {          // (x, u, v) at height zq; x = z, or p for the pressure-weighted variant
            var i = 0; while (i < pr.z.size - 2 && pr.z[i + 1] < zq) i++
            val z0 = pr.z[i]; val z1 = pr.z[i + 1]; val f = ((zq - z0) / (z1 - z0)).coerceIn(0.0, 1.0)
            if (!pw) return doubleArrayOf(zq, pr.u[i] + f * (pr.u[i + 1] - pr.u[i]), pr.v[i] + f * (pr.v[i + 1] - pr.v[i]))
            val pq = pr.p!![i] + f * (pr.p[i + 1] - pr.p[i])                      // MetPy get_layer: p linear in z at a height bound
            val lp0 = ln(pr.p[i]); val lp1 = ln(pr.p[i + 1]); val g = if (lp1 == lp0) 0.0 else (ln(pq) - lp0) / (lp1 - lp0)
            return doubleArrayOf(pq, pr.u[i] + g * (pr.u[i + 1] - pr.u[i]), pr.v[i] + g * (pr.v[i + 1] - pr.v[i]))
        }
        val pts = ArrayList<DoubleArray>(); pts += interp(bot)
        for (i in pr.z.indices) if (pr.z[i] > bot + 1e-9 && pr.z[i] < top - 1e-9) pts += doubleArrayOf(if (pw) pr.p!![i] else pr.z[i], pr.u[i], pr.v[i])
        pts += interp(top)
        var su = 0.0; var sv = 0.0
        for (k in 1 until pts.size) { val dx = pts[k][0] - pts[k - 1][0]; su += dx * (pts[k][1] + pts[k - 1][1]) / 2; sv += dx * (pts[k][2] + pts[k - 1][2]) / 2 }
        val span = pts.last()[0] - pts.first()[0]
        return su / span to sv / span
    }

    /** (right mover, left mover, 0–6 km mean wind). */
    fun bunkers(pr: Profile, pressureWeighted: Boolean = false): Triple<L2.Motion, L2.Motion, L2.Motion> {
        val b = pr.z.first()
        val (mu, mv) = layerMean(pr, b, b + 6000.0, pressureWeighted)
        val (lu, lv) = layerMean(pr, b, b + 500.0, pressureWeighted)
        val (hu, hv) = layerMean(pr, b + 5500.0, b + 6000.0, pressureWeighted)
        val su = hu - lu; val sv = hv - lv; val sm = hypot(su, sv)
        if (sm < 1e-6) return Triple(L2.Motion(mu, mv), L2.Motion(mu, mv), L2.Motion(mu, mv))
        val du = DEV * sv / sm; val dv = -DEV * su / sm               // shear rotated 90° clockwise, scaled to 7.5 m/s
        return Triple(L2.Motion(mu + du, mv + dv), L2.Motion(mu - du, mv - dv), L2.Motion(mu, mv))
    }

    /** Open-Meteo GFS hourly JSON → profile AGL at the hour nearest nowMs (levels below ground or above 300 hPa dropped). */
    fun parse(json: String, nowMs: Long = System.currentTimeMillis()): Profile {
        val root = JSONObject(json); val elev = root.optDouble("elevation", 0.0)
        val h = root.getJSONObject("hourly"); val t = h.getJSONArray("time")
        var idx = 0; var best = Long.MAX_VALUE
        for (i in 0 until t.length()) { val ms = java.time.LocalDateTime.parse(t.getString(i)).toInstant(java.time.ZoneOffset.UTC).toEpochMilli(); val d = abs(ms - nowMs); if (d < best) { best = d; idx = i } }
        fun d(k: String) = h.optJSONArray(k)?.let { if (it.isNull(idx)) Double.NaN else it.getDouble(idx) } ?: Double.NaN
        val z = ArrayList<Double>(); val p = ArrayList<Double>(); val s = ArrayList<Double>(); val dir = ArrayList<Double>()
        val ps = d("surface_pressure"); val s10 = d("wind_speed_10m"); val d10 = d("wind_direction_10m")
        if (!s10.isNaN() && !d10.isNaN()) { z += 10.0; p += if (ps.isNaN()) 1013.25 * exp(-elev / 8400.0) else ps; s += s10; dir += d10 }
        for (lev in LEVELS) {
            val gz = d("geopotential_height_${lev}hPa"); val ws = d("wind_speed_${lev}hPa"); val wd = d("wind_direction_${lev}hPa")
            if (gz.isNaN() || ws.isNaN() || wd.isNaN()) continue
            val agl = gz - elev
            if (agl <= (z.lastOrNull() ?: 0.0) || (!ps.isNaN() && lev >= ps)) continue      // underground / not above the previous level
            z += agl; p += lev.toDouble(); s += ws; dir += wd
        }
        require(z.isNotEmpty() && z.last() >= 6000.0 + z.first()) { "GFS profile does not reach 6 km AGL" }
        return Profile.fromDirSpeed(z.toDoubleArray(), p.toDoubleArray(), s.toDoubleArray(), dir.toDoubleArray())
    }
    /** (right mover, 0–6 km mean wind). */
    suspend fun fetch(lat: Double, lon: Double): Pair<L2.Motion, L2.Motion> = bunkers(parse(Net.get(url(lat, lon)))).let { it.first to it.third }
}
