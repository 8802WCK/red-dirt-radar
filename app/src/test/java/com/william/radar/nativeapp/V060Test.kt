package com.william.radar.nativeapp

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.*

/** v0.6.0 beta: loop player / cold start / crossfade / scrub logic, soft edges (synthetic rules + real TOKC and KTLX
 *  for REF / VEL / SRV / SW), Windy layers (real HRRR fixtures: wind rotation, arrows, field image, loader budget and
 *  reuse), and the vertical cross-section (synthetic volume, beam height, real KTLX volume, volume pickers). */
class V060Test {
    @Test fun versionIs060() {   // 0.6.1: at least 0.6.0 (exact version in V061Test), as the older version tests do
        assertTrue("versionCode ${BuildConfig.VERSION_CODE} must be ≥ 28", BuildConfig.VERSION_CODE >= 28)
        assertTrue(BuildConfig.VERSION_NAME, Ver.atLeast(BuildConfig.VERSION_NAME, "0.6.0"))
    }

    // ---------------------------------------------------------------- loop player
    /** 0.7.11: restored 0.6.0–0.7.4 rule (disclosed): stay idle on newest while loading. */
    @Test fun playerHoldsNewestWhileLoading() {
        assertTrue("no loop yet", Logic.Loop.playerIdle(hasLoop = false, loading = false))
        assertTrue("2+ frames while the rest still loads: hold newest", Logic.Loop.playerIdle(hasLoop = true, loading = true))
        assertTrue(Logic.Loop.playerIdle(hasLoop = false, loading = true))
        assertFalse("loop complete: play", Logic.Loop.playerIdle(hasLoop = true, loading = false))
    }

    @Test fun radarScopeTimingAndCrossfade() {
        // 0.7.4-r2 (William's RadarScope side-by-side): 0.6 / 0.3 / 0.18 s, newest 1.5 s (v0.6.0–0.7.4: 1.5 / 1.0 / 0.6 s, 3 s)
        assertEquals(listOf(600L, 300L, 180L), Logic.Loop.SPEEDS.map { it.second })
        assertEquals(1500L, Logic.Loop.DWELL_MS)
        for (f in listOf(0L, 150L, 300L, 400L)) {
            val p = Logic.Loop.fadePlan(f)
            assertEquals(f, p.inMs); assertEquals(0L, p.inDelay); assertEquals(f, p.outMs); assertEquals(f / 2, p.outDelay)
            // the new frame is fully in before the old one is half out: no see-through dip in the middle of a fade
            assertTrue(p.inDelay + p.inMs <= p.outDelay + p.outMs)
            assertTrue(p.outDelay >= p.inDelay)
        }
        // every speed leaves the fade at most half the frame
        for ((_, ms) in Logic.Loop.SPEEDS) assertTrue(Logic.Loop.fadeMs(true, ms) * 2 <= ms)
        assertEquals(0L, Logic.Loop.fadeMs(false, 1000))
    }

    @Test fun scrubIndexIsNearestAndClamped() {
        assertEquals(-1, Logic.Loop.scrubIndex(0f, 0))
        assertEquals(0, Logic.Loop.scrubIndex(-3f, 10)); assertEquals(9, Logic.Loop.scrubIndex(42f, 10))
        assertEquals(3, Logic.Loop.scrubIndex(3.49f, 10)); assertEquals(4, Logic.Loop.scrubIndex(3.5f, 10)); assertEquals(4, Logic.Loop.scrubIndex(4.2f, 10))
        assertEquals(0, Logic.Loop.scrubIndex(0.4f, 1))
    }

    @Test fun opacityPlanTouchesOnlyTheTwoChangingSlots() {
        val slots = listOf("a", "b", null, "c", "d")
        assertEquals(listOf(1 to false, 3 to true), Logic.L2Slots.opacityPlan(slots, "b", "c", force = false))
        assertEquals(emptyList<Pair<Int, Boolean>>(), Logic.L2Slots.opacityPlan(slots, "c", "c", force = false))
        assertEquals("new frame not uploaded yet: only the old one is touched (it stays: not hidden)", listOf(0 to false),
            Logic.L2Slots.opacityPlan(slots, "a", "zz", force = false))
        assertEquals(listOf(0 to false, 1 to false, 2 to false, 3 to true, 4 to false), Logic.L2Slots.opacityPlan(slots, "b", "c", force = true))
        assertEquals(listOf(0 to true), Logic.L2Slots.opacityPlan(slots, null, "a", force = false))
    }

    @Test fun crossSectionTapStates() {
        assertEquals(-1, Logic.XsPick.next(0)); assertEquals(2, Logic.XsPick.next(1)); assertEquals(0, Logic.XsPick.next(2))
    }

    // ---------------------------------------------------------------- soft edges: synthetic
    private val LAT0 = 35.0; private val LON0 = -97.0
    private val NG = 800; private val GS = 250
    private fun cut(m: Int, nAz: Int, nyq: Float = 28f, el: Float = 0.5f, value: (ri: Int, g: Int) -> Float?): Cut {
        val c = Cut(1); c.complete = true; c.kept = true; c.momentNames += L2.MOMENTS[m]; c.maxGates[m] = NG; c.addEl(el)
        val (scale, off) = when (m) { L2.VEL, L2.SW -> 2f to 129f; else -> 2f to 66f }
        for (ri in 0 until nAz) {
            val d8 = ByteArray(NG) { g -> val v = value(ri, g); when { v == null -> 0; v.isNaN() -> 1; else -> (v * scale + off).toInt().coerceIn(2, 255).toByte() } }
            val moms = arrayOfNulls<Moment>(L2.MOMENTS.size); moms[m] = Moment(NG, 0, GS, scale, off, d8, null)
            c.radials += Radial(ri * 360f / nAz, if (nAz >= 720) 1 else 2, 0L, 0, nyq, moms)
        }
        return c
    }
    private fun tile(halfKm: Double = 190.0, n: Int = 380): L2.Tile { val kmLon = L2.KM_LAT * cos(Math.toRadians(LAT0))
        return L2.Tile(LAT0 + halfKm / L2.KM_LAT, LAT0 - halfKm / L2.KM_LAT, LON0 - halfKm / kmLon, LON0 + halfKm / kmLon, n, n) }
    /** Classic, sharp Smooth and soft Smooth pixels of the same tile. */
    private fun three(c: Cut, prod: Int, lat0: Double = LAT0, lon0: Double = LON0, t0: L2.Tile? = null): Triple<IntArray, IntArray, IntArray> {
        val m = L2.momentOf(prod); val mo = c.radials.firstNotNullOf { it.moms.getOrNull(m) }
        val lut = L2.lut(prod, mo); val ai = L2.azIndex(c); val base = t0 ?: tile()
        fun nt() = L2.Tile(base.north, base.south, base.west, base.east, base.w, base.h)
        val a = nt(); val b = nt(); val s = nt()
        L2.render(a, c, m, lat0, lon0, lut, ai); Smooth.render(b, c, m, lat0, lon0, lut, ai); Smooth.render(s, c, m, lat0, lon0, lut, ai, soft = true)
        return Triple(a.px, b.px, s.px)
    }
    private fun alpha(p: Int) = (p ushr 24) and 255
    /** Where both draw and the nearest gate is drawable (sharp Smooth draws a data colour), soft draws the SAME colour
     *  (alpha may be < 255 at an edge). Soft may leave out sharp pixels only at edges (corners of small cells, coverage
     *  < 0.35): at most [maxDropped] of the sharp pixels. Returns the number of pixels compared. */
    private fun sameColourWhereSharpDraws(label: String, b: IntArray, s: IntArray, maxDropped: Double = 0.03): Int {
        var n = 0; var dropped = 0; var drawn = 0
        for (i in b.indices) if (b[i] != 0 && b[i] != L2.FOLDED) { drawn++
            if (s[i] == 0) { dropped++; continue }
            if ((s[i] and 0xFFFFFF) == (L2.FOLDED and 0xFFFFFF)) continue   // range folding outweighs the data here (VEL edge)
            assertEquals("$label px $i colour", b[i] and 0xFFFFFF, s[i] and 0xFFFFFF); n++ }
        assertTrue("$label: soft dropped $dropped of $drawn sharp pixels (≤ ${maxDropped * 100} %)", dropped <= drawn * maxDropped)
        return n
    }

