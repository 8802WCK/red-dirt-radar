package com.william.radar.nativeapp

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/** v0.5.0: "Smooth" radar (RadarScope-style). Each pixel's value is interpolated between the 2 × 2 gates around it
 *  (bilinear in range and azimuth) instead of taking the nearest gate, then coloured with the same table. Rules, so the
 *  picture stays honest:
 *  1. The nearest gate decides whether a pixel is drawn at all, exactly as Classic: below threshold, range folded, outside
 *     the sweep or hidden by the interference mask → the Classic colour (transparent / folded purple). Echo edges, holes
 *     and range-folded areas stay where Classic draws them; nothing is smoothed into an empty gate.
 *     A gate the colour table hides (REF below 5 dBZ) counts as empty too.
 *  2. Only filled, unmasked, visible neighbour gates take part (weights renormalised), so edges are not dragged toward
 *     "no data" and a drawn pixel never turns transparent: Smooth draws exactly the pixels Classic draws.
 *  3. VEL / SRV: a neighbour more than half the radial's Nyquist velocity away from the nearest gate is left out. A fold
 *     boundary (a jump of nearly 2 × Nyquist) is never blended into a false zero line, and strong real shear stays crisp.
 *  4. The result is a weighted average of the gates used, so it always lies between their min and max: no new extremes,
 *     no sign change that the gates themselves do not have, so no invented couplets.
 *  5. Azimuth neighbours come from the radials sorted by azimuth (wrap at 0/360 handled); radials further apart than
 *     1.5 × their nominal spacing (missing radials, sector edges) are not bridged. r2: a radial closer than ¼ spacing
 *     (an overlap radial, often at the start/end of a sweep) is skipped and the next one used.
 *  The raw data is never changed and the tap readout still reads the real gate (L2.sampleGate). Pure Kotlin, same
 *  geometry and geometry cache as L2.render, unit-tested on the box against Classic and real volumes. */
object Smooth {
    /** VEL/SRV neighbours further than this fraction of the radial's Nyquist from the nearest gate are left out. */
    const val FOLD_FRACTION = 0.5f
    /** Used when a radial carries no Nyquist velocity (m/s). */
    const val FOLD_DEFAULT_MS = 8f
    /** Azimuth neighbours are bridged up to this many nominal spacings. */
    const val GAP_SPACINGS = 1.5
    /** r2: a neighbour closer than this many nominal spacings is a duplicate (overlap radial) and is skipped. */
    const val DUP_SPACINGS = 0.25

    /** Radials of one cut sorted by azimuth. */
    class Ring(c: Cut) {
        val n = c.radials.size
        /** ring position → radial index */
        val ord: IntArray = c.radials.indices.sortedBy { (c.radials[it].az.toDouble() % 360.0 + 360.0) % 360.0 }.toIntArray()
        /** radial index → ring position */
        val pos = IntArray(n).also { p -> ord.forEachIndexed { k, ri -> p[ri] = k } }
        private val az = DoubleArray(n) { (c.radials[ord[it]].az.toDouble() % 360.0 + 360.0) % 360.0 }
        private val nominal = DoubleArray(n) { if (c.radials[ord[it]].azRes == 1) 0.5 else 1.0 }
        /** The radial on the other side of [azDeg] from radial [ri], or -1 (single radial, duplicate azimuth or a gap).
         *  out[0] = that radial's weight, 0..0.5 (the nearest radial keeps the rest). */
        fun partner(ri: Int, azDeg: Double, out: DoubleArray): Int {
            out[0] = 0.0
            if (n < 2) return -1
            val p = pos[ri]
            val d = ((azDeg - az[p]) % 360.0 + 540.0) % 360.0 - 180.0          // signed, −180..180
            val dir = if (d >= 0) 1 else -1
            var q = (p + dir + n) % n
            fun spanTo(k: Int) = if (dir > 0) ((az[k] - az[p]) % 360.0 + 360.0) % 360.0 else ((az[p] - az[k]) % 360.0 + 360.0) % 360.0
            var span = spanTo(q)
            // r2 (Claude rec. 3): a radial closer than 1/4 of the nominal spacing is an overlap/duplicate of this one (sweeps
            // can close with a few overlapping radials): skip it and take the next radial on that side
            var steps = 1
            while (span < DUP_SPACINGS * nominal[p] && steps < n - 1) { q = (q + dir + n) % n; span = spanTo(q); steps++ }
            if (span < DUP_SPACINGS * nominal[p] || span > GAP_SPACINGS * maxOf(nominal[p], nominal[q])) return -1
            out[0] = minOf(abs(d) / span, 0.5)
            return ord[q]
        }
    }

