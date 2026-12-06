package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

/** v0.6.1 (William's 0.6.0 phone video): overlay order through the one anchored insert on a model with MapLibre's exact
 *  insert semantics, screen-spaced Windy arrows by zoom (no re-download), and the tap readout following the shown frame. */
class V061Test {
    @Test fun versionIs061() {   // 0.7.0: at least 0.6.1 (exact version in V070Test), as the older version tests do
        assertTrue("versionCode ${BuildConfig.VERSION_CODE} must be ≥ 29", BuildConfig.VERSION_CODE >= 29)
        assertTrue(BuildConfig.VERSION_NAME, Ver.atLeast(BuildConfig.VERSION_NAME, "0.6.1"))
    }

    // ---------------------------------------------------------------- #1 layer order
    /** The style's layer list with MapLibre Native's insert rules (mbgl Collection::add / Style::Impl::addLayer): an
     *  anchor id that is not in the list puts the layer on TOP (index = size), a duplicate id throws. */
    private class NativeStyle {
        val ids = (listOf("bg", "b_topo", "ofm_water", "ofm_roads") +
            MapStyle.ALERT_LAYERS + listOf("l_trans", "l_places", "ofm_labels", "storm_line", "me_dot", "range_ring_line")).toMutableList()
        fun addBelow(id: String, below: String) {
            check(id !in ids) { "Layer $id already exists" }
            val i = ids.indexOf(below); if (i < 0) ids.add(id) else ids.add(i, id)
        }
        fun remove(id: String) { ids.remove(id) }
    }
    /** The overlay calls RadarMap makes, in the same order, with the same ids (Logic.compLayers, Logic.L2Slots.plan),
     *  every add through OverlayStack exactly as RadarMap does. */
    private class MapModel(val st: NativeStyle = NativeStyle()) {
        var reads = 0
        val stack = OverlayStack({ reads++; st.ids.toList() }, { st.remove(it) }, { id, below -> st.addBelow(id, below) }, exists = { it in st.ids })
        /** r1: RadarMap removes overlays through dropLayer (style remove + stack.removed). */
        fun drop(id: String) { st.remove(id); stack.removed(id) }
        private fun add(id: String) = stack.insert(id) { st.addBelow(id, it) }
        var slots: List<String?> = emptyList()
        var compIds: List<String> = emptyList()
        var arrowsSrc = false; var fieldSrc = false
        fun composite(minutes: List<Int>, valid: Long) = stack.batch {     // setComposite: drop the unwanted, add the new (replaceRaster)
            val want = Logic.compLayers(minutes, valid / 1000, valid).map { it.id }
            compIds.filter { it !in want }.forEach { drop(it) }
            want.filter { it !in st.ids }.forEach { add(it) }; compIds = want
        }
        fun site(on: Boolean) = stack.batch { drop("site"); if (on) add("site") }          // setSite: remove, then replaceRaster
        fun l2(keys: List<String>?, tiles: Int = 9) = stack.batch {                       // setL2Loop
            if (keys == null) return@batch
            val have = slots.filterNotNull().toSet()
            val plan = Logic.L2Slots.plan(slots, keys)
            for ((slot, _) in plan.upload) for (i in 0 until tiles) { val id = "l2_${slot}_$i"; if (id !in st.ids) add(id) }
            for (slot in plan.free) for (i in 0 until 9) drop("l2_${slot}_$i")
            slots = plan.slots; assertTrue(have.isEmpty() || slots.isNotEmpty())
        }
        fun l2Off() { for (k in slots.indices) for (i in 0 until 9) drop("l2_${k}_$i"); slots = emptyList() }
        fun windy(arrows: Boolean, field: Boolean) = stack.batch {                        // setWindy (arrows, then field)
            if (!arrows) { drop(MapOrder.CASE); drop(MapOrder.ARROWS); arrowsSrc = false }
            else { arrowsSrc = true; if (MapOrder.ARROWS !in st.ids) add(MapOrder.ARROWS); if (MapOrder.CASE !in st.ids) add(MapOrder.CASE) }
            if (!field) { drop(MapOrder.FIELD); fieldSrc = false } else if (!fieldSrc) { fieldSrc = true; add(MapOrder.FIELD) }
        }
        /** Every overlay in its band: field < comp < site < l2 < case < arrows < alerts. */
        fun assertOrder(step: String) {
            val ids = st.ids
            assertEquals("$step: ${ids.filter { MapOrder.rank(it) != null }}", emptyList<String>(), MapOrder.violations(ids))
            val radar = ids.indices.filter { MapOrder.isRadar(ids[it]) }; val alert = ids.indexOf(MapStyle.ALERT_LAYERS.first())
            val a = ids.indexOf(MapOrder.ARROWS); val c = ids.indexOf(MapOrder.CASE); val f = ids.indexOf(MapOrder.FIELD)
            assertTrue("$step: every radar layer below the alerts", radar.all { it < alert })
            if (a >= 0) { assertTrue("$step: casing right under the arrows", c == a - 1); assertTrue("$step: arrows above every radar layer", radar.all { it < c }); assertTrue(a < alert) }
            if (f >= 0) assertTrue("$step: field under every radar layer", radar.all { it > f })
            assertEquals("$step: no repair needed", 0, stack.repairs)
        }
    }
    private val T0 = java.time.Instant.parse("2026-11-15T23:00:00Z").toEpochMilli()
    private fun frames(from: Int, n: Int) = (from until from + n).map { "TOKC/$it" }

