package com.william.radar.nativeapp
import kotlin.math.*
object DA {
    var L1 = true
    var EXT = true
    var EXT_T = 2.0f
    var EXT_GROW = 1.5f
    /** Extreme-value check: a raw velocity is always within ±Vn, so |v| > 2Vn needs a fold of ±1 or more in the
     *  "outward" direction. For every 4-connected group of such gates the burden of proof is reversed: the group is
     *  pulled one fold toward zero unless its boundary clearly supports the extreme value (neighbours that are also
     *  far beyond Vn, e.g. a real tornado core). */
    fun extremeFix(out: Array<FloatArray>, noisy: Array<BooleanArray>, ord: List<Int>, ny: FloatArray) {
        val n = ord.size
        repeat(3) {
            val seen = Array(n) { BooleanArray(out[ord[it]].size) }
            fun ext(p: Int, g: Int, t: Float = EXT_T): Boolean { val i = ord[p]; return g >= 0 && g < out[i].size && !out[i][g].isNaN() && !noisy[i][g] && abs(out[i][g]) > t * ny[i] }
            var changed = 0
            for (p0 in 0 until n) for (g0 in out[ord[p0]].indices) { if (seen[p0][g0] || !ext(p0, g0)) continue
                val comp = ArrayList<Long>(); val st = ArrayDeque<Long>(); st.add((p0.toLong() shl 32) or g0.toLong()); seen[p0][g0] = true
                val sgn = sign(out[ord[p0]][g0])
                while (st.isNotEmpty()) { val x = st.removeLast(); comp += x; val p = (x shr 32).toInt(); val g = x.toInt()
                    for ((pp, gg) in arrayOf((p - 1 + n) % n to g, (p + 1) % n to g, p to g - 1, p to g + 1))
                        if (ext(pp, gg, EXT_GROW) && !seen[pp][gg] && sign(out[ord[pp]][gg]) == sgn) { seen[pp][gg] = true; st.add((pp.toLong() shl 32) or gg.toLong()) } }
                val diffs = ArrayList<Float>()
                for (x in comp) { val p = (x shr 32).toInt(); val g = x.toInt(); val v = out[ord[p]][g]
                    for ((pp, gg) in arrayOf((p - 1 + n) % n to g, (p + 1) % n to g, p to g - 1, p to g + 1)) { val i = ord[pp]
                        if (gg < 0 || gg >= out[i].size || out[i][gg].isNaN() || noisy[i][gg]) continue
                        if (abs(out[i][gg]) > EXT_GROW * ny[i] && sign(out[i][gg]) == sgn) continue
                        diffs += out[i][gg] - v } }
                val w = 2 * ny[ord[(comp[0] shr 32).toInt()]]; val k = -sgn.toInt()
                val keep = diffs.sumOf { abs(it).toDouble() } / max(1, diffs.size); val shift = diffs.sumOf { abs(it - k * w).toDouble() } / max(1, diffs.size)
                if (diffs.size < 3 || keep >= shift - 0.25 * w) { for (x in comp) out[ord[(x shr 32).toInt()]][x.toInt()] += k * w; changed++ } }
            if (changed == 0) return
        }
    }
    fun dealias(c: Cut, probe: (String, Array<FloatArray>) -> Unit): Array<FloatArray> {
        val n = c.radials.size
        val cutNyq = c.radials.firstOrNull { it.nyq > 0 }?.nyq ?: 0f
        val raw = Array(n) { i -> val mo = c.radials[i].moms.getOrNull(L2.VEL); if (mo == null) FloatArray(0) else FloatArray(mo.ng) { g -> val r = mo.raw(g); if (r < 2) Float.NaN else mo.value(r) } }
        if (cutNyq <= 0f || n < 3) return raw
        val ny = FloatArray(n) { c.radials[it].nyq.takeIf { v -> v > 0 } ?: cutNyq }
        val ord = (0 until n).sortedBy { c.radials[it].az }
        // Coherence mask: aliasing preserves the phase φ = π·v/Vn, noise does not. Gates whose 3×5 neighbourhood has
        // mean resultant length < 0.6 (or < 6 neighbours) are treated as noise: they are not unfolded and never used as references.
        val pos = IntArray(n).also { p -> ord.forEachIndexed { k, i -> p[i] = k } }
        val cs = Array(n) { i -> FloatArray(raw[i].size) { g -> val v = raw[i][g]; if (v.isNaN()) Float.NaN else cos(PI * v / ny[i]).toFloat() } }
        val sn = Array(n) { i -> FloatArray(raw[i].size) { g -> val v = raw[i][g]; if (v.isNaN()) Float.NaN else sin(PI * v / ny[i]).toFloat() } }
        val noisy = Array(n) { i -> BooleanArray(raw[i].size) }
        for (i in 0 until n) { val nb = intArrayOf(ord[(pos[i] - 1 + n) % n], i, ord[(pos[i] + 1) % n])
            for (g in raw[i].indices) { if (raw[i][g].isNaN()) continue
                var sc = 0f; var ss = 0f; var k = 0
                for (j in nb) for (d in -2..2) { val q = cs[j].getOrNull(g + d) ?: continue; if (!q.isNaN()) { sc += q; ss += sn[j][g + d]; k++ } }
                noisy[i][g] = k < 6 || hypot(sc, ss) / k < 0.6f } }
        fun unfold(v: Float, ref: Float, vn: Float): Float = v + 2 * vn * ((ref - v) / (2 * vn)).roundToInt()
        val out = Array(n) { FloatArray(raw[it].size) { Float.NaN } }
        // start radial: lowest gate-to-gate wrapped shear with plenty of data
        var start = ord[0]; var best = Double.MAX_VALUE
        for (i in ord) { val a = raw[i]; var s = 0.0; var k = 0; var last = Float.NaN
            for (v in a) if (!v.isNaN()) { if (!last.isNaN()) { var d = v - last; val w = 2 * ny[i]; d -= w * (d / w).roundToInt(); s += abs(d); k++ }; last = v }
            // prefer smooth radials with small |v| (near-perpendicular to the flow → least likely to be aliased)
            if (k > 50) { var av = 0.0; for (v in a) if (!v.isNaN()) av += abs(v); val m = s / k + 0.15 * av / k; if (m < best) { best = m; start = i } } }
        val startPos = ord.indexOf(start)
        for (step in 0 until n) {
            val i = ord[(startPos + step) % n]; val a = raw[i]; val o = out[i]; val vn = ny[i]
            val p = if (step == 0) null else out[ord[(startPos + step - 1) % n]]
            val win = FloatArray(5); var wn = 0; var wk = 0; var lastG = -100
            for (g in a.indices) { val v = a[g]; if (v.isNaN()) continue
                if (noisy[i][g]) { o[g] = v; continue }
                if (g - lastG > 12) { wn = 0; wk = 0 }
                var az = Float.NaN
                if (p != null) { val pn = noisy[ord[(startPos + step - 1) % n]]; var s = 0f; var k = 0; for (d in -2..2) { val q = p.getOrNull(g + d) ?: continue; if (!q.isNaN() && !pn[g + d]) { s += q; k++ } }; if (k > 0) az = s / k }
                var rad = Float.NaN; if (wn > 0) { var sm = 0f; for (q in 0 until wn) sm += win[q]; rad = sm / wn }
                val ref = when { !az.isNaN() && !rad.isNaN() -> 0.5f * (az + rad); !az.isNaN() -> az; !rad.isNaN() -> rad; else -> v }
                val u = unfold(v, ref, vn); o[g] = u
                win[wk] = u; wk = (wk + 1) % 5; if (wn < 5) wn++; lastG = g }
        }
        probe("unfold", out)
        // consistency passes: pull gates that disagree with their 3x5 neighbourhood mean by > Nyquist
        repeat(2) {
            for (ps in 0 until n) { val i = ord[ps]; val o = out[i]; val vn = ny[i]
                val ji = intArrayOf(ord[(ps - 1 + n) % n], i, ord[(ps + 1) % n])
                for (g in o.indices) { val v = o[g]; if (v.isNaN() || noisy[i][g]) continue
                    var s = 0f; var k = 0
                    for (j in ji) for (d in -2..2) { if (j == i && d == 0) continue; val q = out[j].getOrNull(g + d) ?: continue; if (!q.isNaN() && !noisy[j][g + d]) { s += q; k++ } }
                    if (k >= 4) { val m = s / k; if (abs(v - m) > vn) o[g] = unfold(v, m, vn) } } }
        }
        probe("consistency", out)
        // region pass: label connected regions of equal fold count; a region whose boundary disagrees with its
        // neighbours by more than Vn on average is shifted by 2Vn (smallest regions first; the largest region is the anchor).
        regionFix(out, raw, noisy, ord, ny); probe("region1", out); regionFix(out, raw, noisy, ord, ny); probe("region2", out)
        if (EXT) { extremeFix(out, noisy, ord, ny); probe("extreme", out) }
        // global sanity: over a full sweep the azimuthal mean of a mostly-uniform wind is ~0 (VAD), so a
        // whole-field offset of k·2Vn means the start radial was aliased → remove it.
        // Only trusted with near-full azimuthal coverage (mean of 10° sector means, ≥32 of 36 sectors with data).
        val ss = DoubleArray(36); val sc = IntArray(36)
        for (i in 0 until n) { val sec = ((c.radials[i].az / 10).toInt()).coerceIn(0, 35); out[i].forEachIndexed { g, v -> if (!v.isNaN() && !noisy[i][g]) { ss[sec] += v; sc[sec]++ } } }
        val have = (0 until 36).filter { sc[it] >= 50 }
        if (have.size >= 32) { val mean = have.sumOf { ss[it] / sc[it] } / have.size; val k = (mean / (2 * cutNyq)).roundToInt()
            if (k != 0) for (i in 0 until n) { val o = out[i]; val w = 2 * ny[i] * k; for (g in o.indices) if (!o[g].isNaN() && !noisy[i][g]) o[g] -= w } }
        probe("global", out)
        return out
    }

