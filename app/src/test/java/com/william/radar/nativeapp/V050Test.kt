package com.william.radar.nativeapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.cos

/** v0.5.0: Smooth radar (Smooth.kt): the per-pixel rules on synthetic cuts (constant field, ramp, wrap at 0/360, gaps,
 *  velocity folds, couplets, range folding, below-threshold edges, interference mask), the same rules on real TOKC and
 *  KTLX sweeps for REF / VEL / SRV / SW, the renderer split, the Smooth / Classic decision, the fallbacks, and the
 *  map's core-tile filtering rule. */
class V050Test {
    @Test fun versionIs050OrLater() {   // v0.6.0: exact-version check moved to V060Test.versionIs060 (precedent: V045Test)
        assertTrue("versionCode ${BuildConfig.VERSION_CODE} must be ≥ 27", BuildConfig.VERSION_CODE >= 27)
        assertTrue(BuildConfig.VERSION_NAME, Ver.atLeast(BuildConfig.VERSION_NAME, "0.5.0"))
    }

    @Test fun versionLineageCompare() {
        assertTrue(Ver.atLeast("0.5.0", "0.4.2")); assertTrue(Ver.atLeast("0.5.0", "0.3.6.1")); assertTrue(Ver.atLeast("0.4.4", "0.4.4"))
        assertTrue(Ver.atLeast("0.3.6.2", "0.3.6.1")); assertTrue(Ver.atLeast("0.3.10", "0.3.8"))
        assertFalse(Ver.atLeast("0.4.1", "0.4.2")); assertFalse(Ver.atLeast("0.3.6", "0.3.6.1")); assertFalse(Ver.atLeast("0.3.9", "0.4.0"))
    }

    // ---------------------------------------------------------------- synthetic cuts
    private val LAT0 = 35.0; private val LON0 = -97.0
    private val NG = 800; private val GS = 250

    /** Synthetic cut for moment [m]: [nAz] radials evenly spaced (or the azimuths in [azs]), 800 gates × 250 m. [value]
     *  gives the physical value (null = below threshold, NaN = range folded). VEL uses the WSR-88D 0.5 m/s code. */
    private fun cut(m: Int, nAz: Int, nyq: Float = 28f, azs: List<Float>? = null, value: (ri: Int, g: Int) -> Float?): Cut {
        val c = Cut(1); c.complete = true; c.kept = true; c.momentNames += L2.MOMENTS[m]; c.maxGates[m] = NG; c.addEl(0.5f)
        val (scale, off) = when (m) { L2.VEL -> 2f to 129f; L2.SW -> 2f to 129f; else -> 2f to 66f }
        val az = azs ?: List(nAz) { it * 360f / nAz }
        for (ri in az.indices) {
            val d8 = ByteArray(NG) { g -> val v = value(ri, g); when { v == null -> 0; v.isNaN() -> 1; else -> (v * scale + off).toInt().coerceIn(2, 255).toByte() } }
            val moms = arrayOfNulls<Moment>(L2.MOMENTS.size); moms[m] = Moment(NG, 0, GS, scale, off, d8, null)
            c.radials += Radial(az[ri], if (az.size >= 720) 1 else 2, 0L, 0, nyq, moms)
        }
        return c
    }
    private fun tile(halfKm: Double = 190.0, n: Int = 380): L2.Tile { val kmLon = L2.KM_LAT * cos(Math.toRadians(LAT0))
        return L2.Tile(LAT0 + halfKm / L2.KM_LAT, LAT0 - halfKm / L2.KM_LAT, LON0 - halfKm / kmLon, LON0 + halfKm / kmLon, n, n) }
    /** Classic and Smooth pixels of the same tile. */
    private fun both(c: Cut, prod: Int, filter: Boolean = true, lat0: Double = LAT0, lon0: Double = LON0, t0: L2.Tile? = null): Pair<IntArray, IntArray> {
        val m = L2.momentOf(prod); val mo = c.radials.firstNotNullOf { it.moms.getOrNull(m) }
        val lut = L2.lut(prod, mo); val ai = L2.azIndex(c)
        val a = t0?.let { L2.Tile(it.north, it.south, it.west, it.east, it.w, it.h) } ?: tile(); val b = L2.Tile(a.north, a.south, a.west, a.east, a.w, a.h)
        L2.render(a, c, m, lat0, lon0, lut, ai, filter = filter); Smooth.render(b, c, m, lat0, lon0, lut, ai, filter = filter)
        return a.px to b.px
    }
    private fun valueAt(c: Cut, m: Int, ri: Int, gFrac: Double, az: Double, lut: IntArray? = null): Float {
        val mo = c.radials[ri].moms[m]!!; val rr = mo.first + gFrac * mo.gs; val gi = (gFrac + 0.5).toInt()
        val l = lut ?: L2.lut(if (m == L2.VEL) L2.VEL else m, mo)
        return Smooth.value(c, m, Smooth.Ring(c), ri, gi, rr, az, null, Smooth.foldLimit(c, m, ri), l, DoubleArray(1))
    }
    private fun drawnSame(label: String, a: IntArray, b: IntArray) {
        val diff = a.indices.count { (a[it] == 0) != (b[it] == 0) }
        assertEquals("$label: Smooth draws exactly the pixels Classic draws", 0, diff)
        val fold = a.indices.count { (a[it] == L2.FOLDED) != (b[it] == L2.FOLDED) }
        assertEquals("$label: range-folded pixels identical", 0, fold)
    }

