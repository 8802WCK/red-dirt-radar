package com.william.radar.nativeapp

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 0.7.5-r3: the REAL loop player (LoopPlayer.kt, the code MainActivity runs) on Compose's virtual clock.
 *  S1 backward flash, S2 idle forgets the shown scan, S3 park while not resumed, N1 scrub writes the shown scan, and the
 *  (0.7.11) hold-the-newest-while-loading path. Every test here was run against a reverted fix and failed (README table). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V075r3AndroidTest {
    @get:Rule val rule = createComposeRule()
    private val st = LoopPlayerState()
    private var scans by mutableStateOf(listOf(10L, 20L, 30L))
    private var playing by mutableStateOf(true)
    private var resumed by mutableStateOf(true)
    private var loading by mutableStateOf(false)
    /** What the screen would ask the map for, recorded at EVERY composition (MainActivity: player.wanted(l2Frames, l2Scans)). */
    private val wantedLog = ArrayList<Long?>()

    @Before fun host() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            LoopPlayerEffect(st, scans, playing, scans.size >= 2, resumed, Logic.Loop.speedMs(1), Logic.Loop.STEP_MS, loading)
            val w = st.wanted(scans, scans)
            SideEffect { wantedLog += w }
        }
        rule.mainClock.advanceTimeByFrame()
    }
    /** Apply the test's state writes, then run one frame (recompose + effects). */
    private fun frame() { Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeByFrame(); rule.waitForIdle() }
    /** Advance virtual time in frames until [done] (bounded by [maxMs] of virtual time, not wall clock). */
    private fun advanceUntil(maxMs: Long = 20_000, done: () -> Boolean): Boolean {
        var t = 0L
        while (t < maxMs) { if (done()) return true; Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(16); rule.waitForIdle(); t += 16 }
        return done()
    }

    @Test fun s1PrependWhilePlayingNeverAsksForAnOlderFrame() {
        assertTrue("reaches scan 20 while playing", advanceUntil { st.shownScan == 20L })
        assertEquals(1, st.idx)
        wantedLog.clear()
        scans = listOf(1L, 2L, 10L, 20L, 30L)   // backfill prepends two older frames between player ticks
        frame()
        assertTrue("compositions after the prepend: $wantedLog", wantedLog.isNotEmpty())
        assertEquals("never an older frame for even one composition (0.7.5-r2 asked for scan 2): $wantedLog", listOf(20L), wantedLog.distinct())
        assertEquals("index retargeted onto scan 20", 3, st.idx)
    }

    @Test fun s2NoLoopForgetsTheShownScanSoTheNextLoopStartsAtNewest() {
        assertTrue("an older frame on screen", advanceUntil { st.shownScan == 10L })
        scans = emptyList(); frame()   // station switch / Level II off: the list empties
        assertEquals(-1, st.idx); assertNull("shown scan forgotten", st.shownScan)
        scans = listOf(10L, 20L, 30L, 40L); frame()
        assertEquals("new loop starts at its newest frame, not mid-loop on 10", 40L, st.shownScan)
        assertEquals(3, st.idx)
    }

    @Test fun s3NotResumedParksWithoutResettingTheIndex() {
        assertTrue(advanceUntil { st.shownScan == 10L })
        val idx = st.idx
        resumed = false; frame()
        assertFalse("no ticks for 5 s of virtual time while not resumed", advanceUntil(5_000) { st.idx != idx })
        assertEquals(10L, st.shownScan)
        resumed = true; frame()
        assertTrue("runs again when resumed", advanceUntil { st.shownScan == 20L })
    }

    @Test fun n1ScrubWritesTheShownScanSoARefreshDoesNotSnapBack() {
        assertEquals("first tick shows the newest", 30L, st.shownScan)
        playing = false; frame()
        st.scrubTo(0, scans); frame()
        assertEquals(10L, st.shownScan)
        wantedLog.clear()
        scans = listOf(1L, 2L, 10L, 20L, 30L); frame()
        assertEquals("stays on the scrubbed scan after a refresh: $wantedLog", listOf(10L), wantedLog.distinct())
        assertEquals(2, st.idx)
    }

    // 0.7.11: replaces newestIsNotHeldWhileLoadingButIsHeldAfter (0.7.5 asserted the player stepped to scan 10 within
    // 400 ms while loading; 0.7.11 asserts it does NOT move for 5 s of virtual time while loading).
    @Test fun newestIsHeldWhileLoadingThenTheLoopPlaysFromNewestDwellToOldest() {
        assertTrue("an older frame on screen first", advanceUntil { st.shownScan == 10L })
        loading = true; frame()   // a load starts mid-loop (station / product / tilt): back to the newest frame
        assertEquals(-1, st.idx); assertNull(st.shownScan)
        assertFalse("no ticks for 5 s of virtual time while loading", advanceUntil(5_000) { st.idx != -1 })
        assertEquals("the screen asks for the newest frame while loading", 30L, st.wanted(scans, scans))
        loading = false; frame()
        assertEquals("0.7.12: first tick after the load starts immediately at oldest (1/N)", 10L, st.shownScan)
        assertTrue("steps through newest at wrap", advanceUntil { st.shownScan == 30L })
        assertFalse("the newest frame is held 1.5 s at the wrap", advanceUntil(Logic.Loop.speedMs(1) + 100) { st.shownScan != 30L })
        assertTrue("then wraps cleanly back to oldest", advanceUntil { st.shownScan == 10L })
    }
}
