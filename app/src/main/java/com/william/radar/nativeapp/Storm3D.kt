package com.william.radar.nativeapp

import kotlin.math.*

/** v0.7.0 (William, Nov 16: "3D only on demand for tornado storms, like Radar Omega, not always on").
 *  A 3D view of ONE storm, built only when asked for from a tornado-threat cell (an NWS TVS/ETVS detection near the tap,
 *  or a tap inside a Tornado Warning): the reflectivity gates of the newest full volume inside a [RADIUS_KM] cylinder around
 *  the storm become points in 3D (4/3-earth beam height), drawn by the CPU into an image that can be turned (yaw), tilted
 *  (pitch) and thresholded (≥ 20 / 35 / 50 dBZ shows the shell, the core or the hail core). No GL, no always-on cost:
 *  nothing is downloaded or kept until the user taps "3D", and closing the sheet drops it all (RadarVm.clearStorm3d).
 *  Pure Kotlin (IntArray image), unit-tested on synthetic volumes and the real El Reno KTLX volume. */
object Storm3D {
    const val RADIUS_KM = 25.0
    const val TOP_KM = 18.0
    /** Vertical exaggeration: storms are ~15 km tall and ~50 km wide; 1.6 × reads like Radar Omega's default. */
    const val VERT = 1.6
    /** Points kept at most (each 16 bytes): ≈ 5 MB. Beyond it, gates are thinned evenly (stride). */
    const val MAX_POINTS = 300_000
    val THRESHOLDS = listOf(20f, 35f, 50f)

    /** Offer the 3D button for a tapped point? Only for tornado threats: a TVS/ETVS within [TVS_KM] (distance known), or a
     *  tap inside a Tornado Warning polygon (the alert event names under the finger). */
    const val TVS_KM = 10.0
    fun offer(tvsKm: Double?, alertEvents: List<String>): Boolean =
        (tvsKm != null && tvsKm <= TVS_KM) || alertEvents.any { it.trim().equals("Tornado Warning", ignoreCase = true) }

    /** Points in storm-centred km (x east, y north, z up) + ARGB colour + dBZ. */
    class Scene(val x: FloatArray, val y: FloatArray, val z: FloatArray, val dbz: FloatArray, val n: Int, val scan: Long, val icao: String,
                val tilts: Int, val maxZkm: Double, val stride: Int) {
        /** Height (km) of the highest point at or above [minDbz] (echo top for that threshold), 0 if none. */
        fun topKm(minDbz: Float): Double { var t = 0.0; for (i in 0 until n) if (dbz[i] >= minDbz && z[i] > t) t = z[i].toDouble(); return t }
        fun count(minDbz: Float): Int { var k = 0; for (i in 0 until n) if (dbz[i] >= minDbz) k++; return k }
    }