    @Test fun constantFieldWithHolesIsIdenticalToClassic() {
        // 30 dBZ ring 25–150 km with a hole sector and ragged edges: nothing to blend, so Smooth == Classic pixel for pixel
        val c = cut(L2.REF, 720) { ri, g -> if (g in 100 until 600 && ri !in 100..140 && (g + ri) % 37 != 0) 30f else null }
        val (a, b) = both(c, L2.REF)
        assertTrue(a.count { it != 0 } > 20_000)
        assertArrayEquals(a, b)
    }

    @Test fun rangeAndAzimuthAreBilinear() {
        // value = gate index × 0.5 dB + radial ⟂: exact bilinear weights inside one cell
        val c = cut(L2.REF, 720) { ri, g -> 10f + 0.5f * (g % 80) + (if (ri % 2 == 0) 0f else 10f) }
        // along range on radial 10 (az 5.0°): a quarter of the way from gate 20 to 21
        assertEquals(0.75f * 20f + 0.25f * 20.5f, valueAt(c, L2.REF, 10, 20.25, 5.0), 1e-4f)
        // across radials 10 (5.0°, +0) and 11 (5.5°, +10) at gate 20: 0.2 of the way → weight 0.2 on radial 11
        assertEquals(20f + 0.2f * 10f, valueAt(c, L2.REF, 10, 20.0, 5.1), 1e-3f)
        // the nearest radial always keeps ≥ half the weight
        assertEquals(20f + 0.5f * 10f, valueAt(c, L2.REF, 10, 20.0, 5.3), 1e-3f)
        // and the picture really is smoother: a 4 dB-per-gate staircase gains in-between colours Classic never draws
        val st = cut(L2.REF, 720) { _, g -> 10f + 4f * (g % 10) }
        val (a, b) = both(st, L2.REF)
        assertTrue("smooth ${b.toSet().size} colours vs classic ${a.toSet().size}", b.toSet().size > a.toSet().size)
        drawnSame("ramp", a, b)
    }

