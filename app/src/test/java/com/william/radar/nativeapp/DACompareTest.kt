package com.william.radar.nativeapp
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.*
/** Compare app dealias (mean region shift) vs prototype L1 region shift on archive cases. */
class DACompareTest {
    private fun jumps(c: Cut, vals: Array<FloatArray>, vn: Float): Int { var j = 0
        vals.forEach { a -> var last = Float.NaN; for (v in a) { if (!v.isNaN() && !last.isNaN() && abs(v - last) > vn) j++; if (!v.isNaN()) last = v } }; return j }
    private fun extreme(c: Cut, vals: Array<FloatArray>, vn: Float) = vals.sumOf { a -> a.count { !it.isNaN() && abs(it) > 2 * vn } }
    private fun mm(a: Array<FloatArray>): String { var lo = 0f; var hi = 0f; a.forEach { r -> r.forEach { if (!it.isNaN()) { lo = min(lo, it); hi = max(hi, it) } } }; return "${(lo * L2.KT).roundToInt()}/${(hi * L2.KT).roundToInt()}" }
    @Test fun compare() {
        val fs = (File("${Fix.L2}/elreno").listFiles { f -> f.name.startsWith("KTLX") && f.name.endsWith("gz") }!!.sorted() +
            (File("${Fix.L2}/moore").listFiles { f -> f.name.endsWith("gz") }?.sorted() ?: emptyList()))
        Fix.require(fs.isNotEmpty())
        for (f in fs) { val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(GZIPInputStream(f.inputStream()).readBytes())
            val c = L2.pickCut(p.vol, 0.5f, L2.VEL) ?: continue; val vn = c.radials.first { it.nyq > 0 }.nyq
            val app = L2.dealias(c); DA.L1 = true; val l1 = DA.dealias(c) { _, _ -> }
            var diff = 0; app.forEachIndexed { i, a -> a.forEachIndexed { g, x -> if (!x.isNaN() && abs(x - l1[i][g]) > 1) diff++ } }
            println("CMP ${f.name.substring(4, 19)} jumps app ${jumps(c, app, vn)} L1 ${jumps(c, l1, vn)} | |v|>2Vn app ${extreme(c, app, vn)} L1 ${extreme(c, l1, vn)} | gates differing $diff | min/max app ${mm(app)} L1 ${mm(l1)}") }
    }
}