    /** VEL/SRV neighbour limit for radial [ri] (m/s), or 0 = no limit (REF, SW). */
    fun foldLimit(c: Cut, m: Int, ri: Int): Float =
        if (L2.momentOf(m) != L2.VEL) 0f else (c.radials[ri].nyq.takeIf { it > 0f } ?: (FOLD_DEFAULT_MS / FOLD_FRACTION)) * FOLD_FRACTION

    /** Smoothed value at slant range [rr] (m) and azimuth [azDeg] whose nearest gate is ([ri], [gi]) and is filled and
     *  not masked (the caller checked). [tmp] is a scratch array of size ≥ 1. */
    fun value(c: Cut, m: Int, ring: Ring, ri: Int, gi: Int, rr: Double, azDeg: Double, mk: SpikeMask?, foldLim: Float, lut: IntArray, tmp: DoubleArray): Float {
        val moN = c.radials[ri].moms[m]!!
        val vN = moN.value(moN.raw(gi))
        val rj = ring.partner(ri, azDeg, tmp); val t = if (rj >= 0) tmp[0] else 0.0
        var sw = 0.0; var sv = 0.0
        for (k in 0 until 4) {
            val r = if (k < 2) ri else rj
            if (r < 0) continue
            val wa = if (k < 2) 1.0 - t else t
            if (wa <= 0.0) continue
            val mo = (if (r == ri) moN else c.radials[r].moms.getOrNull(m)) ?: continue
            val u = (rr - mo.first) / mo.gs
            val gb = floor(u).toInt(); val f = u - gb
            val g = gb + (k and 1)
            val w = wa * (if ((k and 1) == 0) 1.0 - f else f)
            if (w <= 0.0 || g < 0 || g >= mo.ng) continue
            val raw = mo.raw(g); if (raw < 2 || raw >= lut.size || lut[raw] == 0) continue   // empty, folded, or hidden by the table
            if (mk != null && mk.masked(r, g)) continue
            val v = mo.value(raw)
            if (foldLim > 0f && abs(v - vN) > foldLim) continue
            sw += w; sv += w * v
        }
        return if (sw > 0.0) (sv / sw).toFloat() else vN
    }

    /** v0.6.0 soft edges: half-width of the coverage band around 0.5 that fades from transparent to opaque. */
    const val EDGE_BAND = 0.15

    /** v0.6.0 (soft edges, RadarScope-like): colour of the point at slant range [rr], azimuth [azDeg], nearest radial
     *  [ri], drawn from the bilinear 2 × 2 gates around it WITHOUT Classic's nearest-gate cut-out:
     *  - coverage = bilinear weight of the drawable gates (filled, visible in the table, not masked); for VEL/SRV the
     *    range-folded gates count too and win the colour when they outweigh the data;
     *  - alpha = smoothstep over coverage 0.35…0.65, so echo edges and holes become smooth curves at gate scale instead
     *    of bin stair-steps; a lone gate still shows (its centre has coverage 1);
     *  - the value is the weighted mean of the drawable gates; VEL/SRV leave out gates more than the fold limit away
     *    from the heaviest gate (rule 3), so a fold is never blended. Where the nearest gate is drawable the heaviest gate
     *    IS the nearest gate, so the colour equals the sharp Smooth colour (asserted on real sweeps).
     *  Returns ARGB (0 = nothing). */
    fun softColor(c: Cut, m: Int, ring: Ring, ri: Int, rr: Double, azDeg: Double, mk: SpikeMask?, lut: IntArray, tmp: DoubleArray, wv: DoubleArray, vv: FloatArray, mi: IntArray): Int {
        val rj = ring.partner(ri, azDeg, tmp); val t = if (rj >= 0) tmp[0] else 0.0
        val vel = L2.momentOf(m) == L2.VEL
        var cov = 0.0; var rf = 0.0; var best = -1; var bw = 0.0
        for (k in 0 until 4) {
            wv[k] = 0.0
            val r = if (k < 2) ri else rj
            if (r < 0) continue
            val wa = if (k < 2) 1.0 - t else t
            if (wa <= 0.0) continue
            val mo = c.radials[r].moms.getOrNull(m) ?: continue
            val u = (rr - mo.first) / mo.gs
            val gb = floor(u).toInt(); val f = u - gb
            val g = gb + (k and 1)
            val w = wa * (if ((k and 1) == 0) 1.0 - f else f)
            if (w <= 0.0 || g < 0 || g >= mo.ng) continue
            if (mk != null && mk.masked(r, g)) continue
            val raw = mo.raw(g)
            if (raw == 1) { if (vel) rf += w; continue }
            if (raw < 2 || raw >= lut.size || lut[raw] == 0) continue
            wv[k] = w; vv[k] = mo.value(raw); mi[k] = r; cov += w
            if (w > bw) { bw = w; best = k }
        }
        val x = ((cov + rf - (0.5 - EDGE_BAND)) / (2 * EDGE_BAND)).coerceIn(0.0, 1.0)
        if (x <= 0.0) return 0
        val a = (x * x * (3 - 2 * x) * 255).roundToInt().coerceIn(1, 255)
        val rgb = if (rf > cov || best < 0) lut[1] else {
            val ref = vv[best]; val lim = foldLimit(c, m, mi[best])
            var sw = 0.0; var sv = 0.0
            for (k in 0 until 4) { val w = wv[k]; if (w <= 0.0) continue
                if (lim > 0f && abs(vv[k] - ref) > lim) continue
                sw += w; sv += w * vv[k] }
            color(c.radials[mi[best]].moms[m]!!, (sv / sw).toFloat(), lut)
        }
        return (a shl 24) or (rgb and 0xFFFFFF)
    }

