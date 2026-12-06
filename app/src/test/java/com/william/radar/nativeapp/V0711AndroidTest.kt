package com.william.radar.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 0.7.11, Checklist #18: the state SEQUENCE of a 21-frame loop loading newest-first (2 → 8 → 9 → 12 → 17 → 21, as in
 *  William's 0.7.10 video-1201c), through the real LoopPlayerEffect / LoopPlayerState, Logic.uiHeaderFrame, StatusHeader,
 *  LoopLoadingRow and frameCountBarBtn, wired the way MainActivity wires them. Asserted at EVERY published batch: the
 *  screen asks for the newest frame only, header "21/21" next to "Loading k/21" (no "· playing"), the bar button "21f ▾".
 *  After the load: newest held DWELL_MS, then ONE pass 1/21 → 21/21 in strictly ascending scan order, no backward jump,
 *  never starting mid-loop. Reverted (0.7.10: playerIdle = !hasLoop, no loading key) it must fail at the first batch
 *  (2 frames: 0.7.10 steps to the older one, header "20/21"). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
class V0711AndroidTest {
    @get:Rule val rule = createComposeRule()
    private val now = java.time.Instant.parse("2026-12-02T02:22:00Z").toEpochMilli()   // 8:22 PM CST
    private val all21 = (20 downTo 0).map { now - 60_000L - it * 413_000L }            // 6:03p … 8:21p, oldest first

    private fun text(tag: String) =
        rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("")

    @Test fun loadingSequenceHoldsNewestThenPlaysOneCleanPassFromOldest() {
        var scans by mutableStateOf(all21.takeLast(1))
        var loading by mutableStateOf<Pair<Int, Int>?>(1 to 21)
        val st = LoopPlayerState()
        val wanted = ArrayList<Long>()          // what the screen asks the map for, every composition
        val headers = ArrayList<String>()       // header "k/n" at every composition
        rule.mainClock.autoAdvance = false
        rule.setContent {
            // 0.7.11 contract (player told to hold while loading). 0.7.13: MainActivity passes Logic.Loop.loadHold(...) here (V0713AndroidTest)
            LoopPlayerEffect(st, scans, true, scans.size >= 2, true, Logic.Loop.speedMs(1), Logic.Loop.STEP_MS, loading != null)
            val idxNow = st.idxNow(scans)
            val displayIdx = if (idxNow in scans.indices) idxNow else scans.lastIndex
            val (hdrIdx, hdrCount) = Logic.uiHeaderFrame(displayIdx, scans.size, loading?.second)
            val w = st.wanted(scans, scans)
            SideEffect { if (w != null) wanted += w; headers += "${hdrIdx + 1}/$hdrCount" }
            Column(Modifier.width(448.dp)) {
                StatusHeader(HeaderState("KTLX", "Oklahoma City, OK", "REF 0.5°", scans[displayIdx], scans.last(),
                    hdrIdx, hdrCount, 0, emptyList(), 0, 0, emptyList(), emptyList(), now, loading), false, false, {}, {})
                loading?.let { (k, n) -> LoopLoadingRow(k, n) }   // MainActivity 0.7.11: no "· playing"
            }
        }
        fun runMs(ms: Long) { var t = 0L; while (t < ms) { Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(16); rule.waitForIdle(); t += 16 } }

        for (k in listOf(2, 8, 9, 12, 17, 21)) {
            wanted.clear(); headers.clear()
            scans = all21.takeLast(k); loading = k to 21
            runMs(1_200)   // ~4 frame times of virtual time per batch: 0.7.10 stepped and wrapped inside this window
            assertEquals("batch $k: only the newest frame is asked for while loading: $wanted", listOf(all21.last()), wanted.distinct())
            assertEquals("batch $k: header slot $headers", listOf("21/21"), headers.distinct())
            assertEquals("21/21", text(TAG_HEADER_COUNT))
            assertEquals("Loading $k/21", text(TAG_LOOP_LOADING))
            assertEquals("21f ▾", frameCountBarBtn(21, {}, loaded = null) {}.text)   // MainActivity: loaded = null while loading
        }

        wanted.clear(); headers.clear()
        loading = null
        // 0.7.12 (Item 3b): user already saw newest while loading, so post-load starts immediately at 1/21 (oldest)
        // without an extra 1.5 s dwell on newest, while still holding newest 1.5 s at the wrap.
        runMs(32)
        assertEquals("starts immediately at oldest (1/21) after load: $wanted", all21.first(), st.shownScan)
        assertEquals("21f ▾", frameCountBarBtn(21, {}, loaded = 21) {}.text)
        runMs(21 * Logic.Loop.speedMs(1) + Logic.Loop.DWELL_MS + 500)
        val seq = wanted.fold(ArrayList<Long>()) { acc, s -> if (acc.lastOrNull() != s) acc += s; acc }
        val start = seq.indexOf(all21.first())
        assertTrue("starts on 1/21 immediately (no extra newest cycle): $seq", start in 0..1)
        val pass = seq.drop(start).take(21)
        assertEquals("one pass 6:03p … 8:21p, every frame once, ascending", all21, pass)
        assertEquals("wraps cleanly back to 1/21 after newest dwell: $seq", all21.first(), seq.getOrNull(start + 21))
        assertTrue("header walks 1/21 … 21/21: $headers", headers.containsAll((1..21).map { "$it/21" }))
        assertTrue("header never shows another denominator: $headers", headers.all { it.endsWith("/21") })
    }
}