    @Test fun anchorIsAlwaysALayerInTheStyle() {
        val base = NativeStyle().ids
        val lists = listOf(base, base + MapOrder.ARROWS, listOf("bg"), listOf("bg", "comp_x"), listOf("bg", MapOrder.ARROWS, "l2_0_0"))
        for (ids in lists) for (id in listOf("l2_3_1", "site", "comp_202611152300", MapOrder.ARROWS, MapOrder.CASE, MapOrder.FIELD))
            assertTrue("$id in $ids", MapOrder.anchor(id, ids) in ids)
        assertThrows(IllegalArgumentException::class.java) { MapOrder.anchor("alerts_fill", base) }
    }

    /** Why the anchor must exist: on MapLibre a missing anchor does not fail, the layer lands on top of everything. */
    @Test fun missingAnchorPutsALayerOnTopInMapLibre() {
        val st = NativeStyle(); st.addBelow("comp_old", MapOrder.ARROWS)   // arrows not there yet
        assertEquals("comp_old", st.ids.last())
        assertTrue("above the alerts and labels", MapOrder.violations(st.ids).isNotEmpty())
        val m = MapModel(); m.composite(listOf(0), T0); m.assertOrder("through the stack")
    }

    @Test fun realOrderAfterEverySequence() {
        val m = MapModel()
        // cold start: composite + site tiles before Level II or Windy
        m.composite(listOf(0, 5, 10), T0); m.site(true); m.assertOrder("cold start")
        m.windy(arrows = true, field = false); m.assertOrder("arrows arrive after the radar")
        m.l2(frames(0, 4)); m.assertOrder("Level II backfill after the arrows")
        // loop: frame swaps reuse slots; a new frame takes a freed slot (layers re-added after the arrows exist)
        repeat(6) { k -> m.l2(frames(k + 1, 4)); m.assertOrder("loop step $k") }
        m.l2(frames(20, 6)); m.assertOrder("loop grows (new slots)")
        m.l2(frames(30, 2), tiles = 4); m.assertOrder("loop shrinks, fewer tiles")
        // composite refresh (new valid time) and site rebuild while looping
        m.composite(listOf(0, 5, 10), T0 + 300_000); m.site(true); m.assertOrder("composite refresh + site rebuild")
        m.l2Off(); m.composite(listOf(0), T0 + 600_000); m.site(true); m.assertOrder("Level II off")
        m.l2(frames(40, 4)); m.assertOrder("Level II back on")
        // site change: Windy drops its arrows at once, the new site's arrive later; radar rebuilt meanwhile
        m.windy(arrows = false, field = false); m.l2Off(); m.site(true); m.l2(frames(50, 3)); m.assertOrder("site change, no arrows")
        m.windy(arrows = true, field = false); m.assertOrder("new site's arrows")
        // field on / off, Windy toggle
        m.windy(arrows = true, field = true); m.assertOrder("temperature field")
        m.composite(listOf(0, 5), T0 + 900_000); m.l2(frames(60, 4)); m.assertOrder("radar added with the field on")
        m.windy(arrows = false, field = false); m.assertOrder("Windy off"); m.windy(arrows = true, field = true); m.assertOrder("Windy on again")
        // style reload: a fresh style, the overlays come back in another order (Windy first)
        val r = MapModel(); r.windy(arrows = true, field = true); r.assertOrder("reload: windy first")
        r.l2(frames(0, 4)); r.site(true); r.composite(listOf(0, 5), T0); r.assertOrder("reload: radar after")
    }