    private fun regionFix(out: Array<FloatArray>, raw: Array<FloatArray>, noisy: Array<BooleanArray>, ord: List<Int>, ny: FloatArray) {
        val n = ord.size; val off = IntArray(n + 1); for (p in 0 until n) off[p + 1] = off[p] + out[ord[p]].size
        val lab = IntArray(off[n]) { -1 }
        fun ok(p: Int, g: Int): Boolean { val i = ord[p]; return g >= 0 && g < out[i].size && !out[i][g].isNaN() && !noisy[i][g] }
        fun fold(p: Int, g: Int): Int { val i = ord[p]; return ((out[i][g] - raw[i][g]) / (2 * ny[i])).roundToInt() }
        val members = ArrayList<IntArray>()   // packed (p, g) lists
        val stack = IntArray(off[n]); val buf = ArrayList<Int>()
        for (p0 in 0 until n) for (g0 in out[ord[p0]].indices) { if (!ok(p0, g0) || lab[off[p0] + g0] >= 0) continue
            val id = members.size; val k = fold(p0, g0); var sp = 0; buf.clear()
            lab[off[p0] + g0] = id; stack[sp++] = off[p0] + g0
            while (sp > 0) { val x = stack[--sp]; buf += x
                var p = java.util.Arrays.binarySearch(off, x).let { if (it >= 0) it else -it - 2 }; while (off[p + 1] == off[p]) p++
                val g = x - off[p]
                for ((pp, gg) in arrayOf((p - 1 + n) % n to g, (p + 1) % n to g, p to g - 1, p to g + 1))
                    if (ok(pp, gg) && lab[off[pp] + gg] < 0 && fold(pp, gg) == k) { lab[off[pp] + gg] = id; stack[sp++] = off[pp] + gg } }
            members += buf.toIntArray() }
        if (members.size < 2) return
        val big = members.indices.maxBy { members[it].size }
        fun pg(x: Int): Pair<Int, Int> { var p = java.util.Arrays.binarySearch(off, x).let { if (it >= 0) it else -it - 2 }; while (off[p + 1] == off[p]) p++; return p to x - off[p] }
        for (id in members.indices.sortedBy { members[it].size }) { if (id == big) continue
            var sum = 0.0; var cnt = 0; val diffs = ArrayList<Float>()
            for (x in members[id]) { val (p, g) = pg(x); val v = out[ord[p]][g]
                for ((pp, gg) in arrayOf((p - 1 + n) % n to g, (p + 1) % n to g, p to g - 1, p to g + 1))
                    if (ok(pp, gg) && lab[off[pp] + gg] != id) { sum += out[ord[pp]][gg] - v; cnt++; diffs += out[ord[pp]][gg] - v } }
            if (cnt < 3) continue
            val (p0, _) = pg(members[id][0]); val w = 2 * ny[ord[p0]]
            val k = if (!L1) (sum / cnt / w).roundToInt() else {
                // L1 boundary cost: a couplet boundary (inbound one side, outbound the other) has a large mean jump that no
                // shift removes; only shift when it clearly reduces the total |jump| across the boundary.
                var sa = 0.0; for (x in members[id]) { val (p, g) = pg(x); sa += out[ord[p]][g] }; val mean = sa / members[id].size
                fun score(k: Int) = diffs.sumOf { abs(it - k * w).toDouble() } / cnt + 0.5 * abs(mean + k * w)
                val kb = (-2..2).minBy { score(it) }; if (kb != 0 && score(kb) < score(0) - 0.25 * w) kb else 0 }
            if (k != 0) for (x in members[id]) { val (p, g) = pg(x); out[ord[p]][g] += k * w }
        }
    }


}