    @Test fun wrapAtZeroAndThreeSixty() {
        // radial 719 at 359.5° = 40 dBZ, radial 0 at 0.0° = 20 dBZ, others 30
        val c = cut(L2.REF, 720) { ri, _ -> when (ri) { 719 -> 40f; 0 -> 20f; else -> 30f } }
        assertEquals("halfway across north", 30f, valueAt(c, L2.REF, 719, 50.0, 359.75), 1e-3f)
        assertEquals("0.1° east of 0.0° blends with 0.5°", 0.8f * 20f + 0.2f * 30f, valueAt(c, L2.REF, 0, 50.0, 0.1), 1e-3f)
        assertEquals("0.1° west of north blends with 359.5°", 0.8f * 20f + 0.2f * 40f, valueAt(c, L2.REF, 0, 50.0, 359.9), 1e-3f)
        val r = Smooth.Ring(c); val o = DoubleArray(1)
        assertEquals(719, r.partner(0, 359.9, o)); assertEquals(0.2, o[0], 1e-9)
        assertEquals(0, r.partner(719, 359.7, o)); assertEquals(0.4, o[0], 1e-9)
    }

    @Test fun gapsAreNotBridged() {
        // 1° radials with 10–20° missing: radial at 10° has no partner on its east side; the west side still blends
        val azs = (0 until 360).map { it.toFloat() }.filter { it <= 10f || it >= 20f }
        val c = cut(L2.REF, 0, azs = azs) { ri, _ -> if (azs[ri] == 10f) 20f else 40f }
        val ri10 = azs.indexOf(10f); val o = DoubleArray(1)
        assertEquals(-1, Smooth.Ring(c).partner(ri10, 10.4, o))
        assertEquals(20f, valueAt(c, L2.REF, ri10, 50.0, 10.4), 1e-4f)
        assertEquals(0.6f * 20f + 0.4f * 40f, valueAt(c, L2.REF, ri10, 50.0, 9.6), 1e-3f)
        // r2 (Claude rec. 3): a duplicate azimuth is skipped and the next radial on that side is the partner
        // (0.5.0 returned -1 here: no blending at all next to a duplicate)
        val d = cut(L2.REF, 0, azs = listOf(5f, 5f, 6f)) { _, _ -> 30f }
        val rd = Smooth.Ring(d)
        assertEquals(2, rd.partner(rd.ord[0], 5.1, o)); assertEquals(0.1, o[0], 1e-6)
        // all radials on one azimuth: nothing to blend with
        val e = cut(L2.REF, 0, azs = listOf(7f, 7f, 7f)) { _, _ -> 30f }
        assertEquals(-1, Smooth.Ring(e).partner(0, 7.2, o))
    }

    /** r2 (Claude rec. 3): a sweep that starts and ends with an overlap radial 0.02° from its neighbour. The overlap
     *  radial is skipped, so the real neighbours still blend across the sweep's start/end (no unsmoothed seam). */
    @Test fun overlapRadialsAtSweepStartAndEndAreSkipped() {
        val azs = List(720) { it * 0.5f } + listOf(0.02f, 359.48f)   // overlaps of radial 0 (0.0°) and radial 719 (359.5°)
        val c = cut(L2.REF, 0, azs = azs) { ri, _ -> when (ri) { 0 -> 20f; 1 -> 30f; 719 -> 40f; 718 -> 36f; 720 -> 21f; 721 -> 39f; else -> 33f } }
        assertEquals(1, c.radials[0].azRes)
        val r = Smooth.Ring(c); val o = DoubleArray(1)
        // east of 0.0°: the 0.02° overlap is skipped, 0.5° is the partner (0.2 / 0.5 = 0.4)
        assertEquals(1, r.partner(0, 0.2, o)); assertEquals(0.4, o[0], 1e-6)
        assertEquals(0.6f * 20f + 0.4f * 30f, valueAt(c, L2.REF, 0, 50.0, 0.2), 1e-3f)
        // west of 359.5°: the 359.48° overlap is skipped, 359.0° is the partner
        assertEquals(718, r.partner(719, 359.3, o)); assertEquals(0.4, o[0], 1e-6)
        assertEquals(0.6f * 40f + 0.4f * 36f, valueAt(c, L2.REF, 719, 50.0, 359.3), 1e-3f)
        // across north from either side the real radials still pair (359.5° ↔ 0.0°)
        assertEquals(0, r.partner(719, 359.75, o)); assertEquals(0.5, o[0], 1e-6)
        assertEquals(719, r.partner(0, 359.9, o)); assertEquals(0.2, o[0], 1e-6)
        // the overlap radials themselves, when nearest, pair with the next real radial beyond their twin
        assertEquals(1, r.partner(720, 0.1, o)); val z = 0.02f.toDouble(); assertEquals((0.1 - z) / (0.5 - z), o[0], 1e-9)
        assertEquals(718, r.partner(721, 359.4, o)); val y = 359.48f.toDouble(); assertEquals((y - 359.4) / (y - 359.0), o[0], 1e-9)
        // and a full render still draws exactly Classic's pixels
        val (a, b) = both(c, L2.REF); drawnSame("overlap sweep", a, b)
    }

