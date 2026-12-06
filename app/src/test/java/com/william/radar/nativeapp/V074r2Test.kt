package com.william.radar.nativeapp

import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 0.7.4-r2 (William's 0.7.4 KAMA video, Nov 24): Play during the loop's backfill must never leave the map without a radar
 *  frame. Drives the real RadarVm + L2Live (synthetic KTLX volumes) and the real MapController, with the screen's own
 *  rules (Logic.Loop.playerIdle / wantedFrame / follow, the order of MainActivity's effects: uploadLoop, then
 *  showL2Frame) and a fake map that keeps RadarMap's GPU-slot rules: a frame whose bitmaps were already dropped cannot
 *  be uploaded again (it comes back as "missing"), and a key not on the GPU keeps the frame already shown. At every
 *  screen step with a frame list, a detail slot or the archive slot must be on screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V074r2Test {
    @get:Rule val rule = createComposeRule()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private val now = java.time.Instant.parse("2026-11-23T08:00:00Z").toEpochMilli()
    /** [count] synthetic KTLX volumes (REF + VEL in the 0.5° cut), 4.5 min apart, the newest live. */
    private fun feed(count: Int): V036Test.FakeBuckets {
        val icao = "KTLX"; val step = 270_000L
        val fb = V036Test.FakeBuckets(icao)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(java.time.ZoneOffset.UTC)
        val newestStart = now - 6 * 60_000L
        for (i in 0 until count) { val st = newestStart - i * step
            val recs = Synth.records(icao, Synth.nexradCuts(st), radials = 360, gates = 120,
                vel = { c -> if (c.elNum == 1) { r: Int, g: Int -> (129 + (r % 90) - 45 + g % 5).coerceIn(2, 255) } else null })
            if (i == 0) { val ch = Synth.chunks(icao, st, recs); fb.vols[500] = fmt.format(java.time.Instant.ofEpochMilli(st)) to ch; fb.avail[500] = ch.size }
            else fb.archive[fb.archiveKey(fmt.format(java.time.Instant.ofEpochMilli(st)))] = Synth.file(icao, st, recs) }
        return fb
    }

    /** RadarMap's Level II rules (l2Batch / showL2 / showL2Lite), without MapLibre. */
    class GpuPort : MapPort by V045MapSeamTest.FakePort() {
        var slots = setOf<String>(); var liteOn = false; var liteShows = 0; var missingTotal = 0
        override var displayedL2Key: String? = null
        override fun setL2Loop(all: List<Pair<String, List<Pair<L2.Tile, Bitmap>>>>?, shown: String?): Pair<List<String>, List<String>> {
            if (all == null) { slots = emptySet(); showL2(null); return emptyList<String>() to emptyList() }
            val frames = all.filter { it.first in slots || it.second.isNotEmpty() }
            val missing = all.filter { it !in frames }.map { it.first }; missingTotal += missing.size
            slots = frames.map { it.first }.toSet(); showL2(shown)
            return frames.map { it.first } to missing
        }
        override fun showL2(key: String?) {
            displayedL2Key = when { key == null -> null; key in slots -> key; else -> displayedL2Key?.takeIf { it in slots } } }
        override fun showL2Lite(tile: L2.Tile?, bmp: Bitmap?) { liteOn = tile != null && bmp != null && !bmp.isRecycled; if (liteOn) liteShows++ }
        override fun dropL2Lite() { liteOn = false }
        val radarOnScreen: Boolean get() = displayedL2Key != null || liteOn
    }

    /** MainActivity's player and map effects, one step = one player tick. 0.7.5-r3 (Claude S1/S4): the player state is
     *  the production LoopPlayerState and the map is asked for [LoopPlayerState.wanted] (the index retargeted by scan in
     *  the same composition), then the list effect [LoopPlayerState.follow] runs: MainActivity's order, not a better one. */
    /** MainActivity's player and map effects driven by the REAL LoopPlayerEffect on Compose's virtual clock (Claude r3 #9). */
    inner class Screen(private val vm: RadarVm, private val mc: MapController, private val port: GpuPort) {
        private val st = LoopPlayerState()
        private var scansState by mutableStateOf<List<Long>>(emptyList())
        private var playingState by mutableStateOf(true)
        private var loadingState by mutableStateOf(false)
        var playing: Boolean
            get() = playingState
            set(v) { playingState = v }
        private var lastList: List<RadarVm.L2Frame>? = null; var shownKey: String? = null
        var steps = 0; var loadingSteps = 0; var playingWhileLoading = 0; var notNewestWhileLoading = 0; var advancedWhileLoading = 0
        val blanks = ArrayList<String>(); val shownKeys = LinkedHashSet<String>()
        init {
            rule.mainClock.autoAdvance = false
            rule.setContent {
                LoopPlayerEffect(st, scansState, playingState, scansState.size >= 2, true, Logic.Loop.speedMs(1), Logic.Loop.STEP_MS, loadingState)
            }
            rule.mainClock.advanceTimeByFrame()
        }
        fun step() = kotlinx.coroutines.runBlocking {
            val fr = vm.l2Frames; val loading = vm.l2Loading != null; val scans = fr.map { it.scan }
            val prevIdx = st.idx; val prevShown = st.shownScan
            scansState = scans; loadingState = loading
            Snapshot.sendApplyNotifications(); rule.waitForIdle()
            if (fr !== lastList) { lastList = fr
                val shown = fr.firstOrNull { it.key == shownKey } ?: st.wanted(fr, scans)
                mc.uploadLoop(vm, fr, true, shown?.key) }
            // Advance Compose's virtual clock until exactly one LoopPlayerEffect tick fires (no 16ms drift or 1.5s dwell stall)
            if (playing && fr.size >= 2) {
                var waited = 0L
                while (st.idx == prevIdx && st.shownScan == prevShown && waited < 2500L) {
                    rule.mainClock.advanceTimeBy(16L); rule.waitForIdle()
                    waited += 16L
                }
            } else {
                rule.mainClock.advanceTimeByFrame(); rule.waitForIdle()
            }
            val wanted = st.wanted(fr, scans)
            shownKey = mc.showL2Frame(wanted)
            steps++
            if (loading) { loadingSteps++; if (playing) playingWhileLoading++; if (wanted !== fr.lastOrNull()) { notNewestWhileLoading++; if (playing) advancedWhileLoading++ } }
            if (fr.isNotEmpty()) {
                if (!port.radarOnScreen) blanks += "step $steps: ${fr.size} frames, loading=${vm.l2Loading}, playing=$playing, wanted=${wanted?.key?.takeLast(40)}"
                shownKey?.let { shownKeys += it }
            }
        }
    }
    private fun mapWith(port: MapPort): MapController {
        val h = V045MapSeamTest.FakeHost(); val mc = MapController(h); mc.start(0.0, 0.0, {}, {}, {}); h.onReady!!(port); return mc }

    /** Load a loop of [loop] frames from [vols] volumes with Play off, tap Play once the loop shows "loading 2/…", pause
     *  and play again half way, then keep playing after the load. Returns the run's numbers. */
    private fun playDuringBackfill(loop: Int, vols: Int, expectFrames: Int) {
        val fb = feed(vols)
        val vm = RadarVm().also { it.heapMax = 268_000_000L
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log) } }
        val port = GpuPort(); val mc = mapWith(port); val sc = Screen(vm, mc, port)
        sc.playing = false
        vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, loop, true, null)
        var tapped = false; var toggled = false; var maxLoading = 0; val t0 = System.nanoTime()
        // 0.7.5-r3 (Gemini/Claude): the bound is monotonic (nanoTime) and "settled" is a completion signal: the frame
        // count unchanged across one full poll iteration (vm.pollTicks.get()), not a wall-clock quiet window
        val end = System.nanoTime() + 240_000L * 1_000_000L
        var last = -1; var tickAtChange = vm.pollTicks.get()
        while (System.nanoTime() < end) {
            idle(); sc.step()
            val ld = vm.l2Loading
            if (ld != null) { maxLoading = maxOf(maxLoading, ld.first)
                if (!tapped && ld.first >= 2) { sc.playing = true; tapped = true }   // the tap in the video ("Loading loop 2/10")
                if (tapped && !toggled && ld.first >= ld.second / 2) { sc.playing = false; idle(); sc.step(); sc.playing = true; toggled = true } }
            val n = vm.l2Frames.size
            if (n != last) { last = n; tickAtChange = vm.pollTicks.get() }
            if (tapped && ld == null && vm.l2FilterLoading == null && n >= expectFrames && vm.pollTicks.get() > tickAtChange) break
            Thread.sleep(20)   // pacing between screen steps (a player tick), not a wait for an assertion
        }
        val fr = vm.l2Frames
        println("V074r2 Play during backfill, $loop-frame loop: ${fr.size} frames (${fr.count { it.isLite }} archive), ${sc.steps} screen steps, " +
            "${sc.loadingSteps} while loading (${sc.playingWhileLoading} with Play on, advanced off newest: ${sc.advancedWhileLoading}), " +
            "blank steps ${sc.blanks.size}, re-requests ${port.missingTotal}, ${(System.nanoTime() - t0) / 1_000_000_000L} s")
        assertTrue("Play tapped at loading 2/…", tapped)
        assertTrue("Play was on for screen steps while the loop loaded: ${sc.playingWhileLoading}", sc.playingWhileLoading >= 1)
        assertTrue("paused and played again mid-backfill", toggled)
        assertEquals("radar on screen at every step with frames: ${sc.blanks.take(5)}", 0, sc.blanks.size)
        assertEquals("0.7.11 (restores 0.7.4 pin): with Play on, the loop stays on the newest frame during load", 0, sc.advancedWhileLoading)
        assertTrue("loop loaded: ${fr.size} of $expectFrames", fr.size >= expectFrames)
        // ---- playback after the backfill: every frame comes on screen, in order, and nothing blanks
        sc.blanks.clear(); sc.shownKeys.clear(); val mismatches = ArrayList<String>()
        repeat(fr.size * 2 + 2) {
            idle(); sc.step()
            val want = vm.l2Frames.firstOrNull { f -> f.key == sc.shownKey }
            if (want == null) mismatches += "step ${sc.steps}: shown ${sc.shownKey?.takeLast(30)} not in the list"
        }
        val keys = vm.l2Frames.map { it.key }
        println("V074r2 playback after the load, $loop-frame loop: ${sc.shownKeys.size} of ${keys.size} frames shown in ${fr.size * 2 + 2} steps, " +
            "archive slot shown ${port.liteShows} times, blank steps ${sc.blanks.size}")
        assertEquals("no blank step while playing: ${sc.blanks.take(5)}", 0, sc.blanks.size)
        assertEquals("every frame shown: missing ${keys.filter { it !in sc.shownKeys }.size}", keys.toSet(), sc.shownKeys.filter { it in keys }.toSet())
        assertTrue("shown frame always in the loop: ${mismatches.take(3)}", mismatches.isEmpty())
        pacedPass(vm, mc, port, loop)
        vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, loop, true, null); idle()
    }

    /** r2 (William's RadarScope side-by-side): one pass at the default speed (Normal) on the real schedule, wall-clock
     *  paced, with the screen's decode-ahead (Logic.Loop.aheadFrame). No frame stays on screen more than 2× the target
     *  step (the newest frame's 1.5 s hold is the end of the pass), nothing blanks, and archive steps are served from
     *  the frame decoded ahead. */
    private fun pacedPass(vm: RadarVm, mc: MapController, port: GpuPort, loop: Int) {
        val frs = vm.l2Frames; val times = frs.map { it.scan }
        val frameMs = Logic.Loop.frameMsFor(frs.size, Logic.Loop.speedMs(1))
        val sched = Logic.Loop.schedule(times, frameMs, Logic.Loop.STEP_MS)
        // r3 (Claude r2 M2): two passes, the loop wrap included. Pass 1 starts cold (frame 0 decoded on the step); on pass 2
        // every archive step, frame 0 after the wrap too, must be served from the decode ahead
        var deadline = System.nanoTime()
        for (pass in 1..2) {
        val hits0 = mc.liteAheadHits; val dec0 = mc.liteDecodes
        val shownAt = LongArray(frs.size); val lat = DoubleArray(frs.size); var blanks = 0
        for (i in frs.indices) {
            if (i > 0 || pass > 1) kotlinx.coroutines.runBlocking { mc.awaitAhead() }
            val t = System.nanoTime()
            kotlinx.coroutines.runBlocking { mc.showL2Frame(frs[i], Logic.Loop.aheadFrame(frs, i, true)) }
            shownAt[i] = System.nanoTime(); lat[i] = (shownAt[i] - t) / 1e6
            if (!port.radarOnScreen) blanks++
            deadline += sched[i] * 1_000_000L
            val w = deadline - System.nanoTime(); if (w > 0) Thread.sleep(w / 1_000_000L, (w % 1_000_000L).toInt())
        }
        val held = (0 until frs.size - 1).map { (shownAt[it + 1] - shownAt[it]) / 1e6 }
        val over = held.withIndex().filter { it.value > 2.0 * frameMs }
        val liteSteps = frs.count { it.isLite }; val hits = mc.liteAheadHits - hits0
        val liteLat = frs.indices.filter { frs[it].isLite }.map { lat[it] }.sorted()
        println("V074r2 paced pass $pass, $loop-frame loop at Normal: ${frs.size} frames, target ${frameMs} ms a frame, newest held ${sched.last()} ms; " +
            "on screen ${"%.0f".format(held.minOrNull() ?: 0.0)}–${"%.0f".format(held.maxOrNull() ?: 0.0)} ms (frames over 2× target: ${over.size}); " +
            "archive steps $liteSteps, served from the decode ahead $hits, decodes ${mc.liteDecodes - dec0}, " +
            "archive step time median ${"%.1f".format(liteLat.getOrElse(liteLat.size / 2) { 0.0 })} ms max ${"%.1f".format(liteLat.lastOrNull() ?: 0.0)} ms; blanks $blanks")
        if (frs.size <= Logic.Loop.LONG_FROM) assertTrue("default step 250–300 ms: $frameMs", frameMs in 250L..300L)
        assertEquals("newest held 1.5 s", 1500L, sched.last())
        assertTrue("every frame but the newest ≤ 2× the step in the schedule", sched.dropLast(1).all { it <= 2 * frameMs })
        assertEquals("pass $pass: no frame on screen more than 2× the target step: ${over.take(5).map { "#${it.index} ${"%.0f".format(it.value)} ms" }}", 0, over.size)
        assertEquals("pass $pass: nothing blank during the paced pass", 0, blanks)
        if (liteSteps > 0) {
            if (pass == 1) assertTrue("pass 1 (cold start): archive steps served from the decode ahead: $hits of $liteSteps", hits >= liteSteps - 1)
            else assertEquals("pass 2 (after the wrap): every archive step served from the decode ahead", liteSteps, hits)
        }
        }
    }

    @Test fun aheadFrameIsTheNextWhilePlaying() {
        val l = listOf("a", "b", "c")
        assertEquals("b", Logic.Loop.aheadFrame(l, 0, true)); assertEquals("wraps", "a", Logic.Loop.aheadFrame(l, 2, true))
        assertNull("paused", Logic.Loop.aheadFrame(l, 0, false)); assertNull("idle (newest while loading)", Logic.Loop.aheadFrame(l, -1, true))
        assertNull(Logic.Loop.aheadFrame(listOf("a"), 0, true))
    }
    /** Outer Level II tiles nearest (crisp gates); bilinear only on the Smooth core of REF / SW. */
    @Test fun gateEdgesStayCrisp() {
        for (i in 0 until 9) if (i != 4) { assertFalse("outer tile $i nearest", RenderMode.tileLinear(i, true)); assertFalse(RenderMode.tileLinear(i, false)) }
        assertTrue("Smooth REF core bilinear (unchanged)", RenderMode.tileLinear(4, RenderMode.coreLinear(true, L2.REF)))
        assertFalse("Classic core nearest", RenderMode.tileLinear(4, RenderMode.coreLinear(false, L2.REF)))
        assertFalse("VEL core nearest even in Smooth", RenderMode.tileLinear(4, RenderMode.coreLinear(true, L2.VEL)))
    }
    /** Radar opacity: dark map 1.0 (unchanged), light maps 0.9 by default; 0.7.4's written-back 0.75 default moves to
     *  0.9 once, a value set with the slider is kept. */
    @Test fun radarOpacityDefaultsAndUserSettingKept() {
        val p = org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("v074r2-op", android.content.Context.MODE_PRIVATE)
        p.edit().clear().commit()
        assertEquals(1f, Prefs.opacityDark(p), 0f); assertEquals(0.9f, Prefs.opacityLight(p), 0f)
        p.edit().putFloat("op", 0.75f).commit(); assertEquals("0.7.4's untouched default", 0.9f, Prefs.opacityLight(p), 0f)
        p.edit().putFloat("op", 0.75f).putBoolean("opUser", true).commit(); assertEquals("set by the user: kept", 0.75f, Prefs.opacityLight(p), 0f)
        p.edit().putFloat("op", 0.6f).putBoolean("opUser", false).commit(); assertEquals("any other value: kept", 0.6f, Prefs.opacityLight(p), 0f)
        p.edit().putFloat("opDark", 0.8f).commit(); assertEquals("dark map user value kept", 0.8f, Prefs.opacityDark(p), 0f)
    }

    @Test fun playDuringBackfill10Frames() = playDuringBackfill(10, 14, 10)
    @Test fun playDuringBackfill200Frames() = playDuringBackfill(200, 205, 195)

    /** wantedFrame: the player's index, else the newest; null only for an empty list. */
    @Test fun wantedFrameIsTheIndexElseTheNewest() {
        val l = listOf("a", "b", "c")
        assertEquals("b", Logic.Loop.wantedFrame(l, 1)); assertEquals("c", Logic.Loop.wantedFrame(l, -1))
        assertEquals("list shrank under the index: newest", "c", Logic.Loop.wantedFrame(l, 7)); assertNull(Logic.Loop.wantedFrame(emptyList<String>(), -1))
    }
}
