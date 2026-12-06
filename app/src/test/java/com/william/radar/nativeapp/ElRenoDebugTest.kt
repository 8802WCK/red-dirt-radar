package com.william.radar.nativeapp
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.*
class ElRenoDebugTest {
    @Test fun dump() {
        val f = File(System.getProperty("elreno.vol") ?: "${Fix.L2}/elreno/KTLX20130531_230523_V06.gz"); Fix.require(f.exists())
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(GZIPInputStream(f.inputStream()).readBytes()); val v = p.vol
        val c = L2.pickCut(v, 0.5f, L2.VEL)!!; val dv = L2.dealias(c); val probes = ArrayList<Pair<String, Array<FloatArray>>>()
        DA.dealias(c) { n, o -> probes += n to Array(o.size) { o[it].copyOf() } }
        val lat = (System.getProperty("elreno.lat") ?: "35.4545").toDouble(); val lon = (System.getProperty("elreno.lon") ?: "-98.0415").toDouble()
        val dy = (lat - v.lat) * L2.KM_LAT; val dx = (lon - v.lon) * L2.KM_LAT * cos(Math.toRadians(v.lat))
        val az = (Math.toDegrees(atan2(dx, dy)) + 360) % 360; val rk = hypot(dx, dy)
        val ord = c.radials.indices.sortedBy { c.radials[it].az }; val k0 = ord.indexOfFirst { c.radials[it].az >= az }
        val mo = c.radials[ord[k0]].moms[L2.VEL]!!; val g0 = ((rk * 1000 / cos(Math.toRadians(c.el.toDouble())) - mo.first) / mo.gs).roundToInt()
        println("az $az range $rk gate $g0 nyq ${c.radials[0].nyq}")
        for (k in k0 - 8..k0 + 8) { val i = ord[(k + ord.size) % ord.size]; val m = c.radials[i].moms[L2.VEL]!!
            val sb = StringBuilder("%6.2f ".format(c.radials[i].az))
            for (g in g0 - 10..g0 + 10) { val r = m.raw(g); sb.append(if (r < 2) "   . /   . " else "%4d/%4d  ".format((m.value(r) * L2.KT).roundToInt(), (dv[i][g] * L2.KT).roundToInt())) }
            println(sb) }
        DA.L1 = true; val l1 = DA.dealias(c) { st, a -> println("STAGE $st bad=" + c.radials.indices.sumOf { i -> a[i].count { !it.isNaN() && abs(it) > 2 * c.radials[i].nyq } }) }
        val bad = c.radials.indices.flatMap { i -> l1[i].indices.filter { g -> !l1[i][g].isNaN() && abs(l1[i][g]) > 2 * c.radials[i].nyq }.map { g -> i to g } }
        println("BAD ${bad.size}: " + bad.groupBy { (i, g) -> "%.0f°/%.0fkm".format(c.radials[i].az, (c.radials[i].moms[L2.VEL]!!.first + g * 250) / 1000.0) }.map { (k, v) -> "$k x${v.size} raw ${v.first().let { (i, g) -> (c.radials[i].moms[L2.VEL]!!.let { m -> m.value(m.raw(g)) } * L2.KT).roundToInt() }} out ${v.first().let { (i, g) -> (l1[i][g] * L2.KT).roundToInt() }}" }.take(60).joinToString("; "))
        val tgt = ord.filter { abs(c.radials[it].az - 281.4f) < 0.35f }
        for ((n, o) in probes) { var f2 = 0; o.forEachIndexed { i, a -> val m = c.radials[i].moms[L2.VEL]!!; a.forEachIndexed { g, x -> val r = m.raw(g); if (r >= 2 && !x.isNaN() && abs(x - m.value(r)) > 3 * c.radials[i].nyq) f2++ } }
            println("$n: |fold|>=2 gates $f2; probe " + tgt.joinToString { i -> (g0 + 8..g0 + 10).joinToString("/") { g -> (o[i][g] * L2.KT).roundToInt().toString() } }) }
    }
}