    @Test fun velocityFoldIsNeverBlendedIntoAZeroLine() {
        // raw (not dealiased) fold: +26 m/s inside 100 km, −26 beyond, and alternating sectors; Nyquist 28
        val c = cut(L2.VEL, 720, nyq = 28f) { ri, g -> val near = g < 400; val sec = (ri / 60) % 2 == 0; if (near == sec) 26f else -26f }
        for (ri in listOf(0, 59, 60, 300)) for (gf in listOf(398.6, 399.4, 399.5, 400.4, 120.0))
            for (d in listOf(-0.24, -0.1, 0.0, 0.1, 0.24)) {
                val v = valueAt(c, L2.VEL, ri, gf, ri * 0.5 + d)
                assertTrue("ri $ri g $gf az+$d → $v must stay ±26", abs(abs(v) - 26f) < 1e-3f)
            }
        val (a, b) = both(c, L2.VEL)
        assertEquals("only the two Classic colours appear", a.filter { it != 0 }.toSet(), b.filter { it != 0 }.toSet())
        assertArrayEquals(a, b)
    }

    @Test fun noNewExtremesNoInventedCouplets() {
        // smooth inbound/outbound flow with a sharp couplet (±35 m/s, beyond half-Nyquist apart) and noise
        val rnd = java.util.Random(5)
        val noise = Array(720) { FloatArray(NG) { rnd.nextFloat() * 3f } }
        val c = cut(L2.VEL, 720, nyq = 28f) { ri, g -> when {
            g in 300..304 && ri in 200..203 -> 35f; g in 300..304 && ri in 204..207 -> -35f
            g in 50 until 700 -> 10f * kotlin.math.sin(ri * Math.PI / 180).toFloat() + noise[ri][g]; else -> null } }
        val lut = L2.lut(L2.VEL, c.radials[0].moms[L2.VEL]!!); val ring = Smooth.Ring(c); val lim = Smooth.foldLimit(c, L2.VEL, 0)
        assertEquals(14f, lim, 0f)
        repeat(20_000) {
            val ri = rnd.nextInt(720); val gf = 51 + rnd.nextDouble() * 640; val az = ri * 0.5 + (rnd.nextDouble() - 0.5) * 0.5
            val gi = (gf + 0.5).toInt(); val mo = c.radials[ri].moms[L2.VEL]!!; if (!mo.filled(gi)) return@repeat
            val vN = mo.value(mo.raw(gi))
            val v = Smooth.value(c, L2.VEL, ring, ri, gi, gf * GS, az, null, lim, lut, DoubleArray(1))
            // bounds from the 3 × 3 block around the nearest gate (a superset of the 2 × 2 corners), within the limit
            val pool = ArrayList<Float>()
            for (dr in -1..1) { val r = c.radials[(ri + dr + 720) % 720].moms[L2.VEL]!!
                for (dg in -1..1) { val g = gi + dg; if (r.filled(g)) { val x = r.value(r.raw(g)); if (abs(x - vN) <= lim) pool += x } } }
            assertTrue("ri $ri g $gf: $v outside [${pool.min()}, ${pool.max()}]", v >= pool.min() - 1e-3f && v <= pool.max() + 1e-3f)
            assertTrue("within the fold limit of the nearest gate", abs(v - vN) <= lim + 1e-3f)
        }
        // the couplet itself: its gates keep their own sign and full strength (the other side is > limit away)
        assertEquals(35f, valueAt(c, L2.VEL, 203, 302.0, 101.6, lut), 1e-3f)
        assertEquals(-35f, valueAt(c, L2.VEL, 204, 302.0, 101.9, lut), 1e-3f)
        val (a, b) = both(c, L2.VEL); drawnSame("couplet", a, b)
    }

