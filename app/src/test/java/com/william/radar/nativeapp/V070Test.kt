package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.*

/** v0.7.0 (beta): disk cache for the loop backfill and the forecast, light data, Windy forecast hours + point wind/gust,
 *  on-demand storm 3D, render bands. Real fixtures: KTLX Nov 2 2026 (today, v036 chunks), El Reno KTLX May 31 2013,
 *  HRRR 2026-11-12 12z f01 (UGRD/VGRD/GUST). */
class V070Test {
    private val today = File(Fix.L2, "today"); private val v036 = File(Fix.L2, "v036")
    private val FMT = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    private fun ms(s: String) = java.time.LocalDateTime.parse(s, FMT).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
    private fun tmp(): File = Files.createTempDirectory("v070").toFile().also { it.deleteOnExit() }

    @Test fun versionIs070() {   // 0.7.1: at least 0.7.0 (exact version in V071Test), as the older version tests do
        assertTrue("versionCode ${BuildConfig.VERSION_CODE} must be ≥ 30", BuildConfig.VERSION_CODE >= 30)
        assertTrue(BuildConfig.VERSION_NAME, Ver.atLeast(BuildConfig.VERSION_NAME, "0.7.0"))
    }

    // ---------------------------------------------------------------- disk cache
    @Test fun diskCacheKeepsReplacesAgesAndTrimsLeastRecentlyUsed() {
        var now = 1_000_000_000_000L
        val c = DiskCache(tmp(), maxBytes = 3_000, maxAgeMs = 3_600_000L) { now }
        assertNull(c.get("a"))
        c.put("a", ByteArray(1_000) { 1 }); now += 10_000
        c.put("b", ByteArray(1_000) { 2 }); now += 10_000
        assertArrayEquals(ByteArray(1_000) { 1 }, c.get("a")); now += 10_000   // "a" used: now newer than "b"
        c.put("c", ByteArray(1_000) { 3 }); now += 10_000
        assertEquals(3_000L, c.bytes)
        c.put("d", ByteArray(1_000) { 4 }); now += 10_000   // over 3 000: the least recently used ("b") goes
        assertNull("least recently used dropped", c.get("b"))
        assertNotNull(c.get("a")); assertNotNull(c.get("c")); assertNotNull(c.get("d"))
        assertTrue(c.bytes <= 3_000L)
        c.put("a", ByteArray(10) { 9 }); assertArrayEquals("replaced", ByteArray(10) { 9 }, c.get("a"))
        c.put("huge", ByteArray(5_000)); assertNull("larger than the whole store: not kept", c.get("huge"))
        now += 3_600_001L
        assertNull("unused for longer than maxAge", c.get("c"))
        c.trim(); assertEquals("everything aged out", 0L, c.bytes)
        assertTrue("no temp files left", c.dir.listFiles()!!.none { it.name.endsWith(".tmp") })
        c.put("x", ByteArray(5)); c.clear(); assertNull(c.get("x"))
    }
    @Test fun diskCacheFailuresAreIgnored() {
        val f = File(tmp(), "not-a-dir").also { it.writeText("file") }
        val c = DiskCache(f, 1_000, 1_000)   // the "directory" is a file: writes fail quietly, reads miss
        c.put("a", ByteArray(10)); assertNull(c.get("a")); assertEquals(0L, c.bytes)
    }

