package com.william.radar.nativeapp

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

/** v0.4.5 items 3 + 4: the .idx inventory, byte-range fetcher, NOAA file names and the network budget (P0-9 / W-1 / W-4).
 *  Every request goes through a counting fake source, so "zero calls" is counted, not assumed. */
class V045NetTest {
    private val hrrrIdx by lazy { Fix.file("grib/hrrr.t12z.wrfsfcf01.grib2.idx").readText() }
    private val gfsIdx by lazy { Fix.file("grib/gfs.t12z.pgrb2.0p25.f003.idx").readText() }

    /** Serves a fake GRIB "file" whose messages sit at the offsets of a real .idx; counts every call. */
    class FakeSource(private val idx: Map<String, String>, private val files: Map<String, ByteArray>, val fail404: Set<String> = emptySet(),
                     val failIo: Int = 0) : RangeSource {
        val calls = ArrayList<String>(); private var ioLeft = failIo
        override suspend fun text(url: String): String { calls += "idx $url"
            if (url in fail404) throw HttpError(404); if (ioLeft > 0) { ioLeft--; throw java.io.IOException("net down") }
            return idx[url] ?: throw HttpError(404) }
        override suspend fun range(url: String, from: Long, to: Long?): ByteArray { calls += "range $url $from-${to ?: ""}"
            val f = files[url] ?: throw HttpError(404); return f.copyOfRange(from.toInt(), ((to ?: (f.size - 1L)) + 1).toInt()) }
    }
    /** A byte "file" with a minimal GRIB-shaped message ("GRIB" … "7777") at each offset of [entries]. */
    private fun fakeFile(entries: List<GribIdx.Entry>, size: Int): ByteArray {
        val b = ByteArray(size)
        for (e in entries.distinctBy { it.offset }) { val s = e.offset.toInt(); val t = (e.end ?: size.toLong()).toInt()
            "GRIB".toByteArray().copyInto(b, s); "7777".toByteArray().copyInto(b, t - 4) }
        return b
    }
    private fun compact(idx: String, scale: Long): String = idx.lines().filter { it.isNotBlank() }.joinToString("\n") { l ->
        val p = l.split(':').toMutableList(); p[1] = (p[1].toLong() / scale).toString(); p.joinToString(":") }

    // ------------------------------------------------------------------ .idx
    @Test fun parsesRealHrrrAndGfsInventories() {
        val h = GribIdx.parse(hrrrIdx); val g = GribIdx.parse(gfsIdx)
        assertEquals(170, h.size); assertEquals(743, g.size)
        val u = h.single { it.variable == "UGRD" && it.level == "10 m above ground" }
        assertEquals("77", u.msg); assertEquals(51109507L, u.offset); assertEquals("ends where VGRD 10 m starts", 53491122L, u.end)
        assertEquals("2026111212", u.run); assertEquals("1 hour fcst", u.forecast)
        assertNull("last message reads to the end", h.last().end)
        assertTrue("offsets ascend", h.zipWithNext().all { (a, b) -> b.offset >= a.offset })
        val prmsl = g.first(); assertEquals("PRMSL", prmsl.variable); assertEquals(0L, prmsl.offset); assertEquals(986490L, prmsl.end)
        // the fixture files are exactly these ranges
        assertEquals(Fix.file("grib/hrrr-20261112-12z-f01-UGRD10m.grib2").length(), u.end!! - u.offset)
        assertEquals(Fix.file("grib/gfs-20261112-12z-f003-PRMSL.grib2").length(), prmsl.end!! - prmsl.offset)
    }

    @Test fun subMessagesShareTheirRangeAndBadLinesAreSkipped() {
        val txt = "1:0:d=2026111312:REFC:entire atmosphere:anl:\n2.1:100:d=2026111312:UGRD:10 m above ground:anl:\n2.2:100:d=2026111312:VGRD:10 m above ground:anl:\n" +
            "garbage line\n3:x:d=2026111312:TMP:2 m above ground:anl:\n4:250:d=2026111312:TMP:2 m above ground:anl:\n"
        val e = GribIdx.parse(txt)
        assertEquals(listOf("1", "2.1", "2.2", "4"), e.map { it.msg })
        assertEquals(250L, e[1].end); assertEquals(250L, e[2].end)
        val sel = GribIdx.select(e, listOf(GribIdx.Want("UGRD", "10 m above ground"), GribIdx.Want("VGRD", "10 m above ground"), GribIdx.Want("CAPE", "surface")))
        assertEquals(2, sel.size)
        assertEquals("one range for a shared message", listOf(GribIdx.Span(100, 249, listOf(e[1]))), GribIdx.spans(sel.values))
    }