    @Test fun radarReAddedAfterTheArrowsGoesUnderThem() {
        val m = MapModel(); m.windy(arrows = true, field = false); m.l2(frames(0, 2))
        m.st.remove("l2_0_0"); m.stack.insert("l2_0_0") { m.st.addBelow("l2_0_0", it) }
        m.assertOrder("slot tile re-added")
        assertTrue(m.st.ids.indexOf("l2_0_0") < m.st.ids.indexOf(MapOrder.CASE))
    }

    @Test fun orderRepairLiftsTheWindyLayersBackOverTheRadar() {
        val m = MapModel(); m.l2(frames(0, 1), tiles = 1); m.windy(arrows = true, field = true)
        m.st.addBelow("l2_9_0", MapStyle.ALERT_LAYERS.first())   // a radar layer that bypassed the stack: above the arrows
        assertTrue(MapOrder.violations(m.st.ids).isNotEmpty())
        m.stack.check()
        assertEquals(1, m.stack.repairs); assertEquals(emptyList<String>(), MapOrder.violations(m.st.ids))
        assertTrue(m.st.ids.indexOf(MapOrder.FIELD) < m.st.ids.indexOf("l2_0_0"))
        m.stack.check(); assertEquals("nothing to repair the second time", 1, m.stack.repairs)
    }

    @Test fun violationsReadTheRealList() {
        assertEquals(emptyList<String>(), MapOrder.violations(listOf("bg", MapOrder.FIELD, "comp_a", "site", "l2_0_0", MapOrder.CASE, MapOrder.ARROWS) + MapStyle.ALERT_LAYERS))
        assertEquals(listOf("l2_0_0 above windy_arrows"), MapOrder.violations(listOf("comp_a", MapOrder.ARROWS, "l2_0_0") + MapStyle.ALERT_LAYERS))
        assertEquals(1, MapOrder.violations(listOf("site", "comp_a")).size)
    }

    // ---------------------------------------------------------------- #2 arrows by zoom
    private fun grib(name: String) = Grib2.decode(Fix.file("grib/$name").readBytes())
    private val u by lazy { grib("hrrr-20261112-12z-f01-UGRD10m.grib2") }
    private val v by lazy { grib("hrrr-20261112-12z-f01-VGRD10m.grib2") }
    /** r2: an arrow's shaft end points; screen measures are taken in Web Mercator dp at the view's zoom (= on screen). */
    private class Arrow(val lat: Double, val lon: Double, val tail: Pair<Double, Double>, val tip: Pair<Double, Double>, val kt: Double)
    private fun parse(json: String): List<Arrow> {
        val fs = JSONObject(json).getJSONArray("features")
        return (0 until fs.length()).map { k -> val f = fs.getJSONObject(k)
            val sh = f.getJSONObject("geometry").getJSONArray("coordinates").getJSONArray(0)
            val a = sh.getJSONArray(0); val b = sh.getJSONArray(1)
            val la = (a.getDouble(1) + b.getDouble(1)) / 2; val lo = (a.getDouble(0) + b.getDouble(0)) / 2
            Arrow(la, lo, a.getDouble(1) to a.getDouble(0), b.getDouble(1) to b.getDouble(0), f.getJSONObject("properties").getDouble("spd")) }
    }
    private fun screenDp(lat1: Double, lon1: Double, lat2: Double, lon2: Double, z: Double) =
        hypot(Windy.mercX(lon1, z) - Windy.mercX(lon2, z), Windy.mercY(lat1, z) - Windy.mercY(lat2, z))
    private fun lenDp(a: Arrow, z: Double) = screenDp(a.tail.first, a.tail.second, a.tip.first, a.tip.second, z)
    /** Screen distance (dp) to the nearest other arrow, median over the arrows within 6 spacings (on screen) of a point. */
    private fun medianGapDp(a: List<Arrow>, view: Windy.View, lat: Double = view.lat, lon: Double = view.lon): Double {
        val z = view.zoom
        val near = a.filter { screenDp(it.lat, it.lon, lat, lon, z) < 6 * view.spacingDp }
        val gaps = near.map { p -> a.filter { it !== p }.minOf { screenDp(p.lat, p.lon, it.lat, it.lon, z) } }.sorted()
        return gaps[gaps.size / 2]
    }