    /** Colour of value [v] with the nearest gate's scale (same table as Classic: codes ≥ 2 only). */
    fun color(moN: Moment, v: Float, lut: IntArray): Int = lut[(v * moN.scale + moN.offset).roundToInt().coerceIn(2, lut.size - 1)]

    /** Smooth counterpart of L2.render: same tiles, same geometry cache, same Classic decision per pixel (rule 1). */
    fun render(t: L2.Tile, c: Cut, m: Int, lat0: Double, lon0: Double, lut: IntArray, ai: IntArray, y0: Int = 0, y1: Int = t.h,
               filter: Boolean = true, ring: Ring = Ring(c), soft: Boolean = false, nonWeather: Boolean = false, clearAir: Boolean = false) {
        val mk = L2.effectiveMask(c, m, filter, nonWeather, clearAir)
        if (t.px.size != t.w * t.h) t.px = IntArray(t.w * t.h)
        val px = t.px; val g = L2.geoLut(t, lat0, lon0)
        val el = c.el.toDouble()
        var maxR = 0.0; for (r in c.radials) r.moms.getOrNull(m)?.let { if (it.maxRange > maxR) maxR = it.maxRange.toDouble() }
        val maxS = L2.Geo.ground(maxR, el)
        val step = 10.0; val nT = (maxS / step).toInt() + 3; val sl = DoubleArray(nT) { L2.Geo.slant(it * step, el) }
        var fr: L2.Geo.Frame? = null; var lon: DoubleArray? = null; var cl: DoubleArray? = null; var sn: DoubleArray? = null
        val yn = L2.mercY(t.north); val ys = L2.mercY(t.south)
        val rads = c.radials; val o = DoubleArray(3); val gs = g.s; val ga = g.az; val sub = g.sub; val subDone = g.subDone
        val tmp = DoubleArray(1); val wv = DoubleArray(4); val vv = FloatArray(4); val mi = IntArray(4)
        for (y in y0 until y1) {
            val row = y * t.w
            if (!g.done[y] || !subDone[y]) {
                if (fr == null) { fr = L2.Geo.Frame(lat0, lon0); lon = DoubleArray(t.w) { x -> Math.toRadians(t.west + (t.east - t.west) * (x + 0.5) / t.w) }
                    cl = DoubleArray(t.w) { cos(lon[it]) }; sn = DoubleArray(t.w) { sin(lon[it]) } }
                val lat = L2.invMercY(yn + (ys - yn) * (y + 0.5) / t.h)
                val rt = fr.rowTerms(lat); val ncp = rt[0]; val nz1 = rt[1]
                val fill = !g.done[y]
                for (x in 0 until t.w) { fr.inv(ncp, nz1, cl!![x], sn!![x], o); val a = fr.az(o)
                    if (fill) { gs[row + x] = o[0].toFloat(); ga[row + x] = L2.azBin(a).toChar() }
                    val a10 = a * L2.AZ_PER_DEG; sub[row + x] = ((a10 - floor(a10)) * 256).toInt().coerceIn(0, 255).toByte() }
                g.done[y] = true; subDone[y] = true
            }
            var exactLat = Double.NaN
            for (x in 0 until t.w) {
                var s = gs[row + x].toDouble()
                if (abs(s - maxS) < 0.5) { if (exactLat.isNaN()) exactLat = L2.invMercY(yn + (ys - yn) * (y + 0.5) / t.h); s = L2.exactS(t, lat0, lon0, exactLat, x) }
                var col = 0
                if (s <= maxS) {
                    val bin = ga[row + x].code
                    val ri = ai[bin]
                    if (ri >= 0 && soft) {   // v0.6.0: soft edges (no nearest-gate cut-out, no gate-edge refinement needed)
                        val f = s / step; val i0 = f.toInt(); val rr = sl[i0] + (sl[i0 + 1] - sl[i0]) * (f - i0)
                        val az = (bin + ((sub[row + x].toInt() and 0xFF) + 0.5) / 256.0) / L2.AZ_PER_DEG
                        col = softColor(c, m, ring, ri, rr, az, mk, lut, tmp, wv, vv, mi)
                    } else if (ri >= 0) { val mo = rads[ri].moms.getOrNull(m)
                        if (mo != null) {
                            var f = s / step; var i0 = f.toInt(); var rr = sl[i0] + (sl[i0 + 1] - sl[i0]) * (f - i0)
                            var q = (rr - mo.first) / mo.gs + 0.5
                            if (abs(q - Math.round(q)) < 0.002) {
                                if (exactLat.isNaN()) exactLat = L2.invMercY(yn + (ys - yn) * (y + 0.5) / t.h)
                                s = L2.exactS(t, lat0, lon0, exactLat, x); f = s / step; i0 = f.toInt(); rr = sl[i0] + (sl[i0 + 1] - sl[i0]) * (f - i0)
                                q = (rr - mo.first) / mo.gs + 0.5 }
                            val gi = q.toInt()
                            if (gi in 0 until mo.ng && (mk == null || !mk.masked(ri, gi))) {
                                val raw = mo.raw(gi)
                                col = if (raw < 2 || lut[raw] == 0) lut[raw] else {
                                    val az = (bin + ((sub[row + x].toInt() and 0xFF) + 0.5) / 256.0) / L2.AZ_PER_DEG
                                    color(mo, value(c, m, ring, ri, gi, rr, az, mk, foldLimit(c, m, ri), lut, tmp), lut) }
                            } } }
                }
                px[row + x] = col
            }
        }
    }
}

