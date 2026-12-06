package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import kotlin.math.*

/**
 * v0.4.4: real-data render checks (BLK-1), the interference filter as a mask (BLK-2), storm-mode timing and the setup
 * card (BLK-4 logic), diagnostic lines (BLK-5 prep), the renderer seam, the UI timers and the dead-code wipe guard.
 * Every check here is on real NWS Level II files (fixtures-manifest.tsv; required under -Pci) unless it says synthetic.
 */
class V044Test {

    /** v0.4.5: was the strict 25 / 0.4.4 check; the exact-version check moved to V045Test.versionIs045 (same pattern as
     *  0.4.4 did with V043Test). This one keeps guarding that the version never goes below 0.4.4 / 25. */
    @Test fun versionIs044OrLater() {
        assertTrue("versionCode ${BuildConfig.VERSION_CODE} must be ≥ 25", BuildConfig.VERSION_CODE >= 25)
        val (a, b, c) = BuildConfig.VERSION_NAME.substringBefore('-').split('.').take(3).map { it.toInt() }
        assertTrue(BuildConfig.VERSION_NAME, a > 0 || b > 4 || (b == 4 && c >= 4))
    }

    // ---------------------------------------------------------------- helpers
    private fun vol(f: File): Volume {
        Fix.require(f.path, f.isFile)
        val b = if (f.name.endsWith(".gz")) java.util.zip.GZIPInputStream(f.inputStream()).readBytes() else f.readBytes()
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(b); return p.vol
    }
    private fun mercY(lat: Double) = ln(tan(PI / 4 + Math.toRadians(lat) / 2))
    private fun invMercY(y: Double) = Math.toDegrees(2 * atan(exp(y)) - PI / 2)
    private val TOKC_LAT = 35.276; private val TOKC_LON = -97.510   // used only when a volume has no site position
    private fun siteOf(v: Volume) = (if (v.lat.isNaN()) TOKC_LAT else v.lat) to (if (v.lon.isNaN()) TOKC_LON else v.lon)

    class Check(val drawn: Int, val sampled: Int, val agree: Int, val values: List<Float>)

    /**
     * Draw [c] for product [prod] the way the app does (L2.render with the product LUT) on a [halfKm] square around the
     * radar, then: (1) pixels are drawn (non-empty), (2) every drawn pixel is a color of that product's table (color
     * range), (3) at ~400 drawn pixels the gate under the pixel center (L2.sampleGate, same geometry) has exactly that
     * color and a value inside [valueOk] (value check). v0.4.4-r2 (MF-3): (3) shows the render path equals the reference
     * sampler (L2.sampleGate) using the same color table; it is not an independent truth. Exact: every sampled pixel.
     */
    private fun renderCheck(label: String, v: Volume, c: Cut, prod: Int, halfKm: Double = 300.0, filter: Boolean = true,
                            minDrawn: Int = 500, valueOk: (Float) -> Boolean): Check {
        val (lat0, lon0) = siteOf(v)
        val m = L2.momentOf(prod)
        val mo = c.radials.firstNotNullOf { it.moms.getOrNull(m) }
        val lut = L2.lut(prod, mo); val ai = L2.azIndex(c)
        val kmLon = L2.KM_LAT * cos(Math.toRadians(lat0)); val n = 500
        val t = L2.Tile(lat0 + halfKm / L2.KM_LAT, lat0 - halfKm / L2.KM_LAT, lon0 - halfKm / kmLon, lon0 + halfKm / kmLon, n, n)
        L2.render(t, c, m, lat0, lon0, lut, ai, filter = filter)
        val palette = lut.filter { it != 0 }.toHashSet()
        val drawnIdx = t.px.indices.filter { t.px[it] != 0 }
        assertTrue("$label: drawn ${drawnIdx.size} px ≥ $minDrawn", drawnIdx.size >= minDrawn)
        val off = drawnIdx.firstOrNull { t.px[it] !in palette }
        assertNull("$label: pixel color ${off?.let { Integer.toHexString(t.px[it]) }} is not in the ${L2.TABLES[prod].name} table", off)
        val yn = mercY(t.north); val ys = mercY(t.south)
        val stride = maxOf(1, drawnIdx.size / 400)
        var sampled = 0; var agree = 0; val values = ArrayList<Float>()
        for (k in drawnIdx.indices step stride) {
            val i = drawnIdx[k]; val x = i % n; val y = i / n
            val lat = invMercY(yn + (ys - yn) * (y + 0.5) / n); val lon = t.west + (t.east - t.west) * (x + 0.5) / n
            val s = L2.sampleGate(c, m, lat0, lon0, lat, lon, ai, filter) ?: continue
            sampled++
            if (lut[s.raw] == t.px[i] && !s.masked) { agree++; s.value?.let { values += it; assertTrue("$label: value $it out of range", valueOk(it)) } }
        }
        assertTrue("$label: sampled $sampled", sampled >= minOf(200, drawnIdx.size / stride))
        // the sampler and the renderer share the gate geometry; they can differ only on a gate/radial boundary
        assertEquals("$label: render path equals reference sampler at every sampled pixel", sampled, agree)
        println("RENDER $label: drawn=${drawnIdx.size} sampled=$sampled agree=$agree values ${values.minOrNull()}..${values.maxOrNull()}")
        return Check(drawnIdx.size, sampled, agree, values)
    }

