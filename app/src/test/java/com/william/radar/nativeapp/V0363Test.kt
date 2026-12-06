package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** v0.3.6.3: Claude's pre-soak items on 0.3.6.2 (3: composite preload limited to frames the loop shows; 5: gap/step log
 *  line and the l2Frames/loopGridStep desync; 6: no newest-composite flash while looping; 4: newest composite fallback). */
class V0363Test {
    /** William's 6:46 PM CT loop (real scan times, V0362Test) under a 6:45 PM CT composite. */
    private val scans = listOf("18:16:26", "18:19:51", "18:23:44", "18:27:49", "18:31:50", "18:35:44", "18:39:49", "18:43:50", "18:46:25").map { V0362Replay.at(it) }
    private val cv = V0362Replay.at("18:45:00")

    /** Item 3: the number of composite layers preloading (drawn at COMP_HIDDEN, i.e. fetching tiles while not on screen)
     *  is ≤ the number of Level II frames, for every loop length up to the 90-min cap; 0.3.6.2 preloaded every layer. */
    @Test fun preloadingLayersAtMostOnePerL2Frame() {
        for (n in 2..19) {   // 19 frames × ~4 min reaches the 90-min cap
            val sc = (0 until n).map { scans.last() - (n - 1 - it) * 4 * 60_000L - 20_000L * (it % 3) }
            val mins = Logic.compMinutes(cv - sc.first())
            val keep = Logic.compKeep(mins, cv, sc, looping = true)
            val layers = Logic.compLayers(keep, cv / 1000, cv)
            // whichever frame is on screen, the others are the preloading ones
            for (shown in -1 until layers.size) {
                val preloading = layers.indices.count { it != shown && Logic.compOpacity(it, shown, 0.75f) == RadarMap.COMP_HIDDEN }
                assertTrue("n=$n shown=$shown: $preloading preloading > ${sc.size + 2}", preloading <= sc.size + 1)  // v0.3.7.2: mapped-only (bound still ≤ n+1)
            }
            assertTrue(keep.size <= sc.size + 1)
            // every Level II frame still finds the same composite frame as with the full set (nothing it needs was dropped)
            for (s in sc) assertEquals(Logic.compFrameFor(cv, s, minutes = mins)?.let { mins[it] }, Logic.compFrameFor(cv, s, minutes = keep)?.let { keep[it] })
        }
        // William's 9 frames: 0.3.6.2 had a layer per 5 min back to 45 min (10 at a 40-min loop rounded to 45), all preloading
        val mins = Logic.compMinutes(cv - scans.first())
        val keep = Logic.compKeep(mins, cv, scans, looping = true)
        assertEquals(10, mins.size)
        val mapped9 = scans.mapNotNull { Logic.compFrameFor(cv, it, minutes = mins) ?: Logic.compFrameFor(cv, it, tolMs = Logic.COMP_HOLD_MS, minutes = mins) }.toSet()
        assertEquals("keep must equal mapped (mapped-only)", mapped9.size, keep.size)
        assertEquals(listOf(30, 25, 20, 15, 10, 5, 0), Logic.compKeep(mins, cv, emptyList(), looping = false))   // composite's own loop
        assertEquals(mins.filter { it <= 30 }, Logic.compKeep(mins, null, scans, looping = true))              // v0.3.8: null must not wipe
        // a frame that leaves the loop drops its layer: newer composite, oldest scan gone
        val keep2 = Logic.compKeep(Logic.compMinutes(cv + 300_000L - scans[1]), cv + 300_000L, scans.drop(1) + (scans.last() + 240_000L), true)
        val ids1 = Logic.compLayers(keep, 0, cv).map { it.id }; val ids2 = Logic.compLayers(keep2, 0, cv + 300_000L).map { it.id }
        assertFalse(ids1.first() in ids2); assertTrue(ids2.size <= 10)
    }

    /** Item 5: one log line when the gap list or the grid step changes (also the first time), none while both stay the
     *  same, with the picked times; gaps touching the live pair are logged too (0.3.6.2: only retried holes). */
    @Test fun gapOrStepChangeIsLogged() {
        val w = Logic.Loop.GapWatch()
        val first = w.line(scans, 240_000L, emptyList())
        assertEquals("loop: gaps none; step 4:00; 9 frames 6:16 6:19 6:23 6:27 6:31 6:35 6:39 6:43 6:46", first)
        assertNull(w.line(scans, 240_000L, emptyList()))
        assertNull(w.line(scans.drop(1) + (scans.last() + 240_000L), 240_000L, emptyList()))   // new frame, same gaps/step: quiet
        // William's red marks as a frame list: 3/5/7 missing
        val six = scans.filterIndexed { i, _ -> i !in setOf(2, 4, 6) }
        val g = Logic.Loop.gaps(six, 240_000L)
        assertEquals(3, g.size)
        val line = w.line(six, 240_000L, g) { it == g.last() }!!
        assertEquals("loop: gaps 6:19–6:27, 6:27–6:35, 6:35–6:43 (live pair); step 4:00; 6 frames 6:16 6:19 6:27 6:35 6:43 6:46", line)
        assertNotNull(w.line(six, 270_000L, g))   // step change alone
        w.reset(); assertNotNull(w.line(six, 270_000L, g))
    }

