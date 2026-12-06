package com.william.radar.nativeapp

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** 0.7.15 r3: Claude r2 + Gemini r2 reviews (fixes and the optimisations asked for). */
class V0715r3Test {
    @get:Rule val tmp = TemporaryFolder()
    private val v036 = File(Fix.L2, "v036")
    private fun ms(st: String) = java.text.SimpleDateFormat("yyyyMMdd_HHmmss").apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(st)!!.time
    private fun chunks(fb: V036Test.FakeBuckets, n: Int): String {
        val d = File(v036, "chunks_KTLX_$n"); Fix.require("KTLX chunks $n", d.isDirectory)
        val fs = d.listFiles()!!.sortedBy { it.name }; val st = fs[0].name.substring(0, 15).replace('-', '_')
        fb.vols[n] = st to fs.map { it.readBytes() }; fb.avail[n] = fs.size; return st }

    // ---------- Claude #2: a same-site restart is a first poll again
    @Test fun aRestartedFeedStopsAtTheFirstGroupAgainAndRestartsItsClock() = runBlocking {
        val fb = V036Test.FakeBuckets("KTLX"); val st = chunks(fb, 40); val size = fb.vols.getValue(40).second.size
        var now = ms(st) + 240_000L; val log = Logic.EventLog()
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now }, log = log)
        lv.step(); val n1 = lv.cur!!.keys.size
        assertTrue("first poll stops at the first group: $n1 of $size", n1 in 1 until size)
        now += 50_000L; lv.beginLoad(); assertEquals("⏱ clock restarted", 0L, lv.sinceStart())
        lv.step()
        assertEquals("the poll after beginLoad stops at the first group again (r2 pulled the rest)", n1, lv.cur!!.keys.size)
        assertEquals("⏱ chunk listing logged again for the new load", 2, log.lines().count { "⏱ chunk listing" in it })
        lv.step(); assertTrue("the next poll pulls the rest", lv.cur!!.keys.size > n1)
    }

    // ---------- Claude opt 1 / Gemini A: draw before the previous volume
    @Test fun theFirstPollLeavesThePreviousVolumeForAfterTheFirstFrame() = runBlocking {
        val fb = V036Test.FakeBuckets("KTLX"); chunks(fb, 40); val st = chunks(fb, 41)
        val log = Logic.EventLog()
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { ms(st) + 240_000L }, log = log)
        lv.step()
        assertEquals(41, lv.cur!!.num)
        assertTrue("the shown tilt is on hand after the first poll", L2.sweepsNear(lv.cur!!.vol, 0.5f, L2.REF).isNotEmpty())
        assertNull("prev not pulled before the first frame", lv.prev); assertTrue(lv.prevPending)
        assertTrue("pulled after it", lv.pullPrev()); assertEquals(40, lv.prev!!.num); assertFalse(lv.prevPending)
        assertTrue("prev keeps no chunks past its stop (Claude #5)", lv.prev!!.spare.isEmpty())
        assertTrue(log.lines().any { "⏱ prev pulled" in it })
        assertFalse("nothing pending: a second call pulls nothing", lv.pullPrev())
    }

    /** Claude #5: with 4 GETs in flight to the end (shrinking window off) the prev pull fetches past its stop; those
     *  chunks are dropped, not kept on prev (it is never pulled again). */
    @Test fun chunksPastThePrevStopAreDroppedNotKept() = runBlocking {
        val fb = V036Test.FakeBuckets("KTLX"); chunks(fb, 40); val st = chunks(fb, 41)
        val log = Logic.EventLog()
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { ms(st) + 240_000L }, log = log)
        lv.oneNearEnd = false; lv.step(); assertTrue(lv.pullPrev())
        assertTrue("prev keeps nothing past its stop", lv.prev!!.spare.isEmpty())
        assertTrue("fetched past the stop and dropped: ${log.lines()}", log.lines().any { "past the stop dropped" in it })
    }
    // ---------- Claude opt 2: chunk listing after the last held key
    @Test fun theNextChunkListingAsksOnlyForKeysAfterTheLastHeld() = runBlocking {
        val fb = V036Test.FakeBuckets("KTLX"); val st = chunks(fb, 40); val size = fb.vols.getValue(40).second.size
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { ms(st) + 240_000L })
        lv.step(); val last = lv.cur!!.keys.last()
        lv.step()
        val l40 = fb.chunkListings.filter { "prefix=KTLX/40/" in it }
        assertFalse("the first listing asks for all keys", "start-after" in l40.first())
        assertTrue("the second asks after $last: $l40", l40.last().endsWith("&start-after=$last"))
        assertEquals("every chunk held, in order", (0 until size).map { fb.key(40, it) }, lv.cur!!.keys.toList())
    }

    // ---------- r3: archive day listing follows IsTruncated
    @Test fun aDayListingFollowsContinuationTokens() = runBlocking {
        val asked = ArrayList<String>(); val tok = "1/a+b="
        val lv = L2Live("KTLX", 0.5f, { throw java.io.IOException("no fetch") }, { u -> asked += u
            if ("continuation-token=" in u) { assertTrue("token URL-encoded: $u", u.endsWith("&continuation-token=1%2Fa%2Bb%3D"))
                "<ListBucketResult><IsTruncated>false</IsTruncated><Key>2026/12/03/KTLX/KTLX20261203_120500_V06</Key></ListBucketResult>" }
            else "<ListBucketResult><IsTruncated>true</IsTruncated><Key>2026/12/03/KTLX/KTLX20261203_120000_V06</Key><Key>2026/12/03/KTLX/KTLX20261203_120000_V06_MDM</Key>" +
                "<NextContinuationToken>$tok</NextContinuationToken></ListBucketResult>" }, null)
        val ks = lv.listDay("2026/12/03/KTLX/", "")
        assertEquals("both pages, _MDM dropped", listOf("2026/12/03/KTLX/KTLX20261203_120000_V06", "2026/12/03/KTLX/KTLX20261203_120500_V06"), ks)
        assertEquals(2, asked.size)
    }

    // ---------- Claude opt 4: first request = largest of the last three needs + 10 %
    @Test fun theFirstRequestUsesTheLargestOfTheLastThreeNeeds() {
        val lv = L2Live("KTLX", 0.5f, { throw java.io.IOException() }, { throw java.io.IOException() }, null)
        for (n in listOf(1_000_000, 1_500_000, 1_200_000)) lv.noteNeed("k", n)
        assertEquals(1_500_000, lv.needOf("k"))
        lv.noteNeed("k", 900_000); assertEquals("1.0 MB dropped, 1.5 MB still among the last 3", 1_500_000, lv.needOf("k"))
        lv.noteNeed("k", 800_000); assertEquals("1.5 MB now older than the last 3", 1_200_000, lv.needOf("k"))
        assertEquals(0, lv.needOf("other"))
    }

    // ---------- Claude #5 / Gemini: prev and behind pulls keep one GET in flight near their stop
    @Test fun aShrinkingWindowStopsStartingGetsPastTheEnd() = runBlocking {
        val keys = (0 until 12).map { "k$it" }
        suspend fun run(shrink: Boolean): Int { val started = AtomicInteger(); val applied = ArrayList<String>()
            L2Live.orderedFetch(keys, 4, { k -> started.incrementAndGet(); delay(5); k }, { applied.size >= 5 },
                if (shrink) ({ if (applied.size >= 3) 1 else 4 }) else null) { k, _ -> applied += k }
            assertEquals(5, applied.size); return started.get() }
        val fixed = run(false); val shrunk = run(true)
        assertEquals("fixed window of 4: GETs started", 8, fixed)
        assertEquals("one in flight from the 3rd chunk on", 6, shrunk)
        // a whole real volume (the KTLX 11:13 chunks): the last 0.5° cut has started only once it is fed to the end
        val f = File(v036, "KTLX20261102_111314_V06"); Fix.require("KTLX 11:13:14 volume", f.isFile); val vol = f.readBytes()
        val p = L2.Parser(L2Live.keepFor(0.5f))
        assertFalse("nothing parsed yet", L2Live.lastTargetCutStarted(p.vol, 0.5f))
        p.feed(vol.copyOfRange(0, 400_000)); assertFalse("first 400 kB: first 0.5° cuts only", L2Live.lastTargetCutStarted(p.vol, 0.5f))
        p.feed(vol.copyOfRange(400_000, vol.size)); assertTrue("whole volume", L2Live.lastTargetCutStarted(p.vol, 0.5f))
    }

    // ---------- Claude #1 / Gemini: the Range cache's memory copies
    @Test fun theRangeCacheKeepsTwoSmallBlobsInMemoryAndDropsThemOnClear() = runBlocking {
        val dc = DiskCache(tmp.newFolder(), 50_000_000L, 3_600_000L)
        val data = ByteArray(4_000_000) { (it * 7).toByte() }
        val cr = CachedRange(dc, kotlinx.coroutines.Dispatchers.IO) { _, a, b -> data.copyOfRange(a.toInt(), minOf(b + 1, data.size.toLong()).toInt()) to data.size.toLong() }
        val u = (0 until 4).map { L2Live.ARCHIVE + "2026/12/03/KTLX/KTLX20261203_12%02d00_V06".format(it) }
        cr.range(u[0], 0, 99_999); cr.range(u[1], 0, 99_999); assertEquals(2, cr.memSize)
        cr.range(u[2], 0, 99_999); assertEquals("at most 2 blobs (r2: 4)", 2, cr.memSize)
        cr.range(u[3], 0, 3_499_999); assertEquals("a 3.5 MB blob is not kept (cap 3 MB)", 2, cr.memSize)
        assertArrayEquals("still answered right", data.copyOfRange(100, 200), cr.range(u[3], 100, 199).first)
        dc.clear(); assertEquals("DiskCache.clear drops the memory copies", 0, cr.memSize)
        cr.range(u[0], 0, 9); assertEquals(1, cr.memSize); cr.clearMem(); assertEquals(0, cr.memSize)
        // a backfill pass ends → afterBackfill (the app clears the memory copies there)
        val lv = L2Live("KTLX", 0.5f, { throw java.io.IOException() }, { "<ListBucketResult></ListBucketResult>" }, { _, _, _ -> throw java.io.IOException() })
        var ends = 0; lv.afterBackfill = { ends++ }; lv.backfill(3, spanMs = 0L); assertEquals(1, ends)
    }

    // ---------- Claude opt 3: disk reads outside the lock, writes behind
    @Test fun diskReadsTakeNoLockAndWritesRunBehind() {
        val queued = ArrayList<Runnable>()
        val dc = DiskCache(tmp.newFolder(), 50_000_000L, 3_600_000L, writer = { r -> queued += r })
        val b = ByteArray(1000) { it.toByte() }
        dc.putAsync("a", b)
        assertArrayEquals("readable before the write lands", b, dc.get("a")); assertEquals(0L, dc.bytes)
        queued.toList().forEach { it.run() }; queued.clear()
        assertEquals(1000L, dc.bytes); assertArrayEquals(b, dc.get("a"))
        dc.putAsync("b", b); dc.clear(); queued.forEach { it.run() }
        assertNull("a write queued before clear() is dropped", dc.get("b")); assertEquals(0L, dc.bytes)
        dc.put("c", b)
        // a reader is not held up by whoever holds the store's lock (r2: get was @Synchronized)
        var got: ByteArray? = null
        synchronized(dc) { val t = Thread { got = dc.get("c") }; t.start(); t.join(3_000); assertFalse("get finished while the lock was held", t.isAlive) }
        assertArrayEquals(b, got)
    }

    // ---------- Claude #6 / Gemini: log lines
    @Test fun aLineIsStampedOnceAndTheTimingListStartsOverPerLoad() {
        var stamps = 0; val log = Logic.EventLog(clock = { stamps++; 0L })
        log.add("⏱ first chunk +5 ms"); assertEquals("one time stamp for a ⏱ line (r2: 2)", 1, stamps)
        assertEquals(1, log.timing().size); assertEquals(1, log.view(5).size)
        log.clearTiming(); assertTrue(log.timing().isEmpty()); assertEquals("the line stays in the log", 1, log.view(5).size)
    }
    @Test fun theBackfillSummaryCountsOnlyThisPass() {
        val lv = L2Live("KTLX", 0.5f, { throw java.io.IOException() }, { throw java.io.IOException() }, null)
        val s = lv.summary(listOf(L2Live.VolStat("20261203_120000", 10, 20, 0, 1_000_000, 1)), 2_000_000L, 500_000L)!!
        assertTrue(s, s.endsWith("chunks fetched ahead 2000 kB, unused 1500 kB"))
    }
    // ---------- Gemini: connection pool
    @Test fun theHttpClientKeepsTwelveIdleConnections() {
        assertSame(Net.pool, Net.http.connectionPool); assertEquals(12, Net.POOL_IDLE)
        assertSame("alerts share it", Net.pool, Net.alertsHttp.connectionPool)
    }
}