    @Test fun spansMergeOnlyAdjacentOrWithinGap() {
        val e = GribIdx.parse(hrrrIdx)
        val want = listOf("UGRD" to "10 m above ground", "VGRD" to "10 m above ground", "TMP" to "2 m above ground").map { GribIdx.Want(it.first, it.second) }
        val sel = GribIdx.select(e, want).values
        val tight = GribIdx.spans(sel)
        assertEquals("TMP 2 m apart; UGRD+VGRD adjacent → one range", 2, tight.size)
        assertEquals(GribIdx.Span(43221569, 44466044, listOf(e.single { it.msg == "71" })), tight[0])
        assertEquals(51109507L, tight[1].from); assertEquals(55872736L, tight[1].to); assertEquals(2, tight[1].entries.size)
        assertEquals("a 7 MB gap allowance merges all three", 1, GribIdx.spans(sel, maxGap = 7_000_000).size)
        val last = e.last(); val open = GribIdx.spans(listOf(last)).single()
        assertNull("last message: open-ended range", open.to)
    }

    // ------------------------------------------------------------------ fetcher
    @Test fun fetcherGetsExactlyTheWantedMessages() = runBlocking {
        val url = "https://x/hrrr.t12z.wrfsfcf01.grib2"
        val idx = compact(hrrrIdx, 1000)   // same structure, 1/1000 the bytes
        val e = GribIdx.parse(idx); val size = (e.last().offset + 5_000).toInt(); val file = fakeFile(e, size)
        val src = FakeSource(mapOf("$url.idx" to idx), mapOf(url to file))
        val f = IdxFetcher(src, NetBudget(clock = { 0L }, enabled = { true }))
        val want = listOf(GribIdx.Want("UGRD", "10 m above ground"), GribIdx.Want("VGRD", "10 m above ground"), GribIdx.Want("NOPE", "surface"))
        val r = f.fetch(url, want)
        assertEquals("idx + one merged range", listOf("idx $url.idx", "range $url 51109-55871"), src.calls)
        assertEquals(want.take(2).toSet(), r.fields.keys); assertEquals(listOf(want[2]), r.missing); assertEquals("2026111212", r.run)
        val u = e.single { it.msg == "77" }
        assertArrayEquals(file.copyOfRange(u.offset.toInt(), u.end!!.toInt()), r.fields[want[0]])
        // the last message (open range) is fetched to the end of the object
        val src2 = FakeSource(mapOf("$url.idx" to idx), mapOf(url to file))
        val lastE = e.last(); val r2 = IdxFetcher(src2, NetBudget(clock = { 0L }, enabled = { true })).fetch(url, listOf(GribIdx.Want(lastE.variable, lastE.level)))
        assertEquals("range $url ${lastE.offset}-", src2.calls.last()); assertEquals(size - lastE.offset.toInt(), r2.fields.values.single().size)
    }

    @Test fun fetcherRejectsWrongBytes() {
        val url = "https://x/f"; val idx = "1:0:d=2026111312:UGRD:10 m above ground:anl:\n2:100:d=2026111312:VGRD:10 m above ground:anl:\n"
        val bad = ByteArray(200)   // no GRIB header
        val f = IdxFetcher(FakeSource(mapOf("$url.idx" to idx), mapOf(url to bad)), NetBudget(clock = { 0L }, enabled = { true }))
        assertThrows(Grib2.Malformed::class.java) { runBlocking { f.fetch(url, listOf(GribIdx.Want("UGRD", "10 m above ground"))) } }
        val f2 = IdxFetcher(FakeSource(mapOf("$url.idx" to "<html>not an inventory</html>"), mapOf()), NetBudget(clock = { 0L }, enabled = { true }))
        assertThrows(Grib2.Malformed::class.java) { runBlocking { f2.fetch(url, listOf(GribIdx.Want("UGRD", "10 m above ground"))) } }
    }

