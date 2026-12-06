// Adapted copy of the Nov 2 2026 review harness: the azindex section now reads the bin count from azIndex() (0.1° bins since v0.3.0).
package com.william.radar.nativeapp

import java.io.File
import kotlin.math.*

// Independent review harness: exercises the app's own L2 code (Level2.kt, L2Live.kt) and the DA.kt prototype.
fun reviewHarnessMain(args: Array<String>) {
    val sample = File(args[0]).readBytes()
    val only = args.getOrNull(1)
    fun sec(name: String, f: () -> Unit) { if (only == null || only == name) { println("\n===== $name ====="); f() } }

    sec("decode") {
        val t0 = System.nanoTime(); val p = L2.Parser(); p.feed(sample); val ms = (System.nanoTime() - t0) / 1e6
        val v = p.vol
        println("bytes ${sample.size} records ${p.records} cuts ${v.cuts.size} decode ${ms.toInt()} ms VCP ${v.vcp} icao ${v.icao} lat ${v.lat} lon ${v.lon} h ${v.heightM} complete ${v.complete}")
        for (c in v.cuts.values) {
            val r0 = c.radials.firstOrNull { it.moms.any { m -> m != null } }
            println("  cut ${c.elNum} el %.2f radials ${c.radials.size} complete ${c.complete} moms ${c.momentNames.sorted()} nyq %.1f azRes ${r0?.azRes} ".format(c.el, c.radials.firstOrNull { it.nyq > 0 }?.nyq ?: 0f) +
                (r0?.moms?.mapIndexedNotNull { i, m -> m?.let { "${L2.MOMENTS[i]}(${it.ng}g ${it.first}/${it.gs}m ${if (it.wide) 16 else 8}b s${it.scale} o${it.offset})" } }?.joinToString(" ") ?: ""))
        }
    }

    sec("incremental") {
        val a = L2.Parser(); a.feed(sample)
        for (step in listOf(997, 65_536, 1_500_000)) {
            val b = L2.Parser(); var i = 0
            while (i < sample.size) { val n = min(step, sample.size - i); b.feed(sample.copyOfRange(i, i + n)); i += n }
            val ra = a.vol.cuts.values.sumOf { it.radials.size }; val rb = b.vol.cuts.values.sumOf { it.radials.size }
            println("step $step: radials whole $ra vs pieces $rb  ${if (ra == rb) "OK" else "MISMATCH"}")
        }
    }

    sec("corrupt") {
        // flip bytes in the middle of the 5th bzip2 record
        val bb = java.nio.ByteBuffer.wrap(sample); var o = 24; var k = 0
        while (k < 5) { o += 4 + abs(bb.getInt(o)); k++ }
        val sz = abs(bb.getInt(o)); val bad = sample.copyOf(); for (j in 0 until 64) bad[o + 4 + sz / 2 + j] = (bad[o + 4 + sz / 2 + j].toInt() xor 0x5A).toByte()
        val p = L2.Parser()
        val r = runCatching { p.feed(bad) }
        println("corrupted record 5 → ${r.exceptionOrNull()?.javaClass?.simpleName ?: "no exception"}; records decoded before failure ${p.records}; radials ${p.vol.cuts.values.sumOf { it.radials.size }}")
        // a bogus length word: everything after it is silently discarded
        val bad2 = sample.copyOf(); java.nio.ByteBuffer.wrap(bad2).putInt(o, 30_000_000)
        val p2 = L2.Parser(); p2.feed(bad2)
        println("bogus length at record 5 → records ${p2.records}, radials ${p2.vol.cuts.values.sumOf { it.radials.size }} (whole file has ${L2.Parser().also { it.feed(sample) }.vol.cuts.values.sumOf { it.radials.size }}), no error raised")
    }

    sec("geometry") {
        // One 0.5° radial at az 90.0–90.5 (centre 90.25) with data every gate to 460 km. Where does the app draw it?
        val lat0 = 35.333; val lon0 = -97.278
        val c = Cut(1); c.complete = true; c.momentNames += "REF"
        val ng = 1840
        for (i in 0 until 720) { val az = i * 0.5f + 0.25f
            val moms = arrayOfNulls<Moment>(L2.MOMENTS.size)
            val d = ByteArray(ng) { if (i == 180) 100 else 0 }
            moms[L2.REF] = Moment(ng, 125, 250, 2f, 66f, d, null)
            c.radials += Radial(az, 1, 0, 1, 0f, moms) }
        c.addElPublic(0.5f)
        val ai = L2.azIndex(c); val lut = IntArray(256) { if (it == 100) -1 else 0 }
        // geodesic forward on a sphere: where a beam leaving at az 90.25° really is at ground range s
        val R = 6371.0
        fun fwd(s: Double, azDeg: Double): Pair<Double, Double> { val d = s / R; val a = Math.toRadians(azDeg); val p1 = Math.toRadians(lat0)
            val p2 = asin(sin(p1) * cos(d) + cos(p1) * sin(d) * cos(a)); val l2 = atan2(sin(a) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
            return Math.toDegrees(p2) to lon0 + Math.toDegrees(l2) }
        println("ground km | true lat of beam centre | app-drawn lat (centre of painted pixels) | N-S offset km")
        for (s in listOf(50.0, 100.0, 150.0, 230.0, 300.0, 400.0)) {
            val (tl, tlon) = fwd(s, 90.25)
            // a thin column tile at that longitude, 60 km tall, 20 m/px
            val t = L2.Tile(lat0 + 0.3, lat0 - 0.6, tlon - 0.0005, tlon + 0.0005, 1, 4500)
            L2.render(t, c, L2.REF, lat0, lon0, lut, ai)
            val ys = t.px.indices.filter { t.px[it] != 0 }
            if (ys.isEmpty()) { println("$s: nothing drawn"); continue }
            val yn = ln(tan(PI / 4 + Math.toRadians(t.north) / 2)); val ysx = ln(tan(PI / 4 + Math.toRadians(t.south) / 2))
            val yc = ys.average(); val lat = Math.toDegrees(2 * atan(exp(yn + (ysx - yn) * (yc + 0.5) / t.h)) - PI / 2)
            println("%5.0f | %.4f | %.4f | %+.2f km (beam width there %.2f km)".format(s, tl, lat, (lat - tl) * 111.195, s * Math.toRadians(0.5)))
        }
    }

    sec("azindex") {
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(sample)
        val c = L2.pickCut(p.vol, 0.5f, L2.REF)!!; val ai = L2.azIndex(c)
        val holes = ai.count { it < 0 }
        val firstAz = c.radials.sortedBy { it.az }.take(4).map { it.az }
        // how many bins does each radial own after overwrite?
        val own = IntArray(c.radials.size); ai.forEach { if (it >= 0) own[it]++ }
        println("bins without radial $holes; radial azimuths start ${firstAz}; radials owning 0/1/2 bins: ${own.count { it == 0 }}/${own.count { it == 1 }}/${own.count { it == 2 }}")
        // offset: bin centre vs owning radial az
        var se = 0.0; for (b in ai.indices) { val r = ai[b]; if (r < 0) continue; var d = (b + 0.5) * 360.0 / ai.size - c.radials[r].az; if (d > 180) d -= 360; if (d < -180) d += 360; se += d }
        println("mean (bin centre − radial az) = %.3f° over ${ai.size} bins".format(se / ai.size))
    }

    // ---------- dealiasing ----------
    fun synth(vn: Float, noise: Double, seed: Int, truth: (Double, Double) -> Double): Pair<Cut, Array<FloatArray>> {
        val rnd = java.util.Random(seed.toLong()); val c = Cut(1); c.complete = true; c.momentNames += "VEL"; c.maxGates[L2.VEL] = 920
        val tr = Array(720) { FloatArray(920) }
        for (i in 0 until 720) { val az = i * 0.5 + 0.25
            val d = ShortArray(920) { g -> val km = 2.0 + g * 0.25; val t = truth(az, km).toFloat(); tr[i][g] = t
                if (g < 8) 0 else if (rnd.nextDouble() < noise) { tr[i][g] = Float.NaN; (((rnd.nextDouble() * 2 - 1) * vn) * 2 + 1000).roundToInt().toShort() }
                else { val w = 2 * vn; val a = t - w * ((t / w).roundToInt()); (a * 2 + 1000).roundToInt().toShort() } }
            val moms = arrayOfNulls<Moment>(L2.MOMENTS.size); moms[L2.VEL] = Moment(920, 2000, 250, 2f, 1000f, null, d)
            c.radials += Radial(az.toFloat(), 1, 0L, 1, vn, moms) }
        return c to tr
    }
    /** env wind from 200° at 15 m/s + a Rankine cyclonic vortex (core radius rc km, peak vt m/s) centred at (az0, r0 km). */
    fun scene(vt: Double, rc: Double, az0: Double, r0: Double, envFrom: Double = 200.0, env: Double = 15.0): (Double, Double) -> Double {
        val eu = -env * sin(Math.toRadians(envFrom)); val ev = -env * cos(Math.toRadians(envFrom))
        val cx = r0 * sin(Math.toRadians(az0)); val cy = r0 * cos(Math.toRadians(az0))
        return { az, km -> val a = Math.toRadians(az); val x = km * sin(a); val y = km * cos(a)
            val dx = x - cx; val dy = y - cy; val d = hypot(dx, dy)
            val sp = if (d < 1e-6) 0.0 else if (d <= rc) vt * d / rc else vt * rc / d
            val u = eu + sp * (-dy / max(d, 1e-6)); val v = ev + sp * (dx / max(d, 1e-6))
            u * sin(a) + v * cos(a) }
    }
    fun evalDa(c: Cut, out: Array<FloatArray>, tr: Array<FloatArray>, vn: Float, near: Pair<Double, Double>?): String {
        var ok = 0; var n = 0; var bad = 0; var badNear = 0; var nNear = 0; var ext = 0
        for (i in out.indices) for (g in out[i].indices) { val v = out[i][g]; val t = tr[i][g]; if (v.isNaN() || t.isNaN()) continue; n++
            val e = abs(v - t) > 0.6; if (!e) ok++ else bad++
            if (abs(v) > abs(t) + vn) ext++
            if (near != null) { val az = c.radials[i].az.toDouble(); val km = 2.0 + g * 0.25
                val x = km * sin(Math.toRadians(az)) - near.second * sin(Math.toRadians(near.first)); val y = km * cos(Math.toRadians(az)) - near.second * cos(Math.toRadians(near.first))
                if (hypot(x, y) < 5) { nNear++; if (e) badNear++ } } }
        return "correct %.2f%%, wrong gates %d (within 5 km of vortex: %d/%d), gates inflated by >Vn: %d".format(100.0 * ok / n, bad, badNear, nNear, ext)
    }
    sec("dealias") {
        val vn = 27.8f   // 54 kt, typical VCP 212 0.5°
        println("Vn %.1f m/s; env 15 m/s from 200°; Rankine vortex at az 270°, 45 km (El Reno-like geometry from KTLX)".format(vn))
        for ((vt, rc) in listOf(20.0 to 1.0, 35.0 to 1.0, 50.0 to 0.8, 65.0 to 0.6, 80.0 to 0.5)) {
            for (noise in listOf(0.0, 0.05)) {
                val (c, tr) = synth(vn, noise, 11) { a, k -> scene(vt, rc, 270.0, 45.0)(a, k) }
                val t0 = System.nanoTime(); val app = L2.dealias(c); val ms = (System.nanoTime() - t0) / 1_000_000
                DA.L1 = true; val l1 = DA.dealias(c) { _, _ -> }
                println("vt %2.0f m/s (ΔV %3.0f kt) noise %2.0f%%: APP %s [%d ms]\n%33s L1  %s".format(vt, 2 * vt * L2.KT, noise * 100, evalDa(c, app, tr, vn, 270.0 to 45.0), ms, "", evalDa(c, l1, tr, vn, 270.0 to 45.0)))
            }
        }
        // a vortex placed close to the start radial's neighbourhood and a vortex at long range (beam-scale smoothing)
        for ((az0, r0) in listOf(5.0 to 30.0, 120.0 to 140.0)) {
            val (c, tr) = synth(vn, 0.03, 5) { a, k -> scene(50.0, 1.5, az0, r0)(a, k) }
            val app = L2.dealias(c); DA.L1 = true; val l1 = DA.dealias(c) { _, _ -> }
            println("vortex az $az0 r $r0 vt 50: APP ${evalDa(c, app, tr, vn, az0 to r0)}\n                          L1  ${evalDa(c, l1, tr, vn, az0 to r0)}")
        }
    }

    sec("live") {
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(sample)
        val c = L2.pickCut(p.vol, 0.5f, L2.VEL)!!; val vn = c.radials.first { it.nyq > 0 }.nyq
        val raw = Array(c.radials.size) { i -> val mo = c.radials[i].moms[L2.VEL]!!; FloatArray(mo.ng) { g -> val r = mo.raw(g); if (r < 2) Float.NaN else mo.value(r) } }
        fun jumps(v: Array<FloatArray>) = v.sumOf { a -> var j = 0; var l = Float.NaN; for (x in a) { if (!x.isNaN() && !l.isNaN() && abs(x - l) > vn) j++; if (!x.isNaN()) l = x }; j }
        fun ext(v: Array<FloatArray>) = v.sumOf { a -> a.count { !it.isNaN() && abs(it) > 2 * vn } }
        val t0 = System.nanoTime(); val app = L2.dealias(c); val ms = (System.nanoTime() - t0) / 1_000_000
        DA.L1 = true; val l1 = DA.dealias(c) { _, _ -> }
        val valid = raw.sumOf { a -> a.count { !it.isNaN() } }
        println("KTLX 2026-11-01 19:34Z 0.5° VEL: Vn %.1f m/s, %d valid gates, max |raw| %.1f".format(vn, valid, raw.maxOf { a -> a.filter { !it.isNaN() }.maxOfOrNull { abs(it) } ?: 0f }))
        println("radial jumps > Vn: raw ${jumps(raw)}, app ${jumps(app)}, L1 ${jumps(l1)}; gates |v|>2Vn: app ${ext(app)}, L1 ${ext(l1)}; app dealias ${ms} ms (JVM)")
        // render timing for the full layout
        val ref = L2.pickCut(p.vol, 0.5f, L2.REF)!!; val mo = ref.radials.first { it.moms[L2.REF] != null }.moms[L2.REF]!!
        val lut = L2.lut(L2.REF, mo); val ai = L2.azIndex(ref); val tiles = L2.layout(p.vol.lat, p.vol.lon)
        val t1 = System.nanoTime(); tiles.forEach { L2.render(it, ref, L2.REF, p.vol.lat, p.vol.lon, lut, ai) }
        val px = tiles.sumOf { it.w * it.h }
        println("render 9 tiles single-thread ${(System.nanoTime() - t1) / 1_000_000} ms; ${px} px = %.1f MB ARGB per full frame".format(px * 4 / 1e6))
        val half = L2.layout(p.vol.lat, p.vol.lon, coreM = 500.0, outerM = 1000.0); println("half-res frame %.1f MB; 10-frame loop ≈ %.0f MB of bitmaps".format(half.sumOf { it.w * it.h } * 4 / 1e6, (px + 9 * half.sumOf { it.w * it.h }) * 4 / 1e6))
    }
}

fun Cut.addElPublic(e: Float) = addEl(e)
