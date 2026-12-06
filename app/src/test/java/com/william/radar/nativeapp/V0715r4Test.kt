package com.william.radar.nativeapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 0.7.15 r4: Gemini's r3 review (CachedRange held prefix, bounded write-behind, small items). */
class V0715r4Test {
    @get:Rule val tmp = TemporaryFolder()
    private val v036 = File(Fix.L2, "v036"); private val today = File(Fix.L2, "today")
    private val FMT = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    private fun ms(s: String) = java.time.LocalDateTime.parse(s, FMT).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()

    // ---------- 1: the from == 0 probe over a smaller stored prefix (deterministic: no threads, no scheduling)
    @Test fun anUnlearnedFirstAskOverASmallerStoredPrefixIsAnsweredFromDisk() = runBlocking {
        val store = DiskCache(tmp.newFolder(), 50_000_000L, 3_600_000L); val data = ByteArray(4_000_000) { (it * 31).toByte() }
        val u = L2Live.ARCHIVE + "2026/12/03/KTLX/KTLX20261203_120000_V06"
        var calls = ArrayList<Pair<Long, Long>>()
        val remote: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { _, a, b -> calls += a to b; data.copyOfRange(a.toInt(), minOf(b + 1, data.size.toLong()).toInt()) to data.size.toLong() }
        // launch 1: a learned 960,000 B first request stores a 960,000 B prefix
        assertEquals(960_000, CachedRange(store, Dispatchers.IO, remote).range(u, 0, 959_999).first.size); assertEquals(1, calls.size)
        // launch 2 (new CachedRange, nothing in memory): the unlearned 1.5 MB ask is smaller-prefix + ask
        val cr = CachedRange(store, Dispatchers.IO, remote)
        val (b, tot) = cr.range(u, 0, 1_499_999)
        assertEquals("no network: the held prefix answers the probe", 1, calls.size)
        assertEquals(960_000, b.size); assertArrayEquals(data.copyOfRange(0, 960_000), b); assertEquals(4_000_000L, tot)
        // the client then asks again from the end of what it got
        val (c, _) = cr.range(u, 960_000, 1_459_999); assertEquals(2, calls.size); assertEquals(960_000L to 1_459_999L, calls.last()); assertEquals(500_000, c.size)
        // a non-zero straddling ask is answered from the held part too (r4 Claude: no from == 0 special case); the next ask fetches the rest
        val (d, _) = cr.range(u, 1_000_000, 1_999_999); assertEquals("no network", 2, calls.size); assertArrayEquals(data.copyOfRange(1_000_000, 1_460_000), d)
        val (e, _) = cr.range(u, 1_460_000, 1_999_999); assertEquals(1_460_000L to 1_999_999L, calls.last()); assertArrayEquals(data.copyOfRange(1_460_000, 2_000_000), e)
    }
    /** r4 (Claude): the non-zero case alone, on a small prefix. */
    @Test fun anAskThatStartsInsideTheHeldBytesAndRunsPastThemIsServedFromThemWithNoNetworkCall() = runBlocking {
        val store = DiskCache(tmp.newFolder(), 50_000_000L, 3_600_000L); val data = ByteArray(10_000) { (it * 7).toByte() }
        val u = L2Live.ARCHIVE + "2026/12/03/KTLX/KTLX20261203_130000_V06"; val calls = ArrayList<Pair<Long, Long>>()
        val cr = CachedRange(store, Dispatchers.IO) { _, a, b -> calls += a to b; data.copyOfRange(a.toInt(), minOf(b + 1, 10_000L).toInt()) to 10_000L }
        cr.range(u, 0, 2_999); assertEquals(1, calls.size)
        val (b, _) = cr.range(u, 2_500, 3_499); assertEquals("no network call", 1, calls.size); assertArrayEquals(data.copyOfRange(2_500, 3_000), b)
        val (c, _) = cr.range(u, 3_000, 3_499); assertEquals(3_000L to 3_499L, calls.last()); assertArrayEquals(data.copyOfRange(3_000, 3_500), c)
    }
    /** The same on the real volumes, one volume at a time (backfillConcurrency 1: no scheduling luck). */
    @Test fun relaunchBackfillComesFromDiskWithOneWorker() = runBlocking {
        val fs = (today.listFiles() ?: emptyArray()).filter { it.name.startsWith("KTLX") && it.name.endsWith("_V06") }.sortedBy { it.name }
        Fix.require("KTLX Nov 2 2026 volumes (today)", fs.size >= 8)
        val store = DiskCache(tmp.newFolder(), Caches.L2_MAX_BYTES, Caches.L2_MAX_AGE_MS)
        fun st(f: File) = f.name.removePrefix("KTLX").removeSuffix("_V06")
        val last = fs.last(); val now = ms(st(last)) + 300_000
        suspend fun launch(learn: Boolean): Pair<L2Live, Int> {
            val fb = V036Test.FakeBuckets("KTLX")
            for (f in fs.dropLast(1)) fb.archive[fb.archiveKey(st(f))] = f.readBytes()
            fb.vols[7] = st(last) to V036Test.split(last.readBytes()); fb.avail[7] = fb.vols.getValue(7).second.size
            var calls = 0; val remote: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b -> calls++; fb.range(u, a, b) }
            val cr = CachedRange(store, remote = remote)
            val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, { u, a, b -> cr.range(u, a, b) }, clock = { now }); lv.backfillConcurrency = 1; lv.learnPieces = learn
            lv.step(); repeat(2) { val (_, span) = V036Test.size(lv, 6); lv.backfill(5, spanMs = span) }
            return lv to calls
        }
        // launch 1 learns the size of a finished volume, so every later volume stores a prefix shorter than 1.5 MB; launch 2 is a
        // fresh feed that has learned nothing (learnPieces off = every first ask is the full 1.5 MB), as after an app restart
        val (a, callsA) = launch(true)
        assertTrue("first launch downloads", callsA > 0)
        assertTrue("some stored prefix is smaller than the 1.5 MB first ask (learned pieces): ${store.dir.listFiles()!!.map { it.length() }}",
            store.dir.listFiles()!!.any { it.length() in 100_000 until 1_400_000 })
        val (b, callsB) = launch(false)
        assertEquals("relaunch: no range download", 0, callsB)
        assertEquals(a.hist.keys, b.hist.keys); assertEquals(a.frames(L2.REF).map { it.third.t1 }, b.frames(L2.REF).map { it.third.t1 })
    }

    // ---------- 2: bounded write-behind
    @Test fun theWriteBehindQueueHoldsAtMostTwoBlobsBehindTheOneBeingWritten() {
        val ex = Caches.l2Writer(); val gate = CountDownLatch(1); val started = CountDownLatch(1)
        try {
            ex.execute { started.countDown(); gate.await(20, TimeUnit.SECONDS) }; assertTrue(started.await(5, TimeUnit.SECONDS))
            val dc = DiskCache(tmp.newFolder(), 50_000_000L, 3_600_000L, writer = ex)
            repeat(6) { dc.putAsync("k$it", ByteArray(1000) { b -> b.toByte() }) }
            assertEquals("2 queued; the other 4 were written by the callers", 2, dc.pendingCount); assertEquals(4_000L, dc.bytes)
            gate.countDown(); val t0 = System.currentTimeMillis()
            while (dc.pendingCount > 0 && System.currentTimeMillis() - t0 < 5_000) Thread.sleep(10)
            assertEquals(0, dc.pendingCount); assertEquals(6_000L, dc.bytes)
        } finally { gate.countDown(); ex.shutdownNow() }
    }

    // ---------- 2b (r4, Claude): newest copy wins, 6 MB cap, concurrent writers
    private class Manual : java.util.concurrent.Executor { val q = ArrayList<Runnable>(); override fun execute(r: Runnable) { q += r } }
    @Test fun anOlderShorterCopyNeverOverwritesANewerOne() {
        val dir = tmp.newFolder(); val ex = Manual(); val dc = DiskCache(dir, 50_000_000L, 3_600_000L, writer = ex)
        val short = ByteArray(1_000) { 1 }; val long = ByteArray(2_000) { 2 }
        dc.putAsync("k", short); dc.putAsync("k", long)
        assertEquals("one copy waits per key", 1, dc.pendingCount); assertEquals(2_000L, dc.pendingBytes); assertArrayEquals("readers see the newest", long, dc.get("k"))
        for (r in ex.q.reversed()) r.run()   // the older write runs last
        assertEquals(0, dc.pendingCount); assertArrayEquals(long, DiskCache(dir, 50_000_000L, 3_600_000L).get("k"))
    }
    @Test fun atMostSixMegabytesWaitToBeWrittenThenTheCallerWrites() {
        val dir = tmp.newFolder(); val ex = Manual(); val dc = DiskCache(dir, 50_000_000L, 3_600_000L, writer = ex)
        repeat(3) { dc.putAsync("k$it", ByteArray(2_000_000) { b -> it.toByte() }) }
        assertEquals(3, dc.pendingCount); assertEquals(6_000_000L, dc.pendingBytes); assertEquals("nothing written yet", 0L, dc.bytes)
        dc.putAsync("k3", ByteArray(2_000_000) { 3 })
        assertEquals("the 4th was written by the caller", 2_000_000L, dc.bytes); assertEquals(3, dc.pendingCount)
        assertTrue(dc.pendingBytes <= DiskCache.PENDING_CAP_BYTES); assertEquals(2_000_000, DiskCache(dir, 50_000_000L, 3_600_000L).get("k3")!!.size)
    }
    @Test fun fourWritersTenRoundsEveryBlobReadsBackAsTheLastOneWritten() {
        repeat(10) { round ->
            val dir = tmp.newFolder(); val ex = Caches.l2Writer(); val dc = DiskCache(dir, 100_000_000L, 3_600_000L, writer = ex)
            fun blob(w: Int, j: Int) = ByteArray(100_000 * (j + 1)) { b -> (w * 31 + j + b).toByte() }
            try {
                val ts = (0 until 4).map { w -> Thread { for (j in 0 until 10) dc.putAsync("w$w", blob(w, j)) }.also { it.start() } }
                ts.forEach { it.join(30_000) }
                val t0 = System.currentTimeMillis(); while (dc.pendingCount > 0 && System.currentTimeMillis() - t0 < 20_000) Thread.sleep(10)
                assertEquals("round $round drained", 0, dc.pendingCount)
                val fresh = DiskCache(dir, 100_000_000L, 3_600_000L)
                for (w in 0 until 4) assertArrayEquals("round $round writer $w", blob(w, 9), fresh.get("w$w"))
            } finally { ex.shutdownNow() }
        }
    }

    // ---------- 3: small items
    @Test fun archiveFallbackFollowsContinuationTokens() = runBlocking {
        val old = "2026/12/03/KTLX/KTLX20261203_174452_V06"; val new = "2026/12/03/KTLX/KTLX20261203_175000_V06"
        val head = File("src/test/resources/l2/KTLX20261203_174452_V06.head3m").readBytes(); val got = ArrayList<String>()
        val lv = L2Live("KTLX", 0.5f, { u -> got += u.removePrefix(L2Live.ARCHIVE); head },
            { u -> if ("continuation-token=" in u) "<IsTruncated>false</IsTruncated><Key>$new</Key>"
                else "<IsTruncated>true</IsTruncated><Key>$old</Key><NextContinuationToken>t1</NextContinuationToken>" }, null,
            clock = { L2Live.startMs(new)!! + 600_000L })
        assertTrue(lv.archiveStep()); assertEquals("the newest key is on page 2", listOf(new), got)
    }
    @Test fun beginLoadDropsAPendingPrevPull() = runBlocking {
        val fb = V036Test.FakeBuckets("KTLX")
        fun chunks(n: Int): String { val d = File(v036, "chunks_KTLX_$n"); Fix.require("KTLX chunks $n", d.isDirectory)
            val fs = d.listFiles()!!.sortedBy { it.name }; val s = fs[0].name.substring(0, 15).replace('-', '_'); fb.vols[n] = s to fs.map { it.readBytes() }; fb.avail[n] = fs.size; return s }
        chunks(40); val st = chunks(41)
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { ms(st) + 240_000L })
        lv.step(); assertTrue("first poll leaves prev pending", lv.prevPending)
        lv.beginLoad(); assertFalse("a restart forgets it (the next first poll decides again)", lv.prevPending)
        assertFalse(lv.pullPrev()); assertNull(lv.prev)
    }
}
