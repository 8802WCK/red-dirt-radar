package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 0.7.0 beta r1: Claude's review of 0.7.0 (#1 hour slider / retry time, #2 per-message storing + optional gust,
 *  #3 light-data hysteresis + hold, #4 3D render cancel, minors) and the earlier open items (@Volatile reflection). */
class V070r1Test {
    private fun tmp(): File = Files.createTempDirectory("v070r1").toFile().also { it.deleteOnExit() }
    private val RUN = V070Fakes.RUN

    // ---------------------------------------------------------------- #1 retry time, slider label
    @Test fun retryWaitFollowsTheRefusal() {
        val now = 1_000_000L; val poll = RadarVm.WINDY_POLL_MS
        assertEquals("per-minute cap: retry in seconds", 31_000L, Windy.retryWaitMs(now + 30_000, now, poll))
        assertEquals("hourly bytes: when the hour frees up", 3_601_000L, Windy.retryWaitMs(now + 3_600_000, now, poll))
        assertEquals("already allowed: 1 s", 1_000L, Windy.retryWaitMs(now - 5_000, now, poll))
        assertEquals("no time given (budget off): normal poll", poll, Windy.retryWaitMs(null, now, poll))
    }
    @Test fun sliderLabelSaysWhatIsOnScreen() {
        assertEquals("Wind +5 h · loading…", Windy.hourLabel(5, null, null))
        assertEquals("Wind +5 h · Thu 11 AM CT", Windy.hourLabel(5, RUN, 5))
        assertEquals("Wind +5 h · Thu 11 AM CT (showing +3 h)", Windy.hourLabel(5, RUN, 3))
    }

    // ---------------------------------------------------------------- #2 store each message, optional gust
    /** HRRR file laid out like the real wrfsfc (GUST early, wind late) with other messages between, so every wanted
     *  message is its own range. */
    internal class GappedHrrr(runMs: Long) : RangeSource {   // r2: internal (reused by V070r2Test)
        private fun f(n: String) = Fix.file("grib/$n").readBytes()
        val parts: List<Pair<Pair<String, String>, ByteArray>> = listOf(
            ("GUST" to "surface") to f("hrrr-20261112-12z-f01-GUSTsfc.grib2"), ("REFC" to "entire atmosphere") to ByteArray(500) { 7 },
            ("TMP" to "2 m above ground") to f("hrrr-20261112-12z-f01-TMP2m.grib2"), ("DPT" to "2 m above ground") to ByteArray(500) { 8 },
            ("UGRD" to "10 m above ground") to f("hrrr-20261112-12z-f01-UGRD10m.grib2"), ("CAPE" to "255-0 mb above ground") to ByteArray(500) { 9 },
            ("VGRD" to "10 m above ground") to f("hrrr-20261112-12z-f01-VGRD10m.grib2"), ("PRES" to "surface") to ByteArray(500) { 6 })
        val body = parts.fold(ByteArray(0)) { a, p -> a + p.second }
        val offsets = run { var o = 0L; parts.map { p -> o.also { o += p.second.size } } }
        val idx = parts.indices.joinToString("\n") { i -> "${i + 1}:${offsets[i]}:d=2026111212:${parts[i].first.first}:${parts[i].first.second}:1 hour fcst:" } + "\n"
        val url = NoaaModels.url(NoaaModels.Model.HRRR, runMs, 1)
        val ranges = ArrayList<Long>()   // start offsets asked
        fun size(v: String) = parts.first { it.first.first == v }.second.size.toLong()
        fun off(v: String) = offsets[parts.indexOfFirst { it.first.first == v }]
        override suspend fun text(url: String): String { if (url == "${this.url}.idx") return idx; throw HttpError(404) }
        override suspend fun range(url: String, from: Long, to: Long?): ByteArray { require(url == this.url); ranges += from
            return body.copyOfRange(from.toInt(), ((to ?: (body.size - 1L)) + 1).toInt()) }
    }
    private fun key(v: String, level: String) = "${NoaaModels.url(NoaaModels.Model.HRRR, RUN, 1)}|$v|$level"