/** v0.5.0: the Smooth renderer, same tile split as [CpuRenderer] (v0.7.0: [Bands]; 0.5.0–0.6.1: core tile in 4 row bands). */
open class SmoothDrawer(private val soft: Boolean, override val name: String) : RadarRenderer {
    override val ownsTextures = false
    override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean) =
        drawWith(Bands::parts, tiles, c, m, lat, lon, lut, ai, filter, false, false)
    override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean, nonWeather: Boolean) =
        drawWith(Bands::parts, tiles, c, m, lat, lon, lut, ai, filter, nonWeather, false)
    override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean, nonWeather: Boolean, clearAir: Boolean) =
        drawWith(Bands::parts, tiles, c, m, lat, lon, lut, ai, filter, nonWeather, clearAir)
    /** v0.7.0: [split] = row bands per tile ([Bands]); same pixels for any split. */
    internal suspend fun drawWith(split: (Int, L2.Tile) -> Int, tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean, nonWeather: Boolean = false, clearAir: Boolean = false) {
        val ring = Smooth.Ring(c)
        // v0.7.0 (fresh eyes): a tile's pixel array is made HERE, before the bands start. render() allocates it when missing,
        // and two bands of a fresh tile could each allocate their own and lose the other's rows (0.4.4–0.6.1: latent for
        // the 4 core bands on the first frame of a site)
        Bands.prepare(tiles)
        L2.effectiveMask(c, m, filter, nonWeather, clearAir) // pre-cache merged mask once per cut before parallel bands
        coroutineScope {
            tiles.flatMapIndexed { i, t -> val parts = split(i, t)
                (0 until parts).map { k -> async { Smooth.render(t, c, m, lat, lon, lut, ai, t.h * k / parts, t.h * (k + 1) / parts, filter, ring, soft, nonWeather, clearAir) } } }.awaitAll()
        }
    }
}
/** v0.5.0: Smooth with Classic's exact pixel set (sharp edges; Layers → Edges: Sharp). */
object SmoothRenderer : SmoothDrawer(false, "Smooth")
/** v0.6.0: Smooth with soft edges (default; Smooth.softColor). */
object SoftRenderer : SmoothDrawer(true, "Smooth soft")