    private val REF_OK: (Float) -> Boolean = { it >= L2.TABLES[L2.REF].min && it <= 95.5f }   // hidden below 5 dBZ
    private val SW_OK: (Float) -> Boolean = { it >= 0f && it <= 64f * L2.KT }
    /** VEL/SRV pixel values (kt): within 2 × Nyquist (+ storm motion for SRV); for TDWR cuts the radar unfolded itself
     *  (values legitimately beyond its low Nyquist) within the color table's ±140 kt. */
    private fun velOk(c: Cut, nyqMs: Float, motionKt: Double = 0.0): (Float) -> Boolean {
        val lim = if (L2.radarUnfolded(c)) 140.0 + motionKt else 2 * nyqMs * L2.KT + motionKt + 1.0
        return { abs(it) <= lim } }
    private val MOTION = L2.Motion.fromDirSpeed(240.0, 35.0)

    /** Known dealias misfolds (0.3.0–0.4.4 unfolder, unchanged in 0.4.4): gates whose dealiased |v| is above 2 × Nyquist.
     *  Each is a small raw value (0–12 m/s) shifted one fold (+/−2 Vn) at the edge of a region, at 170–290 km, which
     *  extremeFix keeps because its neighbors were shifted too. Locked here so it cannot get worse; fixing it is
     *  dealiaser work (RISK.md / SELFCHECK P0-2). Key: file name + elevation number. */
    private var lastOver = 0
    private val KNOWN_OVER_2VN = mapOf(
        "KTLX20240428_024012_V06 el2" to 15, "KTLX20240428_024012_V06 el6" to 10, "KTLX20240428_024012_V06 el12" to 11,
        "KTLX20240428_024012_V06 el18" to 4, "KFDR20130531_231524_V06.gz el2" to 160, "KTLX20130531_230523_V06.gz el2" to 1,
        "KTLX20130531_231434_V06.gz el2" to 2, "KTLX20130531_231911_V06.gz el2" to 1)

    /** P0-2: |dealiased velocity| ≤ 2 × the radial's Nyquist at every gate (WSR-88D; raw values are within ±Vn), except
     *  the [KNOWN_OVER_2VN] count for that cut. TDWR cuts the radar already unfolded are not unfolded again: there the
     *  check is that the app passes the radar's values through unchanged. Returns the gates checked. */
    private fun assertWithin2Nyq(label: String, c: Cut, key: String = "", filter: Boolean = true): Int {
        val d = L2.deriveVel(c, true, null, filter = filter)
        if (L2.radarUnfolded(c)) {
            var n = 0
            for (ri in c.radials.indices) { val a = c.radials[ri].moms[L2.VEL] ?: continue; val b = d.radials[ri].moms[L2.VEL]!!
                for (g in 0 until a.ng) { val ra = a.raw(g); if (ra < 2) continue; n++
                    assertEquals("$label: radar-unfolded value passed through", a.value(ra), b.value(b.raw(g)), 0.25f + 1e-3f) } }
            println("VEL $label: radar-unfolded (TDWR), $n gates passed through"); lastOver = 0
            return n
        }
        val cutNyq = c.radials.firstOrNull { it.nyq > 0 }?.nyq ?: 0f
        assertTrue("$label: has a Nyquist", cutNyq > 0f)
        var n = 0; var worst = 0f; val over = ArrayList<String>()
        d.radials.forEachIndexed { ri, r -> val mo = r.moms[L2.VEL] ?: return@forEachIndexed
            val ny = c.radials[ri].nyq.takeIf { it > 0 } ?: cutNyq
            val mk = d.spikeMasks[L2.VEL]
            for (g in 0 until mo.ng) { val raw = mo.raw(g); if (raw < 2 || mk?.masked(ri, g) == true) continue; n++
                val v = mo.value(raw); worst = maxOf(worst, abs(v) / ny)
                if (abs(v) > 2 * ny + 0.25f) over += "az ${r.az} ${(mo.first + g * mo.gs) / 1000} km $v" } }   // 0.25 = half the 0.5 m/s code step
        val allowed = KNOWN_OVER_2VN[key] ?: 0; lastOver = over.size
        println("VEL $label: $n gates, worst |v|/Nyquist = ${"%.2f".format(worst)}, over 2 Vn: ${over.size} (known $allowed)")
        assertTrue("$label: ${over.size} gates over 2 × Nyquist (known $allowed): ${over.take(5)}", over.size <= allowed)
        return n
    }

