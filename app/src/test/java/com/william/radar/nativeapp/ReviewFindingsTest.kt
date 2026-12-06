package com.william.radar.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.*

/** Gates for the Nov 2 2026 independent review findings (harness in ReviewHarness.kt / ReviewAzFix.kt / ReviewHard.kt). */
class ReviewFindingsTest {
    private val sample by lazy { Fix.ktlx1101() }   // v0.4.4: manifest fixture (was a classpath resource)
    private val lat0 = 35.3333625793457; private val lon0 = -97.27776336669922
    private fun radials(p: L2.Parser) = p.vol.cuts.values.sumOf { it.radials.size }

    // ---------- finding 2: geometry ----------
    @Test fun geodesyMatchesPyproj() {
        // reference points: pyproj Geod(ellps='WGS84').fwd from KTLX (generated Nov 2 2026)
        val ref = listOf(Triple(90.25, 100e3, 35.324427091 to -96.177960596), Triple(90.25, 230e3, 35.297861445 to -94.748821538),
            Triple(0.0, 230e3, 37.406071291 to -97.277763367), Triple(45.0, 400e3, 37.839994121 to -94.064901670),
            Triple(200.0, 460e3, 31.424571115 to -98.931285750), Triple(135.0, 50e3, 35.014063173 to -96.890404331),
            Triple(270.0, 300e3, 35.288352252 to -100.576279611))
        for ((az, s, ll) in ref) {
            val (la, lo) = L2.Geo.forward(lat0, lon0, az, s)
            val errM = hypot((la - ll.first) * 111_000, (lo - ll.second) * 111_000 * cos(Math.toRadians(la)))
            val inv = L2.Geo.inverse(lat0, lon0, ll.first, ll.second); val vin = L2.Geo.vincentyInverse(lat0, lon0, ll.first, ll.second)
            println("GEO az $az s ${s / 1000} km: forward err %.3f m | fast inverse s %.2f m err, az %.5f° err | Vincenty inverse s %.3f m, az %.6f°"
                .format(errM, inv[0] - s, inv[1] - az, vin[0] - s, vin[1] - az))
            assertTrue("forward", errM < 0.5)
            assertTrue("fast inverse range", abs(inv[0] - s) < 5.0)
            assertTrue("fast inverse azimuth", abs(((inv[1] - az + 540) % 360) - 180) < 0.002)
            assertTrue("vincenty inverse", abs(vin[0] - s) < 0.01 && abs(((vin[1] - az + 540) % 360) - 180) < 1e-6)
        }
        // 4/3-earth beam: h ≈ r·sinθ + r²/(2·ae) = 2007 + 3114 ≈ 5120 m for 0.5° at 230 km; ground/slant round-trip
        val h = L2.Geo.height(230e3, 0.5); println("GEO beam height 0.5° @230 km %.0f m".format(h)); assertEquals(5120.0, h, 30.0)
        for (r in listOf(10e3, 100e3, 230e3, 460e3)) assertEquals(r, L2.Geo.slant(L2.Geo.ground(r, 0.5), 0.5), 0.01)
    }

    @Test fun renderedBeamIsWhereTheGeodesicSaysAtAllRanges() {
        // This probe paints one long radial so it can check geodesic placement. The interference filter would treat
        // that as a spoke and mask it; v0.4.4 draws with filter = false (no global switch).
        for (azc in listOf(90.25, 45.25, 180.25)) {
            val c = Cut(1); c.complete = true; c.momentNames += "REF"; val ng = 1840
            for (i in 0 until 720) { val az = i * 0.5f + 0.25f; val moms = arrayOfNulls<Moment>(L2.MOMENTS.size)
                moms[L2.REF] = Moment(ng, 125, 250, 2f, 66f, ByteArray(ng) { if (abs(az - azc) < 0.01) 100 else 0 }, null)
                c.radials += Radial(az, 1, 0, 1, 0f, moms) }
            c.addElPublic(0.5f)
            val ai = L2.azIndex(c); val lut = IntArray(256) { if (it == 100) -1 else 0 }
            for (s in listOf(50e3, 100e3, 150e3, 230e3, 300e3, 400e3)) {
                val (tl, tlon) = L2.Geo.forward(lat0, lon0, azc, s)
                // across-beam profile: a thin tile perpendicular-ish to the beam (column for E-W beams, row for N-S beams)
                val ns = abs(cos(Math.toRadians(azc))) > 0.9
                val t = if (!ns) L2.Tile(tl + 0.05, tl - 0.05, tlon - 0.00005, tlon + 0.00005, 1, 1000) else L2.Tile(tl + 0.00005, tl - 0.00005, tlon - 0.06, tlon + 0.06, 1200, 1)
                L2.render(t, c, L2.REF, lat0, lon0, lut, ai, filter = false)
                val idx = t.px.indices.filter { t.px[it] != 0 }; assertTrue("beam drawn at $azc/$s", idx.isNotEmpty())
                val off = if (!ns) { val yc = idx.average() + 0.5; val la = t.north - (t.north - t.south) * yc / t.h; (la - tl) * 111_195 }
                          else { val xc = idx.average() + 0.5; val lo = t.west + (t.east - t.west) * xc / t.w; (lo - tlon) * 111_195 * cos(Math.toRadians(tl)) }
                // perpendicular offset only matters for the 45° beam's column cut: convert to across-beam distance
                val across = if (azc == 45.25) off * sin(Math.toRadians(azc)) else off
                println("BEAM az $azc s ${(s / 1000).toInt()} km: drawn centre off by %+.0f m (beam width %.0f m)".format(across, s * Math.toRadians(0.5)))
                assertTrue("az $azc at ${s / 1000} km off ${across.roundToInt()} m", abs(across) < 60 + 0.05 * s * Math.toRadians(0.5))
            }
        }
    }

