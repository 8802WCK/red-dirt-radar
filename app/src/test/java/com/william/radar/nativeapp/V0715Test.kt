package com.william.radar.nativeapp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** 0.7.15: speed round (Claude + Gemini reviews of 0.7.14). Letters = README claims. */
class V0715Test {
    @get:Rule val tmp = TemporaryFolder()
    @After fun reset() { LoopSnap.resetForTests() }
    @Test fun versionIs0715AndFastStartOff() {
        // r2 (Claude test gap): the newest version test keeps exact asserts (was assertTrue(VERSION_CODE >= 45) only)
        assertTrue(BuildConfig.VERSION_CODE >= 45)   // 0.8.0-beta: was assertEquals(45, …) + assertEquals("0.7.15", VERSION_NAME); exact asserts moved to V080bPlacesTest
        assertEquals(Int.MAX_VALUE, RadarVm().fastStartMinFrames)
    }

    // ---------- C: chunk GETs in flight, applied in key order
    @Test fun outOfOrderCompletionsAreAppliedInKeyOrderWithFourInFlight() = runBlocking {
        val keys = (0 until 10).map { "k%02d".format(it) }
        val gates = keys.associateWith { CompletableDeferred<Unit>() }
        val inFlight = AtomicInteger(); var maxIn = 0; val applied = ArrayList<String>()
        val job = launch {
            L2Live.orderedFetch(keys, 4, { k -> maxIn = maxOf(maxIn, inFlight.incrementAndGet()); gates[k]!!.await(); inFlight.decrementAndGet(); k.uppercase() }, { false }) { k, v ->
                assertEquals(k.uppercase(), v); applied += k }
        }
        // finish in reverse order inside each window: nothing may be applied until k00 is done
        val t0 = System.currentTimeMillis(); while (maxIn < 4 && System.currentTimeMillis() - t0 < 2_000) delay(1)
        for (k in keys.reversed()) { gates[k]!!.complete(Unit); delay(2) }
        job.join()
        assertEquals("applied strictly in key order", keys, applied)
        assertEquals("four GETs in flight", 4, maxIn)
    }
    @Test fun stopMidBatchCancelsTheRestAndNeverAppliesIt() = runBlocking {
        val keys = (0 until 12).map { "k$it" }
        val started = ArrayList<String>(); val cancelled = AtomicInteger(); val applied = ArrayList<String>()
        L2Live.orderedFetch(keys, 4, { k -> started += k
            try { if (k == "k0" || k == "k1" || k == "k2") k else { delay(60_000); k } } catch (e: kotlinx.coroutines.CancellationException) { cancelled.incrementAndGet(); throw e } },
            { applied.size >= 3 }) { k, _ -> applied += k }
        assertEquals(listOf("k0", "k1", "k2"), applied)
        assertTrue("GETs past the stop were in flight: $started", started.size > 3)
        assertEquals("every one of them cancelled", started.size - 3, cancelled.get())
    }
    private val vol = File("src/test/resources/l2/KTLX20261203_174452_V06.head3m").readBytes()
    /** The sample cut where the chunks bucket cuts it: volume header + first LDM record, then one record per chunk. */
    private fun records(): List<ByteArray> {
        val out = ArrayList<ByteArray>(); var o = 24; var first = true
        while (o + 4 <= vol.size) { val n = Math.abs(java.nio.ByteBuffer.wrap(vol, o, 4).int); val e = minOf(vol.size, o + 4 + n)
            out += if (first) vol.copyOfRange(0, e) else vol.copyOfRange(o, e); first = false; o = e }
        return out
    }
    private fun ref05(v: Volume) = L2.sweepsNear(v, 0.5f, L2.REF).first()
    private fun assertSameGates(a: Cut, b: Cut, what: String) {
        assertEquals("$what radials", a.radials.size, b.radials.size)
        for (i in a.radials.indices) { val x = a.radials[i].moms[L2.REF]!!; val y = b.radials[i].moms[L2.REF]!!
            assertEquals(x.ng, y.ng); for (g in 0 until x.ng) if (x.raw(g) != y.raw(g)) fail("$what radial $i gate $g differs") }
    }
    @Test fun chunksFetchedFourAtATimeParseGateForGateLikeTheWholeFile() = runBlocking(Dispatchers.Default) {
        val rs = records(); assertTrue("${rs.size} records", rs.size > 20)
        val keys = rs.indices.map { "%03d".format(it) }
        val rnd = java.util.Random(7)
        val p = L2.Parser(L2Live.keepFor(0.5f), keepMom = { it == L2.REF || it == L2.RHO })
        L2Live.orderedFetch(keys, 4, { k -> delay(rnd.nextInt(4).toLong()); rs[k.toInt()] }, { false }) { _, b -> p.feed(b) }
        val whole = L2.Parser(L2Live.keepFor(0.5f), keepMom = { it == L2.REF || it == L2.RHO }).also { it.feed(vol) }.vol
        assertSameGates(ref05(whole), ref05(p.vol), "windowed")
    }