    /** SRV = dealiased VEL − storm motion along the beam, at every 5th gate (P0-2). */
    private fun assertSrvIsVelMinusMotion(label: String, c: Cut, mot: L2.Motion) {
        val dv = L2.deriveVel(c, true, null, filter = true); val sv = L2.deriveVel(c, true, mot, filter = true)
        var n = 0
        for (ri in c.radials.indices) { val a = dv.radials[ri].moms[L2.VEL] ?: continue; val b = sv.radials[ri].moms[L2.VEL]!!
            val az = Math.toRadians(c.radials[ri].az.toDouble()); val along = (mot.u * sin(az) + mot.v * cos(az)).toFloat()
            for (g in 0 until a.ng step 5) { val ra = a.raw(g); if (ra < 2) continue; n++
                assertEquals("$label az ${c.radials[ri].az} gate $g", a.value(ra) - along, b.value(b.raw(g)), 0.5f + 1e-3f) } }   // two 0.5 m/s roundings
        assertTrue("$label: SRV gates checked $n", n > 1000)
    }

    private fun framesOf(vols: List<Pair<String, Volume>>, m: Int): List<Triple<String, Volume, Cut>> =
        vols.flatMap { (name, v) -> L2.sweepsNear(v, 0.5f, m).map { Triple(name, v, it) } }.sortedBy { it.third.t1 }

    private val tokcFiles: List<File> get() {
        val d = File(Fix.L2, "v037/tgftp"); Fix.require("TOKC tgftp Nov 3 2026 (v037)", d.isDirectory)
        return d.listFiles()!!.filter { it.name.endsWith(".bz2") }.sortedBy { it.name }
    }

    // ---------------------------------------------------------------- BLK-1 / P0-1 / P0-2: TOKC render checks
    /** TOKC (TDWR, NWS tgftp, Nov 3 2026 storms): REF/VEL/SRV/SW in Long-range and in All, through the app's own
     *  loop pick; oldest, middle and newest frame of each loop are drawn and checked. */
    @Test fun tokcRendersAllProductsLongAndAll() {
        val vols = tokcFiles.map { it.name to vol(it) }   // parsed once for all 8 views
        for (mode in listOf(Logic.TDWR_SCANS_LONG, Logic.TDWR_SCANS_ALL)) {
            val modeName = if (mode == Logic.TDWR_SCANS_LONG) "Long" else "All"
            for (prod in listOf(L2.REF, L2.VEL, L2.P_SRV, L2.SW)) {
                val m = L2.momentOf(prod)
                val pick = Logic.pickLoop(framesOf(vols, m), mode, m, true, 10, Logic.Loop.STEP_MS)
                assertTrue("TOKC $modeName ${L2.TABLES[prod].name}: loop has frames", pick.frames.size >= 5)
                if (mode == Logic.TDWR_SCANS_LONG && prod == L2.REF)
                    assertTrue("Long: REF loop is long-range scans (+ newest short)", pick.frames.dropLast(1).all { Logic.tdwrLongRange(it.third) })
                val sel = listOf(pick.frames.first(), pick.frames[pick.frames.size / 2], pick.frames.last()).distinct()
                for ((name, v, c0) in sel) {
                    val label = "TOKC $modeName ${L2.TABLES[prod].name} $name el${c0.elNum}"
                    val nyq = c0.radials.firstOrNull { it.nyq > 0 }?.nyq ?: 0f
                    when (prod) {
                        L2.REF -> renderCheck(label, v, c0, prod, valueOk = REF_OK)
                        L2.SW -> renderCheck(label, v, c0, prod, valueOk = SW_OK)
                        L2.VEL -> { assertWithin2Nyq(label, c0, "$name el${c0.elNum}")
                            renderCheck(label, v, L2.deriveVel(c0, true, null, filter = true), prod, valueOk = velOk(c0, nyq)) }
                        L2.P_SRV -> { assertSrvIsVelMinusMotion(label, c0, MOTION)
                            renderCheck(label, v, L2.deriveVel(c0, true, MOTION, filter = true), prod, valueOk = velOk(c0, nyq, MOTION.speedKt)) }
                    }
                }
            }
        }
    }

