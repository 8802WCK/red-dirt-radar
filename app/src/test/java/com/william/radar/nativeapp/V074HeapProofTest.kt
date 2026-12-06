package com.william.radar.nativeapp

import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.management.ManagementFactory
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/** 0.7.4: the 200-frame loop's memory, measured on the box through the real RadarVm + L2Live + renderers.
 *
 *  A fake NEXRAD feed (V036Test.FakeBuckets) serves 206 synthetic KTLX volumes 4.5 min apart over two UTC days (205 in
 *  the archive bucket, the newest as live chunks). Each volume's 0.5° cut is full size, 720 radials × 1832 gates of
 *  REF (the size of a real 0.5° surveillance cut to 460 km), with three storm cells that move from volume to volume and
 *  a clear-air ring near the radar; the higher cuts are small. The map is simulated as MapController does it: every
 *  detail frame's bitmaps are reported uploaded (and dropped) as soon as they appear.
 *
 *  Measured: Java heap after full GCs, sampled every 250 ms while the loop loads (peak) and after it is complete
 *  (retained), minus the heap with the fake feed built, nothing loaded and the shared decoder pool / geo tables empty. The 0.7.3 design (every frame a detail frame,
 *  every volume decoded and kept) is measured the same way at 25 frames for comparison. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V074HeapProofTest {
    private val icao = "KTLX"
    /** 2026-11-23 08:00 UTC: a 200-frame loop reaches back into Nov 22 (two archive days). */
    private val now = java.time.Instant.parse("2026-11-23T08:00:00Z").toEpochMilli()
    private val step = 270_000L
    private fun storm(k: Int, r: Int, g: Int): Int {
        var best = 0.0
        for (i in 0 until 3) {
            val ca = (100 + i * 230 + k * 0.6) % 720; val cg = 300 + i * 420 + (k * 2) % 200
            val da = min(abs(r - ca), 720 - abs(r - ca))
            val d = hypot(g * da * 0.5 * Math.PI / 180.0, (g - cg).toDouble())   // gates
            best = maxOf(best, 58.0 - d * 0.22)
        }
        if (g < 160) best = maxOf(best, 6.0 + (r * 7 + g * 13) % 9)
        return if (best < 5) 0 else minOf(255, (66 + 2 * best).toInt())
    }
    private fun volume(start: Long, k: Int, vcp: Boolean = false): Pair<List<Synth.Record>, ByteArray> {
        // r1 (Claude T2): the 0.5° cut also carries VEL (same size), so a REF → VEL switch has data to restore
        val recs = Synth.records(icao, Synth.nexradCuts(start), perRecord = 120, shape = { c -> if (c.elNum == 1) 720 to 1832 else 360 to 8 },
            raw = { c, r, g -> if (c.elNum == 1) storm(k, r, g) else 80 },
            vel = { c -> if (c.elNum == 1) { r: Int, g: Int -> if (storm(k, r, g) > 0) (129 + (r % 360 - 180) / 6 + g % 7).coerceIn(2, 255) else 0 } else null },
            rho = { c -> if (c.elNum == 1) { _: Int, g: Int -> if (g < 160) 150 else 230 } else null }, rhoGates = 1192,
            vcp = if (vcp) Synth.nexradCuts(start).map { it.el } else null)   // 0.8.0 (A1): the live volumes carry their VCP
        return recs to Synth.file(icao, start, recs)
    }
    private fun fmt(ms: Long) = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(ms))
    /** 205 archive volumes + the newest as live chunks. 0.8.0 (A1): the second newest is live chunks too (it was an
     *  archive volume), so the first poll holds the previous volume back and the backfill pulls it beside its workers. */
    private fun feed(): V036Test.FakeBuckets {
        val fb = V036Test.FakeBuckets(icao)
        val newestStart = now - 6 * 60_000L
        val made = (0..205).toList().parallelStream().map { i -> val st = newestStart - i * step; Triple(i, st, volume(st, 205 - i, vcp = i <= 1)) }.toList()
        for ((i, st, v) in made) {
            if (i <= 1) { val ch = Synth.chunks(icao, st, v.first); fb.vols[500 - i] = fmt(st) to ch; fb.avail[500 - i] = ch.size }
            else fb.archive[fb.archiveKey(fmt(st))] = v.second
        }
        return fb
    }
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun usedAfterGc(): Long { repeat(3) { System.gc(); Thread.sleep(40) }; val r = Runtime.getRuntime(); return r.totalMemory() - r.freeMemory() }
    /** The map: every detail frame with bitmaps is uploaded (bitmaps dropped), as MapController.uploadLoop does. */
    private fun mapUploads(vm: RadarVm) { val up = vm.l2Frames.filter { !it.isLite && !it.released }.map { it.key }; if (up.isNotEmpty()) vm.onL2Uploaded(up, emptyList()) }

    class Run(val frames: Int, val lite: Int, val liteBytes: Long, val decoded: Int, val peakMb: Double, val retainedMb: Double, val seconds: Double, val dlMb: Double,
              val sw: Switch? = null, val besidePrev: Int = 0)
    /** r1 (Claude T2): what a REF → VEL switch on the loaded loop cost: peak heap during the restore (same baseline),
     *  the most history volumes decoded at once, the bytes read again, the frames after it, and whether the header said
     *  "loading" meanwhile. */
    class Switch(val frames: Int, val velFrames: Int, val peakMb: Double, val maxDecoded: Int, val rereadMb: Double, val seconds: Double, val sawLoading: Boolean)
    private fun settled(vm: RadarVm, made: L2Live?, loop: Int, prod: Int) =
        vm.l2Loading == null && vm.l2Frames.size >= loop - 5 && made?.restoreWanted == false && vm.l2Frames.all { it.prod == prod }
    /** r3 (Claude #1): [realCache] = backfill reads go through the app's CachedRange over a DiskCache in a temp folder
     *  (r2 measured with no CachedRange, so its in-memory blob copies were outside the proof); [learn] = learned pieces. */
    private fun load(loop: Int, detail: Int, fb: V036Test.FakeBuckets, switchToVel: Boolean = false, hideNonWeather: Boolean = true,
                     realCache: Boolean = false, learn: Boolean = true): Run {
        var made: L2Live? = null
        val dir = if (realCache) java.nio.file.Files.createTempDirectory("heap-l2").toFile() else null
        // r4 (Gemini): the app's bounded write-behind thread (r3 used a synchronous put, so putAsync + pending were outside the proof)
        val wr = if (realCache) Caches.l2Writer() else null
        val cr = dir?.let { CachedRange(DiskCache(it, Caches.l2BytesFor(loop), Caches.L2_MAX_AGE_MS, writer = wr)) { u, a, b -> fb.range(u, a, b) } }
        val vm = RadarVm().also { vm -> vm.heapMax = 268_000_000L; vm.detailN = detail
            vm.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, cr?.let { c -> { u: String, a: Long, b: Long -> c.range(u, a, b) } } ?: fb.range, clock = { now }, log = log)
                .also { it.learnPieces = learn; it.afterBackfill = { cr?.clearMem() }; made = it } } }
        // each run starts with the process-wide caches empty (decoder buffer pool, geo lookup tables), so a run counts
        // its own; otherwise the second run measured inherits the first run's caches in its baseline
        L2.clearGeoLuts(); repeat(DecodePool.MAX + 1) { DecodePool.take(0) }
        idle(); val base = usedAfterGc()
        val peak = java.util.concurrent.atomic.AtomicLong(0L); val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val sampler = Thread { while (!stop.get()) { peak.accumulateAndGet(usedAfterGc()) { a, b -> maxOf(a, b) }; Thread.sleep(250) } }.apply { isDaemon = true; start() }
        val t0 = System.nanoTime()
        try {
            vm.configureL2(true, icao, 35.333, -97.278, L2.REF, 0.5f, loop, true, null, hideNonWeather = hideNonWeather)
            TestIdle.until(12 * 60_000L, tick = { idle(); mapUploads(vm) }) { settled(vm, made, loop, L2.REF) }
            idle(); mapUploads(vm); idle()
            val secs = (System.nanoTime() - t0) / 1e9
            stop.set(true); sampler.join()
            val retained = usedAfterGc() - base
            val lv = made!!
            var sw: Switch? = null
            if (switchToVel) {
                // r1 (Claude T2): REF → VEL on the full loop: every archive frame must be read and drawn again (restore)
                val peak2 = java.util.concurrent.atomic.AtomicLong(0L); val stop2 = java.util.concurrent.atomic.AtomicBoolean(false)
                val maxDec = java.util.concurrent.atomic.AtomicInteger(0)
                val s2 = Thread { while (!stop2.get()) { peak2.accumulateAndGet(usedAfterGc()) { a, b -> maxOf(a, b) }
                    maxDec.accumulateAndGet(lv.decodedHist) { a, b -> maxOf(a, b) }; Thread.sleep(250) } }.apply { isDaemon = true; start() }
                val dl0 = lv.downloaded; val t1 = System.nanoTime(); var sawLoading = false
                vm.configureL2(true, icao, 35.333, -97.278, L2.VEL, 0.5f, loop, true, null)
                TestIdle.until(12 * 60_000L, tick = {
                    idle(); mapUploads(vm)
                    if (vm.l2Loading != null) sawLoading = true
                    maxDec.accumulateAndGet(lv.decodedHist) { a, b -> maxOf(a, b) }
                }) { settled(vm, made, loop, L2.VEL) }
                idle(); mapUploads(vm); idle()
                stop2.set(true); s2.join()
                sw = Switch(vm.l2Frames.size, vm.l2Frames.count { it.prod == L2.VEL }, (peak2.get() - base) / 1e6, maxDec.get(),
                    (lv.downloaded - dl0) / 1e6, (System.nanoTime() - t1) / 1e9, sawLoading)
                println("V074 heap REF → VEL at $loop frames (realCache=$realCache learn=$learn): ${sw.frames} frames (${sw.velFrames} VEL), peak +${"%.0f".format(sw.peakMb)} MB during the restore, " +
                    "at most ${sw.maxDecoded} history volumes decoded, ${"%.1f".format(sw.rereadMb)} MB read again (no disk cache in unit tests: worst case), " +
                    "${"%.0f".format(sw.seconds)} s, loading shown=${sw.sawLoading} · ${vm.diagExtraLines().last()}")
            }
            val r = Run(vm.l2Frames.size, vm.l2Frames.count { it.isLite }, vm.l2Frames.sumOf { it.lite?.bytes?.toLong() ?: 0L },
                lv.decodedHist, (peak.get() - base) / 1e6, retained / 1e6, secs, lv.downloaded / 1e6, sw, lv.prevBeside)
            println("V074 heap loop=$loop detail=$detail nw=$hideNonWeather: ${r.frames} frames (${r.lite} archive, ${"%.1f".format(r.liteBytes / 1e6)} MB images), " +
                "${r.decoded} history volumes decoded, peak +${"%.0f".format(r.peakMb)} MB, retained +${"%.0f".format(r.retainedMb)} MB, " +
                "${"%.0f".format(r.seconds)} s, ${"%.0f".format(r.dlMb)} MB read · ${vm.diagExtraLines().last()}")
            return r
        } finally { stop.set(true); vm.configureL2(false, icao, 35.333, -97.278, L2.REF, 0.5f, loop, true, null); idle(); wr?.shutdownNow(); dir?.deleteRecursively() }
    }

    /** r3 (Claude #1): the REF → VEL restore at 200 frames through the real Range cache, and (no cache) with learned
     *  pieces off, to explain r2's +200 → +211 MB. */
    @Test fun twoHundredFramesFitThePhoneHeapThroughTheRealRangeCache() {
        val fb = feed()
        val real = load(200, LoopTiers.DETAIL, fb, switchToVel = true, realCache = true).sw!!
        val noLearn = load(200, LoopTiers.DETAIL, fb, switchToVel = true, learn = false).sw!!
        println("r3 heap REF → VEL peak: real cache +${"%.0f".format(real.peakMb)} MB (margin ${"%.0f".format(225.0 - real.peakMb)} MB), " +
            "no cache learn off +${"%.0f".format(noLearn.peakMb)} MB; parse concurrency ${L2Live.PARSE_CONCURRENCY}")
        assertTrue("real cache: ≥ 195 frames after the switch: ${real.frames}", real.frames >= 195)
        assertTrue("peak heap during the restore through the real cache ≤ 225 MB: ${real.peakMb}", real.peakMb <= 225.0)
        assertTrue("learn off: ≥ 195 frames: ${noLearn.frames}", noLearn.frames >= 195)
        assertTrue("learn off peak ≤ 225 MB: ${noLearn.peakMb}", noLearn.peakMb <= 225.0)
    }
    @Test fun twoHundredFramesFitThePhoneHeap() {
        val fb = feed()
        println("V074 heap feed: ${fb.archive.size} archive volumes, ${fb.archive.values.sumOf { it.size } / 1_000_000} MB compressed; max heap ${ManagementFactory.getMemoryMXBean().heapMemoryUsage.max / 1_000_000} MB")
        val new = load(200, LoopTiers.DETAIL, fb, switchToVel = true)
        assertTrue("200-frame loop holds ≥ 195 frames: ${new.frames}", new.frames >= 195)
        assertTrue("0.8.0 (A1): the measured load pulled the previous volume beside the backfill: ${new.besidePrev}", new.besidePrev >= 1)
        assertEquals("detail tier = newest 10", new.frames - LoopTiers.DETAIL, new.lite)
        assertTrue("archive images within the budget (${new.liteBytes})", new.liteBytes <= LoopTiers.liteBudget(268_000_000L))
        assertTrue("decoded history ≤ detail tier + 2: ${new.decoded}", new.decoded <= LoopTiers.DETAIL + 2)
        assertTrue("retained heap for 200 frames ≤ 125 MB (with 1192-gate RHO on 10 detail vols): ${new.retainedMb}", new.retainedMb <= 125.0)
        assertTrue("peak heap while loading 200 frames ≤ 180 MB (phone limit 268 MB): ${new.peakMb}", new.peakMb <= 180.0)
        // r1 (Claude T2): the REF → VEL switch at 200 frames comes back whole, within the same heap bounds and decoded limit
        val sw = new.sw!!
        assertTrue("after REF → VEL the 200-frame loop holds ≥ 195 frames: ${sw.frames}", sw.frames >= 195)
        assertEquals("every frame is VEL after the switch", sw.frames, sw.velFrames)
        assertTrue("decoded history during the restore ≤ detail tier + 2: ${sw.maxDecoded}", sw.maxDecoded <= LoopTiers.DETAIL + 2)
        assertTrue("peak heap during the restore ≤ 225 MB (268 MB phone limit; with 1192-gate RHO): ${sw.peakMb}", sw.peakMb <= 225.0)
        assertTrue("the restore shows \"loading\" (Claude nit)", sw.sawLoading)
        // r1 (Claude T1): against the loop that already works on the Pixel (10 frames, 0.7.3): the 190 archive frames
        // (3.2 MB of images + stubs + the archive GeoLut + the decoder pool) add ≤ ~20 MB retained
        val ten = load(10, LoopTiers.DETAIL, fb)
        println("V074 heap T1: retained 200 frames +${"%.1f".format(new.retainedMb)} MB − 10 frames +${"%.1f".format(ten.retainedMb)} MB = ${"%.1f".format(new.retainedMb - ten.retainedMb)} MB")
        assertEquals("10-frame loop holds 10 frames", 10, ten.frames)
        assertTrue("retained(200) − retained(10) ≤ 20 MB: ${new.retainedMb - ten.retainedMb}", new.retainedMb - ten.retainedMb <= 20.0)
        // the 0.7.3 design (every frame a detail frame, every volume decoded and kept), 25 frames
        val old = load(25, 25, fb)
        val perFrame = old.retainedMb / old.frames
        println("V074 heap 0.7.3 design: ${"%.2f".format(perFrame)} MB retained per frame → ~${"%.0f".format(perFrame * 200)} MB at 200 frames; 0.7.4 at 200 frames: ${"%.0f".format(new.retainedMb)} MB retained, ${"%.0f".format(new.peakMb)} MB peak")
        assertTrue("0.7.4 at 200 frames holds less than the 0.7.3 design at 25", new.retainedMb < old.retainedMb)
        // 0.7.6-r2 (Claude #6): compare 200-frame RHO loop with non-weather filter OFF vs ON
        val off200 = load(200, LoopTiers.DETAIL, fb, hideNonWeather = false)
        println("V076-r2 RHO filter cost at 200 frames: ON peak +${"%.0f".format(new.peakMb)} MB / retained +${"%.0f".format(new.retainedMb)} MB / ${"%.1f".format(new.seconds)} s vs OFF peak +${"%.0f".format(off200.peakMb)} MB / retained +${"%.0f".format(off200.retainedMb)} MB / ${"%.1f".format(off200.seconds)} s")
        assertTrue("200-frame loop with filter OFF also fits heap", off200.peakMb <= 180.0 && off200.retainedMb <= 120.0)
    }
}
