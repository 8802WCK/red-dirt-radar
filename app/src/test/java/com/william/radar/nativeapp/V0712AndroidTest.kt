package com.william.radar.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 0.7.12: tests for Items 3(a), 3(b), 3(e), Checklist #18 and #20, and compact Pixel 11 Pro XL UI at fontScale. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
class V0712AndroidTest {
    @get:Rule val rule = createComposeRule()
    private val now = java.time.Instant.parse("2026-12-02T02:22:00Z").toEpochMilli()
    private val all14 = (13 downTo 0).map { now - 60_000L - it * 413_000L }

    @After fun resetFont() { RuntimeEnvironment.setFontScale(1f) }

    private fun text(tag: String) =
        rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("")

    /** Item 3(a): LoopLoadingRow's LinearProgressIndicator matches StatusHeader's 3 dp flat cyan bar
     *  (no gap, no Material3 stop dot at the right end, same track tint). */
    @Test fun item3a_loopLoadingRowMatchesHeaderProgressStyle() {
        rule.setContent {
            Column(Modifier.width(448.dp).background(Color(0xFF0A0E14))) {
                StatusHeader(HeaderState("KTLX", "Oklahoma City, OK", "REF 0.5°", all14.last(), all14.last(),
                    0, 14, 0, emptyList(), 0, 0, emptyList(), emptyList(), now, 9 to 21), false, false, {}, {})
                LoopLoadingRow(9, 21)
            }
        }
        rule.waitForIdle()
        val hdrNode = rule.onNodeWithTag(TAG_HEADER_PROGRESS, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        val rowNode = rule.onNodeWithTag(TAG_LOOP_LOADING_BAR, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()

        // Same height (3.dp) and same ProgressBarRangeInfo (9/21)
        val hdrBounds = hdrNode.boundsInRoot
        val rowBounds = rowNode.boundsInRoot
        assertEquals("LoopLoadingRow bar height matches header 3dp bar", hdrBounds.height, rowBounds.height, 1.0f)
        assertEquals(
            hdrNode.config[SemanticsProperties.ProgressBarRangeInfo].current,
            rowNode.config[SemanticsProperties.ProgressBarRangeInfo].current,
            0.001f
        )

        // Pixel inspection: no stop indicator dot on the right end, active fill is cyan (#7FD4FF)
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        val midY = ((rowBounds.top + rowBounds.bottom) / 2f).toInt().coerceIn(0, bmp.height - 1)
        val xLeft = (rowBounds.left + rowBounds.width * 0.20f).toInt()
        val xRightEnd = (rowBounds.right - 2f).toInt()
        val leftPx = bmp.getPixel(xLeft, midY)
        val rightPx = bmp.getPixel(xRightEnd, midY)
        val blueLeft = leftPx and 0xFF
        val redLeft = (leftPx ushr 16) and 0xFF
        val blueRight = rightPx and 0xFF
        assertTrue("active fill is cyan (#7FD4FF): 0x${leftPx.toUInt().toString(16)}", blueLeft > 200 && redLeft in 90..150)
        assertTrue("no bright Material3 stop dot at right end: 0x${rightPx.toUInt().toString(16)} vs left=0x${leftPx.toUInt().toString(16)}", blueRight < blueLeft - 80)
    }

    /** Item 3(b) + Checklist #18/#20: loading -> true..false immediately starts at 1/14 (no extra post-load dwell),
     *  then keeps the normal 1.5 s dwell at the wrap each cycle. */
    @Test fun item3b_and_checklist20_skipPostLoadDwellAndKeepWrapDwell() {
        var scans by mutableStateOf(all14.takeLast(1))
        var loading by mutableStateOf<Pair<Int, Int>?>(1 to 14)
        val st = LoopPlayerState()
        val wanted = ArrayList<Long>()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            LoopPlayerEffect(st, scans, true, scans.size >= 2, true, Logic.Loop.speedMs(1), Logic.Loop.STEP_MS, loading != null)
            val w = st.wanted(scans, scans)
            SideEffect { if (w != null) wanted += w }
            Column(Modifier.width(448.dp)) {
                loading?.let { (k, n) -> LoopLoadingRow(k, n) }
            }
        }
        fun runMs(ms: Long) { var t = 0L; while (t < ms) { Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(16); rule.waitForIdle(); t += 16 } }

        for (k in listOf(2, 8, 14)) {
            wanted.clear()
            scans = all14.takeLast(k); loading = k to 14
            runMs(600)
            assertEquals("batch $k holds newest while loading", listOf(all14.last()), wanted.distinct())
            assertEquals("Loading $k/14", text(TAG_LOOP_LOADING))
        }

        // Flip loading true -> false: must immediately show all14.first() (1/14) without a 1.5 s delay
        wanted.clear()
        loading = null
        runMs(32)
        assertEquals("starts immediately at 1/14 (oldest) after load: $wanted", all14.first(), st.shownScan)

        // Run through 14/14 and verify 1.5 s wrap dwell still holds newest at the end of the cycle
        runMs(14 * Logic.Loop.speedMs(1) + Logic.Loop.DWELL_MS + 400)
        val seq = wanted.fold(ArrayList<Long>()) { acc, s -> if (acc.lastOrNull() != s) acc += s; acc }
        val start = seq.indexOf(all14.first())
        assertTrue("reaches 1/14 immediately on effect run: $seq", start in 0..1)
        assertEquals("first pass starts at oldest and ends on newest", all14, seq.drop(start).take(14))
        assertEquals("wraps back to oldest after newest dwell", all14.first(), seq.getOrNull(start + 14))

        // Explicitly confirm newest 1.5 s dwell at the wrap (not just frame order)
        val firstNewestAt = wanted.indexOf(all14.last())
        assertTrue("reaches newest at end of pass 1", firstNewestAt >= 0)
        // Drive from right after pass 1 reaches newest: must stay on newest for DWELL_MS - 100 before wrapping
        var reachedWrap = false
        var steps = 0
        while (!reachedWrap && steps++ < 400) {
            Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(16); rule.waitForIdle()
            if (st.shownScan == all14.last()) reachedWrap = true
        }
        assertTrue("reached wrap within 400 steps (no hang on regression)", reachedWrap)
        wanted.clear()
        runMs(Logic.Loop.DWELL_MS - 100)
        assertEquals("newest is held 1.5 s at the wrap: $wanted", listOf(all14.last()), wanted.distinct())
        runMs(300)
        assertEquals("wraps to 1/14 after newest wrap dwell", all14.first(), st.shownScan)
    }

    /** S1 (Gemini Bug 2): resetKey changing while loading stays true must preserve afterLoad so the loop still starts
     *  immediately at 1/N when loading completes. */
    @Test fun r1_resetKeyChangeWhileLoadingPreservesSkipPostLoadDwell() {
        var scans by mutableStateOf(all14)
        var loading by mutableStateOf(true)
        var resetKey by mutableStateOf("KTLX")
        val st = LoopPlayerState()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            LoopPlayerEffect(st, scans, true, scans.size >= 2, true, Logic.Loop.speedMs(1), Logic.Loop.STEP_MS, loading, resetKey = resetKey)
        }
        fun runMs(ms: Long) { var t = 0L; while (t < ms) { Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(16); rule.waitForIdle(); t += 16 } }

        runMs(100)
        assertEquals(-1, st.idx)

        // Station / product / tilt switch mid-load while loading remains true -> true
        resetKey = "KFDR"
        runMs(100)
        assertEquals(-1, st.idx)

        loading = false
        runMs(32)
        assertEquals("reset mid-load still skips extra 1.5 s post-load dwell and starts at 1/14", all14.first(), st.shownScan)
    }