    /** KTLX (NEXRAD) incl. SAILS: every 0.5° sweep of the Apr 28 2024 SAILS volume and the Nov 1 2026 volume. */
    @Test fun ktlxSailsRendersAllProducts() {
        for (rel in listOf("l2/l3cases/KTLX20240428_024012_V06", Fix.KTLX_1101)) {
            val v = vol(Fix.file(rel))
            val refs = L2.sweepsNear(v, 0.5f, L2.REF); val vels = L2.sweepsNear(v, 0.5f, L2.VEL)
            // v0.4.4-r2 (MF-3): exact sweep counts, so the loops below cannot pass by running zero times
            if (rel.contains("2024")) { assertEquals("SAILS 0.5° REF sweeps", 4, refs.size); assertEquals("SAILS 0.5° VEL sweeps", 4, vels.size) }
            else { assertTrue("Nov 1 REF sweeps", refs.isNotEmpty()); assertTrue("Nov 1 VEL sweeps", vels.isNotEmpty()) }
            // v0.4.5 (Claude r2 nit): collect the Check each renderCheck returns instead of counting loop passes (the old
            // `views` count could not fail). Every sweep must produce one Check that drew and sampled pixels.
            val checks = ArrayList<Pair<String, Check>>()
            for (c in refs) { val lb = "KTLX ${rel.substringAfterLast('/')} REF el${c.elNum}"; checks += lb to renderCheck(lb, v, c, L2.REF, valueOk = REF_OK) }
            for (c in vels) { val nyq = c.radials.first { it.nyq > 0 }.nyq; val lb = "KTLX ${rel.substringAfterLast('/')} el${c.elNum}"
                assertWithin2Nyq("$lb VEL", c, "${rel.substringAfterLast('/')} el${c.elNum}")
                checks += "$lb VEL" to renderCheck("$lb VEL", v, L2.deriveVel(c, true, null, filter = true), L2.VEL, valueOk = velOk(c, nyq))
                assertSrvIsVelMinusMotion("$lb SRV", c, MOTION)
                checks += "$lb SRV" to renderCheck("$lb SRV", v, L2.deriveVel(c, true, MOTION, filter = true), L2.P_SRV, valueOk = velOk(c, nyq, MOTION.speedKt))
                checks += "$lb SW" to renderCheck("$lb SW", v, c, L2.SW, valueOk = SW_OK) }
            assertEquals("$rel: one render check per REF sweep and per VEL/SRV/SW view", refs.size + 3 * vels.size, checks.size)
            assertEquals("$rel: distinct views checked", checks.size, checks.map { it.first }.toSet().size)
            for ((lb, ck) in checks) { assertTrue("$lb: drew pixels", ck.drawn > 0); assertTrue("$lb: sampled pixels", ck.sampled > 0)
                assertTrue("$lb: sampled values in range", ck.values.isNotEmpty()) }
        }
    }

    /** P0-2 over every 0.5° VEL sweep of the real KTLX, El Reno (KTLX/KFDR) and TOKC volumes. */
    @Test fun velWithin2NyquistOnAllRealVolumes() {
        val files = listOf(Fix.file(Fix.KTLX_1101), Fix.file("l2/l3cases/KTLX20240428_024012_V06")) +
            (File(Fix.L2, "elreno").listFiles()?.filter { it.name.endsWith(".gz") }?.sortedBy { it.name } ?: emptyList()).also { Fix.require("El Reno volumes", it.isNotEmpty()) } +
            tokcFiles
        val seen = HashSet<String>(); var gates = 0L; var dirty = 0; var overAll = 0
        for (f in files) { val v = vol(f); for (c in L2.sweepsNear(v, 0.5f, L2.VEL)) { val key = "${f.name} el${c.elNum}"; seen += key
            gates += assertWithin2Nyq(key, c, key); if (lastOver > 0) dirty++; overAll += lastOver } }
        assertTrue("every known misfold cut was checked", seen.containsAll(KNOWN_OVER_2VN.keys))
        // v0.4.4-r2 (MF-3): the numbers the notes quote, asserted
        assertEquals("real 0.5° VEL sweeps checked", 90, seen.size)
        assertEquals("sweeps with misfolds", 8, dirty)
        assertEquals("misfolded gates", 204, overAll)
        println("P0-2: ${seen.size} VEL sweeps, $gates gates; known misfold gates ${KNOWN_OVER_2VN.values.sum()}")
    }

    /** The 0.4.3 dead-code removal must not bring back the "TDWR Long wipes VEL/SW" bug: in Long mode the VEL and SW
     *  loops keep their (short-range) frames; only REF is restricted to long-range scans. */
    @Test fun tdwrLongKeepsVelAndSwFrames() {
        val vols = tokcFiles.map { it.name to vol(it) }
        for (m in listOf(L2.VEL, L2.SW)) {
            val fr = framesOf(vols, m)
            assertTrue(fr.isNotEmpty())
            val long = Logic.pickLoop(fr, Logic.TDWR_SCANS_LONG, m, true, 10, Logic.Loop.STEP_MS)
            val all = Logic.pickLoop(fr, Logic.TDWR_SCANS_ALL, m, true, 10, Logic.Loop.STEP_MS)
            assertEquals("moment $m: Long = All for VEL/SW", all.frames.map { it.third.t1 }, long.frames.map { it.third.t1 })
            assertTrue("moment $m: frames kept (${long.frames.size})", long.frames.size >= 5)
        }
    }

    // ---------------------------------------------------------------- BLK-2 / P0-3 / P0-4: spike mask
    private fun digest(c: Cut): String { val md = MessageDigest.getInstance("SHA-256")
        for (r in c.radials) for (mo in r.moms) if (mo != null) for (g in 0 until mo.ng) { val x = mo.raw(g); md.update((x shr 8).toByte()); md.update(x.toByte()) }
        return md.digest().joinToString("") { "%02x".format(it) } }
    /** Visible (colored) REF gates at ≥ 30 km on radial ri, with or without the mask. */
    private fun visibleFar(c: Cut, ri: Int, masked: Boolean): Int { val mo = c.radials[ri].moms[L2.REF] ?: return 0
        val lut = L2.lut(L2.REF, mo); val mk = L2.spikeMask(c, L2.REF)
        return (0 until mo.ng).count { g -> mo.first + g * mo.gs >= 30_000 && mo.filled(g) && lut[mo.raw(g)] != 0 && !(masked && mk.masked(ri, g)) } }