    @Test fun softInteriorEqualsSharpSmoothAndEdgesFade() {
        // ragged 25–150 km ring with a hole sector and a ramp: inside = same colours as sharp Smooth; edges get partial alpha
        val c = cut(L2.REF, 720) { ri, g -> if (g in 100 until 600 && ri !in 100..140 && (g + ri) % 37 != 0) 20f + g * 0.05f else null }
        val (a, b, s) = three(c, L2.REF)
        val n = sameColourWhereSharpDraws("ring", b, s)
        assertTrue(n > 20_000)
        val drawnA = a.count { it != 0 }; val drawnS = s.count { it != 0 }
        val partial = s.count { it != 0 && alpha(it) < 255 }
        println("soft ring: classic $drawnA, soft $drawnS, partial-alpha $partial")
        assertTrue("edges are faded: $partial", partial > drawnA / 200)
        assertTrue("soft area within 10 % of Classic ($drawnS vs $drawnA)", abs(drawnS - drawnA) <= drawnA / 10)
        // interior of a solid ring (no single-gate holes): every pixel with all 8 Classic neighbours drawn is fully opaque
        val solid = cut(L2.REF, 720) { ri, g -> if (g in 100 until 600 && ri !in 100..140) 20f + g * 0.05f else null }
        val (sa, _, ss) = three(solid, L2.REF)
        val w = 380
        var interior = 0
        for (y in 1 until w - 1) for (x in 1 until w - 1) { val i = y * w + x
            if ((-1..1).all { dy -> (-1..1).all { dx -> sa[i + dy * w + dx] != 0 } }) { interior++; assertEquals("interior px $i alpha", 255, alpha(ss[i])) } }
        assertTrue(interior > 10_000)
    }

    @Test fun softPixelsStayWithinOneGateOfData() {
        // a block of gates 200..399 (50–100 km) × radials 100..199 (50–99.5°): every soft pixel lies within one gate / one radial of it
        val c = cut(L2.REF, 720) { ri, g -> if (g in 200..399 && ri in 100..199) 45f else null }
        val (_, _, s) = three(c, L2.REF)
        val t = tile(); val fr = L2.Geo.Frame(LAT0, LON0); val yn = L2.mercY(t.north); val ys = L2.mercY(t.south)
        var n = 0
        for (y in 0 until t.h) for (x in 0 until t.w) { if (s[y * t.w + x] == 0) continue; n++
            val lat = L2.invMercY(yn + (ys - yn) * (y + 0.5) / t.h); val lon = t.west + (t.east - t.west) * (x + 0.5) / t.w
            val sa = fr.inverse(lat, lon); val r = L2.Geo.slant(sa[0], 0.5); val g = r / GS
            assertTrue("px ($x,$y): gate ${"%.2f".format(g)} outside 199..401", g >= 199.0 && g <= 401.0)
            assertTrue("px ($x,$y): az ${"%.2f".format(sa[1])} outside 49..100.5", sa[1] >= 49.0 && sa[1] <= 100.5) }
        assertTrue(n > 1_000)
    }

    @Test fun loneGateStillShowsAndHiddenStaysHidden() {
        val one = cut(L2.REF, 720) { ri, g -> if (ri == 200 && g == 300) 50f else null }
        val (a, _, s) = three(one, L2.REF, t0 = tile(halfKm = 100.0, n = 800))
        assertTrue("Classic draws the gate", a.count { it != 0 } > 0)
        assertTrue("soft keeps a lone gate visible (opaque centre)", s.any { alpha(it) == 255 })
        val hidden = cut(L2.REF, 720) { _, g -> if (g in 100..400) 2f else null }   // below the REF table's first colour
        val (ah, _, sh) = three(hidden, L2.REF)
        assertEquals(0, ah.count { it != 0 }); assertEquals("hidden values stay hidden", 0, sh.count { it != 0 })
    }

    @Test fun softVelocityKeepsFoldsAndRangeFolding() {
        // ±26 m/s alternating sectors (would blend through zero if folds were averaged) + a range-folded block
        val c = cut(L2.VEL, 720, nyq = 28f) { ri, g -> when { g !in 80 until 600 -> null; g in 300..360 && ri in 400..470 -> Float.NaN
            (ri / 60) % 2 == 0 -> 26f else -> -26f } }
        val (a, b, s) = three(c, L2.VEL)
        sameColourWhereSharpDraws("vel", b, s)
        val m = L2.VEL; val lut = L2.lut(L2.VEL, c.radials[0].moms[m]!!)
        val allowed = setOf(Smooth.color(c.radials[0].moms[m]!!, 26f, lut) and 0xFFFFFF, Smooth.color(c.radials[0].moms[m]!!, -26f, lut) and 0xFFFFFF, L2.FOLDED and 0xFFFFFF)
        assertTrue("no colour from blending across a fold", s.all { it == 0 || (it and 0xFFFFFF) in allowed })
        val rfA = a.count { it == L2.FOLDED }; val rfS = s.count { it != 0 && (it and 0xFFFFFF) == (L2.FOLDED and 0xFFFFFF) }
        assertTrue("range-folded block kept ($rfS vs Classic $rfA)", rfA > 200 && rfS >= rfA * 8 / 10)
    }