    @Test fun arrowsKeepScreenSpacingAtEveryZoom() {
        for (z in listOf(4.0, 5.0, 6.6, 8.0)) {
            val view = Windy.View.of(35.3, -97.5, z)
            val a = parse(Windy.viewArrows(u, v, view))
            assertTrue("z$z: some arrows (${a.size})", a.size > 30)
            assertTrue("z$z: at most ${(2 * Windy.VIEW_N + 1).let { it * it }} arrows (${a.size})", a.size <= (2 * Windy.VIEW_N + 1) * (2 * Windy.VIEW_N + 1))
            val gap = medianGapDp(a, view)
            assertTrue("z$z: arrows about ${Windy.SPACING_DP} dp apart (median nearest $gap dp)", gap in 45.0..56.0)
            for (ar in a) { val dp = lenDp(ar, view.zoom)
                assertTrue("z$z: arrow length readable ($dp dp at ${ar.kt} kt)", dp >= Windy.MIN_LEN_DP - 0.5 && dp <= 0.85 * Windy.SPACING_DP + 0.5)
                assertTrue("calm hidden", ar.kt >= Windy.CALM_KT) }
        }
        // the 0.6.0 bug: the fixed 45 km lattice is ~11 dp apart at zoom 4 (William's dots); now ≥ 45 dp
        val oldGapDp = Windy.SPACING_KM / Windy.View.of(35.3, -97.5, 4.0).kmPerDp
        assertTrue("0.6.0 spacing at zoom 4 was $oldGapDp dp", oldGapDp < 15)
    }

    @Test fun zoomedInSpacingStopsAtTheHrrrGrid() {
        val view = Windy.View.of(35.3, -97.5, 11.0)
        assertEquals("3 km at the camera band (36°)", Windy.MIN_SPACING_KM * 1000.0 / Windy.metersPerDp(36.0, 11.0), view.spacingDp, 1e-9)
        assertEquals(Windy.MIN_SPACING_KM, view.spacingKm, 0.05)
        val a = parse(Windy.viewArrows(u, v, view)); assertTrue(a.size <= (2 * Windy.VIEW_N + 1) * (2 * Windy.VIEW_N + 1))
    }

    /** r2 (Claude #2): the 9 km floor gave ~144 dp at z10 and ~580 dp at z12; with HRRR's 3 km it is ~50 dp to z10. */
    @Test fun zoomedInArrowsStayDense() {
        assertEquals(3.0, Windy.MIN_SPACING_KM, 0.0)
        for ((z, maxDp) in listOf(10.0 to 56.0, 10.5 to 80.0, 11.0 to 110.0, 12.0 to 215.0)) {
            val view = Windy.View.of(35.3, -97.5, z)
            val a = parse(Windy.viewArrows(u, v, view))
            val gap = medianGapDp(a, view)
            val old = 9.0 * 1000.0 / Windy.metersPerDp(35.3, z)
            assertTrue("z$z: median gap $gap dp ≤ $maxDp (0.6.1-r1: ${old.roundToInt()} dp)", gap in 45.0..maxDp && gap < old * 0.4)
        }
    }

    /** r2 (Claude #1): at z4 (all of CONUS on screen) arrows near 30°N, 35°N and 48°N are as far apart and as long on
     *  screen as each other (0.6.1-r1 used the camera's scale: ~24 % bigger near Canada, ~9 % smaller on the Gulf). */
    @Test fun lowZoomSpacingAndLengthEvenAcrossLatitudes() {
        val view = Windy.View.of(35.3, -97.5, 4.0); val a = parse(Windy.viewArrows(u, v, view))
        for (lat in listOf(30.0, 35.0, 48.0)) {
            val gap = medianGapDp(a, view, lat, -97.5)
            assertEquals("gap near ${lat}N", Windy.SPACING_DP, gap, 1.0)
            val band = a.filter { abs(it.lat - lat) < 2.5 && abs(it.lon + 97.5) < 8 }
            assertTrue("arrows near ${lat}N (${band.size})", band.size >= 3)
            for (ar in band) assertEquals("length near ${lat}N at ${ar.kt} kt", Windy.arrowLenDp(ar.kt)!!, lenDp(ar, view.zoom), 1.0)
        }
    }