    @Test fun rangeFoldedAndBelowThresholdEdgesStayWhereClassicHasThem() {
        // VEL 10 m/s field with a range-folded block and empty holes: the folded purple and the holes are identical,
        // and no gate next to them changes value (folded / empty gates never take part)
        val c = cut(L2.VEL, 720) { ri, g -> when { g in 300..340 && ri in 100..200 -> Float.NaN; g in 500..520 -> null; g in 40 until 700 -> 10f; else -> null } }
        val (a, b) = both(c, L2.VEL)
        assertTrue(a.count { it == L2.FOLDED } > 300)
        assertArrayEquals(a, b)
        // REF below the table's 5 dBZ display floor: 2 dBZ gates beside 20 dBZ do not pull it down, and are not drawn
        val r = cut(L2.REF, 720) { ri, g -> if (g in 100 until 600) (if ((g / 7 + ri / 5) % 2 == 0) 20f else 2f) else null }
        val (ra, rb) = both(r, L2.REF)
        assertArrayEquals(ra, rb)
        assertTrue(ra.count { it != 0 } > 5_000)
    }

    @Test fun interferenceMaskedGatesNeverBlendIn() {
        // a +12 dB spoke over a 20 dBZ field (masked by the excess rule): with the filter on, the field next to it
        // stays exactly 20 dBZ; with the filter off the spoke blends into its neighbours (so the exclusion matters)
        val spoke = 600
        val c = cut(L2.REF, 720) { ri, g -> when { ri == spoke && g in 120 until 800 -> 32f; g in 120 until 400 -> 20f; else -> null } }
        assertTrue(L2.spikeMask(c, L2.REF).count(spoke) > 500)
        val (a, b) = both(c, L2.REF, filter = true); assertArrayEquals(a, b)
        val (a2, b2) = both(c, L2.REF, filter = false)
        assertTrue("filter off: spoke blends", a2.indices.count { a2[it] != b2[it] } > 50)
        drawnSame("filter off", a2, b2)
    }

    // ---------------------------------------------------------------- real sweeps: TOKC (TDWR) and KTLX (NEXRAD)
    private fun vol(f: File): Volume { Fix.require(f.path, f.isFile)
        val by = if (f.name.endsWith(".gz")) java.util.zip.GZIPInputStream(f.inputStream()).readBytes() else f.readBytes()
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(by); return p.vol }
    private val MOTION = L2.Motion.fromDirSpeed(240.0, 35.0)
    private fun realTile(lat0: Double, lon0: Double) = L2.Tile(lat0 + 200 / L2.KM_LAT, lat0 - 200 / L2.KM_LAT,
        lon0 - 200 / (L2.KM_LAT * cos(Math.toRadians(lat0))), lon0 + 200 / (L2.KM_LAT * cos(Math.toRadians(lat0))), 600, 600)