    /** TOKC 9:05 and 9:11 PM CT Nov 11 (the spoke William saw at 301°/302°): the spoke AND the 30–100 km stub 0.4.3 left
     *  are gone; what is left on the spoke radials beyond 30 km is no more than on the radials beside them. Raw data unchanged. */
    @Test fun tokcSpokeAndStubMasked() {
        for (rel in listOf(Fix.TOKC_SPIKE, Fix.TOKC_SPIKE_0305)) {
            val v = vol(Fix.file(rel)); val c = L2.pickCut(v, 0.5f, L2.REF) ?: L2.sweepsNear(v, 0.5f, L2.REF).maxBy { it.t1 }
            assertTrue("$rel: long-range REF", Logic.tdwrLongRange(c))
            val before = digest(c)
            val mk = L2.spikeMask(c, L2.REF)
            val spokes = c.radials.indices.filter { c.radials[it].az in 300.7f..302.7f }
            assertEquals("$rel: two spoke radials", 2, spokes.size)
            // "looks like any other radial": the 95th percentile of visible gates ≥ 30 km over every other radial
            val others = c.radials.indices.filter { it !in spokes }.map { visibleFar(c, it, masked = true) }.sorted()
            val maxBeside = others[(others.size * 95) / 100]
            for (ri in spokes) {
                val raw = visibleFar(c, ri, masked = false); val after = visibleFar(c, ri, masked = true)
                println("TOKC $rel az ${c.radials[ri].az}: visible ≥30 km $raw → $after (other radials: p95 $maxBeside, max ${others.last()}) masked ${mk.count(ri)}")
                assertTrue("$rel: the spoke is in the raw data ($raw)", raw > 500)
                assertTrue("$rel az ${c.radials[ri].az}: $after visible gates left beyond 30 km, other radials p95: $maxBeside", after <= maxBeside)
            }
            // nothing masked off the spoke
            for (ri in c.radials.indices) if (ri !in spokes) assertEquals("$rel az ${c.radials[ri].az} masked", 0, mk.count(ri))
            // the rendered image: spoke pixels gone, raw cut untouched
            val (lat0, lon0) = siteOf(v)
            renderCheck("TOKC spike $rel after", v, c, L2.REF, halfKm = 420.0, minDrawn = 50, valueOk = REF_OK)
            assertEquals("raw data unchanged by mask + render", before, digest(c))
            // the VEL/SW cut of these volumes has no spoke: nothing masked there
            for (m in listOf(L2.VEL, L2.SW)) for (c2 in L2.sweepsNear(v, 0.5f, m)) assertTrue("$rel moment $m", L2.spikeMask(c2, m).isEmpty)
            assertTrue(lat0.isFinite() && lon0.isFinite())
        }
    }

    /** Real storms are not touched: no gate masked in any 0.5° REF/VEL/SW sweep of KTLX (Nov 1 2026, SAILS Apr 28 2024),
     *  the El Reno KTLX/KFDR volumes (May 31 2013) and all TOKC Nov 3 2026 storm volumes. */
    @Test fun realStormsUnchangedByMask() {
        val files = listOf(Fix.file(Fix.KTLX_1101), Fix.file("l2/l3cases/KTLX20240428_024012_V06")) +
            (File(Fix.L2, "elreno").listFiles()?.filter { it.name.endsWith(".gz") }?.sortedBy { it.name } ?: emptyList()).also { Fix.require("El Reno volumes", it.isNotEmpty()) } +
            tokcFiles
        var cuts = 0; var gates = 0L
        for (f in files) { val v = vol(f)
            for (c in (L2.sweepsNear(v, 0.5f, L2.REF) + L2.sweepsNear(v, 0.5f, L2.VEL)).distinct()) for (m in listOf(L2.REF, L2.VEL, L2.SW)) {
                if (c.radials.none { it.moms.getOrNull(m) != null }) continue
                val before = digest(c); val mk = L2.spikeMask(c, m); cuts++
                gates += c.radials.sumOf { r -> r.moms.getOrNull(m)?.let { mo -> (0 until mo.ng).count { mo.filled(it) } } ?: 0 }
                assertTrue("${f.name} el${c.elNum} moment $m: ${mk.stats}", mk.isEmpty)
                assertEquals(before, digest(c)) } }
        println("MASK real storms: $cuts cuts, $gates filled gates, 0 masked")
        assertEquals("real cuts checked (v0.4.4-r2 MF-3: exact)", 305, cuts)
    }