    @Test fun offMeansZeroRequests() = runBlocking {
        val src = FakeSource(mapOf(), mapOf())
        val b = NetBudget(clock = { 0L }, enabled = { false })
        val f = IdxFetcher(src, b)
        repeat(5) { assertThrows(NetBudget.Denied.Off::class.java) { runBlocking { f.fetch("https://x/f", listOf(GribIdx.Want("UGRD", "10 m above ground"))) } } }
        assertThrows(NetBudget.Denied.Off::class.java) { runBlocking { f.fetchLatest(NoaaModels.Model.HRRR, 1, listOf(GribIdx.Want("UGRD", "10 m above ground")), 0L) } }
        assertEquals("forecast off: not one call", 0, src.calls.size); assertEquals(0, b.started)
    }

    @Test fun latestRunFallsBackWhenNewestIsNotPublished() = runBlocking {
        val now = Instant.parse("2026-11-13T16:20:00Z").toEpochMilli()
        val runs = NoaaModels.runsToTry(NoaaModels.Model.HRRR, now)
        assertEquals(listOf(Instant.parse("2026-11-13T15:00:00Z").toEpochMilli(), Instant.parse("2026-11-13T14:00:00Z").toEpochMilli()), runs)
        val newest = NoaaModels.url(NoaaModels.Model.HRRR, runs[0], 2); val prev = NoaaModels.url(NoaaModels.Model.HRRR, runs[1], 2)
        val idx = "1:0:d=2026111314:UGRD:10 m above ground:2 hour fcst:\n2:50:d=2026111314:VGRD:10 m above ground:2 hour fcst:\n"
        val file = ByteArray(100).also { "GRIB".toByteArray().copyInto(it, 0); "7777".toByteArray().copyInto(it, 46); "GRIB".toByteArray().copyInto(it, 50) }
        val src = FakeSource(mapOf("$prev.idx" to idx), mapOf(prev to file), fail404 = setOf("$newest.idx"))
        val (run, fallback, r) = IdxFetcher(src, NetBudget(clock = { now }, enabled = { true })).fetchLatest(NoaaModels.Model.HRRR, 2, listOf(GribIdx.Want("UGRD", "10 m above ground")), now)
        assertEquals(runs[1], run); assertTrue("labelled as the previous run", fallback); assertEquals(1, r.fields.size)
        assertEquals(listOf("idx $newest.idx", "idx $prev.idx", "range $prev 0-49"), src.calls)
        // both runs missing → the 404 surfaces (no endless retry)
        val none = FakeSource(mapOf(), mapOf())
        val e = assertThrows(HttpError::class.java) { runBlocking { IdxFetcher(none, NetBudget(clock = { now }, enabled = { true })).fetchLatest(NoaaModels.Model.HRRR, 2, listOf(GribIdx.Want("UGRD", "10 m above ground")), now) } }
        assertEquals(404, e.code); assertEquals(2, none.calls.size)
    }

    @Test fun noaaFileNames() {
        val run = Instant.parse("2026-11-12T12:00:00Z").toEpochMilli()
        assertEquals("https://noaa-hrrr-bdp-pds.s3.amazonaws.com/hrrr.20261112/conus/hrrr.t12z.wrfsfcf01.grib2", NoaaModels.url(NoaaModels.Model.HRRR, run, 1))
        assertEquals("https://noaa-gfs-bdp-pds.s3.amazonaws.com/gfs.20261112/12/atmos/gfs.t12z.pgrb2.0p25.f003", NoaaModels.url(NoaaModels.Model.GFS, run, 3))
        assertThrows(IllegalArgumentException::class.java) { NoaaModels.url(NoaaModels.Model.HRRR, run, 19) }
        // GFS: 6-hourly, ~3.5 h lag; at 15:20 UTC the 12z run is not expected yet → 06z then 00z
        val now = Instant.parse("2026-11-13T15:20:00Z").toEpochMilli()
        assertEquals(listOf("2026-11-13T06:00:00Z", "2026-11-13T00:00:00Z").map { Instant.parse(it).toEpochMilli() }, NoaaModels.runsToTry(NoaaModels.Model.GFS, now))
        // run boundaries across midnight UTC
        val early = Instant.parse("2026-11-14T00:30:00Z").toEpochMilli()
        assertEquals(Instant.parse("2026-11-13T23:00:00Z").toEpochMilli(), NoaaModels.runsToTry(NoaaModels.Model.HRRR, early).first())
    }