    /** Smooth vs Classic on one real sweep: same drawn pixels, same folded pixels, every colour from the table, and a real
     *  share of pixels actually blended. VEL/SRV: 4000 random gates obey the fold limit and the 3 × 3 bounds. */
    private fun realCheck(label: String, v: Volume, c0: Cut, prod: Int, minChanged: Double): String {
        val lat0 = v.lat; val lon0 = v.lon
        val m = L2.momentOf(prod)
        val c = when (prod) { L2.VEL -> L2.deriveVel(c0, true, null, filter = true); L2.P_SRV -> L2.deriveVel(c0, true, MOTION, filter = true); else -> c0 }
        val (a, b) = both(c, prod, lat0 = lat0, lon0 = lon0, t0 = realTile(lat0, lon0))
        val lut = L2.lut(prod, c.radials.firstNotNullOf { it.moms.getOrNull(m) })
        val drawn = a.count { it != 0 }
        assertTrue("$label: drawn $drawn", drawn > 2_000)
        drawnSame(label, a, b)
        val palette = lut.toHashSet(); assertTrue("$label: colours from the table", b.all { it in palette })
        val changed = a.indices.count { a[it] != 0 && a[it] != b[it] }.toDouble() / drawn
        assertTrue("$label: blended ${"%.1f".format(changed * 100)} % of drawn pixels (≥ ${minChanged * 100} %)", changed >= minChanged)
        if (m == L2.VEL) {
            val ring = Smooth.Ring(c); val rnd = java.util.Random(1); var n = 0; val mk = L2.spikeMask(c, m)
            while (n < 4000) {
                val ri = rnd.nextInt(c.radials.size); val mo = c.radials[ri].moms.getOrNull(m) ?: continue
                val gi = rnd.nextInt(mo.ng); if (!mo.filled(gi) || mk.masked(ri, gi) || lut[mo.raw(gi)] == 0) continue
                val vN = mo.value(mo.raw(gi)); val lim = Smooth.foldLimit(c, m, ri)
                val gf = gi + rnd.nextDouble() - 0.5; val p = ring.pos[ri]
                val az = c.radials[ri].az + (rnd.nextDouble() - 0.5) * (if (c.radials[ri].azRes == 1) 0.5 else 1.0)
                val x = Smooth.value(c, m, ring, ri, gi, mo.first + gf * mo.gs, az, mk, lim, lut, DoubleArray(1))
                val pool = ArrayList<Float>()
                for (dp in -1..1) { val rj = ring.ord[(p + dp + ring.n) % ring.n]; val mj = c.radials[rj].moms.getOrNull(m) ?: continue
                    for (dg in -1..1) { val g = gi + dg; if (mj.filled(g) && !mk.masked(rj, g) && lut[mj.raw(g)] != 0) { val y = mj.value(mj.raw(g)); if (abs(y - vN) <= lim) pool += y } } }
                assertTrue("$label ri $ri g $gi: $x not in [${pool.min()}, ${pool.max()}]", x >= pool.min() - 1e-3f && x <= pool.max() + 1e-3f)
                assertTrue("$label: |$x − $vN| ≤ $lim", abs(x - vN) <= lim + 1e-3f)
                n++
            }
        }
        return "$label: drawn $drawn, blended ${"%.1f".format(changed * 100)} %"
    }

    @Test fun realTokcAndKtlxAllProducts() {
        val out = ArrayList<String>()
        val tokc = File(Fix.L2, "v037/tgftp").also { Fix.require("TOKC tgftp Nov 3 2026 (v037)", it.isDirectory) }
            .listFiles()!!.filter { it.name.endsWith(".bz2") }.maxBy { it.name }
        val ktlx = Fix.file(Fix.KTLX_1101)
        for ((name, f) in listOf("TOKC ${tokc.name}" to tokc, "KTLX 1101" to ktlx)) {
            val v = vol(f)
            if (v.lat.isNaN()) { v.lat = 35.276; v.lon = -97.510 }
            for (prod in listOf(L2.REF, L2.VEL, L2.P_SRV, L2.SW)) {
                val c0 = L2.sweepsNear(v, 0.5f, L2.momentOf(prod)).maxBy { it.t1 }
                out += realCheck("$name ${L2.TABLES[prod].name} el${c0.elNum}", v, c0, prod, minChanged = 0.05)
            }
        }
        println(out.joinToString("\n"))
        assertEquals(8, out.size)
    }