/** v0.5.0: which renderer draws, and why (shown under the Smooth / Classic switch and in the diagnostic report). */
object RenderMode {
    data class Decision(val smooth: Boolean, val note: String)
    /** [want] = the user picked Smooth; [fallback] = why Smooth was switched off for this app session (a failed or too-slow
     *  smooth draw), or null. r2 (Claude rec. 2): the GPU check is NOT an input: Smooth is plain Kotlin plus MapLibre's
     *  bilinear filtering, which every phone the app runs on can do; the check stays an opt-in diagnostic (Advanced). */
    fun decide(want: Boolean, fallback: String?): Decision = when {
        !want -> Decision(false, "Classic: every gate drawn as a crisp block")
        fallback != null -> Decision(false, "Smooth switched off for now ($fallback); using Classic")
        else -> Decision(true, "Smooth: values blended between gates; edges, folded areas and velocity folds stay sharp")
    }
    /** Map display filtering of the 250 m core tile: bilinear (GPU) for smoothed REF / SW; nearest otherwise. VEL / SRV
     *  stay nearest even in Smooth so the GPU never blends colours across a fold or shear line. (Outer tiles are already
     *  bilinear in Classic, unchanged.) */
    /** v0.6.0 (honest label): the Smooth chip says when the session fallback has switched Smooth off. */
    fun smoothChip(fallback: String?): String = if (fallback == null) "Smooth" else "Smooth (off for now)"
    fun coreLinear(smooth: Boolean, prod: Int): Boolean = smooth && L2.momentOf(prod) != L2.VEL
    /** r2 (William's RadarScope side-by-side: "crisper"): GPU filtering of Level II tile [i] (4 = the 250 m core):
     *  bilinear only for the Smooth core ([coreLinear]); the eight outer tiles are nearest, so gate edges stay crisp
     *  (0.3.2–0.7.4 drew the outer tiles bilinear, which blurred gates when zoomed in past them). */
    fun tileLinear(i: Int, coreLinear: Boolean): Boolean = i == 4 && coreLinear

    /** Full-resolution smooth renders slower than this, [SLOW_STRIKES] times in a row, switch Smooth off for the session. */
    const val SLOW_MS = 2_500L
    const val SLOW_STRIKES = 3
    class SlowGuard(private val limitMs: Long = SLOW_MS, private val strikes: Int = SLOW_STRIKES) {
        private var run = 0
        /** Record one full-resolution smooth render; returns a fallback reason once the limit is hit, else null. */
        @Synchronized fun record(ms: Long): String? { run = if (ms > limitMs) run + 1 else 0
            return if (run >= strikes) "drawing took over ${limitMs / 1000.0} s, $strikes times in a row" else null }
    }
}

/** v0.5.0: draws with [primary]; if it throws (anything but cancellation, including running out of memory), reports the
 *  failure once per call and draws the same frame with [fallback], so a frame is never lost. */
class FallbackRenderer(private val primary: RadarRenderer, private val fallback: RadarRenderer, private val onFail: (Throwable) -> Unit) : RadarRenderer {
    override val name get() = primary.name
    override val ownsTextures = false
    override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean) =
        draw(tiles, c, m, lat, lon, lut, ai, filter, false)
    override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean, nonWeather: Boolean) =
        draw(tiles, c, m, lat, lon, lut, ai, filter, nonWeather, false)
    override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean, nonWeather: Boolean, clearAir: Boolean) {
        try { primary.draw(tiles, c, m, lat, lon, lut, ai, filter, nonWeather, clearAir) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { onFail(e); fallback.draw(tiles, c, m, lat, lon, lut, ai, filter, nonWeather, clearAir) }
        catch (e: OutOfMemoryError) { onFail(e); fallback.draw(tiles, c, m, lat, lon, lut, ai, filter, nonWeather, clearAir) }
    }
}