    /** Item 5 desync: frames and grid step come from one computation (Loop.view), so the slider's marks match the frames.
     *  0.3.6.2 kept loopGridStep from the previous frame list until the end of a poll (and never reset it on a site switch):
     *  after TOKC (4-min step) a clear-air KTLX loop (10-min volumes) loading file by file had a red mark between EVERY frame. */
    @Test fun marksUseTheStepOfTheFramesShown() {
        val t0 = V0362Replay.at("12:00:00")
        val ktlx = (0 until 6).map { t0 + it * 597_000L }          // VCP 35 clear air, ~10 min apart
        val v = Logic.Loop.view(ktlx, 9, Logic.Loop.STEP_MS)
        assertEquals(Logic.Loop.pickEven(ktlx, 9, Logic.Loop.STEP_MS), v.idx)
        assertEquals(Logic.Loop.stepFor(ktlx, Logic.Loop.STEP_MS), v.step)
        val shown = v.idx.map { ktlx[it] }
        assertEquals(emptyList<Float>(), Logic.Loop.gapMarks(shown, v.step))
        assertEquals(5, Logic.Loop.gapMarks(shown, 240_000L).size)       // 0.3.6.2's stale TOKC step
        // tonight's TOKC loop: no marks with its own step
        assertEquals(emptyList<Float>(), Logic.Loop.gapMarks(scans, Logic.Loop.view(scans, 9, Logic.Loop.STEP_MS).step))
        // v0.4.4 (P0-7): "RadarVm publishes the step with the frames" was a source-text grep; it is now a behavior test
        // that runs the real RadarVm on a recorded TOKC replay: V044VmTest.publishesStepWithFramesNoFalseGaps.
    }

    /** Item 6: while the Level II loop plays, setComposite does not show the newest composite (syncComp picks the frame). */
    @Test fun noNewestFlashWhileLooping() {
        // v0.4.4 (P0-7): was a source-text grep of RadarMap/MainActivity; now the decision setComposite uses is tested.
        val ids = listOf("comp_m10", "comp_m5", "comp_m0")
        assertEquals("looping: keep the shown frame, no showFrame", 1 to false, Logic.CompGate.afterSet(true, ids, "comp_m5"))
        assertEquals("looping, shown frame gone: none (syncComp picks)", -1 to false, Logic.CompGate.afterSet(true, ids, "comp_m15"))
        assertEquals(-1 to false, Logic.CompGate.afterSet(true, ids, null))
        assertEquals("not looping: show the newest", 2 to true, Logic.CompGate.afterSet(false, ids, "comp_m5"))
        assertEquals(0 to true, Logic.CompGate.afterSet(false, emptyList(), null))
        for (shown in ids + listOf(null, "x")) assertFalse("never shows the newest while looping", Logic.CompGate.afterSet(true, ids, shown).second)
    }

    /** Item 4: newest frame from the relative layer when its timestamped tile failed (IEM: HTTP 503 for a time it does not
     *  have yet, checked 8:27 PM CT Nov 2) or is blank (334-byte PNG) while the relative tile has echoes. */
    @Test fun newestCompositeFallback() {
        assertTrue(Logic.compNewestFallback(null, null))
        assertTrue(Logic.compNewestFallback(334, 11053))
        assertFalse(Logic.compNewestFallback(11090, null))
        assertFalse(Logic.compNewestFallback(334, 334))           // nothing anywhere: no reason to switch
        val mins = listOf(10, 5, 0)
        val a = Logic.compLayers(mins, cv / 1000, cv, newestRelative = true)
        assertEquals("comp_m0_${cv / 1000}", a.last().id); assertTrue("nexrad-n0q-900913/{z}" in a.last().tiles)
        assertEquals(Logic.compLayers(mins, cv / 1000, cv).dropLast(1), a.dropLast(1))   // older frames unchanged
        assertEquals("https://mesonet.agron.iastate.edu/cache/tile.py/1.0.0/ridge::USCOMP-N0Q-202611030045/3/1/3.png",
            Logic.compProbeTiles(Logic.compArchiveTiles(cv)))
    }

    @Test fun versionIs0363() {
        val g = File("build.gradle").readText()
        val vc = Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt(); assertTrue(vc >= 14)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.3.6.3"))
        assertTrue(g.contains("applicationId 'com.william.radar.nativeapp'"))
    }
}