    @Test fun aRefusalPartWayKeepsTheMessagesAlreadyDownloaded() = runBlocking {
        val now = RUN + 70 * 60_000L; val src = GappedHrrr(RUN); val store = DiskCache(tmp(), Caches.WINDY_MAX_BYTES, Caches.WINDY_MAX_AGE_MS) { now }
        // budget: the inventory + TMP + UGRD fit, VGRD does not
        val cap = src.idx.length + src.size("TMP") + src.size("UGRD") + 1_000
        val l = WindyLoader(src, NetBudget(clock = { now }, bytesCap = { cap }) { true }, store = store) { now }
        try { l.load(Windy.Field.TEMP, 35.47, -97.52); fail("VGRD must be refused") } catch (e: NetBudget.Denied.Bytes) { }
        assertNotNull("TMP kept", store.get(key("TMP", "2 m above ground"))); assertNotNull("UGRD kept", store.get(key("UGRD", "10 m above ground")))
        assertNull(store.get(key("VGRD", "10 m above ground")))
        assertFalse("optional gust goes last: not fetched before the refusal", src.off("GUST") in src.ranges)
        assertNull("not stored as 'absent'", store.get(key("GUST", "surface")))
        // the next try (budget free again) fetches only what is missing
        src.ranges.clear()
        val o = WindyLoader(src, NetBudget(clock = { now }) { true }, store = store) { now }.load(Windy.Field.TEMP, 35.47, -97.52)
        assertEquals("only VGRD and GUST downloaded", setOf(src.off("VGRD"), src.off("GUST")), src.ranges.toSet())
        assertNotNull(o.gust); assertNotNull(o.image); assertEquals(emptyList<GribIdx.Want>(), o.missing)
    }
    @Test fun aRefusedGustIsGustNaAndAskedAgainLater() = runBlocking {
        val now = RUN + 70 * 60_000L; val src = GappedHrrr(RUN); val store = DiskCache(tmp(), Caches.WINDY_MAX_BYTES, Caches.WINDY_MAX_AGE_MS) { now }
        val cap = src.idx.length + src.size("TMP") + src.size("UGRD") + src.size("VGRD") + 1_000   // the gust does not fit
        val o = WindyLoader(src, NetBudget(clock = { now }, bytesCap = { cap }) { true }, store = store) { now }.load(Windy.Field.TEMP, 35.47, -97.52)
        assertNull("refused gust → n/a", o.gust); assertEquals(emptyList<GribIdx.Want>(), o.missing); assertNotNull(o.image)
        assertTrue(o.windText(35.47, -97.52)!!.endsWith("gust n/a"))
        assertNull("refused is not 'absent': nothing stored", store.get(key("GUST", "surface")))
        src.ranges.clear()
        val again = WindyLoader(src, NetBudget(clock = { now }) { true }, store = store) { now }.load(Windy.Field.TEMP, 35.47, -97.52)
        assertEquals("only the gust", listOf(src.off("GUST")), src.ranges); assertNotNull(again.gust)
    }
    @Test fun fetcherWithoutOptionalsKeepsFileOrderAndFailsWhole() = runBlocking {
        val src = GappedHrrr(RUN); var now = 0L
        val f = IdxFetcher(src, NetBudget(clock = { now }) { true })
        val got = ArrayList<String>()
        val r = f.fetch(src.url, Windy.WIND + Windy.GUST) { w, _ -> got += w.variable }
        assertEquals("no optionals: file order (0.6.x behaviour)", listOf("GUST", "UGRD", "VGRD"), got); assertEquals(emptyList<GribIdx.Want>(), r.refused)
        src.ranges.clear(); got.clear()
        val r2 = IdxFetcher(src, NetBudget(clock = { now }) { true }).fetch(src.url, Windy.WIND + Windy.GUST, setOf(Windy.GUST)) { w, _ -> got += w.variable }
        assertEquals("optional last", listOf("UGRD", "VGRD", "GUST"), got); assertEquals(3, r2.fields.size)
        val cap = src.idx.length + src.size("GUST") - 10L
        try { IdxFetcher(src, NetBudget(clock = { now }, bytesCap = { cap }) { true }).fetch(src.url, Windy.WIND + Windy.GUST); fail() } catch (e: NetBudget.Denied) { }
    }