    /** Reflectivity gates ≥ [minDbz] of every usable tilt within [radiusKm] (ground distance) of (cLat, cLon). */
    fun scene(v: Volume, cLat: Double, cLon: Double, radiusKm: Double = RADIUS_KM, minDbz: Float = THRESHOLDS.first(), maxPoints: Int = MAX_POINTS): Scene? {
        if (v.lat.isNaN()) return null
        val cuts = XSection.tilts(v, L2.REF); if (cuts.isEmpty()) return null
        val fr = L2.Geo.Frame(v.lat, v.lon)
        val c = fr.inverse(cLat, cLon); val sC = c[0]; val azC = Math.toRadians(c[1])
        val cx = sC * sin(azC); val cy = sC * cos(azC)
        val rM = radiusKm * 1000.0
        // angular half-window seen from the radar (whole circle when the storm sits on the radar)
        val halfAz = if (sC <= rM) 180.0 else Math.toDegrees(asin(rM / sC)) + 1.0
        // first pass: count, so the stride keeps the points bounded
        fun visit(emit: (Double, Double, Double, Float) -> Unit) {
            for (cut in cuts) {
                val el = cut.el.toDouble()
                for (rd in cut.radials) {
                    val dAz = abs(((rd.az - c[1]) % 360.0 + 540.0) % 360.0 - 180.0); if (dAz > halfAz) continue
                    val mo = rd.moms.getOrNull(L2.REF) ?: continue
                    val a = Math.toRadians(rd.az.toDouble()); val sa = sin(a); val ca = cos(a)
                    // gates whose ground range lies in [sC − r, sC + r]
                    val gLo = max(0, ((L2.Geo.slant(max(0.0, sC - rM), el) - mo.first) / mo.gs).toInt())
                    val gHi = min(mo.ng - 1, ((L2.Geo.slant(sC + rM, el) - mo.first) / mo.gs).toInt() + 1)
                    for (g in gLo..gHi) {
                        val raw = mo.raw(g); if (raw < 2) continue
                        val dbz = mo.value(raw); if (dbz < minDbz) continue
                        val r = mo.first + g.toDouble() * mo.gs
                        val s = L2.Geo.ground(r, el)
                        val x = s * sa - cx; val y = s * ca - cy; if (x * x + y * y > rM * rM) continue
                        val z = L2.Geo.height(r, el); if (z > TOP_KM * 1000.0) continue
                        emit(x / 1000.0, y / 1000.0, z / 1000.0, dbz)
                    }
                }
            }
        }
        var total = 0; visit { _, _, _, _ -> total++ }
        if (total == 0) return Scene(FloatArray(0), FloatArray(0), FloatArray(0), FloatArray(0), 0, cuts.maxOf { it.t1 }, v.icao, cuts.size, 0.0, 1)
        val stride = max(1, (total + maxPoints - 1) / maxPoints)
        val n = (total + stride - 1) / stride
        val xs = FloatArray(n); val ys = FloatArray(n); val zs = FloatArray(n); val ds = FloatArray(n)
        var i = 0; var k = 0; var top = 0.0
        visit { x, y, z, d -> if (k++ % stride == 0 && i < n) { xs[i] = x.toFloat(); ys[i] = y.toFloat(); zs[i] = z.toFloat(); ds[i] = d; if (z > top) top = z; i++ } }
        return Scene(xs, ys, zs, ds, i, cuts.maxOf { it.t1 }, v.icao, cuts.size, top, stride)
    }

    class Image(val w: Int, val h: Int, val px: IntArray, val drawn: Int)
    /** r1: how often [render] polls its cancel check (points). */
    const val CHECK_EVERY = 4_096