    // ---------- finding 1: azimuth binning ----------
    @Test fun everyRadialDrawnNoRotation() {
        val p = L2.Parser(); p.feed(sample)
        for ((m, el) in listOf(L2.REF to 0.5f, L2.VEL to 0.5f, L2.REF to 1.8f, L2.VEL to 6.4f)) {
            val c = L2.pickCut(p.vol, el, m)!!; val ai = L2.azIndex(c)
            val own = IntArray(c.radials.size); ai.forEach { if (it >= 0) own[it]++ }
            var se = 0.0; var sa = 0.0; var nb = 0; var mx = 0.0
            for (b in ai.indices) { val r = ai[b]; if (r < 0) continue; var d = (b + 0.5) / L2.AZ_PER_DEG - c.radials[r].az; if (d > 180) d -= 360; if (d < -180) d += 360; se += d; sa += abs(d); mx = max(mx, abs(d)); nb++ }
            val holes = ai.count { it < 0 }
            // pixel→radial angular error: ideal nearest-radial assignment gives mean |err| = spacing/4, max = spacing/2 (+ half a 0.1° bin)
            val sp = if (c.radials[0].azRes == 2) 1.0 else 0.5
            println("AZ ${L2.MOMENTS[m]} cut ${c.elNum} (${c.radials.size} radials): never drawn ${own.count { it == 0 }}, empty bins $holes, mean bin-centre offset %+.4f° (rotation), mean |offset| %.4f° (ideal %.3f), max %.3f°".format(se / nb, sa / nb, sp / 4, mx))
            assertEquals(0, own.count { it == 0 }); assertEquals(0, holes)
            assertTrue("no rotation beyond 0.1° bin quantisation", abs(se / nb) < 0.5 / L2.AZ_PER_DEG); assertTrue(sa / nb < sp / 4 + 0.01); assertTrue(mx < sp / 2 + 0.1)
        }
    }

    // ---------- finding 3: corrupt data ----------
    private fun recordOffset(k: Int): Int { val bb = ByteBuffer.wrap(sample); var o = 24; repeat(k) { o += 4 + abs(bb.getInt(o)) }; return o }
    @Test fun damagedRecordIsSkippedNotFatal() {
        val whole = radials(L2.Parser().also { it.feed(sample) })
        val o = recordOffset(5); val sz = abs(ByteBuffer.wrap(sample).getInt(o))
        val bad = sample.copyOf(); for (j in 0 until 64) bad[o + 4 + sz / 2 + j] = (bad[o + 4 + sz / 2 + j].toInt() xor 0x5A).toByte()
        for (step in listOf(bad.size, 997, 65_536)) {
            val p = L2.Parser(); var i = 0; while (i < bad.size) { val n = min(step, bad.size - i); p.feed(bad.copyOfRange(i, i + n)); i += n }
            println("CORRUPT bzip2 damage in record 5 (feed $step): radials ${radials(p)}/$whole, warnings ${p.warnings} '${p.lastWarning}'")
            assertTrue(p.warnings >= 1); assertTrue(radials(p) >= whole - 240); assertTrue(p.vol.complete)
        }
    }
    @Test fun bogusLengthRecovers() {
        val whole = radials(L2.Parser().also { it.feed(sample) })
        val o = recordOffset(5)
        for (bogus in listOf(30_000_000, 4_000_000, 100, 0)) {
            val bad = sample.copyOf(); ByteBuffer.wrap(bad).putInt(o, bogus)
            for (step in listOf(bad.size, 997)) {
                val p = L2.Parser(); var i = 0; while (i < bad.size) { val n = min(step, bad.size - i); p.feed(bad.copyOfRange(i, i + n)); i += n }
                println("CORRUPT length word $bogus at record 5 (feed $step): radials ${radials(p)}/$whole, warnings ${p.warnings} '${p.lastWarning}'")
                assertTrue(p.warnings >= 1); assertTrue("bogus $bogus step $step", radials(p) >= whole - 240); assertTrue(p.vol.complete)
            }
        }
        // garbage inserted between records → resync, nothing lost
        val o2 = recordOffset(7); val junk = ByteArray(5000) { (it * 37 + 11).toByte() }
        val bad = sample.copyOfRange(0, o2) + junk + sample.copyOfRange(o2, sample.size)
        val p = L2.Parser(); p.feed(bad)
        println("CORRUPT 5000 junk bytes before record 7: radials ${radials(p)}/$whole, warnings ${p.warnings} '${p.lastWarning}'")
        assertEquals(whole, radials(p)); assertTrue(p.warnings >= 1)
        // a clean file raises no warnings
        assertEquals(0, L2.Parser().also { it.feed(sample) }.warnings)
    }

