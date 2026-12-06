package com.william.radar.nativeapp
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.*

/** v0.3.0 dealias regression: El Reno 31 May 2013 23:05 UTC (KTLX 230523) produced a bogus +150 kt streak from a
 *  double region shift across the couplet. Old algorithm = DA harness with L1=false, EXT=false (v0.2.1 behaviour). */
class DealiasRegressionTest {
    private fun load(f: File) = L2.Parser(L2Live.keepFor(0.5f)).also { it.feed(GZIPInputStream(f.inputStream()).readBytes()) }.vol
    private fun jumps(vals: Array<FloatArray>, vn: Float): Int { var j = 0
        vals.forEach { a -> var last = Float.NaN; for (v in a) { if (!v.isNaN() && !last.isNaN() && abs(v - last) > vn) j++; if (!v.isNaN()) last = v } }; return j }
    private fun extreme(vals: Array<FloatArray>, vn: Float) = vals.sumOf { a -> a.count { !it.isNaN() && abs(it) > 2 * vn } }
    private fun gateLL(v: Volume, c: Cut, i: Int, g: Int): Pair<Double, Double> { val r = c.radials[i]; val mo = r.moms[L2.VEL]!!
        val ll = L2.Geo.gate(v.lat, v.lon, r.az.toDouble(), (mo.first + g * mo.gs).toDouble(), c.el.toDouble()); return ll }

    @Test fun elReno2305NoDoubleShift() {
        val f = File("${Fix.L2}/elreno/KTLX20130531_230523_V06.gz"); Fix.require(f.exists())
        val v = load(f); val c = L2.pickCut(v, 0.5f, L2.VEL)!!; val vn = c.radials.first { it.nyq > 0 }.nyq
        DA.L1 = false; DA.EXT = false; val old = DA.dealias(c) { _, _ -> }; DA.L1 = true; DA.EXT = true
        val new = L2.dealias(c)
        // NWS damage-track position at 23:05:47 UTC (6:05 PM CDT) from the survey track interpolation
        val tLat = 35.4719; val tLon = -98.0645
        var nearExt = 0; var nearMax = 0f; var nearMin = 0f
        for (i in c.radials.indices) for (g in new[i].indices) { val x = new[i][g]; if (x.isNaN()) continue
            val (la, lo) = gateLL(v, c, i, g); val dk = hypot((la - tLat) * L2.KM_LAT, (lo - tLon) * L2.KM_LAT * cos(Math.toRadians(tLat)))
            if (dk < 10) { if (abs(x) > 2 * vn) nearExt++; nearMax = max(nearMax, x); nearMin = min(nearMin, x) } }
        val maxAll = new.maxOf { a -> a.filter { !it.isNaN() }.maxOfOrNull { abs(it) } ?: 0f } * L2.KT
        println("REG 230523 |v|>2Vn old ${extreme(old, vn)} new ${extreme(new, vn)} | near-track(10 km) >2Vn $nearExt, min/max ${(nearMin * L2.KT).roundToInt()}/${(nearMax * L2.KT).roundToInt()} kt | max|v| ${maxAll.roundToInt()} kt | jumps old ${jumps(old, vn)} new ${jumps(new, vn)}")
        assertTrue("old algorithm reproduced the bug", extreme(old, vn) > 100)
        assertTrue("near-track double shift", nearExt == 0)
        assertTrue("no +150 kt streak", maxAll < 140f)
        assertTrue("≤ 3 gates beyond 2Vn in the whole sweep", extreme(new, vn) <= 3)
        assertTrue("continuity not worse", jumps(new, vn) <= jumps(old, vn))
    }

    @Test fun allArchiveCasesNoRegression() {
        val fs = (File("${Fix.L2}/elreno").listFiles { f -> f.name.startsWith("KTLX") && f.name.endsWith("gz") }!!.sorted() +
            (File("${Fix.L2}/moore").listFiles { f -> f.name.endsWith("gz") }?.sorted() ?: emptyList()))
        Fix.require(fs.size >= 20)
        for (f in fs) { val c = L2.pickCut(load(f), 0.5f, L2.VEL) ?: continue; val vn = c.radials.first { it.nyq > 0 }.nyq
            DA.L1 = false; DA.EXT = false; val old = DA.dealias(c) { _, _ -> }; DA.L1 = true; DA.EXT = true
            val new = L2.dealias(c); val jo = jumps(old, vn); val jn = jumps(new, vn)
            val lo = new.minOf { a -> a.filter { !it.isNaN() }.minOrNull() ?: 0f } * L2.KT; val hi = new.maxOf { a -> a.filter { !it.isNaN() }.maxOrNull() ?: 0f } * L2.KT
            println("REG ${f.name.substring(4, 19)} jumps old $jo new $jn | >2Vn old ${extreme(old, vn)} new ${extreme(new, vn)} | min/max ${lo.roundToInt()}/${hi.roundToInt()} kt")
            assertTrue("${f.name} continuity", jn <= jo * 1.02 + 5)
            assertTrue("${f.name} extremes", extreme(new, vn) <= 3)
            // real El Reno cores must survive the extreme-value check
            if ("231434" in f.name) assertTrue("231434 inbound core kept", lo <= -115f)
            if ("232345" in f.name) assertTrue("232345 outbound peak kept", hi >= 100f)
        }
    }
}