    /** Item 3(e): tapping Pause while loading keeps the map parked on newest when loading completes. */
    @Test fun item3e_pauseTappedDuringLoadStaysPausedWhenLoadCompletes() {
        var scans by mutableStateOf(all14.takeLast(8))
        var loading by mutableStateOf<Pair<Int, Int>?>(8 to 14)
        var playing by mutableStateOf(true)
        val st = LoopPlayerState()
        val wanted = ArrayList<Long>()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            LoopPlayerEffect(st, scans, playing, scans.size >= 2, true, Logic.Loop.speedMs(1), Logic.Loop.STEP_MS, loading != null)
            val w = st.wanted(scans, scans)
            SideEffect { if (w != null) wanted += w }
        }
        fun runMs(ms: Long) { var t = 0L; while (t < ms) { Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(16); rule.waitForIdle(); t += 16 } }

        runMs(300)
        assertEquals(-1, st.idx)

        // User taps Pause while still loading
        playing = false
        runMs(100)
        assertFalse(playing)

        // Load completes: must stay paused on newest (never auto-start!)
        wanted.clear()
        scans = all14; loading = null
        runMs(5_000)
        assertEquals("stays parked on idle after paused load", -1, st.idx)
        assertNull("no scan started", st.shownScan)
        assertEquals("only newest shown while paused after load", listOf(all14.last()), wanted.distinct())