    // ---------- E / F / G: archive backfill over 4–6 copies of the real volume head
    private fun names(n: Int): List<String> { val t0 = L2Live.startMs("2026/12/03/KTLX/KTLX20261203_174452_V06")!!
        val f = java.text.SimpleDateFormat("yyyy/MM/dd/'KTLX'/'KTLX'yyyyMMdd_HHmmss'_V06'").apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        return (0 until n).map { f.format(java.util.Date(t0 - it * 300_000L)) } }
    private class Feed(val lv: L2Live, val asked: MutableList<Pair<String, Long>>)
    private fun feed(n: Int, rgHook: suspend (String) -> Unit = {}): Feed {
        val ks = names(n); val asked = java.util.Collections.synchronizedList(ArrayList<Pair<String, Long>>())
        val t0 = L2Live.startMs(ks[0])!!
        val lv = L2Live("KTLX", 0.5f, { throw java.io.IOException("no fetch") },
            { u -> if (u.contains("list-type=2")) "<ListBucketResult>${ks.sorted().joinToString("") { "<Key>$it</Key>" }}</ListBucketResult>" else throw java.io.IOException("no list") },
            { u, a, b -> rgHook(u); asked += u to a; val e = minOf(b + 1, vol.size.toLong()); vol.copyOfRange(a.toInt(), e.toInt()) to 9_112_017L },
            clock = { t0 + 10 * 60_000L })
        return Feed(lv, asked)
    }
    @Test fun oneParseAtATimeAndThreeAtOnceGiveTheSameGates() = runBlocking(Dispatchers.Default) {
        val whole = ref05(L2.Parser(L2Live.keepFor(0.5f), keepMom = { it == L2.REF || it == L2.RHO }).also { it.feed(vol) }.vol)
        for (pc in listOf(1, 3)) {
            val f = feed(4); f.lv.parseConcurrency = pc
            f.lv.backfill(4, spanMs = 0L, detailVols = 2)
            assertEquals("parses=$pc: all volumes held", 4, f.lv.hist.size)
            for (h in f.lv.hist.values) assertSameGates(whole, ref05(h.parser!!.vol), "parses=$pc ${h.key}")
        }
    }
    @Test fun firstPieceLearnedFromTheNewestVolumeCutsRequests() = runBlocking {
        fun run(learn: Boolean): Pair<Int, L2Live> { val f = feed(4); f.lv.backfillConcurrency = 1; if (!learn) f.lv.learnPieces = false
            runBlocking { f.lv.backfill(4, spanMs = 0L, detailVols = 10) }; return f.asked.size to f.lv }
        val (off, a) = run(false); val (on, b) = run(true)
        assertTrue("learned need ${b.learnedDetail} B (REF+VEL 0.5° ends at 1,507,012 B)", b.learnedDetail in 1_507_012..1_507_012 + L2Live.LEARN_SLICE)
        assertTrue("requests with learning $on < without $off", on < off)
        assertEquals("same volumes held", a.hist.keys, b.hist.keys)
        for (k in a.hist.keys) assertSameGates(ref05(a.hist[k]!!.parser!!.vol), ref05(b.hist[k]!!.parser!!.vol), k)
    }
    @Test fun aFinishedVolumeFreesItsSlotWhileTheNewestIsStillLoading() = runBlocking(Dispatchers.Default) {
        val ks = names(6); val release = CompletableDeferred<Unit>(); val started = java.util.Collections.synchronizedSet(HashSet<String>())
        val f = feed(6) { u -> val k = u.substringAfter(L2Live.ARCHIVE); started += k; if (k == ks[0]) withTimeoutOrNull(5_000) { release.await() } }
        f.lv.backfillConcurrency = 2
        val job = launch { f.lv.backfill(6, spanMs = 0L, detailVols = 0) }
        val t = System.currentTimeMillis(); while (started.size < 4 && System.currentTimeMillis() - t < 4_000) delay(5)
        val seen = started.size; release.complete(Unit); job.join()
        assertTrue("volumes started while the newest was held: $seen (0.7.14: 2)", seen >= 4)
        assertEquals(6, f.lv.hist.size)
    }