    // ---------------------------------------------------------------- cached range reads
    private class Remote(val f: ByteArray) {
        val calls = ArrayList<Pair<Long, Long>>()
        val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b -> calls += a to b
            if (u.endsWith("missing")) throw HttpError(404)
            if (a >= f.size) ByteArray(0) to f.size.toLong() else f.copyOfRange(a.toInt(), minOf(f.size.toLong(), b + 1).toInt()) to f.size.toLong() }
    }
    @Test fun cachedRangeServesPrefixesAppendsAndSkipsHoles() = runBlocking {
        val data = ByteArray(10_000) { (it * 7).toByte() }; val r = Remote(data)
        val store = DiskCache(tmp(), 1_000_000, 3_600_000L)
        val cr = CachedRange(store, remote = r.range); val u = L2Live.ARCHIVE + "2026/11/02/KTLX/KTLX20261102_181017_V06"
        fun exp(a: Int, b: Int) = data.copyOfRange(a, minOf(data.size, b + 1))
        assertArrayEquals(exp(0, 999), cr.range(u, 0, 999).first); assertEquals(1, r.calls.size)
        assertArrayEquals("inside the prefix: from disk", exp(100, 499), cr.range(u, 100, 499).first); assertEquals(1, r.calls.size)
        assertEquals(1L, cr.hits.get()); assertEquals(400L, cr.hitBytes.get())
        val (b, tot) = cr.range(u, 1_000, 2_999); assertArrayEquals(exp(1_000, 2_999), b); assertEquals(10_000L, tot)
        assertEquals("continues at the prefix end", 1_000L to 2_999L, r.calls.last())
        // r4 (Claude, Gemini): an ask that runs past the held bytes is answered from them with no network call; the fetch loop asks again from where the answer stopped
        assertArrayEquals("straddling: the held part from disk, no network", exp(2_500, 2_999), cr.range(u, 2_500, 3_499).first); assertEquals(2, r.calls.size)
        assertArrayEquals("…and the next ask fetches only the new part", exp(3_000, 3_499), cr.range(u, 3_000, 3_499).first)
        assertEquals(3_000L to 3_499L, r.calls.last())
        assertArrayEquals("whole prefix from disk", exp(0, 3_499), cr.range(u, 0, 3_499).first); assertEquals(3, r.calls.size)
        // a request past the prefix would leave a hole: straight to the network, not stored
        assertArrayEquals(exp(8_000, 8_999), cr.range(u, 8_000, 8_999).first); assertEquals(4, r.calls.size)
        assertArrayEquals(exp(8_000, 8_999), cr.range(u, 8_000, 8_999).first); assertEquals("hole not stored", 5, r.calls.size)
        // read to the end: the file is held complete, any later range is answered from disk (also past the end)
        assertArrayEquals(exp(3_500, 20_000), cr.range(u, 3_500, 20_000).first); val n = r.calls.size
        assertArrayEquals(exp(9_000, 20_000), cr.range(u, 9_000, 20_000).first)
        assertArrayEquals(exp(0, 9_999), cr.range(u, 0, 1_500_000).first); assertEquals("complete file: no network", n, r.calls.size)
        // relaunch: a new reader over the same store downloads nothing
        val r2 = Remote(data); val cr2 = CachedRange(store, remote = r2.range)
        assertArrayEquals(exp(0, 9_999), cr2.range(u, 0, 9_999).first); assertEquals(0, r2.calls.size)
        // errors propagate and store nothing; other buckets are never cached
        try { cr.range(L2Live.ARCHIVE + "missing", 0, 99); fail() } catch (e: HttpError) { assertEquals(404, e.code) }
        val other = "https://tgftp.nws.noaa.gov/SL.us008001/DF.of/DC.radar/DS.80tdr/SI.tokc/sn.0001"
        cr.range(other, 0, 99); cr.range(other, 0, 99); assertEquals("tgftp files grow: never cached", n + 3, r.calls.size)
        assertFalse(cr.cacheable(other)); assertTrue(cr.cacheable(u))
    }

    // ---------------------------------------------------------------- light data
    @Test fun lightDataDecisionAndLoopCap() {
        val auto = LightData.Mode.AUTO
        assertFalse(LightData.decide(auto, LightData.Net(false, false, 50_000)).active)
        assertFalse("network unknown: normal", LightData.decide(auto, null).active)
        LightData.decide(auto, LightData.Net(true, false, 20_000)).let { assertTrue(it.active); assertFalse("metered alone: loop not capped", it.capLoop) }
        LightData.decide(auto, LightData.Net(false, true, 50_000)).let { assertTrue(it.active); assertTrue(it.capLoop); assertTrue(it.reason, it.reason.contains("Data Saver")) }
        LightData.decide(auto, LightData.Net(false, false, 900)).let { assertTrue(it.active); assertTrue(it.capLoop); assertTrue(it.reason, it.reason.contains("900")) }
        assertFalse("estimate 0 = unknown, not weak", LightData.decide(auto, LightData.Net(false, false, 0)).active)
        assertTrue(LightData.decide(LightData.Mode.ON, LightData.Net(false, false, 100_000)).capLoop)
        assertFalse(LightData.decide(LightData.Mode.OFF, LightData.Net(true, true, 100)).active)
        val on = LightData.decide(LightData.Mode.ON, null)
        assertEquals(6, LightData.loopFor(10, on)); assertEquals(6, LightData.loopFor(6, on)); assertEquals("Off stays off", 1, LightData.loopFor(1, on))
        assertEquals(10, LightData.loopFor(10, LightData.OFF))
        assertEquals(10, LightData.loopFor(10, LightData.decide(auto, LightData.Net(true, false, null))))
        assertEquals(LightData.Mode.AUTO, LightData.mode(-3)); assertEquals(LightData.Mode.OFF, LightData.mode(9))
    }
    @Test fun lightTiltsMergeVcpAngles() {
        assertEquals(listOf(0.5f, 0.9f, 1.3f), L2Live.mergeTilts(listOf(0.5f), listOf(0.5f, 0.9f, 1.3f)))
        assertEquals("a decoded tilt within 0.25° wins", listOf(0.48f, 0.9f), L2Live.mergeTilts(listOf(0.48f, 0.9f), listOf(0.5f, 0.9f)))
        assertEquals(listOf(0.5f), L2Live.mergeTilts(listOf(0.5f), emptyList()))
    }
    @Test fun netBudgetByteCapFollowsLightData() = runBlocking {
        var light = false; var now = 0L
        val b = NetBudget(clock = { now }, bytesCap = { if (light) LightData.FORECAST_BYTES_PER_HOUR else NetBudget.Limits.FORECAST.bytesPerHour }) { true }
        b.run(0, { it }) { 25_000_000L }
        assertNull("25 MB of 60: more allowed", b.check(5_000_000))
        light = true; assertEquals(20_000_000L, b.bytesPerHourNow)
        assertTrue("light: over 20 MB/h", b.check(1) is NetBudget.Denied.Bytes)
        now += 3_600_000L; assertNull("an hour later", b.check(5_000_000))
        assertEquals(60_000_000L, NetBudget(clock = { now }) { true }.bytesPerHourNow)
    }

    /** Light data on the real KTLX chunks of Nov 2 (volumes 40–43): each new volume is read only through the 0.5° cuts,
     *  the newest frame still arrives for every volume, the volume still rolls over, and the bytes drop. */
    @Test fun lightModeReadsLessAndStillRollsOver() = runBlocking {
        val dirs = (40..42).map { File(v036, "chunks_KTLX_$it") }; val v43 = File(v036, "KTLX20261102_112347_V06")
        Fix.require("KTLX chunks 40–42 + 11:23:47 volume", dirs.all { it.isDirectory } && v43.isFile)
        fun run(light: Boolean): Pair<Long, L2Live> = runBlocking {
            val fb = V036Test.FakeBuckets("KTLX")
            dirs.forEachIndexed { i, d -> val fs = d.listFiles()!!.sortedBy { it.name }
                fb.vols[40 + i] = fs[0].name.substring(0, 15).replace('-', '_') to fs.map { it.readBytes() } }
            fb.vols[43] = "20261102_112347" to V036Test.split(v43.readBytes())
            var bytes = 0L; val fetch: suspend (String) -> ByteArray = { u -> fb.fetch(u).also { bytes += it.size } }
            var now = ms("20261102_111700")
            val lv = L2Live("KTLX", 0.5f, fetch, fb.text, fb.range, clock = { now }); lv.light = light
            fb.avail[40] = fb.vols.getValue(40).second.size; lv.step(); assertEquals(40, lv.cur!!.num)
            for (v in 41..43) {
                now += 210_000; fb.avail[v] = 5; lv.step(); fb.avail[v] = fb.vols.getValue(v).second.size; lv.step()
                assertEquals("light=$light rolled over to $v", v, lv.cur!!.num)
            }
            val fr = lv.frames(L2.REF).map { it.third.t1 }
            val starts = fb.vols.values.map { ms(it.first) } + (ms("20261102_112347") + 300_000)
            for (i in 0 until 4) assertTrue("light=$light: volume ${40 + i} has a 0.5° frame", fr.any { it >= starts[i] && it < starts[i + 1] })
            bytes to lv
        }
        val (normal, _) = run(false); val (light, lv) = run(true)
        println("light data, KTLX volumes 40–43 live: ${normal / 1000} kB normal vs ${light / 1000} kB light (${"%.0f".format(light * 100.0 / normal)} %)")
        assertTrue("light reads less ($light vs $normal)", light < normal)
        assertTrue("tilt list still offers the VCP's tilts in light mode: ${lv.tilts()}", lv.tilts().size > 3)
    }

    /** The loop backfill through the disk cache: a relaunch rebuilds the same history without one range download. */
    @Test fun relaunchBackfillComesFromDisk() = runBlocking {
        val fs = (today.listFiles() ?: emptyArray()).filter { it.name.startsWith("KTLX") && it.name.endsWith("_V06") }.sortedBy { it.name }
        Fix.require("KTLX Nov 2 2026 volumes (today)", fs.size >= 8)
        val store = DiskCache(tmp(), Caches.L2_MAX_BYTES, Caches.L2_MAX_AGE_MS)
        fun st(f: File) = f.name.removePrefix("KTLX").removeSuffix("_V06")
        val last = fs.last(); val now = ms(st(last)) + 300_000
        suspend fun launch(): Triple<L2Live, Int, CachedRange> {
            val fb = V036Test.FakeBuckets("KTLX")
            for (f in fs.dropLast(1)) fb.archive[fb.archiveKey(st(f))] = f.readBytes()
            fb.vols[7] = st(last) to V036Test.split(last.readBytes()); fb.avail[7] = fb.vols.getValue(7).second.size
            var calls = 0; val remote: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b -> calls++; fb.range(u, a, b) }
            val cr = CachedRange(store, remote = remote)
            val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, { u, a, b -> cr.range(u, a, b) }, clock = { now })
            lv.step(); repeat(2) { val (_, span) = V036Test.size(lv, 6); lv.backfill(5, spanMs = span) }
            return Triple(lv, calls, cr)
        }
        val (a, callsA, _) = launch(); val (b, callsB, crB) = launch()
        println("disk cache: first launch ${callsA} range downloads (${a.archiveBytes / 1000} kB), relaunch ${callsB} (${crB.hitBytes.get() / 1000} kB from disk, ${store.bytes / 1000} kB stored)")
        assertTrue("first launch downloads", callsA > 0)
        assertEquals("relaunch: no range download", 0, callsB)
        assertEquals(a.hist.keys, b.hist.keys)
        assertEquals(a.frames(L2.REF).map { it.third.t1 }, b.frames(L2.REF).map { it.third.t1 })
        assertTrue(a.frames(L2.REF).size >= 5)
    }

    // ---------------------------------------------------------------- Windy: hours, point wind and gust
    @Test fun compassAndReadoutText() {
        assertEquals("N", Windy.compass(0.0)); assertEquals("N", Windy.compass(359.0)); assertEquals("NNE", Windy.compass(22.5))
        assertEquals("SSW", Windy.compass(203.0)); assertEquals("W", Windy.compass(-90.0)); assertEquals("NW", Windy.compass(315.0))
        val valid = java.time.Instant.parse("2026-11-21T13:00:00Z").toEpochMilli()   // 7 AM CST
        assertEquals("Sat 7 AM CT", Windy.validLabel(valid))
        assertEquals("Wind Sat 7 AM CT (HRRR +5 h): from SSW (203°) 12 kt, gusts 21 kt", Windy.pointText(Windy.Point(203.0, 12.4, 21.2), valid, 5))
        assertEquals("Wind Sat 7 AM CT (HRRR +1 h): calm (1 kt), gust n/a", Windy.pointText(Windy.Point(10.0, 1.0, null), valid, 1))
        assertEquals("summer: CDT is still labelled CT", "Wed 1 PM CT", Windy.validLabel(java.time.Instant.parse("2026-07-01T18:00:00Z").toEpochMilli()))
    }
    @Test fun pointWindAndGustFromRealHrrr() {
        val u = Grib2.decode(Fix.file("grib/hrrr-20261112-12z-f01-UGRD10m.grib2").readBytes())
        val v = Grib2.decode(Fix.file("grib/hrrr-20261112-12z-f01-VGRD10m.grib2").readBytes())
        val g = Grib2.decode(Fix.file("grib/hrrr-20261112-12z-f01-GUSTsfc.grib2").readBytes())
        for ((lat, lon) in listOf(35.47 to -97.52, 34.0 to -98.5, 36.7 to -95.9)) {
            val p = Windy.point(u, v, g, lat, lon)!!
            val ij = u.grid.nearest(lat, lon)!!; val e = Windy.earthWind(u.grid, u.gridRelativeWind, ij[0], ij[1], u.at(ij[0], ij[1]), v.at(ij[0], ij[1]))
            assertEquals(hypot(e[0].toDouble(), e[1].toDouble()) * Windy.MS_TO_KT, p.kt, 1e-6)
            // "from": a wind blowing toward the east (u > 0) comes from the west
            val toward = (Math.toDegrees(atan2(e[0].toDouble(), e[1].toDouble())) + 360) % 360
            assertEquals(((toward + 180) % 360), p.fromDeg, 1e-6)
            assertNotNull(p.gustKt); assertTrue("gust ${p.gustKt} kt", p.gustKt!! in 0.0..150.0)
            println("HRRR 12z+1 at $lat,$lon: ${Windy.pointText(p, java.time.Instant.parse("2026-11-12T13:00:00Z").toEpochMilli(), 1)}")
        }
        assertNull("no gust grid: gust n/a", Windy.point(u, v, null, 35.47, -97.52)!!.gustKt)
        assertNull("off the HRRR grid", Windy.point(u, v, g, 10.0, -150.0))
    }

    private val RUN = V070Fakes.RUN
    private class Hrrr(hours: Set<Int>, gust: Boolean, run: Long) : V070Fakes.Hrrr(hours, gust, run)

    @Test fun forecastHoursLoadWithGustAndComeBackFromDisk() = runBlocking {
        val now = RUN + 70 * 60_000L
        val store = DiskCache(tmp(), Caches.WINDY_MAX_BYTES, Caches.WINDY_MAX_AGE_MS) { now }
        val src = Hrrr(setOf(1, 5), gust = true, run = RUN)
        val l = WindyLoader(src, NetBudget(clock = { now }) { true }, store = store) { now }
        val o5 = l.load(Windy.Field.NONE, 35.47, -97.52, fh = 5)
        assertEquals(5, o5.fh); assertEquals(RUN + 5 * 3_600_000L, o5.validMs); assertNotNull(o5.gust); assertEquals(emptyList<GribIdx.Want>(), o5.missing)
        assertTrue("the +5 h file was read", src.asked.all { it.startsWith(NoaaModels.url(NoaaModels.Model.HRRR, RUN, 5)) })
        val t = o5.windText(35.47, -97.52)!!; assertTrue(t, t.startsWith("Wind Thu 11 AM CT (HRRR +5 h): ") && t.contains("gusts "))
        val r5 = l.requests
        assertSame("same hour, same place: nothing new", o5, l.load(Windy.Field.NONE, 35.47, -97.52, fh = 5)); assertEquals(r5, l.requests)
        val o1 = l.load(Windy.Field.NONE, 35.47, -97.52, fh = 1); assertEquals(1, o1.fh); assertTrue(l.requests > r5)
        // back to +5 h: the grids on hand are +1 h, the messages come from disk (no request)
        val r1 = l.requests; val again = l.load(Windy.Field.NONE, 35.47, -97.52, fh = 5)
        assertEquals("scrubbing back costs no download", r1, l.requests); assertEquals(5, again.fh)
        assertEquals(o5.windText(35.47, -97.52), again.windText(35.47, -97.52))
        // relaunch (new loader, same store): no request at all
        val l2 = WindyLoader(src, NetBudget(clock = { now }) { true }, store = store) { now }
        l2.load(Windy.Field.NONE, 35.47, -97.52, fh = 5); assertEquals(0, l2.requests)
        try { l.load(Windy.Field.NONE, 35.47, -97.52, fh = 19); fail() } catch (e: IllegalArgumentException) { }
        try { l.load(Windy.Field.NONE, 35.47, -97.52, fh = 0); fail() } catch (e: IllegalArgumentException) { }
    }
    @Test fun runWithoutGustStillLoads() = runBlocking {
        val now = RUN + 70 * 60_000L
        val store = DiskCache(tmp(), Caches.WINDY_MAX_BYTES, Caches.WINDY_MAX_AGE_MS) { now }
        val src = Hrrr(setOf(1), gust = false, run = RUN)
        val o = WindyLoader(src, NetBudget(clock = { now }) { true }, store = store) { now }.load(Windy.Field.NONE, 35.47, -97.52)
        assertNull(o.gust); assertEquals("gust is optional: not reported missing", emptyList<GribIdx.Want>(), o.missing)
        assertTrue(o.windText(35.47, -97.52)!!.endsWith("gust n/a"))
        // relaunch: the "no gust in this run" answer is remembered too, so nothing is asked again
        val l2 = WindyLoader(src, NetBudget(clock = { now }) { true }, store = store) { now }
        assertNull(l2.load(Windy.Field.NONE, 35.47, -97.52).gust); assertEquals(0, l2.requests)
    }

    // ---------------------------------------------------------------- storm 3D
    private val LAT0 = V070Fakes.LAT0
    private fun east(km: Double) = V070Fakes.east(km)
    private fun volume(value: (Double, Double, Double) -> Float?) = V070Fakes.volume(value)
    private val storm get() = V070Fakes.storm()

    @Test fun offerOnlyForTornadoThreats() {
        assertFalse(Storm3D.offer(null, emptyList()))
        assertTrue(Storm3D.offer(9.9, emptyList())); assertTrue(Storm3D.offer(10.0, emptyList())); assertFalse(Storm3D.offer(10.1, emptyList()))
        assertTrue(Storm3D.offer(null, listOf("Severe Thunderstorm Warning", "Tornado Warning")))
        assertFalse("watch / severe warning only", Storm3D.offer(40.0, listOf("Tornado Watch", "Severe Thunderstorm Warning", "Special Weather Statement")))
    }
    @Test fun syntheticStormSceneHasItsTopsAndStaysInTheCylinder() {
        val sc = Storm3D.scene(storm, LAT0, east(60.0))!!
        assertEquals(V070Fakes.ELS.size, sc.tilts); assertEquals(1, sc.stride); assertTrue(sc.n > 1_000)
        for (i in 0 until sc.n) assertTrue("point ${sc.x[i]},${sc.y[i]} in the 25 km cylinder", hypot(sc.x[i].toDouble(), sc.y[i].toDouble()) <= Storm3D.RADIUS_KM + 1e-3)
        for (i in 0 until sc.n) assertTrue("only this storm (within 8.5 km of its centre)", hypot(sc.x[i].toDouble(), sc.y[i].toDouble()) < 8.5)
        println("synthetic storm: ${sc.n} points, top ≥20 ${"%.1f".format(sc.topKm(20f))} km, ≥50 ${"%.1f".format(sc.topKm(50f))} km")
        assertTrue("20 dBZ top ${sc.topKm(20f)}", sc.topKm(20f) in 9.0..12.0)
        assertTrue("50 dBZ top ${sc.topKm(50f)}", sc.topKm(50f) in 5.5..8.0)
        assertTrue(sc.count(50f) in 1 until sc.count(20f))
        val thin = Storm3D.scene(storm, LAT0, east(60.0), maxPoints = 1_000)!!
        assertTrue("bounded: ${thin.n}", thin.n <= 1_000); assertTrue(thin.stride > 1)
        assertNull("no position", Storm3D.scene(volume { _, _, _ -> 30f }.also { it.lat = Double.NaN }, LAT0, V070Fakes.LON0))
        val empty = Storm3D.scene(volume { _, _, _ -> null }, LAT0, east(60.0))!!; assertEquals(0, empty.n)
        assertEquals(0, Storm3D.render(empty, 200.0, 25.0, 20f).drawn)
    }
    @Test fun renderTurnsTiltsAndThresholds() {
        val sc = Storm3D.scene(storm, LAT0, east(60.0))!!
        val a = Storm3D.render(sc, 0.0, 20.0, 20f); val b = Storm3D.render(sc, 90.0, 20.0, 20f); val top = Storm3D.render(sc, 0.0, 90.0, 20f)
        assertEquals(480 * 360, a.px.size); assertTrue(a.drawn > 0)
        assertFalse("turning changes the picture", a.px.contentEquals(b.px)); assertFalse(a.px.contentEquals(top.px))
        val core = Storm3D.render(sc, 0.0, 20.0, 50f); assertTrue("core only: ${core.drawn} < ${a.drawn}", core.drawn in 1 until a.drawn)
        assertTrue("opaque", a.px.all { (it ushr 24) == 255 })
    }
    @Test fun realElRenoSupercellIn3D() {
        val f = File(Fix.L2, "elreno/KTLX20130531_230523_V06.gz"); Fix.require("El Reno KTLX volume", f.isFile)
        val p = L2.Parser(); p.feed(java.util.zip.GZIPInputStream(f.inputStream()).readBytes()); val v = p.vol
        if (v.lat.isNaN()) { v.lat = 35.333; v.lon = -97.278 }
        // centre on the biggest low-level ≥ 40 dBZ cluster (as the 0.6.0 section test)
        val c0 = XSection.tilts(v, L2.REF).first(); val rads = c0.radials.sortedBy { it.az }; var best = -1; var bAz = 0.0; var bR = 0.0
        fun strong(rd: Radial, g: Int): Boolean { val mo = rd.moms[L2.REF] ?: return false; if (g !in 0 until mo.ng) return false
            val raw = mo.raw(g); return raw >= 2 && mo.value(raw) >= 40f }
        for (k in rads.indices step 2) { val mo = rads[k].moms[L2.REF] ?: continue
            for (g in 0 until mo.ng step 4) { val rr = mo.first + g * mo.gs.toDouble(); if (rr !in 20_000.0..150_000.0 || !strong(rads[k], g)) continue
                var n = 0; for (dk in -4..4) for (dg in -8..8) if (strong(rads[(k + dk + rads.size) % rads.size], g + dg)) n++
                if (n > best) { best = n; bAz = rads[k].az.toDouble(); bR = rr } } }
        val s = L2.Geo.ground(bR, c0.el.toDouble()) / 1000
        val lat = v.lat + s * cos(Math.toRadians(bAz)) / L2.KM_LAT; val lon = v.lon + s * sin(Math.toRadians(bAz)) / (L2.KM_LAT * cos(Math.toRadians(v.lat)))
        val t0 = System.nanoTime(); val sc = Storm3D.scene(v, lat, lon)!!; val t1 = System.nanoTime()
        val img = Storm3D.render(sc, 200.0, 25.0, 20f); val t2 = System.nanoTime()
        println("El Reno 3D at az ${"%.0f".format(bAz)}° ${"%.0f".format(s)} km: ${sc.n} points (stride ${sc.stride}), ${sc.tilts} tilts, top ≥20 ${"%.1f".format(sc.topKm(20f))} km, ≥50 ${"%.1f".format(sc.topKm(50f))} km; " +
            "scene ${(t1 - t0) / 1_000_000} ms, view ${(t2 - t1) / 1_000_000} ms (JVM)")
        assertTrue(sc.tilts >= 8); assertTrue(sc.n > 5_000); assertTrue(sc.n <= Storm3D.MAX_POINTS)
        assertTrue("deep storm: ≥ 20 dBZ top ${sc.topKm(20f)} km", sc.topKm(20f) >= 8.0)
        assertTrue("a ≥ 50 dBZ core", sc.count(50f) > 0)
        assertTrue(img.drawn > 1_000)
    }

    // ---------------------------------------------------------------- render bands (item 1)
    @Test fun bandsDrawTheSamePixelsFaster() = runBlocking {
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(Fix.ktlx1101()); val v = p.vol
        if (v.lat.isNaN()) { v.lat = 35.333; v.lon = -97.278 }
        val c = L2.pickCut(v, 0.5f, L2.REF)!!
        val mo = c.radials.firstNotNullOf { it.moms[L2.REF] }; val lut = L2.lut(L2.REF, mo); val ai = L2.azIndex(c)
        val lay = L2.layout(v.lat, v.lon)
        assertEquals((Bands.CORES).coerceIn(4, 8), Bands.parts(4, lay[4]))
        assertEquals(4, Bands.partsFor(4, lay[4], 2)); assertEquals(8, Bands.partsFor(4, lay[4], 16))
        assertEquals("side tiles split in 2", 2, Bands.partsFor(3, L2.Tile(1.0, 0.0, 0.0, 1.0, 255, 2048), 8))
        assertEquals(1, Bands.partsFor(0, L2.Tile(1.0, 0.0, 0.0, 1.0, 255, 255), 8))
        for ((name, drawWith) in listOf<Pair<String, suspend ((Int, L2.Tile) -> Int, List<L2.Tile>) -> Unit>>(
                "Classic" to { s, t -> CpuRenderer.drawWith(s, t, c, L2.REF, v.lat, v.lon, lut, ai, true) },
                "Smooth" to { s, t -> SmoothRenderer.drawWith(s, t, c, L2.REF, v.lat, v.lon, lut, ai, true) })) {
            // fresh layouts each time: also proves no band loses rows on a tile's first frame (pixels made before the bands)
            val old = L2.layout(v.lat, v.lon); val new = L2.layout(v.lat, v.lon)
            drawWith(Bands::legacy, old); drawWith(Bands::parts, new)
            for (i in old.indices) assertArrayEquals("$name tile $i", old[i].px, new[i].px)
            assertTrue(new[4].px.count { it != 0 } > 10_000)
            fun time(s: (Int, L2.Tile) -> Int): Long = (0 until 5).map { val t = L2.layout(v.lat, v.lon); val t0 = System.nanoTime(); runBlocking(kotlinx.coroutines.Dispatchers.Default) { drawWith(s, t) }; System.nanoTime() - t0 }.sorted()[2] / 1_000_000
            time(Bands::parts)   // warm
            val tOld = time(Bands::legacy); val tNew = time(Bands::parts)
            println("render bands, $name full layout KTLX REF (JVM, ${Bands.CORES} cores, median of 5): 4-band ${tOld} ms → ${Bands.parts(4, lay[4])}-band ${tNew} ms")
        }
    }

    // ---------------------------------------------------------------- recent data rate
    @Test fun recentRateIsTheSteadyStateNotTheColdStart() {
        var now = 0L; val m = Diag.Meter { now }; m.start(0)
        assertNull(m.recentMbPerHour()); m.sample(0)
        now += 60_000; m.sample(15_000_000)   // cold start: 15 MB of loop backfill in the first minute
        for (k in 1..20) { now += 60_000; m.sample(15_000_000L + k * 500_000L) }   // then 0.5 MB/min = 30 MB/h
        val all = m.mbPerHour(15_000_000L + 20 * 500_000L)!!.second
        val recent = m.recentMbPerHour()!!
        println("session average ${"%.0f".format(all)} MB/h vs last 15 min ${"%.0f".format(recent)} MB/h")
        assertEquals(30.0, recent, 0.5); assertTrue(all > 60.0)
        assertTrue(Diag.dataLine(1.0 to 60.0, 30.0).endsWith("last 15 min: 30.0 MB/h (steady state; the session figure includes the loop's cold start)"))
        assertEquals(Diag.dataLine(1.0 to 60.0), Diag.dataLine(1.0 to 60.0, null))
    }
}