    @Test fun smoothRendererIsSmoothRenderPerTileAndTimed() = runBlocking {
        val v = vol(Fix.file(Fix.KTLX_1101)); val c = L2.pickCut(v, 0.5f, L2.REF)!!
        val mo = c.radials.firstNotNullOf { it.moms[L2.REF] }; val lut = L2.lut(L2.REF, mo); val ai = L2.azIndex(c)
        val a = L2.layout(v.lat, v.lon); val b = L2.layout(v.lat, v.lon); val k = L2.layout(v.lat, v.lon)
        CpuRenderer.draw(k, c, L2.REF, v.lat, v.lon, lut, ai, true)   // warm the geometry cache
        val t0 = System.nanoTime(); CpuRenderer.draw(k, c, L2.REF, v.lat, v.lon, lut, ai, true); val tc = (System.nanoTime() - t0) / 1_000_000
        SmoothRenderer.draw(a, c, L2.REF, v.lat, v.lon, lut, ai, true)   // first smooth pass also fills the sub-bin cache
        val t1 = System.nanoTime(); SmoothRenderer.draw(a, c, L2.REF, v.lat, v.lon, lut, ai, true); val ts = (System.nanoTime() - t1) / 1_000_000
        val ring = Smooth.Ring(c)
        for (t in b) Smooth.render(t, c, L2.REF, v.lat, v.lon, lut, ai, ring = ring)
        for (i in a.indices) assertArrayEquals("tile $i", b[i].px, a[i].px)
        for (i in a.indices) assertEquals("tile $i drawn set", k[i].px.count { it != 0 }, a[i].px.count { it != 0 })
        println("full layout KTLX REF (JVM, warm): Classic $tc ms, Smooth $ts ms")
        assertEquals("Smooth", SmoothRenderer.name); assertFalse(SmoothRenderer.ownsTextures)
    }

    // ---------------------------------------------------------------- decision, fallbacks, map filtering
    /** r2 (Claude rec. 2): Smooth / Classic depends only on the user's pick and the session fallback. */
    @Test fun smoothOrClassicDecision() {
        val c = RenderMode.decide(false, null); assertFalse(c.smooth); assertTrue(c.note, c.note.startsWith("Classic"))
        val s = RenderMode.decide(true, null); assertTrue(s.smooth); assertTrue(s.note, s.note.startsWith("Smooth"))
        val f = RenderMode.decide(true, "drawing took over 2.5 s, 3 times in a row"); assertFalse(f.smooth); assertTrue(f.note.contains("2.5 s"))
        assertEquals("Classic stays Classic whatever the fallback says", c, RenderMode.decide(false, "x"))
    }

    /** r2 (Claude rec. 2): nothing in the Smooth decision takes the GPU check, and the 0.5.0 startup wait for it is gone
     *  (Level II starts at once; the check runs only when Advanced → GPU check is on, default off: V050AndroidTest). */
    /** 0.5.0 build (Claude N2): the GPU probe runs from an effect keyed on the diagnostic switch alone; the prefs effect
     *  (keyed on both) never calls it. Compose effects can't run on the box, so the source is checked. */
    @Test fun gpuProbeEffectKeysOnTheDiagnosticSwitchOnly() {
        val src = java.io.File("src/main/java/com/william/radar/nativeapp/MainActivity.kt").readText()
        val calls = Regex("""GpuProbe\.verdict\(\)""").findAll(src).toList()
        assertEquals("one probe call site", 1, calls.size)
        val effect = src.lastIndexOf("LaunchedEffect(", calls[0].range.first)
        assertEquals("LaunchedEffect(gpuCheck) {", src.substring(effect, src.indexOf('{', effect) + 1))
        val prefsLine = src.lines().single { it.contains("LaunchedEffect(gpuCheck, smoothWant)") }
        assertTrue(prefsLine, prefsLine.contains("putBoolean(\"gpuCheck\"") && prefsLine.contains("putBoolean(\"smoothRadar\"") && !prefsLine.contains("GpuProbe"))
    }

    @Test fun smoothDoesNotDependOnTheGpuCheck() {
        val takesGpu = RenderMode::class.java.declaredMethods.filter { m -> m.parameterTypes.any { it.name.contains("GpuProbe") } }
        assertEquals(emptyList<java.lang.reflect.Method>(), takesGpu)
        val d = RenderMode::class.java.declaredMethods.single { it.name == "decide" }
        assertEquals(listOf("boolean", "java.lang.String"), d.parameterTypes.map { it.name })
        assertTrue("no startup wait left", Logic::class.java.declaredMethods.none { it.name == "gpuPending" } && Logic::class.java.declaredFields.none { it.name == "GPU_WAIT_MS" })
    }