    /** The mask is taken from the RAW velocities before dealiasing: synthetic spoke of alternating ±Nyquist garbage on
     *  one radial (neighbors empty) next to a smooth storm. Masked gates are NaN in dealias (they cannot pull the unfold),
     *  the derived cut carries the raw cut's mask, and filter = false (Advanced off switch) shows the spoke again. */
    @Test fun velMaskBeforeDealiasAndOffSwitch() {
        val ng = 800; val nyq = 20f
        val c = Cut(1); c.complete = true; c.kept = true; c.momentNames += "VEL"; c.maxGates[L2.VEL] = ng; c.addEl(0.5f)
        for (az in 0 until 360) {
            val d = ByteArray(ng) { g -> when {
                az in 20..80 && g in 20 until 300 -> (129 + 2 * (10 + (az - 50) / 3)).toByte()               // smooth storm, ±20 m/s scale
                az == 200 && g >= 40 -> (if (g % 2 == 0) 129 + 2 * 19 else 129 - 2 * 19).toByte()            // ±19 m/s garbage spoke
                else -> 0 } }
            val moms = arrayOfNulls<Moment>(L2.MOMENTS.size); moms[L2.VEL] = Moment(ng, 0, 250, 2f, 129f, d, null)
            c.radials += Radial(az.toFloat(), 2, 0L, 0, nyq, moms)
        }
        val mk = L2.spikeMask(c, L2.VEL)
        assertTrue("spoke masked", mk.count(200) > 600); assertEquals("storm not masked", 0, (20..80).sumOf { mk.count(it) })
        val dl = L2.dealias(c, mk)
        assertTrue("masked gates are not unfolded", (0 until ng).filter { mk.masked(200, it) }.all { dl[200][it].isNaN() })
        val d1 = L2.deriveVel(c, true, null, filter = true)
        assertSame("derived cut carries the raw cut's mask", mk, d1.spikeMasks[L2.VEL])
        val d0 = L2.deriveVel(c, true, null, filter = false)
        assertNull("filter off: no mask", d0.spikeMasks[L2.VEL])
        fun spokePx(cut: Cut, filter: Boolean): Int {
            val t = L2.Tile(35.0 + 1.5, 35.0 - 1.5, -97.0 - 1.8, -97.0 + 1.8, 300, 300)
            val mo = cut.radials[0].moms[L2.VEL]!!; L2.render(t, cut, L2.VEL, 35.0, -97.0, L2.lut(L2.VEL, mo), L2.azIndex(cut), filter = filter)
            // pixels in the 199–201° wedge beyond 30 km
            var n = 0; for (y in 0 until 300) for (x in 0 until 300) { if (t.px[y * 300 + x] == 0) continue
                val lat = 35.0 + 1.5 - 3.0 * (y + 0.5) / 300; val lon = -97.0 - 1.8 + 3.6 * (x + 0.5) / 300
                val s = L2.Geo.inverse(35.0, -97.0, lat, lon); if (s[0] > 30_000 && s[1] in 199.0..201.0) n++ }
            return n }
        assertEquals("filter on: spoke not drawn", 0, spokePx(d1, true))
        assertTrue("filter off (Advanced switch): spoke drawn", spokePx(d0, false) > 50)
        assertTrue("raw cut with filter off draws it too", spokePx(c, false) > 50)
    }

    /** Tap readout: the RAW value of a masked gate, marked "(filtered)"; the off switch reads it unmarked. */
    @Test fun readoutShowsRawValueAndFiltered() {
        val v = vol(Fix.file(Fix.TOKC_SPIKE)); val c = L2.pickCut(v, 0.5f, L2.REF)!!
        val (lat0, lon0) = siteOf(v)
        val ri = c.radials.indices.first { c.radials[it].az in 302.0f..302.5f }
        val mk = L2.spikeMask(c, L2.REF); val mo = c.radials[ri].moms[L2.REF]!!
        val g = (0 until mo.ng).first { mk.masked(ri, it) && mo.first + it * mo.gs > 120_000 && L2.lut(L2.REF, mo)[mo.raw(it)] != 0 }
        val rangeM = mo.first + g * mo.gs.toDouble()
        val (lat, lon) = L2.Geo.forward(lat0, lon0, c.radials[ri].az.toDouble() + 0.0, L2.Geo.ground(rangeM, c.el.toDouble()))
        val on = L2.sampleGate(c, L2.REF, lat0, lon0, lat, lon)!!; val off = L2.sampleGate(c, L2.REF, lat0, lon0, lat, lon, filter = false)!!
        assertTrue("masked", on.masked); assertFalse(off.masked)
        assertEquals("raw value shown", L2.TABLES[L2.REF].toDisplay(mo.value(mo.raw(g))), on.value!!, 0.01f)
        assertEquals(on.raw, off.raw)
        val txt = RadarVm.readoutText(L2.REF, on, 150.0, "TOKC", c.t1)
        assertTrue(txt, txt.contains("%.1f dBZ (filtered: interference)".format(java.util.Locale.US, on.value)))
        assertFalse(RadarVm.readoutText(L2.REF, off, 150.0, "TOKC", c.t1).contains("filtered"))
        assertEquals("old sample() unchanged", off.raw to off.value, L2.sample(c, L2.REF, lat0, lon0, lat, lon))
    }