/** v0.7.0 shared fakes (V070Test, V070AndroidTest): an HRRR bucket serving chosen forecast hours, and synthetic volumes. */
internal object V070Fakes {
    val RUN = java.time.Instant.parse("2026-11-12T12:00:00Z").toEpochMilli()
    /** HRRR bucket fake serving forecast hours [hours] of the 12z run (the f01 messages for each), with or without GUST. */
    open class Hrrr(val hours: Set<Int>, gust: Boolean, run: Long) : RangeSource {
        val parts = (listOf("UGRD" to "10 m above ground" to "hrrr-20261112-12z-f01-UGRD10m.grib2", "VGRD" to "10 m above ground" to "hrrr-20261112-12z-f01-VGRD10m.grib2") +
            (if (gust) listOf("GUST" to "surface" to "hrrr-20261112-12z-f01-GUSTsfc.grib2") else emptyList())).map { it.first to Fix.file("grib/${it.second}").readBytes() }
        val body = parts.fold(ByteArray(0)) { a, p -> a + p.second }
        val idx = run { var off = 0L; parts.mapIndexed { i, (vl, b) -> "${i + 1}:$off:d=2026111212:${vl.first}:${vl.second}:1 hour fcst:".also { off += b.size } }.joinToString("\n") + "\n" }
        val urls = hours.associateBy { NoaaModels.url(NoaaModels.Model.HRRR, run, it) }
        val asked = ArrayList<String>()
        override suspend fun text(url: String): String { asked += url; if (url.endsWith(".idx") && url.removeSuffix(".idx") in urls) return idx; throw HttpError(404) }
        override suspend fun range(url: String, from: Long, to: Long?): ByteArray { asked += "$url $from-$to"; require(url in urls)
            return body.copyOfRange(from.toInt(), ((to ?: (body.size - 1L)) + 1).toInt()) }
    }
    const val LAT0 = 35.0; const val LON0 = -97.0
    val ELS = listOf(0.5f, 0.9f, 1.3f, 1.8f, 2.4f, 3.1f, 4.0f, 5.1f, 6.4f, 8.0f, 10.0f, 12.5f, 15.6f, 19.5f)
    fun east(km: Double) = LON0 + km / (L2.KM_LAT * cos(Math.toRadians(LAT0)))
    /** Synthetic volume: [value] (ground km east, km north, height km) → dBZ or null, sampled at every gate. */
    fun volume(value: (Double, Double, Double) -> Float?): Volume {
        val v = Volume(); v.lat = LAT0; v.lon = LON0; v.icao = "KSYN"; val ng = 1_000; val gs = 250
        for ((k, el) in ELS.withIndex()) {
            val c = Cut(k + 1); c.complete = true; c.kept = true; c.momentNames += L2.MOMENTS[L2.REF]; c.maxGates[L2.REF] = ng; c.addEl(el)
            for (ri in 0 until 360) { val az = ri.toDouble(); val sa = sin(Math.toRadians(az)); val ca = cos(Math.toRadians(az))
                val d8 = ByteArray(ng) { g -> val r = g * gs.toDouble(); val s = L2.Geo.ground(r, el.toDouble()) / 1000; val z = L2.Geo.height(r, el.toDouble()) / 1000
                    val d = value(s * sa, s * ca, z); if (d == null) 0 else (d * 2f + 66f).toInt().coerceIn(2, 255).toByte() }
                val moms = arrayOfNulls<Moment>(L2.MOMENTS.size); moms[L2.REF] = Moment(ng, 0, gs, 2f, 66f, d8, null)
                c.radials += Radial(az.toFloat(), 2, 0L, 0, 28f, moms) }
            v.cuts[k + 1] = c
        }
        return v
    }
    /** A storm 60 km east of the radar: 30 dBZ within 8 km up to 12 km, a 55 dBZ core within 3 km up to 8 km; a second
     *  storm 150 km north that must stay out of the scene. */
    fun storm() = volume { x, y, z ->
        val d = hypot(x - 60.0, y); val d2 = hypot(x, y - 150.0)
        when { d < 3 && z < 8 -> 55f; d < 8 && z < 12 -> 30f; d2 < 8 && z < 10 -> 45f; else -> null } }

}