    @Test fun coreTileFilteringOnlyForSmoothedRefAndSw() {
        assertTrue(RenderMode.coreLinear(true, L2.REF)); assertTrue(RenderMode.coreLinear(true, L2.SW))
        assertFalse(RenderMode.coreLinear(true, L2.VEL)); assertFalse(RenderMode.coreLinear(true, L2.P_SRV))
        for (p in listOf(L2.REF, L2.VEL, L2.P_SRV, L2.SW)) assertFalse(RenderMode.coreLinear(false, p))
    }

    @Test fun slowGuardNeedsThreeSlowRendersInARow() {
        val g = RenderMode.SlowGuard()
        assertNull(g.record(3000)); assertNull(g.record(2600)); assertNull("a fast one resets", g.record(900))
        assertNull(g.record(2501)); assertNull(g.record(2501))
        assertNull("exactly the limit is not slow", g.record(2500))
        assertNull(g.record(4000)); assertNull(g.record(4000))
        assertNotNull(g.record(4000))
    }

    @Test fun mapCoreFilterFollowsTheShownFrame() {
        val h = V045MapSeamTest.FakeHost(); val mc = MapController(h)
        mc.coreFilter(true, L2.REF)   // no map yet: nothing to do, no crash
        mc.start(0.0, 0.0, {}, {}, {}); val p = V045MapSeamTest.FakePort(); h.onReady!!(p)
        mc.coreFilter(true, L2.REF); mc.coreFilter(true, L2.VEL); mc.coreFilter(false, L2.REF); mc.coreFilter(true, L2.SW); mc.coreFilter(true, L2.P_SRV)
        assertEquals(listOf("coreLinear(true)", "coreLinear(false)", "coreLinear(false)", "coreLinear(true)", "coreLinear(false)"), p.calls.filter { it.startsWith("coreLinear") })
        mc.onLifecycle(androidx.lifecycle.Lifecycle.Event.ON_DESTROY, V045MapSeamTest.FakeSink())
        val n = p.calls.size; mc.coreFilter(true, L2.REF); assertEquals("after destroy: no call into the map", n, p.calls.size)
    }

    private class Rec(override val name: String, val fail: Throwable? = null) : RadarRenderer {
        override val ownsTextures = false; var calls = 0
        override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean) {
            calls++; fail?.let { throw it }; tiles.forEach { it.px = IntArray(1) { 7 } } }
    }
    @Test fun fallbackRendererDrawsTheFrameAnyway() = runBlocking {
        val c = Cut(1); val t = listOf(L2.Tile(1.0, 0.0, 0.0, 1.0, 1, 1))
        for (e in listOf<Throwable>(IllegalStateException("boom"), OutOfMemoryError("oom"))) {
            val p = Rec("Smooth", e); val k = Rec("CPU"); val seen = ArrayList<Throwable>()
            FallbackRenderer(p, k) { seen += it }.draw(t, c, 0, 0.0, 0.0, IntArray(0), IntArray(0), true)
            assertEquals(1, p.calls); assertEquals(1, k.calls); assertEquals(listOf(e), seen); assertEquals(7, t[0].px[0])
        }
        val ok = Rec("Smooth"); val k = Rec("CPU"); var failed = false
        FallbackRenderer(ok, k) { failed = true }.draw(t, c, 0, 0.0, 0.0, IntArray(0), IntArray(0), true)
        assertEquals(1, ok.calls); assertEquals(0, k.calls); assertFalse(failed)
        val cancel = Rec("Smooth", CancellationException("gone")); val k2 = Rec("CPU")
        assertThrows(CancellationException::class.java) { runBlocking { FallbackRenderer(cancel, k2) { fail("not a failure") }.draw(t, c, 0, 0.0, 0.0, IntArray(0), IntArray(0), true) } }
        assertEquals("cancellation is not drawn again", 0, k2.calls)
    }
}