    // ---------------------------------------------------------------- renderer seam
    /** CpuRenderer (the 0.4.4 seam) draws exactly what L2.render draws, tile for tile (KTLX REF, full 9-tile layout). */
    @Test fun cpuRendererIsTheOldPath() = runBlocking {
        val v = vol(Fix.file(Fix.KTLX_1101)); val c = L2.pickCut(v, 0.5f, L2.REF)!!
        val mo = c.radials.firstNotNullOf { it.moms[L2.REF] }; val lut = L2.lut(L2.REF, mo); val ai = L2.azIndex(c)
        val a = L2.layout(v.lat, v.lon, coreM = 500.0, outerM = 1000.0); val b = L2.layout(v.lat, v.lon, coreM = 500.0, outerM = 1000.0)
        CpuRenderer.draw(a, c, L2.REF, v.lat, v.lon, lut, ai, true)
        for (t in b) L2.render(t, c, L2.REF, v.lat, v.lon, lut, ai)
        for (i in a.indices) assertArrayEquals("tile $i", b[i].px, a[i].px)
        assertTrue(a.sumOf { t -> t.px.count { it != 0 } } > 10_000)
        assertEquals("CPU", CpuRenderer.name); assertFalse(CpuRenderer.ownsTextures)
    }

    // ---------------------------------------------------------------- BLK-5 prep: diagnostic lines
    @Test fun diagnosticLines() {
        var now = 1_000_000L; val m = Diag.Meter { now }
        assertEquals("Render: no frames drawn yet (CPU)", Diag.renderLine(CpuRenderer, m.renderTimes()))
        for (ms in 1L..25L) m.render(ms * 10)
        assertEquals(Diag.RENDER_KEEP, m.renderTimes().size)
        assertEquals("Render: last 250 ms · avg 155 ms · max 250 ms over 20 frames (CPU)", Diag.renderLine(CpuRenderer, m.renderTimes()))
        assertNull(m.mbPerHour(5_000_000)); now += 59_999; assertNull("needs a minute", m.mbPerHour(6_000_000))
        now += 1; val r = m.mbPerHour(6_000_000)!!
        assertEquals(1.0, r.first, 1e-9); assertEquals(60.0, r.second, 1e-6)
        assertEquals("Data: 1.0 MB this session = 60.0 MB/h (app downloads: Level II, alerts, storms, SPC; map tiles not counted)", Diag.dataLine(r))
        assertEquals("Data: measuring (needs 1 min)", Diag.dataLine(null))
        assertEquals("Heap: 120 MB used of 512 MB max", Diag.heapLine(120_000_000, 512_000_000))
        assertTrue(Diag.textureLine(CpuRenderer, 10, 80_000_000).startsWith("GPU textures: n/a (CPU renderer; MapLibre holds ~80 MB"))
        val gpu = object : RadarRenderer { override val name = "GPU"; override val ownsTextures = true
            override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean) {} }
        assertEquals("GPU textures: 80 MB in 10 frames (GPU)", Diag.textureLine(gpu, 10, 80_000_000))
    }

    /** v0.4.4-r2 (MF-1): the baseline is taken at start(), so the FIRST report after a soak has MB/h, not "measuring". */
    @Test fun meterBaselineAtStart() {
        var now = 0L; val m = Diag.Meter { now }
        assertFalse(m.started)
        m.start(1_000_000); assertTrue(m.started)
        now += 30 * 60_000L
        val r = m.mbPerHour(26_000_000)
        assertNotNull("first call after 30 min already has a rate", r)
        assertEquals(25.0, r!!.first, 1e-9); assertEquals(50.0, r.second, 1e-6)
        m.start(99_000_000); now += 30 * 60_000L
        assertEquals("a second start() does not move the baseline", 50.0, m.mbPerHour(51_000_000)!!.first, 1e-9)
    }

    /** v0.4.4-r2 (MF-2): Layers shows the recorded failure whenever there is one. */
    @Test fun stormStartNoticeWheneverRecorded() {
        assertNull(Logic.stormStartNotice(""))
        assertEquals("Last start failure: 8:01 PM CT: IllegalStateException", Logic.stormStartNotice("8:01 PM CT: IllegalStateException"))
    }

    /** v0.4.4-r2 (seam for the dropped V0363Test grep): the composite rebuild is followed by the loop sync, in that order,
     *  and while looping the newest frame is never shown by the rebuild itself. Reverting CompositeSync.set to skip the
     *  sync fails this test. MainActivity calls only CompositeSync.set (one call), not RadarMap.setComposite. */
    @Test fun compositeSetThenSync() {
        val calls = ArrayList<String>()
        val fake = object : CompositeTarget {
            var mins = emptyList<Int>()
            override fun setComposite(on: Boolean, bust: Long, minutes: List<Int>, compValid: Long?, newestRelative: Boolean, looping: Boolean) {
                calls += "set(looping=$looping)"; mins = if (on) minutes else emptyList()
                val (_, show) = Logic.CompGate.afterSet(looping, minutes.map { "m$it" }, null)
                if (show) calls += "showFrame(newest)" }
            override val frameCount get() = mins.size
            override val frameMinutes get() = mins
            override fun hideComposite() { calls += "hide" }
            override fun showFrame(i: Int) { calls += "showFrame($i)" }
        }
        val cs = CompositeSync { fake }
        val valid = 1_762_900_000_000L; val mins = listOf(20, 15, 10, 5, 0)
        // looping, Level II scan 10 min before the newest composite: rebuild, then the 10-min frame (index 2)
        val r = cs.set(true, 1L, mins, valid, false, looping = true, showComp = true, shownScan = valid - 10 * 60_000L)
        assertEquals(listOf("set(looping=true)", "showFrame(2)"), calls)
        assertEquals(valid - 10 * 60_000L, r!!.time)
        // not looping: the rebuild shows the newest itself and the sync does nothing
        calls.clear(); assertNull(cs.set(true, 1L, mins, valid, false, looping = false, showComp = true, shownScan = null))
        assertEquals(listOf("set(looping=false)", "showFrame(newest)"), calls)
        // no map yet: nothing
        assertNull(CompositeSync { null }.set(true, 1L, mins, valid, false, true, true, valid))
    }

    @Test fun netCountsBytes() {
        val before = Net.rxBytes.get()
        Net.rxBytes.addAndGet(1234)
        assertEquals(before + 1234, Net.rxBytes.get())
    }

    // ---------------------------------------------------------------- BLK-4 logic: first poll, setup card
    @Test fun stormFirstPollWithin5s() {
        assertTrue(AlertWatch.FIRST_POLL_MS <= 5_000)
        assertEquals("no poll yet", AlertWatch.FIRST_POLL_MS, AlertWatch.firstPollDelayMs(Long.MAX_VALUE))
        assertEquals("clock went back", AlertWatch.FIRST_POLL_MS, AlertWatch.firstPollDelayMs(-5_000))
        assertEquals("last poll 20 s ago", AlertWatch.FIRST_POLL_MS, AlertWatch.firstPollDelayMs(20_000))
        assertEquals("last poll 15 s ago", AlertWatch.FIRST_POLL_MS, AlertWatch.firstPollDelayMs(15_000))
        // the poll that started storm mode ran 3 s ago: next poll one storm interval after IT, not a duplicate now
        assertEquals(AlertWatch.STORM_MS - 3_000, AlertWatch.firstPollDelayMs(3_000))
        assertEquals(AlertWatch.STORM_MS, AlertWatch.firstPollDelayMs(0))
        // so the gap between two polls is never longer than the storm interval
        for (s in 0L until AlertWatch.JUST_POLLED_MS step 500) assertEquals(AlertWatch.STORM_MS, s + AlertWatch.firstPollDelayMs(s))
    }

    @Test fun setupCardOnlyWhenSomethingIsLeft() {
        assertTrue(Logic.setupCardShown(warnOn = true, dismissed = false, batteryExempt = false, dndOverride = false))
        assertTrue(Logic.setupCardShown(true, false, true, false))
        assertTrue(Logic.setupCardShown(true, false, false, true))
        assertFalse("both done", Logic.setupCardShown(true, false, true, true))
        assertFalse("dismissed", Logic.setupCardShown(true, true, false, false))
        assertFalse("alerts off", Logic.setupCardShown(false, false, false, false))
    }

    // ---------------------------------------------------------------- timers
    /** The 250 ms tick runs only while a gate is pending: on any sequence of shows/ticks, tick() with no gate pending
     *  is a no-op, so skipping it changes nothing; and the gate is always dropped by the first tick after READY_MS. */
    @Test fun gateTickOnlyWhenNeeded() {
        val rnd = java.util.Random(44); var next = 0; val ids = ArrayList<String>()
        var st = Logic.CompGate.State(); var now = 0L; var ticksRun = 0; var ticksSkipped = 0
        repeat(3000) {
            now += rnd.nextInt(1500)
            val keep = ids.takeLast(4).toSet()
            when (rnd.nextInt(5)) {
                0 -> { val id = "c${next++}"; ids += id; st = Logic.CompGate.created(st, id, now) }        // a new composite layer
                1, 2 -> if (ids.isNotEmpty()) st = Logic.CompGate.show(st, ids[maxOf(0, ids.size - 1 - rnd.nextInt(3))], now, keep).state
                3 -> st = Logic.CompGate.setLooping(st, rnd.nextInt(6) == 0)
                else -> {
                    val t = Logic.CompGate.tick(st, now, keep)
                    if (!Logic.Timers.gateTick(Logic.CompGate.needsTick(st))) {
                        ticksSkipped++; assertEquals("skipped tick is a no-op", st, t.state); assertTrue(t.remove.isEmpty() && t.hide.isEmpty())
                    } else ticksRun++
                    st = t.state
                }
            }
        }
        assertTrue("both paths exercised ($ticksRun run, $ticksSkipped skipped)", ticksRun > 20 && ticksSkipped > 20)
        assertTrue(Logic.Timers.clock(true)); assertFalse(Logic.Timers.clock(false))
        assertEquals(250L, Logic.Timers.GATE_TICK_MS); assertEquals(15_000L, Logic.Timers.CLOCK_MS)
    }
}
