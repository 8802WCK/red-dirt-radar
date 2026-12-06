package com.william.radar.nativeapp

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** 0.8.0-beta A (speed items from the 0.7.15 phone log) and B2 (bad-file backoff). */
class V080bSpeedTest {
    private val fmt = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC)
    private val now = Instant.parse("2026-12-04T19:50:00Z").toEpochMilli()
    private val cadence = 300_000L
    private fun nr(a: String, b: String) = kotlin.math.abs(L2Live.startMs(a)!! - L2Live.startMs(b)!!) < 10_000L
    /** Newest two volumes as live chunks (500 = cur, 499 = prev), [arch] older ones in the archive (499 also archived when [prevArchived]). */
    private fun feed(arch: Int, prevArchived: Boolean = false): Pair<V036Test.FakeBuckets, List<String>> {
        val fb = V036Test.FakeBuckets("KTLX"); val names = ArrayList<String>()
        for (i in 0..arch + 1) {
            val st = now - 60_000L - i * cadence; val name = fmt.format(Instant.ofEpochMilli(st)); names += name
            val cuts = Synth.nexradCuts(st, 240_000L)
            val recs = Synth.records("KTLX", cuts, vcp = if (i <= 1) cuts.map { it.el } else null)
            if (i <= 1) { val ch = Synth.chunks("KTLX", st, recs); fb.vols[500 - i] = name to ch; fb.avail[500 - i] = ch.size }
            if (i >= 2 || (i == 1 && prevArchived)) fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
        }
        return fb to names
    }

    // ---------- A1: the previous volume is pulled beside the backfill, not before it
    @Test fun firstPollPrevIsPulledBesideTheArchiveWorkers() = runBlocking {
        val (fb, names) = feed(6, prevArchived = true)
        val inFlight = AtomicInteger(0); val overlap = AtomicBoolean(false)
        val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b -> inFlight.incrementAndGet(); try { delay(120); fb.range(u, a, b) } finally { inFlight.decrementAndGet() } }
        val fetch: suspend (String) -> ByteArray = { u -> if ("/499/" in u) { if (inFlight.get() > 0) overlap.set(true); delay(30) }; fb.fetch(u) }
        val lv = L2Live("KTLX", 0.5f, fetch, fb.text, range, clock = { now })
        lv.step()
        assertTrue("first poll holds prev back", lv.prevPending); assertNull(lv.prev)
        lv.backfill(5, spanMs = 5 * cadence)
        assertEquals("prev = volume 499 after the pass", 499, lv.prev?.num)
        assertEquals(1, lv.prevBeside); assertFalse(lv.prevPending)
        assertTrue("a prev chunk GET ran while an archive Range was in flight", overlap.get())
        assertTrue("⏱ line says beside", lv.log.view(500).any { "⏱ prev pulled" in it && "beside the backfill" in it })
        assertFalse("the archive copy of the prev volume is not fetched", fb.archiveFetched.any { names[1] in it })
        assertEquals("no slack volume while prev is being pulled: count history volumes", 5, lv.hist.size)
    }
    @Test fun aFailedBesidePullLeavesPrevPendingForTheAppsRetry() = runBlocking {
        val (fb, _) = feed(4)
        val fetch: suspend (String) -> ByteArray = { u -> if ("/499/" in u) throw java.io.IOException("drop") else fb.fetch(u) }
        val lv = L2Live("KTLX", 0.5f, fetch, fb.text, fb.range, clock = { now })
        lv.step(); assertTrue(lv.prevPending)
        lv.backfill(3, spanMs = 3 * cadence)
        assertNull(lv.prev); assertTrue("pending again", lv.prevPending)
        assertTrue(lv.log.view(500).any { "beside the backfill failed" in it })
    }

    /** Checklist 28: the beside pull's GET blocks without being cancellable (Thread.sleep); the pass waits for it and
     *  takes prev at the end (takePrev(true)), the archive volumes still all land. */
    @Test fun aBlockingNonCancellablePrevFetchStillLandsAfterThePass() = runBlocking {
        val (fb, _) = feed(5)
        val fetch: suspend (String) -> ByteArray = { u -> if ("/499/" in u) Thread.sleep(150); fb.fetch(u) }
        val lv = L2Live("KTLX", 0.5f, fetch, fb.text, fb.range, clock = { now })
        lv.step(); assertTrue(lv.prevPending)
        lv.backfill(4, spanMs = 4 * cadence)
        assertEquals(499, lv.prev?.num); assertEquals(1, lv.prevBeside); assertEquals(4, lv.hist.size)
    }

    // ---------- A2: sub-timings between the first chunk and the first live frame
    @Test fun pullCountersAndFirstChunkTimeAreRecorded() = runBlocking {
        val (fb, _) = feed(2)
        var t = now
        val fetch: suspend (String) -> ByteArray = { u -> Thread.sleep(3); t += 100; fb.fetch(u) }
        val lv = L2Live("KTLX", 0.5f, fetch, fb.text, fb.range, clock = { t })
        lv.beginLoad(); assertEquals(0L, lv.firstChunkAt)
        lv.step()
        assertTrue("first chunk time set", lv.firstChunkAt > now)
        assertTrue("GET time counted: ${lv.pullNetNs.get()}", lv.pullNetNs.get() >= 3_000_000L)
        assertTrue("decode time counted", lv.pullParseNs.get() > 0L)
        lv.beginLoad(); assertEquals("a new load starts over", 0L, lv.firstChunkAt)
    }
    @Test fun firstFramePartsLine() {
        assertEquals("⏱ first frame parts: fetch rest 2173 ms (GETs 1900 ms, decode 410 ms) · render 380 ms (mask 95 ms)",
            Logic.firstFrameParts(2173, 1900, 410, 94.6, 380))
        assertEquals("⏱ first frame parts: fetch rest n/a (GETs 0 ms, decode 0 ms) · render 12 ms (mask 0 ms)", Logic.firstFrameParts(null, 0, 0, 0.0, 12))
    }

    // ---------- A3: the poll stamp shows the day of an old poll
    @Test fun pollStampNamesAnotherDay() {
        val at = Instant.parse("2026-12-03T22:55:00Z").toEpochMilli()      // Dec 3, 4:55 PM CT
        val rep = Instant.parse("2026-12-04T19:50:00Z").toEpochMilli()     // Dec 4, 1:50 PM CT
        assertEquals("Dec 3 4:55 PM CT (20 h ago)", Logic.pollStamp(at, rep))
        assertEquals("4:55 PM CT", Logic.pollStamp(at, at + 60_000L))
        assertEquals("Dec 4 1:52 PM CT (in the future)", Logic.pollStamp(rep + 120_000L, rep))
        assertEquals("never", Logic.pollStamp(0L, rep))
        assertEquals("1:45 PM CT", Logic.pollStamp(rep - 5 * 60_000L, rep))
    }
    @Test fun backgroundPollChecksTheLastKnownFixWhenNoFreshOne() {
        val fix = AlertWatch.GeoFix(35.5, -97.7, now - 3 * 3_600_000L)
        val p = AlertWatch.pollPoints(null, fix, emptyList(), now)
        assertEquals(listOf("Last known location (3 h ago)"), p.map { it.name })   // 0.8.1: age in the name
        assertTrue("a 7-h-old fix is not used (0.8.1: 6 h; 0.8.0 asserted 25 h)", AlertWatch.pollPoints(null, fix.copy(at = now - 7 * 3_600_000L), emptyList(), now).isEmpty())
        assertEquals("a fresh fix wins", listOf("My location"), AlertWatch.pollPoints(35.4 to -97.6, fix, emptyList(), now).map { it.name })
        val pl = AlertWatch.DEFAULT_PLACES
        assertEquals(listOf("Home (Yukon)", "OKC"), AlertWatch.pollPoints(null, null, pl, now).map { it.name })
    }

    // ---------- B2: a volume that will not decode is skipped for a while; the pass goes on
    @Test fun aBadArchiveFileIsBackedOffAndTheLoopStillFills() = runBlocking {
        val (fb, names) = feed(7)
        var t = now
        val bad = names[3]; val badFeeds = AtomicInteger(0)
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { t }).apply {
            feedHook = { st, _ -> if (nr(st, bad)) { badFeeds.incrementAndGet(); throw IllegalStateException("simulated corrupt volume") } }
        }
        lv.step(); lv.pullPrev()
        lv.backfill(4, spanMs = 4 * cadence)                     // 0.7.15: threw here, every poll
        assertTrue("bad file logged: ${lv.log.view(60).joinToString("\n")}", lv.log.view(500).any { "backfill $bad: bad file" in it && "skipped for 120 s" in it })
        assertTrue(lv.badSkipped(bad)); assertTrue("not in history", lv.hist.keys.none { nr(it, bad) })
        val fed = badFeeds.get(); assertTrue(fed >= 1)
        lv.backfill(4, spanMs = 4 * cadence)
        assertEquals("not fetched again while backed off", fed, badFeeds.get())
        assertEquals("an older volume fills its place: 4 in history", 4, lv.hist.size)
        t += 121_000L
        lv.backfill(4, spanMs = 4 * cadence)
        assertTrue("tried again after the wait", badFeeds.get() > fed)
        assertTrue("the wait doubles", lv.log.view(500).any { "backfill $bad: bad file" in it && "skipped for 240 s" in it })
    }
    @Test fun aNetworkErrorStillEndsThePass() = runBlocking {
        val (fb, names) = feed(4)
        val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b -> if (names[3] in u) throw java.io.IOException("reset") else fb.range(u, a, b) }
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, range, clock = { now })
        lv.step(); lv.pullPrev()
        val e = runCatching { lv.backfill(3, spanMs = 3 * cadence) }.exceptionOrNull()
        assertTrue("IOException rethrown: $e", e is java.io.IOException); assertFalse(lv.badSkipped(names[3]))
    }
}