    // ---------------------------------------------------------------- soft edges: real sweeps
    private fun vol(f: File, all: Boolean = false): Volume { Fix.require(f.path, f.isFile)
        val by = if (f.name.endsWith(".gz")) java.util.zip.GZIPInputStream(f.inputStream()).readBytes() else f.readBytes()
        val p = if (all) L2.Parser() else L2.Parser(L2Live.keepFor(0.5f)); p.feed(by); return p.vol }
    private val MOTION = L2.Motion.fromDirSpeed(240.0, 35.0)

    @Test fun realTokcAndKtlxSoftAllProducts() {
        val out = ArrayList<String>()
        val tokc = File(Fix.L2, "v037/tgftp").also { Fix.require("TOKC tgftp Nov 3 2026 (v037)", it.isDirectory) }
            .listFiles()!!.filter { it.name.endsWith(".bz2") }.maxBy { it.name }
        for ((name, f) in listOf("TOKC" to tokc, "KTLX" to Fix.file(Fix.KTLX_1101))) {
            val v = vol(f); if (v.lat.isNaN()) { v.lat = 35.276; v.lon = -97.510 }
            for (prod in listOf(L2.REF, L2.VEL, L2.P_SRV, L2.SW)) {
                val c0 = L2.sweepsNear(v, 0.5f, L2.momentOf(prod)).maxBy { it.t1 }
                val c = when (prod) { L2.VEL -> L2.deriveVel(c0, true, null, filter = true); L2.P_SRV -> L2.deriveVel(c0, true, MOTION, filter = true); else -> c0 }
                val t = L2.Tile(v.lat + 200 / L2.KM_LAT, v.lat - 200 / L2.KM_LAT, v.lon - 200 / (L2.KM_LAT * cos(Math.toRadians(v.lat))), v.lon + 200 / (L2.KM_LAT * cos(Math.toRadians(v.lat))), 600, 600)
                val (a, b, s) = three(c, prod, v.lat, v.lon, t)
                val label = "$name ${L2.TABLES[prod].name}"
                val same = sameColourWhereSharpDraws(label, b, s)
                val palette = L2.lut(prod, c.radials.firstNotNullOf { it.moms.getOrNull(L2.momentOf(prod)) }).map { it and 0xFFFFFF }.toHashSet()
                assertTrue("$label: soft colours from the table", s.all { it == 0 || (it and 0xFFFFFF) in palette })
                val dA = a.count { it != 0 }; val dS = s.count { it != 0 }; val partial = s.count { it != 0 && alpha(it) < 255 }
                assertTrue("$label drawn $dA", dA > 2_000)
                assertTrue("$label: soft area $dS within 0.8–1.25 × Classic $dA", dS >= dA * 0.8 && dS <= dA * 1.25)
                assertTrue("$label: faded edge pixels $partial", partial > 0)
                out += "$label: classic $dA, soft $dS (partial alpha $partial), same colour as sharp at $same px"
            }
        }
        println(out.joinToString("\n")); assertEquals(8, out.size)
    }

    @Test fun softRendererTimedOnFullLayout() = runBlocking {
        val v = vol(Fix.file(Fix.KTLX_1101)); val c = L2.pickCut(v, 0.5f, L2.REF)!!
        val mo = c.radials.firstNotNullOf { it.moms[L2.REF] }; val lut = L2.lut(L2.REF, mo); val ai = L2.azIndex(c)
        val a = L2.layout(v.lat, v.lon); val k = L2.layout(v.lat, v.lon)
        SmoothRenderer.draw(k, c, L2.REF, v.lat, v.lon, lut, ai, true)
        val t0 = System.nanoTime(); SmoothRenderer.draw(k, c, L2.REF, v.lat, v.lon, lut, ai, true); val ts = (System.nanoTime() - t0) / 1_000_000
        SoftRenderer.draw(a, c, L2.REF, v.lat, v.lon, lut, ai, true)
        val t1 = System.nanoTime(); SoftRenderer.draw(a, c, L2.REF, v.lat, v.lon, lut, ai, true); val tf = (System.nanoTime() - t1) / 1_000_000
        println("full layout KTLX REF (JVM, warm): Smooth sharp $ts ms, Smooth soft $tf ms")
        assertEquals("Smooth soft", SoftRenderer.name); assertFalse(SoftRenderer.ownsTextures)
        assertTrue(a.sumOf { t -> t.px.count { it != 0 } } > 0)
    }

    @Test fun smoothChipIsHonest() {
        assertEquals("Smooth", RenderMode.smoothChip(null))
        assertEquals("Smooth (off for now)", RenderMode.smoothChip("GPU said no"))
    }