    // ---------- H: cache hit answers the whole held prefix
    @Test fun cacheHitReturnsExactlyTheAskedRange() = runBlocking {
        val dc = DiskCache(tmp.newFolder(), 50_000_000L, 3_600_000L); var net = 0
        val cr = CachedRange(dc, Dispatchers.IO) { _, a, b -> net++; vol.copyOfRange(a.toInt(), minOf(b + 1, vol.size.toLong()).toInt()) to 9_112_017L }
        val u = L2Live.ARCHIVE + "2026/12/03/KTLX/KTLX20261203_174452_V06"
        assertEquals(1_000_000, cr.range(u, 0, 999_999).first.size)
        // r2 (Claude #6): a cache holding a longer prefix than asked answers exactly what was asked (0.7.15 r1 asserted
        // the whole held 1,000,000 B prefix came back)
        val (b, t) = cr.range(u, 0, 399_999)
        assertEquals("one network request", 1, net); assertEquals(9_112_017L, t)
        assertEquals("exactly the 400,000 B asked", 400_000, b.size); assertArrayEquals(vol.copyOfRange(0, 400_000), b)
        val (c, _) = cr.range(u, 1_000_000, 1_399_999)
        assertEquals(2, net); assertArrayEquals(vol.copyOfRange(1_000_000, 1_400_000), c)
        // r2: was vol.copyOfRange(200_000, 1_400_000) (r1 whole-prefix answer); now exactly the asked range, from the grown prefix
        assertArrayEquals("held prefix grew", vol.copyOfRange(200_000, 300_000), cr.range(u, 200_000, 299_999).first); assertEquals("no network", 2, net)
    }

    // ---------- I: snapshot file format 2
    @Test fun formatOneFileIsRejectedWithAReason() {
        val d = tmp.newFolder(); val key = LoopSnap.key("KTLX", L2.REF, 0.5f)
        java.io.DataOutputStream(File(d, "$key.snap").outputStream()).use { o -> o.writeInt(0x52444C53); o.writeInt(1); o.writeInt(BuildConfig.VERSION_CODE); o.writeInt(4); o.writeLong(0); o.writeInt(0) }
        assertNull(LoopSnap.read(d, key, "s", System.currentTimeMillis(), 3_600_000L))
        assertTrue(LoopSnap.lastWhy, LoopSnap.lastWhy.contains("another app version"))
        assertNull(LoopSnap.read(d, key, "s", System.currentTimeMillis(), 3_600_000L)); assertTrue(LoopSnap.lastWhy.startsWith("no saved loop"))
    }