    // ---------- finding 4: dealias stress (real-data gates are DealiasRegressionTest) ----------
    @Test fun hardStressNoInflation() {
        val vn = 27.8f; val az0 = 270.0; val r0 = 45.0; var worst = 0; var worstWrong = 0
        for (seed in 1..8) for ((vt, holeKm) in listOf(45.0 to 1.5, 60.0 to 2.0, 70.0 to 2.5)) {
            val rnd = java.util.Random(seed.toLong()); val cx = r0 * sin(Math.toRadians(az0)); val cy = r0 * cos(Math.toRadians(az0))
            fun truth(az: Double, km: Double): Double { val a = Math.toRadians(az); val x = km * sin(a); val y = km * cos(a); val dx = x - cx; val dy = y - cy; val d = hypot(dx, dy)
                val rc = 0.7; val sp = if (d < 1e-6) 0.0 else if (d <= rc) vt * d / rc else vt * rc / d
                var u = -20 * sin(Math.toRadians(210.0)) + sp * (-dy / max(d, 1e-6)); var v = -20 * cos(Math.toRadians(210.0)) + sp * (dx / max(d, 1e-6))
                if (dx > -6 && dx < 0 && dy > -6 && dy < 1) { u += 25.0; v -= 5.0 }
                return u * sin(a) + v * cos(a) }
            val c = Cut(1); c.complete = true; c.momentNames += "VEL"; c.maxGates[L2.VEL] = 920; val tr = Array(720) { FloatArray(920) }
            for (i in 0 until 720) { val az = i * 0.5 + 0.25
                val d = ShortArray(920) { g -> val km = 2.0 + g * 0.25; val t = truth(az, km).toFloat(); tr[i][g] = t
                    val a = Math.toRadians(az); val dd = hypot(km * sin(a) - cx, km * cos(a) - cy)
                    val pNoise = if (dd < holeKm) 0.45 else if (dd < holeKm * 2) 0.15 else 0.02
                    if (g < 8) 0 else if (dd < holeKm && rnd.nextDouble() < 0.25) { tr[i][g] = Float.NaN; 0 }
                    else if (rnd.nextDouble() < pNoise) { tr[i][g] = Float.NaN; (((rnd.nextDouble() * 2 - 1) * vn) * 2 + 1000).roundToInt().toShort() }
                    else { val w = 2 * vn; val al = t - w * ((t / w).roundToInt()); (al * 2 + 1000).roundToInt().toShort() } }
                val moms = arrayOfNulls<Moment>(L2.MOMENTS.size); moms[L2.VEL] = Moment(920, 2000, 250, 2f, 1000f, null, d)
                c.radials += Radial(az.toFloat(), 1, 0L, 1, vn, moms) }
            val out = L2.dealias(c); var bad = 0; var infl = 0
            for (i in out.indices) for (g in out[i].indices) { val v = out[i][g]; val t = tr[i][g]; if (v.isNaN() || t.isNaN()) continue
                if (abs(v - t) > 0.6) bad++; if (abs(v) > abs(t) + vn) infl++ }
            worst = max(worst, infl); worstWrong = max(worstWrong, bad)
        }
        println("HARD worst inflated $worst, worst wrong $worstWrong (of ~650k gates)")
        assertEquals(0, worst); assertTrue(worstWrong <= 130)
    }
    @Test fun liveVolumeNoExtremes() {
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(sample)
        val c = L2.pickCut(p.vol, 0.5f, L2.VEL)!!; val vn = c.radials.first { it.nyq > 0 }.nyq
        val raw = Array(c.radials.size) { i -> val mo = c.radials[i].moms[L2.VEL]!!; FloatArray(mo.ng) { g -> val r = mo.raw(g); if (r < 2) Float.NaN else mo.value(r) } }
        fun jumps(v: Array<FloatArray>) = v.sumOf { a -> var j = 0; var l = Float.NaN; for (x in a) { if (!x.isNaN() && !l.isNaN() && abs(x - l) > vn) j++; if (!x.isNaN()) l = x }; j }
        val app = L2.dealias(c); val ext = app.sumOf { a -> a.count { !it.isNaN() && abs(it) > 2 * vn } }
        println("LIVE jumps raw ${jumps(raw)} app ${jumps(app)}, |v|>2Vn $ext")
        assertEquals(0, ext); assertTrue(jumps(app) < jumps(raw))
    }
}
