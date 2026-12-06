package com.william.radar.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 0.7.13: the player driven exactly as MainActivity drives it (loading = Logic.Loop.loadHold(l2Loading, frames)).
 *  Checklist #21: prefix below / at / above the threshold, prepends while playing, no re-park, wrap dwell. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
class V0713AndroidTest {
    @get:Rule val rule = createComposeRule()
    private val now = java.time.Instant.parse("2026-12-03T05:30:00Z").toEpochMilli()
    private val all21 = (20 downTo 0).map { now - 60_000L - it * 400_000L }

    private var scans by mutableStateOf<List<Long>>(emptyList())
    private var loading by mutableStateOf<Pair<Int, Int>?>(null)
    private val st = LoopPlayerState()
    private val idxSeen = ArrayList<Int>()

    private fun start() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            // r2: exactly MainActivity's wiring (Logic.Loop.loopUi -> hold + filling), plus its loading row
            val ui = Logic.Loop.loopUi(true, true, loading, scans.size)
            LoopPlayerEffect(st, scans, true, scans.size >= 2, true, Logic.Loop.speedMs(1), Logic.Loop.STEP_MS,
                ui.hold, filling = ui.filling)
            loading?.let { (k, n) -> LoopLoadingRow(k, n, filling = ui.filling) }
        }
    }
    private fun runMs(ms: Long) { var t = 0L
        while (t < ms) { Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(16); rule.waitForIdle(); idxSeen += st.idx; t += 16 } }
    private fun load(k: Int, n: Int = 21, from: List<Long> = all21) { scans = from.takeLast(k); loading = k to n }
    private fun label(): String? = runCatching { rule.onNodeWithTag(TAG_LOOP_LOADING, useUnmergedTree = true).fetchSemanticsNode()
        .config[SemanticsProperties.Text].joinToString("") }.getOrNull()
    private fun untilShown(scan: Long, maxSteps: Int = 600): Boolean { var n = 0
        while (st.shownScan != scan && n++ < maxSteps) runMs(16); return st.shownScan == scan }
    private fun nextChange(maxSteps: Int = 600): Long? { val from = st.shownScan; var n = 0
        while (st.shownScan == from && n++ < maxSteps) runMs(16); return st.shownScan.takeIf { it != from } }

    /** 0.7.10 regression guard: frames below the play prefix stay parked on the newest frame. */
    @Test fun belowPrefixStillHoldsNewest() {
        start()
        for (k in 2 until LoopTiers.DETAIL) { load(k); runMs(1_500)
            assertEquals("$k/21 loaded: parked on newest", -1, st.idx); assertNull("$k/21: nothing played", st.shownScan) }
    }

    /** At the prefix the loop starts at the oldest frame present and moves while the load continues. */
    @Test fun startsMovingAtPrefixWhileLoadingContinues() {
        val p = LoopTiers.DETAIL
        start(); load(p - 1); runMs(800); assertEquals(-1, st.idx)
        load(p); runMs(48)
        val oldest = all21[all21.size - p]
        assertEquals("starts at the oldest frame present (1/$p)", oldest, st.shownScan)
        runMs(3 * Logic.Loop.speedMs(1) + 200)
        assertTrue("moving while older frames load: ${st.shownScan}", st.shownScan != oldest && st.idx > 0)
    }

    /** Older frames prepended while playing: the shown frame never jumps (idx retargeted to the same scan). */
    @Test fun prependWhilePlayingDoesNotJump() {
        start(); load(10); runMs(48); runMs(2 * Logic.Loop.speedMs(1) + 100)
        val shown = st.shownScan!!
        load(15); runMs(16)
        assertEquals("same scan on screen", shown, st.shownScan)
        assertEquals("index retargeted into the longer list", scans.indexOf(shown), st.idx)
    }

    /** Loading going on -> off -> on again (span change / hole retry) above the prefix never parks the player. */
    @Test fun neverReparksOnNewestWhenLoadingFlipsMidPlay() {
        start(); load(10); runMs(48); idxSeen.clear()
        runMs(1_000); load(12); runMs(500)
        loading = null; runMs(500)
        loading = 12 to 21; runMs(1_000)
        load(21); runMs(500); loading = null; runMs(500)
        assertTrue("never back to -1 (newest park) once playing: $idxSeen", idxSeen.none { it < 0 })
    }

    /** The newest frame is still held 1.5 s at the wrap while older frames keep loading. */
    @Test fun wrapDwellUnchangedWhileFilling() {
        start(); load(10); runMs(48)
        var steps = 0
        while (st.shownScan != all21.last() && steps++ < 400) runMs(16)
        assertEquals("reached the newest frame", all21.last(), st.shownScan)
        runMs(Logic.Loop.DWELL_MS - 100)
        assertEquals("newest held 1.5 s at the wrap", all21.last(), st.shownScan)
        runMs(300)
        assertEquals("then wraps to the oldest frame present", all21[11], st.shownScan)
    }

    /** r2 F1(b): two passes with a prepend between them both start at the scan the loop started on (12/21). */
    @Test fun pinnedPassStartAcrossPrepends() {
        start(); load(10); runMs(48)
        assertTrue(untilShown(all21.last()))
        assertEquals("pass 1 starts at 12/21", all21[11], nextChange())
        assertTrue(untilShown(all21.last())); load(15)
        assertEquals("pass 2 start pinned (not 7/21)", all21[11], nextChange())
        assertTrue(untilShown(all21.last())); load(20)
        assertEquals("pass 3 start pinned (not 2/21)", all21[11], nextChange())
    }

    /** r2 F1(b): once the load ends, the next wrap goes to the oldest frame (1/21), and passes stay there. */
    @Test fun afterLoadEndsNextWrapIsOldest() {
        start(); load(10); runMs(48)
        assertTrue(untilShown(all21.last())); load(21)
        assertEquals("still filling: pinned", all21[11], nextChange())
        loading = null
        assertTrue(untilShown(all21.last()))
        assertEquals("load done: wraps to 1/21", all21[0], nextChange())
        assertTrue(untilShown(all21.last()))
        assertEquals("and stays 1/21", all21[0], nextChange())
    }

    /** r2 F1(b) + checklist #21: a prepend during the newest-frame dwell does not shorten it; the wrap lands on passStart. */
    @Test fun prependDuringNewestDwellKeepsFullDwell() {
        start(); load(10); runMs(48)
        assertTrue(untilShown(all21.last())); runMs(16); load(15)
        var ms = 16L; while (st.shownScan == all21.last() && ms < 4_000) { runMs(16); ms += 16 }
        assertTrue("newest held the full ${Logic.Loop.DWELL_MS} ms despite a prepend in the dwell: $ms", ms >= Logic.Loop.DWELL_MS - 32)
        assertEquals("wrap lands on the pinned start (12/21), not 7/21", all21[11], st.shownScan)
    }

    /** r2 F1(b): frame time follows the pinned 10-frame window, not the 50-frame list (no long-loop speed-up mid-fill). */
    @Test fun frameTimeFollowsPinnedWindowNotListSize() {
        val all60 = (59 downTo 0).map { now - 60_000L - it * 400_000L }
        start(); load(10, 60, all60); runMs(48)
        load(50, 60, all60)
        assertNotNull(nextChange())
        val t = ArrayList<Long>(); repeat(4) { var steps = 0L; val from = st.shownScan
            while (st.shownScan == from && steps < 100) { runMs(16); steps++ }
            if (st.shownScan != all60.last() && st.shownScan != all60[50]) t += steps * 16 }
        assertTrue("frames ~${Logic.Loop.speedMs(1)} ms, not frameMsFor(50) = ${Logic.Loop.frameMsFor(50, Logic.Loop.speedMs(1))} ms: $t",
            t.isNotEmpty() && t.all { it >= Logic.Loop.speedMs(1) - 20 })
    }

    /** r2 F5 / checklist #18: the row label and the player change together: "Loading k/21" exactly while parked (−1),
     *  "Adding older frames" exactly while the loop plays. Checked every 16 ms across 8 -> 12 frames. */
    @Test fun rowLabelAndPlayerFlipInTheSameComposition() {
        start()
        for (k in 8..12) { load(k)
            repeat(12) { runMs(16)
                val l = label()!!; val parked = st.idx == -1
                assertEquals("k=$k label=\"$l\" idx=${st.idx}", parked, l.startsWith("Loading")) }
        }
        assertEquals("Older frames 12/21", label())
    }

    /** r2 F2 (checklists #4/#17): the fill row at 320/360/448 dp and 1.3x/2.0x font: the bar keeps width and the label is
     *  one line, not ellipsized, inside the row. */
    @Test fun fillRowLayoutAtSmallWidthsAndLargeFonts() {
        var w by mutableStateOf(448); var fs by mutableStateOf(1.3f)
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fs)) {
                Column(Modifier.width(w.dp).testTag("box")) { LoopLoadingRow(75, 75, filling = true) }
            }
        }
        for (width in listOf(320, 360, 448)) for (scale in listOf(1.3f, 2.0f)) {
            w = width; fs = scale; rule.waitForIdle()
            val box = rule.onNodeWithTag("box").fetchSemanticsNode().boundsInRoot
            val bar = rule.onNodeWithTag(TAG_LOOP_LOADING_BAR, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val tn = rule.onNodeWithTag(TAG_LOOP_LOADING, useUnmergedTree = true).fetchSemanticsNode()
            val lr = ArrayList<TextLayoutResult>(); tn.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(lr)
            val tag = "${width} dp @ ${scale}x"
            assertTrue("$tag: bar keeps width (${bar.width})", bar.width > 0f)
            assertEquals("$tag: one line", 1, lr.single().lineCount)
            assertFalse("$tag: not ellipsized", lr.single().isLineEllipsized(0))
            val r = lr.single()
            // softWrap=false lays the paragraph out at the row's max width, so didOverflowWidth compares against that, not the
            // glyphs; "not clipped" = the drawn line ends inside the Text's own size, and no vertical overflow.
            assertTrue("$tag: text not clipped (line ${r.getLineRight(0)} > ${r.size.width})", r.getLineRight(0) <= r.size.width + 0.5f)
            assertFalse("$tag: no vertical clip", r.didOverflowHeight)
            assertTrue("$tag: text inside the row", tn.boundsInRoot.right <= box.right + 1f)
        }
    }
}
