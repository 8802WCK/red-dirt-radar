package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** 0.8.1-beta: fixes from Claude r1 + Gemini r1 of 0.8.0 (JVM). Each test names its finding. */
class V081bTest {
    private val yLat = 35.5067; private val yLon = -97.7625
    private val t0 = 1_780_000_000_000L
    private val kmLon = 1 / (111.32 * Math.cos(Math.toRadians(yLat)))
    private fun cell(id: String, kmWestAt0: Double, dbz: Int = 55) = StormTimer.Cell(id, (0..3).map { k -> yLat to yLon - (kmWestAt0 - 15.0 * k) * kmLon }, dbz)

    // ---------- storm timer (Claude H1/H2, Gemini H1/H2)
    @Test fun h1_aPlaceOutOfTheTracksRadarRangeIsUnknown() {
        val kama = Triple("KAMA", 35.2333, -101.7092)
        val v = StormTimer.verdict("Home (Yukon)", yLat, yLon, emptyList(), t0, t0, kama)
        assertEquals(StormTimer.Kind.UNKNOWN, v.kind)
        assertTrue(v.text, v.text.startsWith("Storm timer for Home (Yukon): unknown (tracks are for KAMA, ") && v.text.endsWith(" mi away)"))
        val ktlx = Triple("KTLX", 35.3331, -97.2778)
        assertEquals("in range: the 0.8.0 answer", StormTimer.Kind.NONE, StormTimer.verdict("Yukon", yLat, yLon, emptyList(), t0, t0, ktlx).kind)
    }
    @Test fun h2_aPassedCellIsNotNowAndDoesNotHideAnIncomingOne() {
        // Claude's case: 3 km west at the volume time, moving east 1 km/min, product 15 min old → now 12 km east
        val passed = cell("P1", 3.0)
        val alone = StormTimer.verdict("Yukon", yLat, yLon, listOf(passed), t0 - 15 * 60_000L, t0)
        assertNotEquals(alone.text, StormTimer.Kind.ETA, alone.kind)
        // Gemini's case: the passed cell must not hide one ~10 min out (25 km west at the volume time, 15 min old → 10 km now)
        val v = StormTimer.verdict("Yukon", yLat, yLon, listOf(passed, cell("B2", 25.0)), t0 - 15 * 60_000L, t0)
        assertEquals("B2", v.cellId); assertEquals(4, v.minutes)
        assertTrue("absolute ETA kept for the widget", kotlin.math.abs(v.etaMs!! - (t0 + 4 * 60_000L)) <= 30_000L)
    }
    @Test fun h2_theHorizonIsCountedFromNow() {
        val north = StormTimer.Cell("D1", cell("x", 30.0).path.map { (la, lo) -> la + 20 / 110.57 to lo }, 60)
        assertEquals("No tracked storm headed for Yukon in the next ~35 min", StormTimer.verdict("Yukon", yLat, yLon, listOf(north), t0 - 10 * 60_000L, t0).text)
    }

    // ---------- B1 (Claude M6 / Gemini D1)
    @Test fun b1_zoomHoldFromTownZoomAndLightOnItsOwn() {
        assertEquals("zoom 8, no Light: the chosen speed", 300L, Logic.Loop.holdFor(300L, 8.0, false))
        assertEquals("zoom 9: ×1.25", 375L, Logic.Loop.holdFor(300L, 9.0, false))
        assertEquals("Light alone: ×1.5", 450L, Logic.Loop.holdFor(300L, 5.0, true))
        assertEquals("both stack", 562L, Logic.Loop.holdFor(300L, 10.0, true))
    }