    // ---------------------------------------------------------------- Windy layers (real HRRR fixtures)
    private fun grib(name: String) = Grib2.decode(Fix.file("grib/$name").readBytes())
    private val hU by lazy { grib("hrrr-20261112-12z-f01-UGRD10m.grib2") }
    private val hV by lazy { grib("hrrr-20261112-12z-f01-VGRD10m.grib2") }
    private val hT by lazy { grib("hrrr-20261112-12z-f01-TMP2m.grib2") }
    private fun bearing(a: DoubleArray, b: DoubleArray): Double {
        val p1 = Math.toRadians(a[0]); val p2 = Math.toRadians(b[0]); val dl = Math.toRadians(b[1] - a[1])
        return Math.toDegrees(atan2(sin(dl) * cos(p2), cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)))
    }

    @Test fun hrrrWindIsRotatedFromGridToEarth() {
        val g = hU.grid; assertTrue("HRRR is Lambert", g is Grib2.Lambert); assertTrue("HRRR winds are grid-relative", hU.gridRelativeWind)
        var checked = 0
        for ((lat, lon) in listOf(35.3 to -97.5, 47.5 to -122.3, 25.8 to -80.2, 44.0 to -70.0, 32.7 to -117.1, 40.0 to -100.0)) {
            val ij = g.nearest(lat, lon)!!; val i = ij[0]; val j = ij[1]
            // a pure grid +y wind must point along the grid's +j direction on the earth (and +x along +i)
            for ((uv, nb) in listOf(floatArrayOf(0f, 10f) to intArrayOf(i, j + 1), floatArrayOf(10f, 0f) to intArrayOf(i + 1, j))) {
                val e = Windy.earthWind(g, true, i, j, uv[0], uv[1])
                assertEquals("speed kept", 10.0, hypot(e[0].toDouble(), e[1].toDouble()), 1e-3)
                val want = bearing(g.latLon(i, j), g.latLon(nb[0], nb[1]))
                val got = Math.toDegrees(atan2(e[0].toDouble(), e[1].toDouble()))
                var d = got - want; d = ((d + 540) % 360) - 180
                assertEquals("($lat,$lon) uv ${uv.toList()}: bearing $got vs grid axis $want", 0.0, d, 0.5); checked++
            }
        }
        assertEquals(12, checked)
        val e = Windy.earthWind(grib("gfs-20261112-12z-f003-UGRD10m.grib2").grid, false, 0, 0, 3f, 4f)
        assertArrayEquals("lat/lon grids are earth-relative", floatArrayOf(3f, 4f), e, 0f)
    }

    @Test fun arrowsGeoJsonFromRealHrrr() {
        val def = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)   // decimal comma locale must not leak into JSON
            val js = Windy.arrows(hU, hV, 35.3, -97.5)
            assertTrue(js.startsWith("{\"type\":\"FeatureCollection\",\"features\":[")); assertTrue(js.endsWith("]}"))
            val n = Regex("\"MultiLineString\"").findAll(js).count()
            assertTrue("arrows: $n", n in 300..1_000)
            val coords = Regex("\\[(-?\\d+\\.\\d{4}),(-?\\d+\\.\\d{4})]").findAll(js).toList()
            assertEquals("every arrow = shaft (2 points) + head (3 points)", n * 5, coords.size)
            for (c in coords) { val lon = c.groupValues[1].toDouble(); val lat = c.groupValues[2].toDouble()
                assertTrue("$lat,$lon near OKC", abs(lat - 35.3) < 7.5 && abs(lon + 97.5) < 9.5) }
            val spd = Regex("\"spd\":(-?\\d+(\\.\\d+)?)").findAll(js).map { it.groupValues[1].toDouble() }.toList()
            assertEquals(n, spd.size); assertTrue("10 m winds 0–100 kt: ${spd.max()}", spd.all { it in 0.0..100.0 })
            assertFalse("no NaN/Infinity", js.contains("NaN") || js.contains("Infinity"))
        } finally { java.util.Locale.setDefault(def) }
    }

    @Test fun fieldColoursAndTempImage() {
        assertEquals(0, Windy.fieldColor(Windy.Field.TEMP, Float.NaN)); assertEquals(0, Windy.fieldColor(Windy.Field.NONE, 280f))
        assertEquals("32 °F stop", (150 shl 24) or 0x7fd6f0, Windy.fieldColor(Windy.Field.TEMP, 273.15f))
        assertEquals("CAPE under 100 J/kg is clear", 0, Windy.fieldColor(Windy.Field.CAPE, 50f))
        assertNotEquals(0, Windy.fieldColor(Windy.Field.CAPE, 1500f))
        assertEquals("very cold clamps to the first stop", Windy.fieldColor(Windy.Field.TEMP, 200f), Windy.fieldColor(Windy.Field.TEMP, 180f))
        val img = Windy.image(Windy.Field.TEMP, hT, 35.3, -97.5)
        assertEquals(400, img.w); assertEquals(400, img.h); assertEquals(160_000, img.px.size)
        assertTrue(img.north > 35.3 && img.south < 35.3 && img.west < -97.5 && img.east > -97.5)
        assertTrue("HRRR covers the whole box around OKC", img.px.count { it != 0 }.toDouble() / img.px.size > 0.95)
    }

    /** Fake NOAA bucket: one HRRR run (Nov 12 12 UTC f01) = the three fixture messages with a matching .idx. */
    private inner class FakeHrrr(val withRun: Boolean = true) : RangeSource {
        val parts = listOf("UGRD" to "10 m above ground" to "hrrr-20261112-12z-f01-UGRD10m.grib2", "VGRD" to "10 m above ground" to "hrrr-20261112-12z-f01-VGRD10m.grib2",
            "TMP" to "2 m above ground" to "hrrr-20261112-12z-f01-TMP2m.grib2").map { it.first to Fix.file("grib/${it.second}").readBytes() }
        val body = parts.fold(ByteArray(0)) { a, p -> a + p.second }
        val idx = run { var off = 0L; parts.mapIndexed { i, (vl, b) -> "${i + 1}:$off:d=2026111212:${vl.first}:${vl.second}:1 hour fcst:".also { off += b.size } }.joinToString("\n") + "\n" }
        val url = NoaaModels.url(NoaaModels.Model.HRRR, RUN, 1)
        val asked = ArrayList<String>()
        /** r2: runs published in the bucket (the same three messages serve every run). */
        var runs = if (withRun) setOf(RUN) else emptySet()
        private fun served(u: String) = runs.any { u == NoaaModels.url(NoaaModels.Model.HRRR, it, 1) }
        override suspend fun text(url: String): String { asked += url; if (url.endsWith(".idx") && served(url.removeSuffix(".idx"))) return idx; throw HttpError(404) }
        override suspend fun range(url: String, from: Long, to: Long?): ByteArray { asked += "$url $from-$to"; require(served(url))
            return body.copyOfRange(from.toInt(), ((to ?: (body.size - 1L)) + 1).toInt()) }
    }
    private val RUN = java.time.Instant.parse("2026-11-12T12:00:00Z").toEpochMilli()

    @Test fun windyLoaderFetchesOnceAndReuses() = runBlocking {
        var now = RUN + 70 * 60_000L   // 13:10 UTC: 12z is the newest due
        var on = true
        val src = FakeHrrr(); val budget = NetBudget(clock = { now }) { on }
        val l = WindyLoader(src, budget) { now }
        val o = l.load(Windy.Field.TEMP, 35.3, -97.5)
        assertEquals(RUN, o.runMs); assertFalse(o.fallback); assertTrue(o.missing.isEmpty())
        assertNotNull(o.image); assertTrue(o.arrows.contains("MultiLineString"))
        assertEquals("idx + one contiguous span", 2, l.requests)
        assertEquals(src.idx.length.toLong() + src.body.size, budget.bytesLastHour())
        now += 9 * 60_000L
        assertSame("same run, same place: no request", o, l.load(Windy.Field.TEMP, 35.3, -97.5)); assertEquals(2, l.requests)
        val w = l.load(Windy.Field.NONE, 35.3, -97.5)
        assertNull("arrows only", w.image); assertEquals(4, l.requests)
        assertEquals("wind only: the span stops before TMP", src.parts[0].second.size + src.parts[1].second.size - 1L, src.asked.last().substringAfterLast('-').toLong())
        on = false
        try { WindyLoader(src, budget) { now }.load(Windy.Field.NONE, 36.0, -97.0); fail("budget off must stop the request") } catch (e: NetBudget.Denied.Off) { }
    }

    /** Thread name without the coroutine debug suffix (" @coroutine#n"). */
    private fun tn() = Thread.currentThread().name.substringBefore(" @")
    /** r1 (Chief of Staff): network calls on the IO dispatcher, decoding back on the caller's. */
    @Test fun windyNetworkRunsOnIoDispatcher() {
        val ex = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "test-io") }
        try {
            val io = ex.asCoroutineDispatcher(); val seen = ArrayList<String>()
            val src = FakeHrrr(); val now = RUN + 70 * 60_000L
            val rec = object : RangeSource {
                override suspend fun text(url: String): String { synchronized(seen) { seen += tn() }; return src.text(url) }
                override suspend fun range(url: String, from: Long, to: Long?): ByteArray { synchronized(seen) { seen += tn() }; return src.range(url, from, to) }
            }
            runBlocking {
                val caller = Thread.currentThread().name
                val o = WindyLoader(rec, NetBudget(clock = { now }) { true }, io) { now }.load(Windy.Field.TEMP, 35.3, -97.5)
                assertNotNull(o.image)
                assertEquals("back on the caller for decoding", caller, Thread.currentThread().name)
            }
            assertEquals(listOf("test-io", "test-io"), seen)
        } finally { ex.shutdown() }
    }

    @Test fun windyLoaderFallbackRetriesEvery15Min() = runBlocking {
        var now = RUN + 60 * 60_000L + 56 * 60_000L   // 13:56 UTC: 13z is due but only 12z exists → fallback
        val src = FakeHrrr(); val l = WindyLoader(src, NetBudget(clock = { now }) { true }) { now }
        val o = l.load(Windy.Field.CAPE, 35.3, -97.5)
        assertEquals(RUN, o.runMs); assertTrue(o.fallback)
        assertEquals("CAPE not in this run's inventory", listOf("CAPE"), o.missing.map { it.variable }); assertNull(o.image)
        val r0 = l.requests
        now += 10 * 60_000L; assertSame(o, l.load(Windy.Field.CAPE, 35.3, -97.5)); assertEquals(r0, l.requests)
        now += 6 * 60_000L; l.load(Windy.Field.CAPE, 35.3, -97.5); assertTrue("retried after 15 min", l.requests > r0)
        try { WindyLoader(FakeHrrr(withRun = false), NetBudget { true }) { now }.load(Windy.Field.NONE, 35.3, -97.5); fail() } catch (e: HttpError) { assertEquals(404, e.code) }
    }

    /** r2 (Claude #3): the grids on hand are the previous run and the newest is late: one .idx try, no re-download. */
    @Test fun lateRunDoesNotRedownloadTheRunOnScreen() = runBlocking {
        var now = RUN + 70 * 60_000L
        val src = FakeHrrr(); val budget = NetBudget(clock = { now }) { true }; val l = WindyLoader(src, budget) { now }
        val o = l.load(Windy.Field.TEMP, 35.3, -97.5); assertFalse(o.fallback); assertEquals(2, l.requests)
        val bytes = budget.bytesLastHour()
        now = RUN + 116 * 60_000L   // 13:56 UTC: 13z due, not published
        val late = l.load(Windy.Field.TEMP, 35.3, -97.5)
        assertEquals(RUN, late.runMs); assertTrue("marked fallback", late.fallback); assertEquals(o.arrows, late.arrows)
        assertEquals("only the 13z .idx was tried", 3, l.requests)
        assertEquals(NoaaModels.url(NoaaModels.Model.HRRR, RUN + 3_600_000L, 1) + ".idx", src.asked.last())
        assertEquals("12z not downloaded again", bytes, budget.bytesLastHour())
        now += 10 * 60_000L; assertSame(late, l.load(Windy.Field.TEMP, 35.3, -97.5)); assertEquals(3, l.requests)
        now += 6 * 60_000L; l.load(Windy.Field.TEMP, 35.3, -97.5); assertEquals("one small retry per 15 min", 4, l.requests)
        src.runs = setOf(RUN, RUN + 3_600_000L); now += 16 * 60_000L
        val fresh = l.load(Windy.Field.TEMP, 35.3, -97.5)
        assertEquals("13z out: fetched", RUN + 3_600_000L, fresh.runMs); assertFalse(fresh.fallback); assertEquals(6, l.requests)
        now += 5 * 60_000L; assertSame(fresh, l.load(Windy.Field.TEMP, 35.3, -97.5)); assertEquals(6, l.requests)
    }

    /** final (Chief of Staff): a load of the old field/place still running when the field changes cannot store its
     *  grids or result (invalidate bumps the generation; before, only clear() did, so the old load overwrote the new
     *  field's grids). The budget serialises requests, so the old load is held inside its download while the change
     *  happens, then allowed to finish. */
    @Test fun inFlightLoadOfOldFieldCannotStoreAfterInvalidate() {
        val now = RUN + 70 * 60_000L
        val src = FakeHrrr(); val first = java.util.concurrent.atomic.AtomicBoolean(true)
        val entered = java.util.concurrent.CountDownLatch(1); val gate = java.util.concurrent.CountDownLatch(1)
        val slow = object : RangeSource {
            override suspend fun text(url: String) = src.text(url)
            override suspend fun range(url: String, from: Long, to: Long?): ByteArray {
                if (first.getAndSet(false)) { entered.countDown(); gate.await() }
                return src.range(url, from, to) }
        }
        val l = WindyLoader(slow, NetBudget(clock = { now }) { true }) { now }
        var old: WindyLoader.Out? = null
        val t = kotlin.concurrent.thread { runBlocking { old = l.load(Windy.Field.TEMP, 35.3, -97.5) } }
        assertTrue("old TEMP load is in its download", entered.await(30, java.util.concurrent.TimeUnit.SECONDS))
        l.invalidate()   // the user picked another field / site meanwhile (RadarVm.configureWindy)
        gate.countDown(); t.join(60_000); assertFalse(t.isAlive)
        assertNotNull("the old load itself completed", old); assertEquals(2, l.requests)
        val again = runBlocking { l.load(Windy.Field.TEMP, 35.3, -97.5) }
        assertEquals("nothing was stored by the invalidated load: downloaded again", 4, l.requests)
        assertNotSame(old, again)
        assertSame("a normal load stores as before", again, runBlocking { l.load(Windy.Field.TEMP, 35.3, -97.5) }); assertEquals(4, l.requests)
    }

    /** r2 (Claude #5): HRRR covers CONUS: a site change rebuilds arrows + image from the grids on hand, no download. */
    @Test fun siteChangeReusesTheDecodedGrids() = runBlocking {
        val now = RUN + 70 * 60_000L
        val l = WindyLoader(FakeHrrr(), NetBudget(clock = { now }) { true }) { now }
        val okc = l.load(Windy.Field.TEMP, 35.3, -97.5); assertEquals(2, l.requests)
        val dal = l.load(Windy.Field.TEMP, 32.8, -96.8)
        assertEquals("no second download on a site switch", 2, l.requests)
        assertNotEquals(okc.arrows, dal.arrows); assertTrue(dal.image!!.north < okc.image!!.north)
        assertEquals(Windy.arrows(grib("hrrr-20261112-12z-f01-UGRD10m.grib2"), grib("hrrr-20261112-12z-f01-VGRD10m.grib2"), 32.8, -96.8), dal.arrows)
        assertEquals(2, l.load(Windy.Field.TEMP, 35.3, -97.5).let { l.requests })
        l.clear(); l.load(Windy.Field.TEMP, 35.3, -97.5); assertEquals("cleared (Windy off): downloads again", 4, l.requests)
    }

    /** r2 (Claude #1): overlay order on a model of the style's layer list (bottom → top), driven by MapOrder exactly as
     *  RadarMap does. Wanted: windy_field < comp_* < site < l2_* < windy_arrows < alerts, whatever arrives first. */
    private class FakeStyle {
        val ids = (listOf("b_topo", "b_street") + MapStyle.ALERT_LAYERS + listOf("l_trans", "storm_lines", "me_dot")).toMutableList()
        private fun addBelow(id: String, anchor: String) { require(anchor in ids) { "anchor $anchor missing" }; ids.remove(id); ids.add(ids.indexOf(anchor), id) }
        fun comp(id: String) = addBelow(id, MapOrder.compBelow(ids))
        fun site() { ids.remove("site"); addBelow("site", MapOrder.siteBelow(ids)) }   // rebuilt every scan with Level II off
        fun l2(id: String) = addBelow(id, MapOrder.l2Below(ids))
        fun windy(field: Boolean) { if (MapOrder.ARROWS !in ids) addBelow(MapOrder.ARROWS, MapOrder.arrowsBelow())
            if (field && MapOrder.FIELD !in ids) addBelow(MapOrder.FIELD, MapOrder.fieldBelow(ids)) }
        fun windyOff() { ids.remove(MapOrder.ARROWS); ids.remove(MapOrder.FIELD) }
        fun check(label: String) {
            val alert = ids.indexOf(MapStyle.ALERT_LAYERS.first()); val radar = ids.indices.filter { MapOrder.isRadar(ids[it]) }
            val a = ids.indexOf(MapOrder.ARROWS); val f = ids.indexOf(MapOrder.FIELD)
            MapStyle.ALERT_LAYERS.forEachIndexed { i, id -> assertEquals("$label: alerts contiguous", alert + i, ids.indexOf(id)) }
            radar.forEach { assertTrue("$label: ${ids[it]} under the alerts: $ids", it < alert) }
            if (a >= 0) { assertTrue("$label: arrows under the alerts", a < alert); radar.forEach { assertTrue("$label: ${ids[it]} under the arrows: $ids", it < a) } }
            if (f >= 0) { assertTrue("$label: field under the arrows", f < a); radar.forEach { assertTrue("$label: ${ids[it]} above the field: $ids", it > f) } }
            val comp = radar.filter { ids[it].startsWith("comp_") }; val site = ids.indexOf("site"); val l2 = radar.filter { ids[it].startsWith("l2_") }
            if (site >= 0) { comp.forEach { assertTrue("$label: comp under site", it < site) }; l2.forEach { assertTrue("$label: site under Level II", site < it) } }
            comp.forEach { c -> l2.forEach { assertTrue("$label: comp under Level II", c < it) } }
        }
    }

    @Test fun windyLayersOrderColdStartBeforeLevel2() {
        val s = FakeStyle()
        s.windy(field = true); s.check("Windy first")
        s.l2("l2_0_4"); s.l2("l2_0_3"); s.l2("l2_1_4"); s.check("Level II after Windy")
        s.comp("comp_m0_1"); s.site(); s.comp("comp_m5_1"); s.check("composite + site after")
        s.windyOff(); s.windy(field = true); s.check("Windy re-enabled over existing radar")
    }

    @Test fun windyLayersOrderLevel2Off() {
        val s = FakeStyle()
        s.comp("comp_m0_1"); s.windy(field = true); s.check("field over composite only")
        repeat(3) { s.site(); s.check("site rebuilt #$it") }
        s.comp("comp_m5_1"); s.check("new composite frame")
        s.windyOff(); s.site(); s.windy(field = false); s.site(); s.check("arrows only")
    }

    @Test fun windyLayersOrderLevel2OnWithComposite() {
        val s = FakeStyle()
        s.comp("comp_m0_1"); s.comp("comp_m5_1"); s.l2("l2_0_4"); s.l2("l2_0_3"); s.check("radar before Windy")
        s.windy(field = true); s.check("Windy after radar")
        s.comp("comp_m10_1"); s.l2("l2_1_4"); s.check("later radar adds")
        assertEquals("field is the lowest overlay", MapOrder.FIELD, s.ids.first { it == MapOrder.FIELD || MapOrder.isRadar(it) })
    }

    // ---------------------------------------------------------------- cross-section
    private val ELS = listOf(0.5f, 0.9f, 1.3f, 1.8f, 2.4f, 3.1f, 4.0f, 5.1f, 6.4f, 8.0f, 10.0f, 12.5f, 15.6f, 19.5f)
    /** Synthetic VCP-12-like volume: REF [dbz] wherever the gate centre is below [topM], else nothing. */
    private fun synthVolume(dbz: Float = 40f, topM: Double = 6_000.0): Volume {
        val v = Volume(); v.lat = LAT0; v.lon = LON0; v.icao = "KSYN"
        for ((k, el) in ELS.withIndex()) {
            val c = cut(L2.REF, 360, el = el) { _, g -> if (L2.Geo.height(g * GS.toDouble(), el.toDouble()) < topM) dbz else null }
            v.cuts[k + 1] = c
        }
        return v
    }
    private fun east(km: Double) = LON0 + km / (L2.KM_LAT * cos(Math.toRadians(LAT0)))

    @Test fun beamHeightIsFourThirdsEarth() {
        val h = L2.Geo.height(L2.Geo.slant(100_000.0, 0.5), 0.5)
        assertEquals("0.5° beam at 100 km", 1_462.0, h, 15.0)
    }

    @Test fun syntheticSectionShowsEchoBelowTopOnly() {
        val v = synthVolume()
        val r = XSection.compute(v, L2.REF, LAT0, east(20.0), LAT0, east(200.0))!!
        assertEquals(180.0, r.lengthKm, 1.0); assertEquals(ELS, r.tilts)
        val col = L2.colorOf(L2.TABLES[L2.REF], L2.TABLES[L2.REF].toDisplay(40f))
        assertTrue(r.px.all { it == 0 || it == col })
        val x = ((100.0 - 20.0) / 180.0 * r.w).toInt()   // column at 100 km from the radar
        fun at(zKm: Double): Int { val y = (r.h - zKm / r.topKm * r.h).toInt().coerceIn(0, r.h - 1); return r.px[y * r.w + x] }
        for (z in listOf(1.5, 2.0, 3.0, 4.0, 5.0)) assertEquals("$z km at 100 km", col, at(z))
        for (z in listOf(7.8, 9.0, 12.0, 14.5)) assertEquals("$z km above the echo top", 0, at(z))
        assertEquals("below the lowest beam", 0, at(0.2))
        assertTrue(r.drawn > 0); assertEquals(r.drawn, r.px.count { it != 0 })
        // far from the radar the lowest beam is higher: at 200 km the 0.5° beam bottom is ≈ 2.6 km
        val xf = r.w - 1; val yLow = (r.h - 1.0 / r.topKm * r.h).toInt(); assertEquals(0, r.px[yLow * r.w + xf])
    }

    @Test fun noFillBetweenTiltsFarApart() {
        // only 0.5° and 4.0°, echo everywhere: at 100 km the beams are at ≈ 1.5 and ≈ 7.6 km (> MAX_GAP_M apart), so the
        // section shows each beam's own depth and leaves the gap between them empty instead of inventing data there
        val v = Volume(); v.lat = LAT0; v.lon = LON0
        for ((k, el) in listOf(0.5f, 4.0f).withIndex()) v.cuts[k + 1] = cut(L2.REF, 360, el = el) { _, _ -> 40f }
        val r = XSection.compute(v, L2.REF, LAT0, east(20.0), LAT0, east(200.0))!!
        val x = ((100.0 - 20.0) / 180.0 * r.w).toInt()
        fun at(zKm: Double) = r.px[(r.h - zKm / r.topKm * r.h).toInt().coerceIn(0, r.h - 1) * r.w + x]
        assertNotEquals("inside the 0.5° beam", 0, at(1.5)); assertNotEquals("inside the 4.0° beam", 0, at(7.6))
        for (z in listOf(3.5, 4.5, 5.5)) assertEquals("$z km: between beams, no data", 0, at(z))
    }

    /** r2 (Claude minor): the fold check uses the smaller Nyquist of the two tilts (an upper tilt with a low Nyquist). */
    @Test fun foldCheckUsesEachTiltPairsNyquist() {
        fun sec(nyqUp: Float): Int {
            val v = Volume(); v.lat = LAT0; v.lon = LON0
            v.cuts[1] = cut(L2.VEL, 360, nyq = 28f, el = 0.5f) { _, g -> if (g in 40..790) 10f else null }
            v.cuts[2] = cut(L2.VEL, 360, nyq = nyqUp, el = 1.3f) { _, g -> if (g in 40..790) 20f else null }
            val r = XSection.compute(v, L2.VEL, LAT0, east(20.0), LAT0, east(200.0))!!
            val x = ((100.0 - 20.0) / 180.0 * r.w).toInt()
            val z = (L2.Geo.height(L2.Geo.slant(100_000.0, 0.5), 0.5) + L2.Geo.height(L2.Geo.slant(100_000.0, 1.3), 1.3)) / 2 / 1000
            return r.px[(r.h - z / r.topKm * r.h).toInt() * r.w + x]
        }
        val t = L2.TABLES[L2.VEL]; fun col(v: Float) = L2.colorOf(t, t.toDisplay(v))
        val same = sec(28f)
        assertTrue("same Nyquist 28: 10 and 20 m/s blend (an in-between colour)", same != 0 && same != col(10f) && same != col(20f))
        val p = sec(15f)
        assertTrue("upper tilt Nyquist 15 (½ = 7.5 < 10 m/s apart): not blended, the nearest tilt's own value", p == col(10f) || p == col(20f))
    }

    @Test fun sectionWithoutTiltsIsNull() {
        val v = synthVolume(); v.cuts.values.forEach { it.complete = false }
        assertNull(XSection.compute(v, L2.REF, LAT0, east(20.0), LAT0, east(100.0)))
        val w = synthVolume(); w.lat = Double.NaN
        assertNull("no site position", XSection.compute(w, L2.REF, LAT0, east(20.0), LAT0, east(100.0)))
    }

    @Test fun realElRenoSupercellSection() {
        val t0 = System.nanoTime()
        // El Reno supercell, May 31 2013 23:05 UTC (KTLX, full volume): a deep storm to section through
        val f = File(Fix.L2, "elreno/KTLX20130531_230523_V06.gz"); Fix.require("El Reno KTLX volume", f.isFile)
        val v = vol(f, all = true); if (v.lat.isNaN()) { v.lat = 35.333; v.lon = -97.278 }
        val tl = XSection.tilts(v, L2.REF)
        assertTrue("KTLX volume tilts: ${tl.map { it.el }}", tl.size >= 8)
        assertEquals(tl.map { it.el }.sorted(), tl.map { it.el })
        // through the core of the biggest low-level echo: the gate with the most ≥ 40 dBZ gates within ±4 radials × ±8 gates
        // (a single strongest gate can be clutter or a wind farm)
        val c0 = tl.first(); val rads = c0.radials.sortedBy { it.az }; var best = -1; var bAz = 0.0; var bR = 0.0
        fun strong(rd: Radial, g: Int): Boolean { val mo = rd.moms[L2.REF] ?: return false; if (g !in 0 until mo.ng) return false
            val raw = mo.raw(g); return raw >= 2 && mo.value(raw) >= 40f }
        for (k in rads.indices step 2) { val mo = rads[k].moms[L2.REF] ?: continue
            for (g in 0 until mo.ng step 4) { val rr = mo.first + g * mo.gs.toDouble(); if (rr !in 20_000.0..150_000.0 || !strong(rads[k], g)) continue
                var n = 0; for (dk in -4..4) for (dg in -8..8) if (strong(rads[(k + dk + rads.size) % rads.size], g + dg)) n++
                if (n > best) { best = n; bAz = rads[k].az.toDouble(); bR = rr } } }
        println("KTLX echo core: $best of 153 gates ≥ 40 dBZ at az ${"%.1f".format(bAz)}°, ${"%.0f".format(bR / 1000)} km")
        assertTrue("echo core in the volume: $best gates ≥ 40 dBZ around it", best >= 100)
        fun pt(km: Double) = doubleArrayOf(v.lat + km * cos(Math.toRadians(bAz)) / L2.KM_LAT, v.lon + km * sin(Math.toRadians(bAz)) / (L2.KM_LAT * cos(Math.toRadians(v.lat))))
        val a = pt(bR / 1000 * 0.5); val b = pt(minOf(bR / 1000 * 1.5, 230.0))
        for (prod in listOf(L2.REF, L2.VEL, L2.P_SRV, L2.SW)) {
            val r = XSection.compute(v, prod, a[0], a[1], b[0], b[1])!!
            val table = L2.TABLES[if (prod == L2.P_SRV) L2.VEL else prod]
            assertTrue("${table.name}: drawn ${r.drawn}", r.drawn > r.w * r.h / 100)
            assertTrue("${table.name}: opaque table colours or range folded", r.px.all { it == 0 || it == L2.FOLDED || (it ushr 24) == 255 })
            if (prod == L2.REF) {
                // the storm column has echo at low levels
                val x = r.w / 2; println("storm column: " + (0 until r.h).joinToString("") { if (r.px[it * r.w + x] != 0) "#" else "." })
                assertTrue("deep echo in the storm column (≥ 8 km of 15)", (0 until r.h).count { r.px[it * r.w + x] != 0 } >= r.h * 8 / 15) }
            println("KTLX section ${table.name}: ${r.tilts.size} tilts, ${"%.0f".format(r.lengthKm)} km, drawn ${r.drawn}/${r.w * r.h}")
        }
        val rt = Runtime.getRuntime(); System.gc()
        println("KTLX full parse + 4 sections: ${(System.nanoTime() - t0) / 1_000_000} ms; ${v.cuts.size} cuts; heap used ≈ ${(rt.totalMemory() - rt.freeMemory()) / 1_000_000} MB (volume still referenced)")
        assertTrue(v.cuts.isNotEmpty())
    }

    @Test fun sectionVolumePickers() {
        val listing = "<ListBucketResult><Contents><Key>2026/11/13/KTLX/KTLX20261113_120000_V06</Key></Contents>" +
            "<Contents><Key>2026/11/13/KTLX/KTLX20261113_121000_V06</Key></Contents><Contents><Key>2026/11/13/KTLX/KTLX20261113_121500_V06_MDM</Key></Contents></ListBucketResult>"
        assertEquals("2026/11/13/KTLX/KTLX20261113_121000_V06", XVolume.newestArchiveKey(listing))
        assertNull(XVolume.newestArchiveKey("<ListBucketResult></ListBucketResult>"))
        assertEquals("2026/11/13/KTLX/", XVolume.archivePrefix("KTLX", java.time.Instant.parse("2026-11-13T00:30:00Z").toEpochMilli()))
        assertEquals("b", XVolume.newestCompleteTgftp(listOf("c", "a", "b"))); assertNull(XVolume.newestCompleteTgftp(listOf("a")))
    }

    @Test fun sectionDownloadRunsOnIoDispatcher() {
        val ex = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "test-io") }
        try {
            val io = ex.asCoroutineDispatcher(); val seen = ArrayList<String>()
            val bytes = Fix.file(Fix.KTLX_1101).readBytes()
            runBlocking {
                val caller = Thread.currentThread().name
                val (_, v) = XVolume.fetch("KTLX", false, { seen += "list:" + tn(); "<Key>2026/11/13/KTLX/KTLX20261113_120000_V06</Key>" },
                    { seen += "bytes:" + tn(); bytes }, java.time.Instant.parse("2026-11-13T12:10:00Z").toEpochMilli(), io)
                assertEquals("parse back on the caller", caller, Thread.currentThread().name); assertTrue(v.cuts.isNotEmpty())
            }
            assertEquals(listOf("list:test-io", "bytes:test-io"), seen)
        } finally { ex.shutdown() }
    }

    /** r1 (Chief of Staff): Windy field bitmaps released only after the next one was handed over; never the current one, never twice. */
    @Test fun handoffReleasesThePreviousOnly() {
        val released = ArrayList<String>(); val h = Handoff<String> { released += it }
        h.replace("a"); assertEquals(emptyList<String>(), released); assertEquals("a", h.current)
        h.replace("b"); assertEquals(listOf("a"), released)
        h.replace("b"); assertEquals("same object handed again: not released", listOf("a"), released)
        h.replace(null); assertEquals(listOf("a", "b"), released); assertNull(h.current)
        h.replace(null); assertEquals(listOf("a", "b"), released)
    }

    @Test fun sectionFetchFallsBackToYesterday() = runBlocking {
        val bytes = Fix.file(Fix.KTLX_1101).readBytes(); val asked = ArrayList<String>()
        val now = java.time.Instant.parse("2026-11-13T00:05:00Z").toEpochMilli()
        val (url, v) = XVolume.fetch("KTLX", false, { u -> asked += u
            if (u.contains("prefix=2026/11/12/KTLX/")) "<Key>2026/11/12/KTLX/KTLX20261112_235500_V06</Key>" else "<ListBucketResult/>" },
            { u -> asked += u; bytes }, now)
        assertEquals(L2Live.ARCHIVE + "2026/11/12/KTLX/KTLX20261112_235500_V06", url)
        assertTrue(asked[0].contains("prefix=2026/11/13/KTLX/")); assertTrue(asked[1].contains("prefix=2026/11/12/KTLX/"))
        assertTrue("all tilts parsed: ${v.cuts.size}", v.cuts.size >= 8)
    }
}