    @Test fun arrowLengthAndCalm() {
        assertNull(Windy.arrowLenDp(1.9)); assertEquals(Windy.MIN_LEN_DP, Windy.arrowLenDp(2.0)!!, 1e-9)
        assertEquals(0.85 * Windy.SPACING_DP, Windy.arrowLenDp(30.0)!!, 1e-9); assertEquals(0.85 * Windy.SPACING_DP, Windy.arrowLenDp(80.0)!!, 1e-9)
        assertEquals(20.0 / 30.0 * 0.85 * Windy.SPACING_DP, Windy.arrowLenDp(20.0)!!, 1e-9)
    }

    @Test fun rebuildOnlyOnAZoomStepOrABigPan() {
        val a = Windy.View.of(35.3, -97.5, 6.6)
        assertEquals(6.5, a.zoom, 0.0)
        assertTrue(Windy.View.needsRebuild(null, a))
        assertFalse("same half-zoom step", Windy.View.needsRebuild(a, Windy.View.of(35.3, -97.5, 6.99)))
        assertTrue("next step", Windy.View.needsRebuild(a, Windy.View.of(35.3, -97.5, 7.0)))
        assertFalse("small pan", Windy.View.needsRebuild(a, Windy.View.of(35.3 + 3 * a.spacingKm / L2.KM_LAT, -97.5, 6.6)))
        assertTrue("pan past 8 spacings", Windy.View.needsRebuild(a, Windy.View.of(35.3 + 9 * a.spacingKm / L2.KM_LAT, -97.5, 6.6)))
    }

    @Test fun latticeStaysPutWhenPanning() {
        val a = Windy.View.of(35.3, -97.5, 6.0); val b = a.copy(lat = a.lat + 0.37, lon = a.lon - 0.51)
        val la = Windy.lattice(a).map { "%.5f,%.5f".format(it.first, it.second) }.toSet()
        val lb = Windy.lattice(b).map { "%.5f,%.5f".format(it.first, it.second) }.toSet()
        assertTrue("most points shared (${(la intersect lb).size} of ${la.size})", (la intersect lb).size > la.size * 0.8)
    }

    /** Fake NOAA bucket: the three fixture messages of one HRRR run. */
    private val RUN = java.time.Instant.parse("2026-11-12T12:00:00Z").toEpochMilli()
    private inner class FakeHrrr : RangeSource {
        val parts = listOf("UGRD" to "10 m above ground" to "hrrr-20261112-12z-f01-UGRD10m.grib2", "VGRD" to "10 m above ground" to "hrrr-20261112-12z-f01-VGRD10m.grib2",
            "TMP" to "2 m above ground" to "hrrr-20261112-12z-f01-TMP2m.grib2").map { it.first to Fix.file("grib/${it.second}").readBytes() }
        val body = parts.fold(ByteArray(0)) { a, p -> a + p.second }
        val idx = run { var off = 0L; parts.mapIndexed { i, (vl, b) -> "${i + 1}:$off:d=2026111212:${vl.first}:${vl.second}:1 hour fcst:".also { off += b.size } }.joinToString("\n") + "\n" }
        val url = NoaaModels.url(NoaaModels.Model.HRRR, RUN, 1)
        override suspend fun text(url: String): String { if (url == "${this.url}.idx") return idx; throw HttpError(404) }
        override suspend fun range(url: String, from: Long, to: Long?): ByteArray { require(url == this.url); return body.copyOfRange(from.toInt(), ((to ?: (body.size - 1L)) + 1).toInt()) }
    }

    @Test fun zoomRebuildsFromTheCachedGridsWithoutDownloading() = runBlocking {
        val now = RUN + 70 * 60_000L
        val l = WindyLoader(FakeHrrr(), NetBudget(clock = { now }) { true }) { now }
        val o = l.load(Windy.Field.NONE, 35.3, -97.5); val req = l.requests
        assertNotNull(o.u); assertNotNull(o.v)
        val counts = listOf(4.0, 5.5, 7.0, 9.0, 10.0, 11.0, 12.0).map { z -> parse(o.arrowsFor(Windy.View.of(35.3, -97.5, z))!!).size }
        assertEquals("no request for any zoom", req, l.requests)
        assertTrue("arrow count changes with zoom ($counts)", counts.toSet().size > 1)
        assertFalse("r2 (Claude #3): the unused fixed 45 km layout is not built on load", o.fixedBuilt)
        assertTrue("built only when asked", o.arrows.contains("MultiLineString")); assertTrue(o.fixedBuilt)
        assertNull("no grids attached = no rebuild", WindyLoader.Out(RUN, false, Windy.Field.NONE, "{}", null, emptyList()).arrowsFor(Windy.View.of(35.3, -97.5, 6.0)))
    }