    // ------------------------------------------------------------------ budget
    @Test fun budgetCapsPerMinuteHourDayAndBytes() = runBlocking {
        var now = 0L; val b = NetBudget(NetBudget.Limits(perMinute = 3, perHour = 5, perDay = 7, bytesPerHour = 1_000), clock = { now }, enabled = { true })
        var calls = 0
        suspend fun go(bytes: Long = 10) = b.run(bytes, { bytes }) { calls++; bytes }
        repeat(3) { go() }
        val m = assertThrows(NetBudget.Denied.Rate::class.java) { runBlocking { go() } }
        assertEquals("retry when the oldest leaves the minute", 60_000L, m.retryAtMs); assertEquals(3, calls)
        now = 60_000; repeat(2) { go() }
        now = 120_000; assertThrows(NetBudget.Denied.Rate::class.java) { runBlocking { go() } }   // 5 per hour
        now = 3_600_000; repeat(2) { go() }; assertEquals(7, calls)
        now = 3_700_000; assertThrows("7 per day", NetBudget.Denied.Rate::class.java) { runBlocking { go() } }
        now = 86_400_000; go(); assertEquals(8, calls)
        // bytes: 980 used + ~30 more > 1000 → refused before the call; exactly 1000 would still be allowed
        now = 90_000_000; go(980)
        val by = assertThrows(NetBudget.Denied.Bytes::class.java) { runBlocking { go(30) } }
        assertEquals(90_000_000L + 3_600_000L, by.retryAtMs)
        assertEquals(980L, b.bytesLastHour())
        assertEquals("denied requests are never started", 9, b.started)
    }

    @Test fun budgetBacksOffAfterFailuresButNotAfter404() = runBlocking {
        var now = 0L; val b = NetBudget(clock = { now }, enabled = { true })
        suspend fun fail(e: Exception) = runCatching { b.run<Long>(1, { it }) { throw e } }.exceptionOrNull()
        assertTrue(fail(HttpError(404)) is HttpError); assertNull("404 = not published yet: no backoff", b.check())
        assertTrue(fail(java.io.IOException("down")) is java.io.IOException)
        assertTrue(b.check() is NetBudget.Denied.Backoff); now = 59_999; assertTrue(b.check() is NetBudget.Denied.Backoff)
        now = 60_000; assertNull(b.check())
        fail(HttpError(503)); assertEquals("second failure: 120 s", 180_000L, b.check()!!.retryAtMs)
        now = 180_000; fail(java.io.IOException()); assertEquals("third: 300 s", 480_000L, b.check()!!.retryAtMs)
        now = 480_000; fail(java.io.IOException()); assertEquals("stays at 300 s", 780_000L, b.check()!!.retryAtMs)
        now = 780_000; assertEquals(5L, b.run(5, { it }) { 5L }); assertNull("success clears the backoff", b.check())
        now = 780_001; fail(java.io.IOException()); assertEquals("after a success the ladder restarts at 60 s", 840_001L, b.check()!!.retryAtMs)
    }

    @Test fun budgetIsSingleFlightAndOffSwitchWinsMidway() = runBlocking {
        var on = true; val b = NetBudget(clock = { 0L }, enabled = { on })
        var inFlight = 0; var maxInFlight = 0
        (1..6).map { async { b.run(1, { 1L }) { inFlight++; maxInFlight = maxOf(maxInFlight, inFlight); delay(5); inFlight--; 1L } } }.awaitAll()
        assertEquals("one request at a time", 1, maxInFlight)
        on = false
        assertTrue(b.check() is NetBudget.Denied.Off)
        val before = b.started
        assertThrows(NetBudget.Denied.Off::class.java) { runBlocking { b.run(1, { 1L }) { 1L } } }
        assertEquals(before, b.started)
    }
}
