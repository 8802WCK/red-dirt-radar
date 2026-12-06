package com.william.radar.nativeapp

import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** 0.7.12: tests for Items 3(c), 3(d) and Item 4 (bounded parallel archive backfill + cache reuse + instrumentation). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V0712Test {
    private val fmt = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC)
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun versionIs0712AndFastStartOff() {
        // 0.7.13: exact 42 / "0.7.12" -> at least (V0713Test.versionIs0713 holds the exact 43 / "0.7.13")
        assertTrue(BuildConfig.VERSION_CODE >= 42)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.7.12"))
        assertEquals(Int.MAX_VALUE, RadarVm().fastStartMinFrames)
    }

    /** Item 3(c): On a cold start with only `cur` (no `prev`), poll 1 uses default 4.5-min stepMs and loads < 21 frames;
     *  poll 2 sees wider spacing (spanChanged = true) while l2Frames.size < 21 and MUST set l2Loading instead of running
     *  silently. */
    @Test fun item3c_spanChangedColdStartShowsL2LoadingWhenShort() {
        val now = Instant.parse("2026-12-01T18:00:00Z").toEpochMilli()
        val cadenceMs = 413_000L   // 6.89 min KTLX clear-air cadence
        val fb = V036Test.FakeBuckets("KTLX")
        for (i in 0 until 21) {
            val st = now - 60_000L - i * cadenceMs
            val name = fmt.format(Instant.ofEpochMilli(st))
            val recs = Synth.records("KTLX", Synth.nexradCuts(st, 360_000L))
            if (i == 0) {
                val ch = Synth.chunks("KTLX", st, recs)
                fb.vols[500] = name to ch; fb.avail[500] = ch.size
            } else {
                fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
            }
        }
        val loadingByPoll = HashMap<Int, ArrayList<Pair<Int, Int>?>>()
        val vm = RadarVm().also {
            it.heapMax = 268_000_000L
            it.liveFactory = { ic, tilt, log ->
                val wrappedRange: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
                    val r = fb.range(u, a, b)
                    synchronized(loadingByPoll) {
                        loadingByPoll.getOrPut(it.pollTicks.get()) { ArrayList() }.add(it.l2Loading)
                    }
                    r
                }
                L2Live(ic, tilt, fb.fetch, fb.text, wrappedRange, clock = { now }, log = log)
            }
        }
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null, hideNonWeather = false)
            assertTrue("poll 1 finished", TestIdle.until(120_000, sleepMs = 15, tick = { idle() }) { vm.pollTicks.get() >= 1 && vm.l2Loading == null })
            val afterPoll1 = vm.l2Frames.size
            assertTrue("poll 1 at 4.5-min default span got < 21 frames (got $afterPoll1)", afterPoll1 < 21)
            assertTrue("poll 2 triggered spanChanged backfill and finished", TestIdle.until(120_000, sleepMs = 15, tick = { idle() }) {
                vm.pollTicks.get() >= 2 && vm.l2Frames.size == 21 && vm.l2Loading == null
            })
            val (poll2Seen, snapshot) = synchronized(loadingByPoll) {
                loadingByPoll[1].orEmpty().filterNotNull() to loadingByPoll.mapValues { it.value.toList() }
            }
            assertTrue("poll 2 (spanChanged && l2Frames.size < 21) showed non-null l2Loading, saw=$snapshot", poll2Seen.isNotEmpty())
            assertTrue("poll 2 l2Loading started below target 21: $poll2Seen", poll2Seen.any { it.first < 21 && it.second == 21 })
        } finally {
            vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null); idle()
        }
    }

    /** Item 3(d): When prev == null (1 live volume), backfill requests takeLast(count + 1) archive volumes so 1 missing
     *  target-tilt archive volume does not leave a 14-frame loop at 13 frames. */
    @Test fun item3d_archiveSlackWhenPrevNullRecoversFullLoop() = runTest {
        val now = Instant.parse("2026-12-01T18:00:00Z").toEpochMilli()
        val cadenceMs = 413_000L
        val fb = V036Test.FakeBuckets("KTLX")
        for (i in 0 until 16) {
            val st = now - 60_000L - i * cadenceMs
            val name = fmt.format(Instant.ofEpochMilli(st))
            // Volume i == 5 lacks the 0.5° cut (only has 1.5°), leaving 14 valid 0.5° volumes total (cur + 13 archive)
            val cuts = if (i == 5) listOf(Synth.CutSpec(1.5f, 1, st, st + 25_000)) else Synth.nexradCuts(st, 360_000L)
            val recs = Synth.records("KTLX", cuts)
            if (i == 0) {
                val ch = Synth.chunks("KTLX", st, recs)
                fb.vols[500] = name to ch; fb.avail[500] = ch.size
            } else {
                fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
            }
        }
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        lv.step()
        assertNull("cold start has prev == null", lv.prev)
        repeat(2) {
            val grid = Logic.Loop.stepFor(lv.frames(L2.REF).map { it.third.t1 }, Logic.Loop.STEP_MS)
            val span = Logic.Loop.backfillSpan(14, grid)
            lv.loopSpanMs = span + grid
            lv.backfill(13, spanMs = span, detailVols = LoopTiers.DETAIL - 1)
        }
        val picked = Logic.pickLoop(lv.frames(L2.REF), Logic.TDWR_SCANS_LONG, L2.REF, false, 14, Logic.Loop.STEP_MS)
        assertEquals("count + 1 slack recovers all 14 frames despite 1 missing-tilt volume", 14, picked.frames.size)
    }

    /** Item 4: Measure 0.7.11 (serial backfillConcurrency = 1) vs 0.7.12 (bounded parallel backfillConcurrency = 4)
     *  on fake S3 buckets for 14 and 21 frames: identical bytes & requests, > 2x faster virtual load time, plus
     *  loop-length switching (14 -> 21 -> 14) reuses already-held volumes with zero re-fetch. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun item4_parallelBackfillSpeedupAndNetworkBudget_14and21() = runTest {
        val now = Instant.parse("2026-12-01T18:00:00Z").toEpochMilli()
        val cadenceMs = 413_000L
        val rttMs = 60L

        suspend fun runColdLoad(n: Int, conc: Int): Triple<Int, Long, Long> {
            val fb = V036Test.FakeBuckets("KTLX")
            for (i in 0 until n + 2) {
                val st = now - 60_000L - i * cadenceMs
                val name = fmt.format(Instant.ofEpochMilli(st))
                val recs = Synth.records("KTLX", Synth.nexradCuts(st, 360_000L))
                if (i == 0 || i == 1) {
                    val idx = if (i == 1) 500 else 501
                    val ch = Synth.chunks("KTLX", st, recs)
                    fb.vols[idx] = name to ch; fb.avail[idx] = ch.size
                } else {
                    fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
                }
            }
            val reqs = AtomicInteger(0)
            val bytes = AtomicLong(0L)
            val metRange: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
                reqs.incrementAndGet()
                delay(rttMs)
                fb.range(u, a, b).also { (arr, _) -> bytes.addAndGet(arr.size.toLong()) }
            }
            val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, metRange, clock = { now }).apply {
                backfillConcurrency = conc
            }
            lv.step()
            val t0 = testScheduler.currentTime
            val grid = Logic.Loop.stepFor(lv.frames(L2.REF).map { it.third.t1 }, Logic.Loop.STEP_MS)
            val span = Logic.Loop.backfillSpan(n, grid)
            lv.loopSpanMs = span + grid
            lv.backfill(n - 1, spanMs = span, detailVols = LoopTiers.DETAIL - 1)
            val elapsed = testScheduler.currentTime - t0
            val picked = Logic.pickLoop(lv.frames(L2.REF), Logic.TDWR_SCANS_LONG, L2.REF, false, n, Logic.Loop.STEP_MS)
            assertEquals("n=$n conc=$conc loaded full $n frames", n, picked.frames.size)
            return Triple(reqs.get(), bytes.get(), elapsed)
        }

        for (n in listOf(14, 21)) {
            val (req11, bytes11, ms11) = runColdLoad(n, 1)
            val (req12, bytes12, ms12) = runColdLoad(n, L2Live.BACKFILL_CONCURRENCY)
            println("V0712 Item4 measurement n=$n: 0.7.11(conc=1) reqs=$req11 bytes=$bytes11 virtualMs=$ms11 | 0.7.12(conc=${L2Live.BACKFILL_CONCURRENCY}) reqs=$req12 bytes=$bytes12 virtualMs=$ms12")
            assertEquals("n=$n zero extra requests", req11, req12)
            assertEquals("n=$n zero extra bytes", bytes11, bytes12)
            assertTrue("n=$n 0.7.12 (${ms12}ms) must be > 2x faster than 0.7.11 (${ms11}ms)", ms12 <= ms11 / 2)
        }

        // Loop-length switch reuse: 14 -> 21 fetches only the 7 added volumes; 21 -> 14 fetches 0
        val fb = V036Test.FakeBuckets("KTLX")
        for (i in 0 until 22) {
            val st = now - 60_000L - i * cadenceMs
            val name = fmt.format(Instant.ofEpochMilli(st))
            val recs = Synth.records("KTLX", Synth.nexradCuts(st, 360_000L))
            if (i == 0 || i == 1) {
                val idx = if (i == 1) 600 else 601
                val ch = Synth.chunks("KTLX", st, recs)
                fb.vols[idx] = name to ch; fb.avail[idx] = ch.size
            } else {
                fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
            }
        }
        val reqs = AtomicInteger(0)
        val metRange: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
            reqs.incrementAndGet(); fb.range(u, a, b)
        }
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, metRange, clock = { now })
        lv.step()
        val span14 = Logic.Loop.backfillSpan(14, cadenceMs)
        lv.loopSpanMs = span14 + cadenceMs
        lv.backfill(13, spanMs = span14, detailVols = LoopTiers.DETAIL - 1)
        // Two live volumes (vols[600], vols[601]) fill prev, so count = 13 (n - 1) is the requested count
        val reqAfter14 = reqs.get()
        assertEquals(13, reqAfter14)

        reqs.set(0)
        val span21 = Logic.Loop.backfillSpan(21, cadenceMs)
        lv.loopSpanMs = span21 + cadenceMs
        lv.backfill(20, spanMs = span21, detailVols = LoopTiers.DETAIL - 1)
        assertEquals("14 -> 21 fetches only the 7 newly needed older volumes", 7, reqs.get())

        reqs.set(0)
        lv.loopSpanMs = span14 + cadenceMs
        lv.backfill(13, spanMs = span14, detailVols = LoopTiers.DETAIL - 1)
        assertEquals("21 -> 14 makes zero network fetches", 0, reqs.get())
    }

    /** B1: One failing archive download in the 4-wide window must not cancel newer sibling downloads or lose
     *  completed volumes before it; newer volumes are saved in order and the error is raised at the failing slot. */
    @Test fun r1_oneFailingVolumeKeepsTheNewerVolumesInItsWindow() = runTest {
        val now = Instant.parse("2026-12-01T18:00:00Z").toEpochMilli()
        val cadenceMs = 413_000L
        val fb = V036Test.FakeBuckets("KTLX")
        val names = ArrayList<String>()
        for (i in 0 until 6) {
            val st = now - 60_000L - i * cadenceMs
            val name = fmt.format(Instant.ofEpochMilli(st))
            names += name
            val recs = Synth.records("KTLX", Synth.nexradCuts(st, 360_000L))
            if (i == 0) {
                val ch = Synth.chunks("KTLX", st, recs)
                fb.vols[500] = name to ch; fb.avail[500] = ch.size
            } else {
                fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
            }
        }
        val failingKey = names[3] // wi == 2 in newest-first order (same 4-wide window as wi=0,1)
        val failRange: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
            if (u.contains(failingKey)) {
                if (a == 0L) {
                    delay(5)
                    val (bytes, tot) = fb.range(u, a, a + 1499) // chunk 1 succeeds (partial 1500 bytes)
                    bytes.copyOf(minOf(bytes.size, 1500)) to tot
                } else {
                    delay(5)
                    throw IOException("simulated mid-stream 503 on $failingKey")
                }
            } else {
                delay(40)
                fb.range(u, a, b)
            }
        }
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, failRange, clock = { now })
        lv.step()
        val published = ArrayList<Int>()
        var caught: Throwable? = null
        try {
            lv.backfill(5, spanMs = 5 * cadenceMs, detailVols = LoopTiers.DETAIL - 1, onFile = {
                published += lv.hist.values.count { it.data.isNotEmpty() }
            })
        } catch (t: IOException) {
            caught = t
        }
        assertNotNull("failing volume rethrows IOException", caught)
        assertTrue("newer volumes wi=0,1 saved before wi=2 failed: saved=${published}", published.containsAll(listOf(1, 2)))
        assertTrue("hist kept both newer volumes: ${lv.hist.keys}", lv.hist[names[1]]?.data?.isNotEmpty() == true && lv.hist[names[2]]?.data?.isNotEmpty() == true)
        assertEquals("partial bytes on failing volume wi=2 are preserved", 1500, lv.hist[failingKey]?.data?.size)
    }

    /** B2: Real DiskCache + CachedRange accessed by 4 concurrent backfill workers on Dispatchers.Default; second run
     *  hits 100% cache with zero network misses and identical frame bytes. */
    @Test fun r1_cachedRangeConcurrentBackfillIsThreadSafeAndHitsCacheOnSecondRun() {
        val now = Instant.parse("2026-12-01T18:00:00Z").toEpochMilli()
        val cadenceMs = 413_000L
        val fb = V036Test.FakeBuckets("KTLX")
        for (i in 0 until 10) {
            val st = now - 60_000L - i * cadenceMs
            val name = fmt.format(Instant.ofEpochMilli(st))
            val recs = Synth.records("KTLX", Synth.nexradCuts(st, 360_000L))
            if (i == 0 || i == 1) {
                val idx = if (i == 1) 700 else 701
                val ch = Synth.chunks("KTLX", st, recs)
                fb.vols[idx] = name to ch; fb.avail[idx] = ch.size
            } else {
                fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
            }
        }
        val dir = Files.createTempDirectory("radar-cache-b2").toFile()
        try {
            val dc = DiskCache(dir, 50_000_000L, 3_600_000L, clock = { now })
            val cr1 = CachedRange(dc, Dispatchers.IO, fb.range)
            val lv1 = L2Live("KTLX", 0.5f, fb.fetch, fb.text, { u, a, b -> cr1.range(u, a, b) }, clock = { now })
            runBlocking(Dispatchers.Default) {
                lv1.step()
                lv1.backfill(8, spanMs = 8 * cadenceMs, detailVols = LoopTiers.DETAIL - 1)
            }
            assertTrue("first run fetched from network", cr1.misses.get() >= 8)
            assertEquals("first run had 0 cache hits", 0L, cr1.hits.get())
            val bytes1 = lv1.hist.mapValues { it.value.data.contentHashCode() }

            val cr2 = CachedRange(dc, Dispatchers.IO, { _, _, _ -> throw AssertionError("unexpected network miss on cached 2nd run") })
            val lv2 = L2Live("KTLX", 0.5f, fb.fetch, fb.text, { u, a, b -> cr2.range(u, a, b) }, clock = { now })
            runBlocking(Dispatchers.Default) {
                lv2.step()
                lv2.backfill(8, spanMs = 8 * cadenceMs, detailVols = LoopTiers.DETAIL - 1)
            }
            assertEquals("second run had 0 network misses", 0L, cr2.misses.get())
            assertTrue("second run served all archive volumes from cache", cr2.hits.get() >= 8)
            assertEquals("identical archive payload bytes", bytes1, lv2.hist.mapValues { it.value.data.contentHashCode() })
        } finally {
            dir.deleteRecursively()
        }
    }

    /** S3 (Gemini Bug 1): Extending an already-partial Hist (initBytes.isNotEmpty()) adopts the worker's already-parsed
     *  L2.Parser instead of throwing it away and re-parsing chunks outside parseLock. */
    @Test fun r1_partialExtensionAdoptsWorkerParserWithoutDoubleParse() = runBlocking(Dispatchers.Default) {
        val now = Instant.parse("2026-12-01T18:00:00Z").toEpochMilli()
        val cadenceMs = 413_000L
        val fb = V036Test.FakeBuckets("KTLX")
        val names = ArrayList<String>()
        for (i in 0 until 5) {
            val st = now - 60_000L - i * cadenceMs
            val name = fmt.format(Instant.ofEpochMilli(st))
            names += name
            val recs = Synth.records("KTLX", Synth.nexradCuts(st, 360_000L))
            if (i == 0) {
                val ch = Synth.chunks("KTLX", st, recs)
                fb.vols[500] = name to ch; fb.avail[500] = ch.size
            } else {
                fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
            }
        }
        val feeds = AtomicInteger(0)
        val fedBytes = AtomicInteger(0)
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now }).apply {
            feedHook = { st, b -> if (st == names[1]) { feeds.incrementAndGet(); fedBytes.addAndGet(b.size) } }
        }
        lv.step()
        // Seed volume names[1] as a partial unfinished retired volume (first 500 bytes, total == null)
        val full1 = fb.archive[fb.archiveKey(names[1])]!!
        val partial = lv.Hist(fb.archiveKey(names[1])).apply {
            retired = true
            data = full1.copyOf(500)
            total = null
            parser.feed(data)
        }
        lv.hist[names[1]] = partial
        val oldParser = partial.parser

        lv.backfill(1, spanMs = cadenceMs, detailVols = LoopTiers.DETAIL - 1)
        val updated = lv.hist[names[1]]!!
        assertEquals("extended to full file bytes", full1.size, updated.data.size)
        assertNotSame("partial extension adopts worker parser instead of discarding and double-parsing", oldParser, updated.parser)
        assertEquals("parsed exactly twice (initBytes once + remaining once, no double-parse)", 2, feeds.get())
        assertEquals("total parsed bytes == full1.size (no duplicate feed)", full1.size, fedBytes.get())
        assertTrue("extended volume decoded 0.5° cut", L2.sweepsNear(updated.vol, 0.5f, L2.REF).isNotEmpty())
    }

    /** S2: Jittered start times (±45 s) on cold start (prev == null) with 1 missing-tilt volume: verifies whether
     *  keepFrom and frames() age limits preserve the extra (count + 1)-th archive volume. */
    @Test fun r1_prevNullSlackWithJitteredStartTimes() = runTest {
        val now = Instant.parse("2026-12-01T18:00:00Z").toEpochMilli()
        val cadenceMs = 413_000L
        val jitters = longArrayOf(0L, -35_000L, 40_000L, -25_000L, 30_000L, -40_000L, 20_000L, -30_000L, 35_000L, -20_000L, 45_000L, -35_000L, 25_000L, -40_000L, 35_000L, 45_000L)
        for (n in listOf(14, 21)) {
            val fb = V036Test.FakeBuckets("KTLX")
            for (i in 0 until n + 2) {
                val jitter = if (i == n) 45_000L else jitters[i % jitters.size]
                val st = now - 60_000L - i * cadenceMs - jitter
                val name = fmt.format(Instant.ofEpochMilli(st))
                val cuts = if (i == 4) listOf(Synth.CutSpec(1.5f, 1, st, st + 25_000)) else Synth.nexradCuts(st, 360_000L)
                val recs = Synth.records("KTLX", cuts)
                if (i == 0) {
                    val ch = Synth.chunks("KTLX", st, recs)
                    fb.vols[500] = name to ch; fb.avail[500] = ch.size
                } else {
                    fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
                }
            }
            val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
            lv.step()
            assertNull(lv.prev)
            repeat(2) {
                val grid = Logic.Loop.stepFor(lv.frames(L2.REF).map { it.third.t1 }, Logic.Loop.STEP_MS)
                val span = Logic.Loop.backfillSpan(n, grid)
                lv.loopSpanMs = span + grid
                lv.backfill(n - 1, spanMs = span, detailVols = LoopTiers.DETAIL - 1)
            }
            val picked = Logic.pickLoop(lv.frames(L2.REF), Logic.TDWR_SCANS_LONG, L2.REF, false, n, Logic.Loop.STEP_MS)
            assertEquals("n=$n with jittered start times and 1 missing-tilt archive volume recovers all $n frames", n, picked.frames.size)
        }
    }

    /** r3 #1 (B1 resumed-prefix path): If re-parsing initBytes on a resumed volume throws, the error is captured
     *  inside fetchOne so sibling newer volumes in the window still finish and save cleanly. */
    @Test fun r3_badPrefixInFetchOneIsolatesErrorAndKeepsSiblings() = runTest {
        val now = Instant.parse("2026-12-01T18:00:00Z").toEpochMilli()
        val cadenceMs = 413_000L
        val fb = V036Test.FakeBuckets("KTLX")
        val names = ArrayList<String>()
        for (i in 0 until 5) {
            val st = now - 60_000L - i * cadenceMs
            val name = fmt.format(Instant.ofEpochMilli(st))
            names += name
            val recs = Synth.records("KTLX", Synth.nexradCuts(st, 360_000L))
            if (i == 0) {
                val ch = Synth.chunks("KTLX", st, recs)
                fb.vols[500] = name to ch; fb.avail[500] = ch.size
            } else {
                fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
            }
        }
        val badKey = names[3] // wi == 2
        val badPrefix = ByteArray(123) { 0x7A }
        val slowRange: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
            delay(40)
            fb.range(u, a, b)
        }
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, slowRange, clock = { now }).apply {
            feedHook = { _, b -> if (b === badPrefix) throw IllegalStateException("simulated corrupt prefix") }
        }
        lv.step()
        lv.hist[badKey] = lv.Hist(fb.archiveKey(badKey)).apply {
            retired = true; data = badPrefix; total = null
        }
        var caught: IllegalStateException? = null
        try {
            lv.backfill(4, spanMs = 4 * cadenceMs, detailVols = LoopTiers.DETAIL - 1)
        } catch (e: IllegalStateException) {
            caught = e
        }
        // 0.8.0 (B2): a decode failure no longer ends the pass; the bad volume is backed off (0.7.12–0.7.15: rethrown)
        assertNull("bad prefix no longer rethrows (0.8.0 B2 bad-file backoff)", caught)
        assertTrue("the failing slot is backed off", lv.badSkipped(badKey))
        assertTrue("newer sibling volumes wi=0,1 still finished and saved",
            lv.hist[names[1]]?.data?.isNotEmpty() == true && lv.hist[names[2]]?.data?.isNotEmpty() == true)
    }

    /** r3 #3: Two archive keys within NEAR_MS (5 s apart) map to one Hist and must produce only one download so
     *  their bytes never interleave and h.parser always matches h.data. */
    @Test fun r3_nearDuplicateArchiveKeysShareOneHistAndDownloadOnce() = runTest {
        val now = Instant.parse("2026-12-01T18:00:00Z").toEpochMilli()
        val cadenceMs = 413_000L
        val fb = V036Test.FakeBuckets("KTLX")
        val stCur = now - 60_000L
        val ch = Synth.chunks("KTLX", stCur, Synth.records("KTLX", Synth.nexradCuts(stCur, 360_000L)))
        val curName = fmt.format(Instant.ofEpochMilli(stCur))
        fb.vols[500] = curName to ch; fb.avail[500] = ch.size

        val stA = stCur - cadenceMs
        val stB = stA + 5_000L // 5 s apart (< NEAR_MS = 15 s)
        val keyA = fb.archiveKey(fmt.format(Instant.ofEpochMilli(stA)))
        val keyB = fb.archiveKey(fmt.format(Instant.ofEpochMilli(stB)))
        val bytesA = Synth.file("KTLX", stA, Synth.records("KTLX", Synth.nexradCuts(stA, 360_000L)))
        val bytesB = Synth.file("KTLX", stB, Synth.records("KTLX", Synth.nexradCuts(stB, 360_000L)))
        fb.archive[keyA] = bytesA
        fb.archive[keyB] = bytesB

        val fetchedUrls = ArrayList<String>()
        val countingRange: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
            synchronized(fetchedUrls) { fetchedUrls += u }
            delay(20)
            fb.range(u, a, b)
        }
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, countingRange, clock = { now })
        lv.step()
        lv.backfill(2, spanMs = 2 * cadenceMs, detailVols = LoopTiers.DETAIL - 1)

        assertEquals("only one download ran for the two <15 s keys: $fetchedUrls", 1, fetchedUrls.size)
        assertTrue("newest key ($keyB) won", fetchedUrls[0].endsWith(keyB))
        assertEquals("single Hist entry created", 1, lv.hist.size)
        val h = lv.hist.values.single()
        assertEquals("Hist data matches newest key bytes exactly", bytesB.size, h.data.size)
        assertArrayEquals("Hist data byte-for-byte equal to newest key", bytesB, h.data)
        assertTrue("parser matches data and decoded 0.5° cut", L2.sweepsNear(h.vol, 0.5f, L2.REF).isNotEmpty())
    }
}