    // ================= 0.7.15 r2 (Claude + Gemini reviews of r1)
    @Test fun aFailedGetThrowsOnlyAfterEveryEarlierChunkIsApplied() = runBlocking(Dispatchers.Default) {
        val keys = (0 until 10).map { "k$it" }; val applied = java.util.Collections.synchronizedList(ArrayList<String>())
        val e = try { L2Live.orderedFetch(keys, 4, { k -> when (k) { "k2" -> { delay(300); k }; "k5" -> throw java.io.IOException("k5 failed"); else -> k } }, { false }) { k, _ -> applied += k }; null }
            catch (x: java.io.IOException) { x }
        assertEquals("k0–k4 applied before the failure surfaces", listOf("k0", "k1", "k2", "k3", "k4"), applied.toList())
        assertEquals("k5 failed", e?.message)
    }
    @Test fun aFailurePastTheStopIsDroppedQuietlyAndFinishedChunksAreHandedBack() = runBlocking(Dispatchers.Default) {
        val keys = (0 until 8).map { "k$it" }; val applied = ArrayList<String>()
        val left = L2Live.orderedFetch(keys, 4, { k -> when (k) { "k0", "k1" -> { delay(150); k }; "k3" -> throw java.io.IOException("past the stop"); else -> k } },
            { applied.size >= 2 }) { k, _ -> applied += k }
        assertEquals(listOf("k0", "k1"), applied)
        assertTrue("finished chunk past the stop handed back: $left", left.any { it.first == "k2" && it.second == "k2" })
        assertTrue("the failed one is not", left.none { it.first == "k3" })
    }
    /** Claude #4 / checklist 28: a GET that blocks in a real socket read (not delay()) stops when the pull stops. */
    @Test fun aBlockingSocketReadIsAbortedWhenThePullStops() = runBlocking(Dispatchers.Default) {
        val srv = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/") { x -> try { val slow = x.requestURI.path.contains("slow")
            x.sendResponseHeaders(200, if (slow) 1_000_000L else 3L); x.responseBody.write(byteArrayOf(1, 2, 3)); x.responseBody.flush()
            if (slow) Thread.sleep(8_000) } catch (_: Exception) { } finally { x.close() } }
        srv.executor = java.util.concurrent.Executors.newCachedThreadPool(); srv.start()
        try {
            val base = "http://127.0.0.1:${srv.address.port}/"; val applied = ArrayList<String>()
            val t0 = System.currentTimeMillis()
            L2Live.orderedFetch(listOf("fast", "slow1", "slow2"), 4, { k -> Net.bytes(base + k) }, { applied.size >= 1 }) { k, _ -> applied += k }
            val ms = System.currentTimeMillis() - t0
            assertEquals(listOf("fast"), applied)
            assertTrue("returned in $ms ms while two GETs were blocked in a socket read for 8 s", ms < 3_000)
        } finally { srv.stop(0) }
    }
    @Test fun aPieceThatReachesTheEndOfTheFileLearnsWhereTheTiltEndsNot64kB() = runBlocking {
        val k = names(1)[0]; val t0 = L2Live.startMs(k)!!; val total = 1_200_000
        val lv = L2Live("KTLX", 0.5f, { throw java.io.IOException("no fetch") },
            { u -> if (u.contains("list-type=2")) "<ListBucketResult><Key>$k</Key></ListBucketResult>" else throw java.io.IOException("no list") },
            { _, a, b -> val e = minOf(b + 1, total.toLong()); vol.copyOfRange(a.toInt(), e.toInt()) to total.toLong() }, clock = { t0 + 10 * 60_000L })
        lv.backfillConcurrency = 1; lv.backfill(1, spanMs = 0L, detailVols = 0)
        // archive tier: 400 kB pieces; the third (800 kB–1.2 MB) reaches the end of the file; REF 0.5° ends at 1,099,460 B
        assertTrue("learned ${lv.learnedLite} B (0.7.15 r1: 865,536)", lv.learnedLite in 1_099_460..1_099_460 + L2Live.LEARN_SLICE)
        // Claude #10 / Gemini: kept per tilt and moment
        lv.setTarget(0.9f); assertEquals("another tilt starts unlearned", 0, lv.learnedLite)
        lv.setTarget(0.5f); assertTrue(lv.learnedLite > 0)
        lv.setHistMoment(L2.VEL); assertEquals("another moment starts unlearned", 0, lv.learnedLite)
    }
    /** Claude test gap (E): three parses really overlap. */
    // r3 (Claude test gap): a fixed 4-thread pool (Dispatchers.Default has as many threads as the machine has cores, so
    // on a 2-core runner the peak could never reach 3); the expected peak is the parse limit itself
    @Test fun threeArchiveParsesRunAtOnce() { val ex = java.util.concurrent.Executors.newFixedThreadPool(4)
        try { runBlocking(ex.asCoroutineDispatcher()) {
            val f = feed(4); val now = AtomicInteger(); var peak = 0
            f.lv.feedHook = { _, _ -> val c = now.incrementAndGet(); synchronized(this@V0715Test) { peak = maxOf(peak, c) }; Thread.sleep(40); now.decrementAndGet() }
            f.lv.backfill(4, spanMs = 0L, detailVols = 2)
            assertEquals("parses at once", L2Live.PARSE_CONCURRENCY, peak)
        } } finally { ex.shutdownNow() }
    }
    /** r3 (Gemini): the need is learned at a record end (exact), the gates are the same as without learning. */
    @Test fun theNeedIsLearnedAtTheEndOfARecord() = runBlocking {
        val ends = HashSet<Long>(); var o = 0L; for (r in records()) { o += r.size; ends += o }   // the first record carries the 24-byte header
        fun run(byRecord: Boolean): L2Live { val f = feed(4); f.lv.backfillConcurrency = 1; f.lv.learnByRecord = byRecord
            runBlocking { f.lv.backfill(4, spanMs = 0L, detailVols = 10) }; return f.lv }
        val rec = run(true); val slice = run(false)
        println("r3 learned need: by record ${rec.learnedDetail} B, by 64 kB slice ${slice.learnedDetail} B")
        assertTrue("learned ${rec.learnedDetail} B is a record end", rec.learnedDetail.toLong() in ends)
        assertTrue("never more than the slice rule (${slice.learnedDetail})", rec.learnedDetail <= slice.learnedDetail)
        assertEquals(slice.hist.keys, rec.hist.keys)
        for (k in rec.hist.keys) assertSameGates(ref05(slice.hist[k]!!.parser!!.vol), ref05(rec.hist[k]!!.parser!!.vol), k)
        val whole = ref05(L2.Parser(L2Live.keepFor(0.5f), keepMom = { it == L2.REF || it == L2.RHO }).also { it.feed(vol) }.vol)
        for (h in rec.hist.values) assertSameGates(whole, ref05(h.parser!!.vol), "whole vs ${h.key}")
    }
    /** Claude test gap (D) + Gemini Low: the listing fetched ahead is used and not fetched again, also across 00:00 UTC. */
    @Test fun listingFetchedAheadIsUsedByBackfillAcrossMidnight() = runBlocking {
        val ks = names(4); val lists = java.util.Collections.synchronizedList(ArrayList<String>())
        fun lv(clock: Long, keysFor: (String) -> List<String>) = L2Live("KTLX", 0.5f, { throw java.io.IOException("no fetch") },
            { u -> if (u.contains("list-type=2")) { lists += u; "<ListBucketResult>${keysFor(u).joinToString("") { "<Key>$it</Key>" }}</ListBucketResult>" } else throw java.io.IOException("no list") },
            { _, a, b -> val e = minOf(b + 1, vol.size.toLong()); vol.copyOfRange(a.toInt(), e.toInt()) to 9_112_017L }, clock = { clock })
        // same day: one listing (ahead), backfill asks for none
        val a = lv(L2Live.startMs(ks[0])!! + 10 * 60_000L) { ks.sorted() }
        a.prelist(4, 0L); assertEquals(1, lists.size)
        a.backfill(4, spanMs = 0L, detailVols = 2); assertEquals("backfill listed nothing again: $lists", 1, lists.size); assertEquals(4, a.hist.size)
        // 00:05 UTC, 21-frame loop: today and yesterday listed ahead; backfill lists neither again
        lists.clear()
        val mid = java.time.Instant.parse("2026-12-04T00:05:00Z").toEpochMilli()
        val b = lv(mid) { u -> if (u.contains("prefix=2026/12/04/")) listOf("2026/12/04/KTLX/KTLX20261204_000100_V06")
            else (0 until 30).map { "2026/12/03/KTLX/KTLX20261203_%02d%02d00_V06".format(21 + it / 12, (it % 12) * 5) } }
        b.prelist(20, 0L)
        assertTrue("both days listed ahead: $lists", lists.size == 2 && lists.any { "prefix=2026/12/04/" in it } && lists.any { "prefix=2026/12/03/" in it })
        b.backfill(20, spanMs = 0L, detailVols = 2)
        assertEquals("backfill listed neither day again: $lists", 2, lists.size)
    }
}
