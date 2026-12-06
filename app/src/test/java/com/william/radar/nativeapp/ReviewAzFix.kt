// Adapted copy of the Nov 2 2026 review AzFix.kt (bin count read from the index; app uses 0.1° bins since v0.3.0).
package com.william.radar.nativeapp
import java.io.File
import kotlin.math.*
/** Proposed azIndex: each 0.5° bin goes to the radial whose centre is nearest the bin centre. */
fun azIndexNearest(c: Cut): IntArray {
    val ord = c.radials.indices.sortedBy { c.radials[it].az }; val az = ord.map { c.radials[it].az.toDouble() }
    return IntArray(720) { b -> val x = b * 0.5 + 0.25
        var k = az.binarySearch(x).let { if (it >= 0) it else -it - 1 }
        var best = -1; var bd = 9.0
        for (j in intArrayOf(k - 1, k, k + 1)) { val jj = ((j % ord.size) + ord.size) % ord.size; var d = abs(az[jj] - x); if (d > 180) d = 360 - d; if (d < bd) { bd = d; best = ord[jj] } }
        val r = c.radials[best]; if (bd <= (if (r.azRes == 1) 0.5 else 1.0)) best else -1 }
}
fun reviewAzFixMain(args: Array<String>) {
    val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(File(args[0]).readBytes())
    for (m in listOf(L2.REF, L2.VEL)) { val c = L2.pickCut(p.vol, 0.5f, m)!!
        for ((name, ai) in listOf("app azIndex" to L2.azIndex(c), "nearest-centre" to azIndexNearest(c))) {
            val own = IntArray(c.radials.size); ai.forEach { if (it >= 0) own[it]++ }
            var se = 0.0; var sa = 0.0; for (b in ai.indices) { val r = ai[b]; if (r < 0) continue; var d = (b + 0.5) * 360.0 / ai.size - c.radials[r].az; if (d > 180) d -= 360; if (d < -180) d += 360; se += d; sa += abs(d) }
            println("${L2.MOMENTS[m]} cut ${c.elNum} $name (${ai.size} bins): radials never drawn ${own.count { it == 0 }}/${c.radials.size}, mean bin−radial offset %+.3f°, mean |offset| %.3f°".format(se / ai.size, sa / ai.size)) } }
    val c7 = p.vol.cuts[7]
}