    // ---------------------------------------------------------------- #3 light data hysteresis + hold
    @Test fun lightDataDoesNotFlapAroundTheThreshold() {
        var now = 0L; val t = LightData.Tracker { now }; val auto = LightData.Mode.AUTO
        fun net(k: Int, saver: Boolean = false) = LightData.Net(true, saver, k)
        assertFalse("strong metered: loop not capped", t.decide(auto, net(5_000)).capLoop)
        now += 10_000; assertFalse("weak, but within the hold", t.decide(auto, net(1_200)).capLoop)
        assertEquals(LightData.HOLD_MS, t.pendingUntil())
        now = LightData.HOLD_MS; assertTrue("hold over: capped", t.decide(auto, net(1_200)).capLoop); assertNull(t.pendingUntil())
        // a cell estimate wandering 1.4–2.9 Mbps for 20 min: no change at all (on below 1.5, off only at ≥ 3)
        var changes = 0; var last = t.decide(auto, net(1_400))
        for (i in 1..120) { now += 10_000; val d = t.decide(auto, net(listOf(1_400, 1_600, 2_900, 2_000)[i % 4])); if (d.capLoop != last.capLoop) changes++; last = d }
        assertEquals(0, changes); assertTrue(last.capLoop)
        now += 10_000; assertFalse("≥ 3 Mbps, last change long ago: off at once", t.decide(auto, net(3_500)).capLoop)
        now += 10_000; assertFalse("weak again right after a change: held", t.decide(auto, net(1_000)).capLoop); assertNotNull(t.pendingUntil())
        now += 10_000; assertFalse("strong again: the held change is dropped", t.decide(auto, net(4_000)).capLoop); assertNull(t.pendingUntil())
        // flapping across 1.5 Mbps every 10 s from strong: at most one change per hold
        val t2 = LightData.Tracker { now }; t2.decide(auto, net(5_000)); var c2 = 0; var l2 = t2.decide(auto, net(5_000))
        for (i in 1..60) { now += 10_000; val d = t2.decide(auto, net(if (i % 2 == 0) 1_400 else 3_200)); if (d.capLoop != l2.capLoop) c2++; l2 = d }
        assertTrue("$c2 changes in 10 min", c2 <= 10 * 60_000 / LightData.HOLD_MS.toInt() + 1)
        // the user's choices apply at once
        assertEquals(LightData.OFF, t2.decide(LightData.Mode.OFF, net(1_000)))
        now += 1_000; assertTrue(t2.decide(LightData.Mode.ON, net(9_000)).capLoop)
        now += 1_000; t2.decide(auto, net(9_000)); now += 1_000
        assertTrue("Data Saver switched on: at once", t2.decide(auto, net(9_000, saver = true)).capLoop)
    }

    // ---------------------------------------------------------------- #4 3D render stops when superseded
    @Test fun renderStopsWhenCancelled() {
        val sc = Storm3D.scene(V070Fakes.storm(), V070Fakes.LAT0, V070Fakes.east(60.0))!!
        try { Storm3D.render(sc, 0.0, 20.0, 20f) { true }; fail() } catch (e: kotlinx.coroutines.CancellationException) { }
        var asks = 0
        try { Storm3D.render(sc, 0.0, 20.0, 20f) { ++asks > 1 }; fail() } catch (e: kotlinx.coroutines.CancellationException) { }
        assertEquals("stopped at the first check inside the point loop", 2, asks)
        var n = 0; val img = Storm3D.render(sc, 0.0, 20.0, 20f) { n++; false }
        assertTrue("checked every ${Storm3D.CHECK_EVERY} points: $n", n >= 2 + sc.n / Storm3D.CHECK_EVERY)
        assertArrayEquals("same picture as without a check", Storm3D.render(sc, 0.0, 20.0, 20f).px, img.px)
    }

    // ---------------------------------------------------------------- minors + earlier open items
    @Test fun cacheCleanupRunsOffTheCallingThread() {
        val dir = tmp(); val old = File(dir, "l2-archive").also { it.mkdirs() }.let { File(it, "stale") }
        old.writeBytes(ByteArray(10)); old.setLastModified(System.currentTimeMillis() - Caches.L2_MAX_AGE_MS - 60_000)
        var job: Runnable? = null
        Caches.init(dir) { job = it }
        assertNotNull("stores ready at once", Caches.l2); assertNotNull(Caches.windy)
        assertTrue("clean-up not run on the caller", old.exists()); assertNotNull(job)
        job!!.run(); assertFalse("clean-up ran on the background job", old.exists())
    }
    @Test fun sharedFieldsAreVolatileAndTheRequestCounterAtomic() {
        fun vol(c: Class<*>, f: String) = assertTrue("${c.simpleName}.$f must be @Volatile", java.lang.reflect.Modifier.isVolatile(c.getDeclaredField(f).modifiers))
        vol(L2Live::class.java, "light")
        for (f in listOf("lightOn", "l2Cache", "xsVol", "windyView", "windyWaitMs")) vol(RadarVm::class.java, f)
        assertEquals(java.util.concurrent.atomic.AtomicInteger::class.java, WindyLoader::class.java.getDeclaredField("req").type)
    }
}