    /** Draw [s] seen from [yawDeg] (0 = looking north, from the south; 90 = looking east, from the west — r1: the 0.7.0
     *  comment had east and west swapped; the camera's forward vector is (sin yaw, cos yaw)) and [pitchDeg]
     *  above the horizon (0 = side view, 90 = straight down). Points ≥ [minDbz]: far ones first (painter's order, bucketed
     *  by depth), each a 2–3 px square in its REF colour, darker with distance and lower down, on a dark ground disc with a
     *  10 km ring, a north tick and the storm centre (white stem).
     *  r1 (Claude #4): [cancelled] is polled every [CHECK_EVERY] points; when it says so the draw stops at once with a
     *  CancellationException (a newer view request or a closed sheet), instead of running to the end. */
    fun render(s: Scene, yawDeg: Double, pitchDeg: Double, minDbz: Float, w: Int = 480, h: Int = 360, cancelled: () -> Boolean = { false }): Image {
        fun check() { if (cancelled()) throw kotlinx.coroutines.CancellationException("3D view superseded") }
        check()
        val px = IntArray(w * h) { BG }
        val yaw = Math.toRadians(yawDeg); val pit = Math.toRadians(pitchDeg.coerceIn(0.0, 90.0))
        val cyw = cos(yaw); val syw = sin(yaw); val cp = cos(pit); val sp = sin(pit)
        val scale = min(w, h) * 0.95 / (2 * RADIUS_KM)
        val ox = w / 2.0; val oy = h * 0.78 - (h * 0.30) * sp   // ground sits low in a side view, centred from above
        // world (x east, y north, z up km) → camera: right = (cos yaw, −sin yaw), forward = (sin yaw, cos yaw)
        fun sx(x: Double, y: Double) = ox + (x * cyw - y * syw) * scale
        fun depth(x: Double, y: Double) = x * syw + y * cyw
        fun sy(x: Double, y: Double, z: Double) = oy - (z * VERT * cp + depth(x, y) * sp) * scale
        // ground: disc of RADIUS_KM, 10 km ring, north tick
        for (a in 0 until 720) { val t = Math.toRadians(a / 2.0)
            for (rk in listOf(RADIUS_KM, 10.0)) plot(px, w, h, sx(rk * sin(t), rk * cos(t)).roundToInt(), sy(rk * sin(t), rk * cos(t), 0.0).roundToInt(), if (rk == 10.0) RING10 else RING) }
        for (q in 0..20) { val yk = RADIUS_KM + q * 0.15; plot(px, w, h, sx(0.0, yk).roundToInt(), sy(0.0, yk, 0.0).roundToInt(), NORTH) }
        // points, far → near (64 depth buckets)
        val B = 64; val cnt = IntArray(B + 1)
        val keep = IntArray(s.n); var m = 0
        val bk = IntArray(s.n)
        for (i in 0 until s.n) { if (i % CHECK_EVERY == 0) check(); if (s.dbz[i] < minDbz) continue
            val d = depth(s.x[i].toDouble(), s.y[i].toDouble()) * cp - s.z[i] * VERT * sp   // larger = farther
            val b = (((RADIUS_KM - d) / (2 * RADIUS_KM + TOP_KM * VERT)) * B).toInt().coerceIn(0, B - 1)
            bk[m] = b; keep[m] = i; cnt[b + 1]++; m++ }
        for (b in 0 until B) cnt[b + 1] += cnt[b]
        val ord = IntArray(m); val pos = cnt.copyOf()
        for (j in 0 until m) ord[pos[bk[j]]++] = keep[j]
        var drawn = 0
        val table = L2.TABLES[L2.REF]
        val size = if (m > 60_000) 2 else 3
        for (j in 0 until m) {   // bucket 0 = farthest
            if (j % CHECK_EVERY == 0) check()
            val i = ord[j]; val x = s.x[i].toDouble(); val y = s.y[i].toDouble(); val z = s.z[i].toDouble()
            val col = L2.colorOf(table, s.dbz[i]); if (col == 0) continue
            val far = (depth(x, y) + RADIUS_KM) / (2 * RADIUS_KM)          // 0 near … 1 far
            val lit = (0.55 + 0.30 * (z / TOP_KM).coerceIn(0.0, 1.0) + 0.15 * (1 - far.coerceIn(0.0, 1.0))).coerceIn(0.0, 1.0)
            val c = shade(col, lit)
            val X = sx(x, y).roundToInt(); val Y = sy(x, y, z).roundToInt()
            for (dy in 0 until size) for (dx in 0 until size) plot(px, w, h, X + dx - size / 2, Y + dy - size / 2, c)
            drawn++
        }
        // storm centre: a thin white stem from the ground to the echo top
        val top = s.topKm(minDbz).coerceAtLeast(1.0)
        for (q in 0..200) plot(px, w, h, sx(0.0, 0.0).roundToInt(), sy(0.0, 0.0, top * q / 200).roundToInt(), STEM)
        return Image(w, h, px, drawn)
    }
    private fun plot(px: IntArray, w: Int, h: Int, x: Int, y: Int, c: Int) { if (x in 0 until w && y in 0 until h) px[y * w + x] = c }
    private fun shade(c: Int, f: Double): Int {
        fun ch(sh: Int) = ((((c shr sh) and 255) * f).roundToInt()).coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
    const val BG = (0xFF shl 24) or 0x05070A
    const val RING = (0xFF shl 24) or 0x2A3446
    const val RING10 = (0xFF shl 24) or 0x1E2633
    const val NORTH = (0xFF shl 24) or 0xC0C8D8
    const val STEM = (0xFF shl 24) or 0xFFFFFF
}