    // ---------- C4 place tap (Claude M8)
    @Test fun m8_aPlaceTapSwitchesRadarOnlyFarAwayAndNeverInAutoMode() {
        val ktlx = Site("KTLX", "OK", 35.3331, -97.2778, "Oklahoma City"); val kfdr = Site("KFDR", "OK", 34.3622, -98.9764, "Frederick")
        val okc = AlertWatch.Place("p1", "OKC", 35.4676, -97.5164); val altus = AlertWatch.Place("p2", "Altus", 34.638, -99.334)
        assertNull("26 km away: keep KTLX", MyPlace.switchTo(okc, ktlx, ktlx, false))
        assertEquals("~230 km: switch", kfdr, MyPlace.switchTo(altus, ktlx, kfdr, false))
        assertNull("auto site mode decides", MyPlace.switchTo(altus, ktlx, kfdr, true))
        val lawton = AlertWatch.Place("p3", "Lawton", 34.6087, -98.3903)
        assertNull("Lawton ~130 km: KFDR is nearer but KTLX still covers it (<=150 km)", MyPlace.switchTo(lawton, ktlx, kfdr, false))
    }

    // ---------- names (Claude Low), last-known fix (Claude D3)
    @Test fun nextNameSeesHomeYukonAsHome() {
        assertEquals("Work", AlertWatch.nextName(AlertWatch.DEFAULT_PLACES))
    }
    @Test fun lastKnownFixIsSixHoursAndNamesItsAge() {
        val now = t0; val fix = AlertWatch.GeoFix(35.5, -97.7, now - 3 * 3_600_000L)
        assertEquals(listOf("Last known location (3 h ago)"), AlertWatch.pollPoints(null, fix, emptyList(), now).map { it.name })
        assertEquals(listOf("Last known location (40 min ago)"), AlertWatch.pollPoints(null, fix.copy(at = now - 40 * 60_000L), emptyList(), now).map { it.name })
        assertTrue("7 h old: not used", AlertWatch.pollPoints(null, fix.copy(at = now - 7 * 3_600_000L), emptyList(), now).isEmpty())
    }
    @Test fun m4_aPartialNwsFailureIsInTheNote() {
        assertEquals("asked NWS for My location, Home (Yukon); failed for Home (Yukon)", AlertWatch.tryNote(listOf("My location", "Home (Yukon)"), listOf("Home (Yukon)")))
        assertNull("all answered", AlertWatch.tryNote(listOf("A"), emptyList()))
    }