        // User taps Play afterward: begins cleanly from 1/14 (oldest)
        wanted.clear()
        playing = true
        runMs(32)
        assertEquals("tapping Play after paused load starts at 1/14", all14.first(), st.shownScan)
    }

    /** Pixel 11 Pro XL (448 dp) with 1.3x font scale: LoopLoadingRow + StatusHeader fit cleanly on 1 line with zero clip. */
    @Test fun compactUiPixel11ProXlWithFontScale() {
        RuntimeEnvironment.setFontScale(1.3f)
        rule.setContent {
            Column(Modifier.width(448.dp)) {
                StatusHeader(HeaderState("KTLX", "Oklahoma City, OK", "REF 0.5°", all14.last(), all14.last(),
                    20, 21, 0, emptyList(), 0, 0, emptyList(), emptyList(), now, 19 to 21), false, false, {}, {})
                LoopLoadingRow(19, 21)
            }
        }
        rule.waitForIdle()
        val loadNode = rule.onNodeWithTag(TAG_LOOP_LOADING, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        val layouts = ArrayList<TextLayoutResult>()
        loadNode.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        val lr = layouts.single()
        assertEquals("Loading 19/21 stays single-line at 1.3x", 1, lr.lineCount)
        assertFalse("not ellipsized", lr.isLineEllipsized(0))
        assertTrue("fits within 448 dp", loadNode.boundsInRoot.right <= rule.onRoot().fetchSemanticsNode().boundsInRoot.right + 1f)
    }

    /** r3 #6 (Claude check #6): In the app, restartL2 cancels l2Job whose finally posts l2Loading = null before the
     *  new poll posts l2Loading = 0..n, producing loading true -> false -> true across a resetKey switch. */
    @Test fun r3_resetKeyAcrossLoadingTrueFalseTrueLifecycle() {
        var scans by mutableStateOf(all14)
        var loading by mutableStateOf(true)
        var resetKey by mutableStateOf("KTLX")
        val st = LoopPlayerState()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            LoopPlayerEffect(st, scans, true, scans.size >= 2, true, Logic.Loop.speedMs(1), Logic.Loop.STEP_MS, loading, resetKey = resetKey)
        }
        fun runMs(ms: Long) { var t = 0L; while (t < ms) { Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(16); rule.waitForIdle(); t += 16 } }

        runMs(100)
        assertEquals(-1, st.idx)

        // Cancelled l2Job's finally briefly posts loading = false, then new site/loop starts with loading = true + new resetKey
        loading = false; resetKey = "KFDR"
        runMs(32)
        loading = true
        runMs(100)
        assertEquals("new load parks cleanly on newest (-1)", -1, st.idx)
        assertNull("shownScan reset during new load", st.shownScan)

        loading = false
        runMs(32)
        assertEquals("starts immediately at 1/14 after true -> false -> true reload", all14.first(), st.shownScan)
    }
}
