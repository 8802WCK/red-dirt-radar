package com.william.radar.nativeapp

import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** 0.7.4-r1: Claude's fixes B, C and D through the real RadarVm + L2Live (the paths the review named), and the stored-fix
 *  guard through the real Prefs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V074r1VmTest {
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun mapUploads(vm: RadarVm) { val up = vm.l2Frames.filter { !it.isLite && !it.released }.map { it.key }; if (up.isNotEmpty()) vm.onL2Uploaded(up, emptyList()) }
    /** Run the view model until [done] or [maxMs]. */
    private fun runUntil(vm: RadarVm, maxMs: Long, done: () -> Boolean): Boolean =
        TestIdle.until(maxMs, tick = { idle(); mapUploads(vm) }, done = done)
    /** Run until the frame list is non-empty, of [prod], loaded, and unchanged across one full poll iteration.
     *  0.7.5-r3 (Gemini/Claude): a completion signal (vm.pollTicks.get()) instead of a 4 s wall-clock quiet window. */
    private fun settle(vm: RadarVm, lv: () -> L2Live?, prod: Int, maxMs: Long = 180_000L): Int {
        var last = -1; var tickAtChange = vm.pollTicks.get()
        runUntil(vm, maxMs) {
            val n = vm.l2Frames.size
            if (n != last) { last = n; tickAtChange = vm.pollTicks.get() }
            n > 0 && vm.l2Frames.all { it.prod == prod } && vm.l2Loading == null && lv()?.restoreWanted == false && vm.pollTicks.get() > tickAtChange
        }
        return vm.l2Frames.size
    }

    // ---------------------------------------------------------------- B: TDWR is never compacted
    /** Real TOKC tgftp files (Nov 2 2026, v0362 fixtures). A long loop on TDWR (asked 50 → capped at 25); then tgftp's
     *  older files go away (404, still listed: tgftp's short window) and REF → VEL: the loop must come back to the VEL
     *  frames of the data already held (all scans, 2-min grid, so the loop reaches past the 10 detail frames), the same count a cold VEL start gets with every file served. 0.7.4 compacted
     *  the archive-tier TDWR volumes; their re-read 404'd and they left the loop for good. */
    @Test fun tdwrProductSwitchKeepsItsFramesWhenTgftpMovesOn() {
        val dir = File(Fix.L2, "v0362/tgftp")
        Fix.require("TOKC tgftp files Nov 2 2026 (v0362)", dir.isDirectory)
        val fs = V0362Replay().load()
        val now = fs.last().start + 8 * 60_000L
        var window = false   // true: only the two newest files are still served
        fun served(f: V0362Replay.F) = !window || f in fs.takeLast(2)
        val text: suspend (String) -> String = { _ -> fs.joinToString("\n") { "${it.bytes.size} ${it.name}" } }
        val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
            val f = fs.first { it.name == u.substringAfterLast('/') }; if (!served(f)) throw HttpError(404)
            if (a >= f.bytes.size) ByteArray(0) to a else f.bytes.copyOfRange(a.toInt(), minOf(f.bytes.size.toLong(), b + 1).toInt()) to f.bytes.size.toLong() }
        fun vm(): Pair<RadarVm, () -> L2Live?> { var made: L2Live? = null
            val v = RadarVm().also { it.heapMax = 268_000_000L; it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, { throw HttpError(404) }, text, range, clock = { now }, log = log).also { l -> made = l } } }
            return v to { made } }
        // reference: a cold VEL start with every file served
        val (ref, refLv) = vm()
        ref.configureL2(true, "TOKC", 35.276, -97.510, L2.VEL, 0.5f, 50, true, null, stepMs = Logic.Loop.RAPID_STEP_MS, tdwrScanMode = Logic.TDWR_SCANS_ALL)
        val want = settle(ref, refLv, L2.VEL); ref.configureL2(false, "TOKC", 35.276, -97.510, L2.VEL, 0.5f, 50, true, null, stepMs = Logic.Loop.RAPID_STEP_MS, tdwrScanMode = Logic.TDWR_SCANS_ALL); idle()
        // the loop under test: REF, then tgftp moves on, then VEL
        val (v, lvOf) = vm()
        v.configureL2(true, "TOKC", 35.276, -97.510, L2.REF, 0.5f, 50, true, null, stepMs = Logic.Loop.RAPID_STEP_MS, tdwrScanMode = Logic.TDWR_SCANS_ALL)
        val nRef = settle(v, lvOf, L2.REF)
        val lv = lvOf()!!
        println("V074r1 TOKC: REF loop $nRef frames (asked 50, TDWR cap ${LoopLen.TDWR_MAX}), ${lv.hist.size} history files, ${lv.hist.values.count { it.compact != null }} compacted; VEL reference $want frames")
        assertTrue("TDWR loop capped at ${LoopLen.TDWR_MAX}: $nRef", nRef in 9..LoopLen.TDWR_MAX)
        assertTrue("more frames than the detail tier, so 0.7.4 would have compacted: $nRef", nRef > LoopTiers.DETAIL)
        assertEquals("no TDWR volume is compacted", 0, lv.hist.values.count { it.compact != null })
        window = true
        val dl0 = lv.downloaded
        v.configureL2(true, "TOKC", 35.276, -97.510, L2.VEL, 0.5f, 50, true, null, stepMs = Logic.Loop.RAPID_STEP_MS, tdwrScanMode = Logic.TDWR_SCANS_ALL)
        val nVel = settle(v, lvOf, L2.VEL)
        println("V074r1 TOKC: after REF → VEL with only the 2 newest files served: $nVel frames (reference $want), restored ${lv.restoredVolumes}, read ${(lv.downloaded - dl0) / 1000} kB")
        assertEquals("frame count recovers to what the held data serves", want, nVel)
        assertEquals("nothing sent back for reading", 0, lv.restoredVolumes)
        v.configureL2(false, "TOKC", 35.276, -97.510, L2.VEL, 0.5f, 50, true, null, stepMs = Logic.Loop.RAPID_STEP_MS, tdwrScanMode = Logic.TDWR_SCANS_ALL); idle()
    }

    // ---------------------------------------------------------------- C: SRV motion change keeps the archive tier
    private val now = java.time.Instant.parse("2026-11-23T08:00:00Z").toEpochMilli()
    /** 57 synthetic KTLX volumes (REF + VEL in the 0.5° cut), the newest live. */
    private fun feed(): V036Test.FakeBuckets {
        val icao = "KTLX"; val step = 270_000L
        val fb = V036Test.FakeBuckets(icao)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(java.time.ZoneOffset.UTC)
        val newestStart = now - 6 * 60_000L
        for (i in 0..56) { val st = newestStart - i * step
            val recs = Synth.records(icao, Synth.nexradCuts(st), radials = 360, gates = 120,
                vel = { c -> if (c.elNum == 1) { r: Int, g: Int -> (129 + (r % 90) - 45 + g % 5).coerceIn(2, 255) } else null })
            if (i == 0) { val ch = Synth.chunks(icao, st, recs); fb.vols[500] = fmt.format(java.time.Instant.ofEpochMilli(st)) to ch; fb.avail[500] = ch.size }
            else fb.archive[fb.archiveKey(fmt.format(java.time.Instant.ofEpochMilli(st)))] = Synth.file(icao, st, recs) }
        return fb
    }
    @Test fun srvMotionChangeKeepsTheArchiveFrames() {
        val icao = "KTLX"; val fb = feed()
        var made: L2Live? = null
        val vm = RadarVm().also { it.heapMax = 268_000_000L
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log).also { l -> made = l } } }
        val m1 = L2.Motion.fromDirSpeed(240.0, 30.0); val m2 = L2.Motion.fromDirSpeed(250.0, 35.0)
        vm.configureL2(true, icao, 35.333, -97.278, L2.P_SRV, 0.5f, 50, true, m1)
        val n0 = settle(vm, { made }, L2.P_SRV)
        val lv = made!!
        val lite0 = vm.l2Frames.count { it.isLite }
        // r1 (second review, opt 12): the 50-frame load drew every file but handed the list to the screen in batches
        println("V074r1 50-frame SRV load: ${vm.renderPasses} render passes, ${vm.framePosts} frame lists posted to the screen (0.7.4: one per pass)")
        assertTrue("frame lists posted in batches: ${vm.framePosts} of ${vm.renderPasses} passes", vm.framePosts * 10 <= vm.renderPasses * 6)
        assertTrue("50-frame SRV loop loaded: $n0 ($lite0 archive)", n0 >= 45 && lite0 >= 35)
        val r0 = lv.restoredVolumes; val dl0 = lv.downloaded
        // a manual nudge (the hourly automatic refresh takes the same path)
        vm.configureL2(true, icao, 35.333, -97.278, L2.P_SRV, 0.5f, 50, true, m2)
        val newSig = "%.2f,%.2f".format(m2.u, m2.v); var minFrames = n0
        val redrawn = runUntil(vm, 60_000L) { minFrames = minOf(minFrames, vm.l2Frames.size); vm.l2Frames.lastOrNull()?.sig?.contains(newSig) == true }
        runUntil(vm, 3_000L) { minFrames = minOf(minFrames, vm.l2Frames.size); false }
        println("V074r1 SRV motion change at $n0 frames: min $minFrames frames during it, restored ${lv.restoredVolumes - r0}, read ${(lv.downloaded - dl0) / 1000} kB")
        assertTrue("the detail tier follows the new motion", redrawn)
        assertEquals("no archive volume sent back for reading", r0, lv.restoredVolumes)
        assertTrue("no drop in frame count: min $minFrames < $n0", minFrames >= n0)
        assertEquals("nothing downloaded again", dl0, lv.downloaded)
        assertEquals("archive frames kept", lite0, vm.l2Frames.count { it.isLite })
        vm.configureL2(false, icao, 35.333, -97.278, L2.P_SRV, 0.5f, 50, true, m2); idle()
    }

    // ---------------------------------------------------------------- second review MEDIUM 4: the cap follows the measurement
    /** A 200-frame loop on a 128 MB heap: capped at start from the 120 kB estimate, then held in full once the real
     *  archive images are measured (0.7.4 kept the start cap for good); Level II off forgets both. */
    @Test fun loopCapRecomputedFromMeasuredImagesAndResetWhenOff() {
        val icao = "KTLX"; val fb = feed(); var made: L2Live? = null
        val vm = RadarVm().also { it.heapMax = 128_000_000L
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log).also { l -> made = l } } }
        val est = LoopTiers.cap(200, 128_000_000L, LoopTiers.LITE_EST_BYTES)
        vm.configureL2(true, icao, 35.333, -97.278, L2.REF, 0.5f, 200, true, null)
        assertEquals("capped from the estimate at start", est, vm.loopCapped)
        val n = settle(vm, { made }, L2.REF)
        println("V074r1 cap: start $est (estimate), after the load ${vm.loopCapped} (0 = not shortened), $n frames, ${vm.diagExtraLines().last()}")
        assertEquals("not shortened once real images are measured", 0, vm.loopCapped)
        assertTrue("archive frames drawn: $n", vm.l2Frames.count { it.isLite } >= 5)
        vm.configureL2(false, icao, 35.333, -97.278, L2.REF, 0.5f, 200, true, null); idle()
        assertEquals(0, vm.loopCapped)
        vm.configureL2(true, icao, 35.333, -97.278, L2.REF, 0.5f, 200, true, null)
        assertEquals("measurement forgotten with Level II off", est, vm.loopCapped)
        vm.configureL2(false, icao, 35.333, -97.278, L2.REF, 0.5f, 200, true, null); idle()
    }

    // ---------------------------------------------------------------- D: the store follows the loop
    @Test fun diskCacheFollowsTheLoopLength() {
        val d = File(System.getProperty("java.io.tmpdir"), "r1-caches-" + System.nanoTime())
        try {
            Caches.init(d) { it.run() }
            val vm = RadarVm()
            vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 200, true, null)
            assertEquals(360_000_000L, Caches.l2!!.maxBytes)
            vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 10, true, null)
            assertEquals(160_000_000L, Caches.l2!!.maxBytes)
        } finally { Caches.resetForTests(); d.deleteRecursively() }
    }

    // ---------------------------------------------------------------- nit: the stored fix
    @Test fun roughFixDoesNotOverwriteAGoodStoredFix() {
        val p = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getSharedPreferences("r1fix", 0)
        p.edit().clear().commit()
        Prefs.setLastFix(p, 35.5067, -97.7625, accM = 12f)                // GPS in Yukon
        Prefs.setLastFix(p, 35.9, -97.1, accM = 60_000f)                   // a cell-tower fix
        assertEquals(35.5067, Prefs.lastFix(p)!!.lat, 1e-4); assertEquals(12f, Prefs.lastFixAcc(p)!!, 0f)
        Prefs.setLastFix(p, 35.51, -97.76, accM = 900f)                    // a good new fix replaces it
        assertEquals(35.51, Prefs.lastFix(p)!!.lat, 1e-4); assertEquals(900f, Prefs.lastFixAcc(p)!!, 0f)
        p.edit().clear().commit()
        Prefs.setLastFix(p, 35.9, -97.1, accM = 60_000f)                   // nothing stored: a rough fix is stored
        assertEquals(35.9, Prefs.lastFix(p)!!.lat, 1e-4)
    }
}