    // ---------- L2Live (Claude H4 regression, prevPending, badVols, first-chunk stamp)
    private val fmt = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC)
    private val now = Instant.parse("2026-12-04T19:50:00Z").toEpochMilli()
    private val cadence = 300_000L
    private fun feed(): Pair<V036Test.FakeBuckets, List<String>> {
        val fb = V036Test.FakeBuckets("KTLX"); val names = ArrayList<String>()
        for (i in 0..7) {
            val st = now - 60_000L - i * cadence; val name = fmt.format(Instant.ofEpochMilli(st)); names += name
            val cuts = Synth.nexradCuts(st, 240_000L)
            val recs = Synth.records("KTLX", cuts, vcp = if (i <= 1) cuts.map { it.el } else null)
            if (i <= 1) { val ch = Synth.chunks("KTLX", st, recs); fb.vols[500 - i] = name to ch; fb.avail[500 - i] = ch.size }
            else fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
        }
        return fb to names
    }
    /** Claude H4 (NOT REAL as stated): real flipped bzip2 bytes through the real fetch + L2.Parser path (no feedHook). */
    @Test fun h4_realFlippedBzip2BytesDoNotAbortTheBackfill() = runBlocking {
        val (fb, names) = feed()
        val key = fb.archiveKey(names[3]); val good = fb.archive.getValue(key); val bad = good.copyOf()
        var flipped = 0; var o = 24
        while (o + 4 < bad.size) { val n = kotlin.math.abs(java.nio.ByteBuffer.wrap(good, o, 4).int); val at = o + 4 + 20 + (n - 20) / 2
            if (n > 40 && at < bad.size) { bad[at] = (bad[at].toInt() xor 0x5A).toByte(); flipped++ }; o += 4 + n }
        var ioErr = 0; o = 24
        while (o + 4 < bad.size) { val n = kotlin.math.abs(java.nio.ByteBuffer.wrap(bad, o, 4).int)
            if (n > 40 && o + 4 + n <= bad.size) runCatching { org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(java.io.ByteArrayInputStream(bad, o + 4, n)).readBytes() }.onFailure { if (it is java.io.IOException) ioErr++ }
            o += 4 + n }
        assertTrue("flipped $flipped records; commons-compress throws IOException on $ioErr", flipped >= 3 && ioErr >= 1)
        fb.archive[key] = bad
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        lv.step(); lv.pullPrev()
        lv.backfill(4, spanMs = 4 * cadence); lv.backfill(4, spanMs = 4 * cadence)
        assertEquals("the pass completes and the loop fills", 4, lv.hist.size)
    }
    /** Claude Low vs Gemini H3 ruling + fix: an archive 503 aborts the pass after the beside-pull was planned. */
    @Test fun prevPendingIsKeptWhenThePassAbortsAndTheNextStepPullsPrevAnyway() = runBlocking {
        val (fb, names) = feed(); val badKey = fb.archiveKey(names[2])
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, { u, a, b -> if (u.endsWith(badKey)) throw HttpError(503) else fb.range(u, a, b) }, clock = { now })
        lv.step(); assertTrue(lv.prevPending)
        assertTrue(runCatching { lv.backfill(4, spanMs = 4 * cadence) }.exceptionOrNull() is HttpError)
        if (lv.prev == null) assertTrue("0.8.1: the flag is put back so the app's after-backfill pullPrev retries now", lv.prevPending)
        lv.step(); assertNotNull("Claude's point: the next step pulls prev (Gemini's 'until rollover' is not so)", lv.prev)
    }
    @Test fun prevPendingIsKeptWhenThePlanFails() = runBlocking {
        val (fb, _) = feed(); var failList = false
        val text: suspend (String) -> String = { u -> if (failList && "prefix=KTLX/499/" in u) throw java.io.IOException("listing down") else fb.text(u) }
        val lv = L2Live("KTLX", 0.5f, fb.fetch, text, fb.range, clock = { now })
        lv.step(); assertTrue(lv.prevPending); failList = true
        runCatching { lv.backfill(4, spanMs = 4 * cadence) }
        assertTrue("plan failed: still pending: ${lv.log.view(30).joinToString("\n")}", lv.prevPending)
    }
    @Test fun l2_aCancelledPrevPlanKeepsPrevPending() = runBlocking {   // 0.8.2 (Gemini r2 L2)
        val (fb, _) = feed(); var cancelList = false
        val text: suspend (String) -> String = { u -> if (cancelList && "prefix=KTLX/499/" in u) throw kotlinx.coroutines.CancellationException("cancelled") else fb.text(u) }
        val lv = L2Live("KTLX", 0.5f, fb.fetch, text, fb.range, clock = { now })
        lv.step(); assertTrue(lv.prevPending); cancelList = true
        runCatching { lv.backfill(4, spanMs = 4 * cadence) }
        assertTrue("plan cancelled: still pending: ${lv.log.view(30).joinToString("\n")}", lv.prevPending)
    }
    @Test fun badVolumesAreForgottenOnANewLoad() = runBlocking {
        val (fb, names) = feed()
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now }).apply {
            feedHook = { st, _ -> if (kotlin.math.abs(L2Live.startMs(st)!! - L2Live.startMs(names[3])!!) < 10_000L) throw IllegalStateException("bad") } }
        lv.step(); lv.pullPrev(); lv.backfill(4, spanMs = 4 * cadence)
        assertEquals(1, lv.badCount())
        assertFalse("its bytes were not joined into history first", lv.log.view(500).any { "backfill ${names[3]}:" in it && "kB from archive" in it })
        lv.beginLoad(); assertEquals("a new load starts clean", 0, lv.badCount())
    }
    @Test fun theFirstChunkIsStampedBeforeItsDecode() = runBlocking {
        val (fb, _) = feed(); fb.avail[500] = 1
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        lv.beginLoad(); lv.step()
        assertTrue("stamped", lv.firstChunkAt > 0L)
        assertEquals("decode total at the stamp excludes the first chunk's own decode", 0L, lv.firstChunkParseNs)
        assertTrue(lv.pullParseNs.get() > 0L)
    }
}