    // ---------------------------------------------------------------- #3 readout follows the shown frame
    @Test fun inspectFollowsTheShownFrameAndSamplesOncePerFrame() {
        val ins = Logic.Inspect(35.0, -97.0, null, listOf("Level II", "IEM composite"))
        val times = mapOf("f1" to "4:51 PM CT", "f2" to "4:57 PM CT")
        val sample = { _: Double, _: Double -> null as String? }
        var calls = 0
        fun at(k: String?) = ins.text(k) { la, lo -> calls++; sample(la, lo) ?: "REF below threshold · 99 mi from TOKC · ${times[k]}" }
        val a = at("f1")
        repeat(20) { assertEquals("crossfade ticks / recompositions: cached", a, at("f1")) }
        assertEquals(1, calls); assertEquals(1, ins.samples)
        assertTrue(a!!.contains("4:51 PM CT")); assertTrue(a.endsWith("Here: Level II · IEM composite"))
        val b = at("f2"); assertTrue("follows the frame: $b", b!!.contains("4:57 PM CT")); assertEquals(2, calls)
        assertTrue(at("f1")!!.contains("4:51 PM CT")); assertEquals("loop wrap samples again", 3, calls)
        assertEquals("Level II off: only the layer list", "Here: Level II · IEM composite", at(null)); assertEquals(3, calls)
    }

    @Test fun inspectKeepsAStormSampleAndNothingMeansNoText() {
        val s = Logic.Inspect(35.0, -97.0, "Storm cell K4", emptyList()); var calls = 0
        assertEquals("Storm cell K4", s.text("f1") { _, _ -> calls++; "x" }); assertEquals("Storm cell K4", s.text("f2") { _, _ -> calls++; "x" }); assertEquals(0, calls)
        assertNull(Logic.Inspect(35.0, -97.0, null, emptyList()).text("f1") { _, _ -> null })
    }

    // ---------------------------------------------------------------- r1 (Chief of Staff cleanups)
    /** #3: one list read per operation (batch start) plus one real order check at the end, however many inserts. */
    @Test fun aBatchReadsTheLayerListTwice() {
        val m = MapModel()
        m.reads = 0; m.l2(frames(0, 1)); assertEquals("9 tiles inserted with 2 reads (0.6.1: 18)", 2, m.reads); assertEquals(9, m.st.ids.count { it.startsWith("l2_") })
        m.reads = 0; m.composite(listOf(0, 5, 10), T0); assertEquals(2, m.reads)
        m.reads = 0; m.stack.insert("site") { m.st.addBelow("site", it) }; assertEquals("a lone insert is its own batch", 2, m.reads)
        m.assertOrder("after batches")
    }

    /** #3: the cached list follows the inserts exactly as MapLibre places them (right under the anchor). */
    @Test fun cachedListMatchesTheRealListInsideABatch() {
        val m = MapModel(); m.windy(arrows = true, field = true)
        m.stack.batch {
            m.l2(frames(0, 2), tiles = 3); m.composite(listOf(0, 5), T0); m.site(true)
            m.drop("l2_0_1"); m.stack.insert("l2_0_1") { m.st.addBelow("l2_0_1", it) }
        }
        m.assertOrder("nested batches")
    }

    /** #3 safety net: a remove the batch was not told about cannot make an anchor point at a missing layer. */
    @Test fun staleCacheNeverHandsMapLibreAMissingAnchor() {
        val m = MapModel(); m.windy(arrows = true, field = false)
        m.stack.batch {
            m.st.remove(MapOrder.CASE)   // removed behind the batch's back: the cache still says the casing is there
            m.stack.insert("l2_0_0") { below -> assertTrue("anchor $below exists", below in m.st.ids); m.st.addBelow("l2_0_0", below) }
        }
        assertTrue("not on top", m.st.ids.indexOf("l2_0_0") < m.st.ids.indexOf(MapOrder.ARROWS))
        assertEquals(emptyList<String>(), MapOrder.violations(m.st.ids))
    }

