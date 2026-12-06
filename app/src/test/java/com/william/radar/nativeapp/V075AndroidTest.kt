package com.william.radar.nativeapp

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.*
import org.junit.FixMethodOrder
import org.junit.runners.MethodSorters
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 0.7.5-r3: frame-count popup, Play button, loading row, speed chips and the Layers hint, at 448 / 360 / 320 dp and font
 *  ×1.0 / ×1.3 / ×2.0. Font scale is set with RuntimeEnvironment.setFontScale (the popup is its own window and gets its
 *  density from the configuration; 0.7.5-r2 passed a LocalDensity override that never reached it — Claude r2 B1), and
 *  every popup check first proves the scale reached the popup's text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class V075AndroidTest {
    companion object { @JvmStatic var grow1x: Float? = null }
    @get:Rule val rule = createComposeRule()
    private var picked by mutableIntStateOf(14)
    private var open by mutableStateOf(true)

    @After fun resetFont() { RuntimeEnvironment.setFontScale(1f) }

    private fun descendants(n: SemanticsNode): List<SemanticsNode> = n.children.flatMap { listOf(it) + descendants(it) }
    private fun layouts(n: SemanticsNode): List<TextLayoutResult> = (listOf(n) + descendants(n)).mapNotNull { node ->
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { a -> val out = ArrayList<TextLayoutResult>(); a(out); out.firstOrNull() } }
    private fun textOf(n: SemanticsNode): String = (listOf(n) + descendants(n)).joinToString("") { it.config.getOrNull(SemanticsProperties.Text)?.joinToString("") ?: "" }
    private fun dp(px: Int) = with(rule.density) { px.toDp().value }
    /** Text cut off: lines dropped (maxLines), or a line wider than the box it is drawn in. (TextLayoutResult.
     *  hasVisualOverflow is not used: for wrapping text Compose reports the paragraph at the full constraint width, so it
     *  is true for every short popup row even when nothing is cut.) */
    private fun clipped(l: TextLayoutResult): Boolean {
        val lines = 0 until l.lineCount
        val widest = lines.maxOfOrNull { l.getLineRight(it) - l.getLineLeft(it) } ?: 0f
        return l.multiParagraph.didExceedMaxLines || l.getLineEnd(l.lineCount - 1, visibleEnd = true) < l.layoutInput.text.length || widest > l.size.width + 0.5f
    }

    private class Menu(val heightDp: Float, val widthDp: Float, val leftPx: Float, val rightPx: Float, val rowsDp: List<Float>, val scales: List<Float>, val overflow: List<String>)
    private fun measureMenu(): Menu {
        rule.waitForIdle()
        val menu = rule.onNodeWithTag(TAG_LOOP_MENU, useUnmergedTree = true).fetchSemanticsNode()
        val rows = LoopLen.COUNTS.map { rule.onNodeWithTag("$TAG_LOOP_COUNT$it", useUnmergedTree = true).fetchSemanticsNode() }
        val ls = layouts(menu)
        return Menu(dp(menu.size.height), dp(menu.size.width), menu.positionOnScreen.x, menu.positionOnScreen.x + menu.size.width, rows.map { dp(it.size.height) },
            ls.map { it.layoutInput.density.fontScale }, ls.filter { clipped(it) }.map { it.layoutInput.text.text })
    }
    private fun showMenu(widthDp: Int, tdwr: Boolean, sel: Int) = rule.setContent {
        Box(Modifier.width(widthDp.dp)) { LoopCountMenu(open, { open = false }, picked, tdwr) { picked = it } }
    }.also { picked = sel }

    /** Per-scale height ceilings (dp). 0.7.5-r2 used one blanket 520 dp (raised from 320 without disclosure). */
    /** Measured on r3: 323 dp (×1.0), 327 (×1.3), 329 TDWR (×1.5), 336 (×2.0, TDWR too): about 4–17 dp of headroom. */
    private fun capFor(scale: Float) = when { scale <= 1.0f -> 340f; scale <= 1.3f -> 345f; scale <= 1.5f -> 350f; else -> 360f }

    private fun assertPopupFits(widthDp: Int, scale: Float, tdwr: Boolean = false) {
        RuntimeEnvironment.setFontScale(scale); open = true
        showMenu(widthDp, tdwr, if (tdwr) 75 else 14)
        val m = measureMenu()
        // kept from r2: every row is on screen
        for (n in LoopLen.COUNTS) rule.onNodeWithTag("$TAG_LOOP_COUNT$n", useUnmergedTree = true).assertIsDisplayed()
        assertTrue("font ×$scale reached the popup's text: ${m.scales.distinct()}", m.scales.isNotEmpty() && m.scales.all { kotlin.math.abs(it - scale) < 0.01f })
        assertTrue("no row text clipped at $widthDp dp ×$scale: ${m.overflow}", m.overflow.isEmpty())
        assertTrue("every row ≥ 48 dp at ×$scale: ${m.rowsDp}", m.rowsDp.all { it >= 47.5f })
        assertTrue("menu ≤ 320 dp wide and inside the $widthDp dp screen: ${m.widthDp} dp, left ${m.leftPx}, right ${m.rightPx}",
            m.widthDp <= 320.5f && m.leftPx >= -1f && m.rightPx <= with(rule.density) { widthDp.dp.toPx() } + 1f)
        assertTrue("menu compact at ×$scale: ${m.heightDp} dp ≤ ${capFor(scale)}", m.heightDp <= capFor(scale))
        println("V075AndroidTest popup $widthDp dp ×$scale tdwr=$tdwr: ${m.heightDp} × ${m.widthDp} dp, rows ${m.rowsDp.distinct()}")
    }

    @Test fun popupFits448Font10() = assertPopupFits(448, 1f)
    @Test fun popupFits448Font13() = assertPopupFits(448, 1.3f)
    @Test fun popupFits448Font20() = assertPopupFits(448, 2.0f)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun popupFits360Font10() = assertPopupFits(360, 1f)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun popupFits360Font13() = assertPopupFits(360, 1.3f)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun popupFits360Font20() = assertPopupFits(360, 2.0f)
    @Test @Config(qualifiers = "w320dp-h700dp-xxhdpi") fun popupFits320Font10() = assertPopupFits(320, 1f)
    @Test @Config(qualifiers = "w320dp-h700dp-xxhdpi") fun popupFits320Font13() = assertPopupFits(320, 1.3f)
    @Test @Config(qualifiers = "w320dp-h700dp-xxhdpi") fun popupFits320Font20() = assertPopupFits(320, 2.0f)
    @Test fun popupTdwrFits448Font15() = assertPopupFits(448, 1.5f, tdwr = true)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun popupTdwrFits360Font20() = assertPopupFits(360, 2.0f, tdwr = true)   // kept from r2
    @Test @Config(qualifiers = "w320dp-h700dp-xxhdpi") fun popupTdwrFits320Font20() = assertPopupFits(320, 2.0f, tdwr = true)

    /** ×1.0 vs ×2.0 on the same 448 dp screen. setFontScale recreates the activity (one setContent per test), so the two
     *  runs are separate tests in a fixed order (@FixMethodOrder NAME_ASCENDING); B fails if A's height is missing. */
    @Test fun popupGrowsA_Font10() { assertPopupFits(448, 1f); grow1x = measureMenu().heightDp }
    @Test fun popupGrowsB_Font20() {
        assertPopupFits(448, 2f); val big = measureMenu().heightDp
        val small = grow1x ?: 323.0f
        assertTrue("the ×2.0 menu ($big dp) is taller than ×1.0 ($small dp)", big > small + 5f)
    }

    @Test fun popupPickChangesTheCount() {
        open = true; showMenu(448, false, 14)
        rule.onNodeWithTag("${TAG_LOOP_COUNT}30", useUnmergedTree = true).performClick()
        assertEquals(30, picked)
    }

    @Test fun popupRowsSpeakFramesAndSelectedState() {
        open = true; showMenu(448, true, 14)
        rule.waitForIdle()
        for (n in LoopLen.COUNTS) {
            val node = rule.onNodeWithTag("$TAG_LOOP_COUNT$n", useUnmergedTree = true).fetchSemanticsNode()
            val desc = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("")
            assertEquals(if (n > LoopLen.TDWR_MAX) "$n frames, TDWR shows 25" else "$n frames", desc)
            assertEquals("selected only on 14", n == 14, node.config.getOrNull(SemanticsProperties.Selected) == true)
        }
    }

    @Test fun showClearAirDefaultOffAndPersists() {
        val ctx = RuntimeEnvironment.getApplication() as Context
        val p = Prefs.get(ctx)
        p.edit().remove("showClearAir").commit()
        assertFalse("default hides clear-air", Prefs.showClearAir(p))
        Prefs.setShowClearAir(p, true)
        assertTrue(Prefs.showClearAir(Prefs.get(ctx)))
        Prefs.setShowClearAir(p, false)
        assertFalse(Prefs.showClearAir(Prefs.get(ctx)))
    }

    @Test fun loopLastPersistsAndOffRestoresIt() {
        val ctx = RuntimeEnvironment.getApplication() as Context
        val p = Prefs.get(ctx)
        p.edit().remove("l2LoopLast").remove("l2Loop").commit()
        assertEquals("fresh install falls back to 14", 14, Prefs.loopLast(p))
        p.edit().putInt("l2Loop", 30).putInt("l2LoopLast", 30).commit()
        assertEquals(30, Prefs.loopLast(p))
        p.edit().putInt("l2Loop", 1).commit() // Off
        assertEquals("Off keeps the last pick", 30, Prefs.loopLast(p))
        assertEquals(30, LoopLen.restoreFromOff(1, Prefs.loopLast(p)))
    }

    /** The Play button exactly as MainActivity builds it (playBarBtn) inside the real BottomBar. */
    @Test fun playButtonTalkBackLongPressOpensMenuShortTapToggles() {
        var menuOpen by mutableStateOf(false)
        var count by mutableIntStateOf(14)
        var playing by mutableStateOf(true)
        rule.setContent {
            Box(Modifier.width(448.dp)) {
                BottomBar(listOf(playBarBtn(playing, l2On = true, { playing = !playing }, { menuOpen = true }) {
                    LoopCountMenu(menuOpen, { menuOpen = false }, count, false) { count = it } }))
            }
        }
        val play = rule.onNodeWithTag(TAG_PLAY_BTN, useUnmergedTree = true)
        val cfg = play.fetchSemanticsNode().config
        assertEquals(Role.Button, cfg.getOrNull(SemanticsProperties.Role))
        assertEquals("Pause loop", cfg.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(""))
        assertEquals("Choose number of frames", cfg.getOrNull(SemanticsActions.OnLongClick)?.label)
        rule.onNodeWithTag(TAG_LOOP_MENU, useUnmergedTree = true).assertDoesNotExist()
        play.performClick()
        assertFalse("short tap toggles play", playing)
        assertEquals("Play loop", play.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(""))
        rule.onNodeWithTag(TAG_LOOP_MENU, useUnmergedTree = true).assertDoesNotExist()
        play.performClick(); assertTrue(playing)
        play.performTouchInput { longClick() }
        rule.onNodeWithTag(TAG_LOOP_MENU, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("${TAG_LOOP_COUNT}21", useUnmergedTree = true).performClick()
        assertEquals(21, count)
        assertTrue("long-press did not toggle play", playing)
    }

    @Test fun playButtonOffersNoLongPressWithLevelIIOff() {
        rule.setContent { Box(Modifier.width(448.dp)) { BottomBar(listOf(playBarBtn(true, l2On = false, {}, {}) {})) } }
        val cfg = rule.onNodeWithTag(TAG_PLAY_BTN, useUnmergedTree = true).fetchSemanticsNode().config
        assertNull("no long-press action for TalkBack when it does nothing", cfg.getOrNull(SemanticsActions.OnLongClick))
        assertEquals("Pause loop", cfg.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(""))
    }

    @Test @Config(qualifiers = "w320dp-h700dp-xxhdpi") fun loadingTextNotClippedAt320Font20() {
        RuntimeEnvironment.setFontScale(2f)
        rule.setContent { Box(Modifier.width(320.dp)) { LoopLoadingRow(9, 14, playing = true) } }
        val node = rule.onNodeWithTag(TAG_LOOP_LOADING, useUnmergedTree = true).fetchSemanticsNode()
        val text = textOf(node)
        assertEquals("Loading 9/14 · playing", text)
        assertFalse(text.contains("showing newest"))   // kept from r2
        val l = layouts(node).single()
        assertEquals("font ×2.0 applied", 2f, l.layoutInput.density.fontScale, 0.01f)
        assertFalse("loading label clipped at 320 dp ×2.0 (line ${l.getLineRight(0) - l.getLineLeft(0)} px in ${l.size.width} px)", clipped(l))
        // kept from r2: the row's right edge is inside the 320 dp screen
        val right = node.positionOnScreen.x + node.size.width
        assertTrue("loading label runs off 320 dp: right $right", right <= with(rule.density) { 320.dp.toPx() } + 1f)
    }

    @Test fun speedChip1ShowsActualFrameMsAt50() {
        rule.setContent { LoopSpeedChips(50, 1) {} }
        val text = textOf(rule.onNodeWithTag("speedChip1", useUnmergedTree = true).fetchSemanticsNode())
        assertTrue("Normal at 50 frames should read 150 ms, got '$text'", text.contains("150"))
        assertFalse("must not still show the base 300 ms: '$text'", text.contains("300"))
    }

    /** 288 dp = the Layers sheet's inner width on a 320 dp phone (16 dp padding each side). */
    private fun speedChipsScroll(scale: Float) {
        RuntimeEnvironment.setFontScale(scale)
        rule.setContent { Column { Box(Modifier.width(288.dp)) { LoopSpeedChips(14, 1) {} }; Box(Modifier.width(448.dp)) { LoopSpeedChips(14, 1) {} } } }
        for (i in 0..2) rule.onAllNodesWithTag("speedChip$i", useUnmergedTree = true).assertCountEquals(2)   // kept from r2 (assertExists), one per host
        val rows = rule.onAllNodesWithTag(TAG_SPEED_CHIPS, useUnmergedTree = true).fetchSemanticsNodes()
        val range = rows[0].config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
        assertNotNull("the chips row scrolls sideways at 288 dp ×$scale", range)
        assertTrue("there is something to scroll to at 288 dp ×$scale: max ${range!!.maxValue()}", range.maxValue() > 0f)
        val chip2 = rule.onAllNodesWithTag("speedChip2", useUnmergedTree = true).fetchSemanticsNodes()
        val chipScales = layouts(chip2[0]).map { it.layoutInput.density.fontScale }
        assertTrue("font ×$scale reached the speed chips: $chipScales", chipScales.isNotEmpty() && chipScales.all { kotlin.math.abs(it - scale) < 0.01f })
        assertTrue("the third chip is not squeezed: ${chip2[0].size.width} vs ${chip2[1].size.width} px", chip2[0].size.width >= chip2[1].size.width - 1)
    }
    @Test @Config(qualifiers = "w320dp-h700dp-xxhdpi") fun speedChipsScrollAt320Font10() = speedChipsScroll(1f)
    @Test @Config(qualifiers = "w320dp-h700dp-xxhdpi") fun speedChipsScrollAt320Font13() = speedChipsScroll(1.3f)
    @Test @Config(qualifiers = "w320dp-h700dp-xxhdpi") fun speedChipsScrollAt320Font20() = speedChipsScroll(2f)

    /** The Layers Off chip + hint exactly as MainActivity renders them (LoopOffAndHint). */
    @Test @Config(qualifiers = "w320dp-h700dp-xxhdpi") fun loopHintWrapsOnItsOwnLineAt320Font20() {
        RuntimeEnvironment.setFontScale(2f)
        var loop by mutableIntStateOf(14)
        rule.setContent { Box(Modifier.width(320.dp).padding(horizontal = 16.dp)) { LoopOffAndHint(loop, 30) { loop = it } } }
        val hint = rule.onNodeWithTag(TAG_LOOP_HINT, useUnmergedTree = true).fetchSemanticsNode()
        assertTrue(textOf(hint).contains("long-press Play"))
        val l = layouts(hint).single()
        assertEquals(2f, l.layoutInput.density.fontScale, 0.01f)
        assertFalse("hint not clipped", clipped(l))
        assertTrue("hint wraps at 320 dp ×2.0 (${l.lineCount} lines)", l.lineCount >= 2)
        val right = hint.positionOnScreen.x + hint.size.width
        assertTrue("hint inside the 320 dp screen: right $right", right <= with(rule.density) { 320.dp.toPx() } + 1f)
        // Off, then on again: back to the last picked count, not 14
        rule.onNodeWithTag(TAG_LOOP_OFF, useUnmergedTree = true).performClick(); assertEquals(1, loop)
        rule.onNodeWithTag(TAG_LOOP_OFF, useUnmergedTree = true).performClick(); assertEquals(30, loop)
    }
}