    /** #3: the repair still runs at the end of a batch, on the real list. */
    @Test fun repairRunsAtTheEndOfABatch() {
        val m = MapModel(); m.l2(frames(0, 1), tiles = 1); m.windy(arrows = true, field = true)
        m.stack.batch {
            m.st.addBelow("l2_9_0", MapStyle.ALERT_LAYERS.first())   // bypasses the stack: above the arrows
            m.stack.insert("l2_9_1") { m.st.addBelow("l2_9_1", it) }
            assertEquals("no repair inside the batch", 0, m.stack.repairs)
        }
        assertEquals(1, m.stack.repairs); assertEquals(emptyList<String>(), MapOrder.violations(m.st.ids))
    }

    /** #1: an arrow-only rebuild does not re-send the field image; a new image (run, field, place) and a new map do. */
    @Test fun windyPushSendsTheFieldOnlyWhenItChanges() {
        val log = ArrayList<String>()
        fun port() = object : MapPort by V045MapSeamTest.FakePort() {
            override fun setWindyArrows(arrows: String?) { log += "arrows ${arrows?.length}" }
            override fun setWindyField(field: GeoImage?) { log += "field ${field?.w}" }
        }
        val p = port(); val w = WindyPush()
        val img = GeoImage(36.0, 34.0, -99.0, -96.0, 4, 4, IntArray(16))
        w.push(p, "a1", img); assertEquals(listOf("arrows 2", "field 4"), log)
        w.push(p, "a22", img); w.push(p, "a333", img)
        assertEquals("camera rebuilds: arrows only", 1, w.fieldUploads); assertEquals(3, w.arrowUploads)
        w.push(p, "a333", img); assertEquals("nothing changed: nothing sent", 3, w.arrowUploads); assertEquals(1, w.fieldUploads)
        val img2 = GeoImage(36.0, 34.0, -99.0, -96.0, 5, 5, IntArray(25))
        w.push(p, "a333", img2); assertEquals("new run/field/place image: sent", 2, w.fieldUploads); assertEquals(3, w.arrowUploads)
        w.push(p, "a333", null); assertEquals("field off: sent (removes it)", 3, w.fieldUploads); assertEquals("field null", log.last())
        val p2 = port(); w.push(p2, "a333", img2); assertEquals("new map (style reload): both again", 4, w.fieldUploads); assertEquals(4, w.arrowUploads)
    }

    /** #2: windyView is written on Main and read by the Windy job on Default. */
    @Test fun windyViewIsVolatile() {
        val f = RadarVm::class.java.getDeclaredField("windyView")
        assertTrue(java.lang.reflect.Modifier.isVolatile(f.modifiers))
    }

    // ---------------------------------------------------------------- r2 (Claude's minor items)
    /** #4: a throwing operation propagates its own exception; no order check, no repair, no extra list read. */
    @Test fun aThrowingBatchIsNotMaskedAndNotRepaired() {
        val m = MapModel(); m.l2(frames(0, 1), tiles = 1); m.windy(arrows = true, field = false)
        m.st.addBelow("l2_9_0", MapStyle.ALERT_LAYERS.first())   // order already wrong: a check would repair it
        val boom = IllegalStateException("map torn down")
        m.reads = 0
        val e = assertThrows(IllegalStateException::class.java) { m.stack.batch<Unit> { m.stack.insert("l2_9_1") { m.st.addBelow("l2_9_1", it) }; throw boom } }
        assertSame("the original exception", boom, e)
        assertEquals("no repair after a failed operation", 0, m.stack.repairs)
        assertEquals("only the batch's opening read (no check)", 1, m.reads)
        m.stack.batch<Unit> { }   // the next good operation checks and repairs as usual
        assertEquals(1, m.stack.repairs); assertEquals(emptyList<String>(), MapOrder.violations(m.st.ids))
    }

    /** #5: the diagnostic line shows a violation only while it is current. */
    @Test fun lastViolationClearsOnceTheOrderIsGood() {
        val m = MapModel(); m.l2(frames(0, 1), tiles = 1); m.windy(arrows = true, field = false)
        m.st.addBelow("l2_9_0", MapStyle.ALERT_LAYERS.first()); m.stack.check()
        assertTrue(m.stack.lastViolation.isNotEmpty()); assertEquals(1, m.stack.repairs)
        m.stack.check(); assertEquals("verified good: cleared", emptyList<String>(), m.stack.lastViolation); assertEquals(1, m.stack.repairs)
    }
}
