package com.william.radar.nativeapp

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** 0.7.2: the Sun & Moon card rendered at Pixel 11 Pro XL size (448×997 dp, xxhdpi, as HeaderRenderTest): both tabs,
 *  the no-moonrise day, and that it stays compact. Screenshots go to /workspace/radar/prove-072-r2/.
 *  r1: the Windy slider keeps its width (Claude MUST 2) and the bottom row never clips a label (Claude minor). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
class V072AndroidTest {
    @get:Rule val rule = createComposeRule()
    private val chi = ZoneId.of("America/Chicago")
    private val yukon = SunMoon.Place(35.5067, -97.7625, "your location")

    private fun save(name: String) {
        val dir = File("/workspace/radar/prove-074/v072-tests"); if (!dir.isDirectory) return   // 0.7.4: was prove-073/v072-tests (kept as 0.7.3 evidence)
        rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, File(dir, name).outputStream())
    }

    @Test fun cardShowsSunThenMoonAndStaysCompact() {
        val now = LocalDate.of(2026, 11, 1).atTime(10, 0).atZone(chi).toInstant().toEpochMilli()
        val sd = SunMoon.sunDay(LocalDate.of(2026, 11, 1), chi, yukon.lat, yukon.lon)
        rule.setContent { Box(Modifier.width(448.dp).background(Color(0xFF0C1016))) { SunMoonCard(yukon, chi, now) } }
        rule.onNodeWithText("Sunrise").assertExists(); rule.onNodeWithText("Last light").assertExists()
        rule.onNodeWithText(SunMoon.hm(sd.riseShown, chi)).assertExists(); rule.onNodeWithText("for your location").assertExists()
        val sh = SunMoon.shootingHours(sd)!!
        rule.onNodeWithText("Legal shooting hours (OK)").assertExists()
        rule.onNodeWithText("${SunMoon.hm(sh.first, chi)} – ${SunMoon.hm(sh.second, chi)}").assertExists()
        rule.onNodeWithText(SunMoon.dur(sd.daylightMs)).assertExists()
        val h = with(rule.density) { rule.onRoot().fetchSemanticsNode().size.height.toDp() }
        assertTrue("card height $h (compact: ≤ 240 dp)", h <= 240.dp)
        save("card-sun-2026-11-01.png")
        rule.onNodeWithText("Moon").performClick()
        rule.onNodeWithText("Moonrise").assertExists()
        rule.onNodeWithText("none today").assertExists()   // Nov 1 2026, Central time: no moonrise (USNO)
        rule.onNodeWithText(SunMoon.moonDay(LocalDate.of(2026, 11, 1), chi, yukon.lat, yukon.lon).phase).assertExists()
        rule.onNodeWithText("Sunrise").assertDoesNotExist()
        save("card-moon-2026-11-01.png")
    }

    /** 0.7.4 (Claude 0.7.3 review: "restore the slider-fills-its-area assert"; William's field video): the wind block is
     *  its own full-width card and the slider spans the card's inner width again (0.7.2's "≥ 440 dp at 448", minus the
     *  card's 2 × WINDY_PAD_H). Replaces 0.7.3's fixed half-width slot check (assertSlotFixed), whose slot is gone. */
    private fun assertSliderFills(rowDp: Int) {
        val inner = rowDp.dp - WINDY_PAD_H * 2
        assertTrue("slider ${widthDp(TAG_WINDY_SLIDER)} fills the card's inner width $inner at $rowDp dp", widthDp(TAG_WINDY_SLIDER).value >= inner.value - 0.5f)
        assertEquals("card spans the row", rowDp.toFloat(), widthDp(TAG_WINDY_SLOT).value, 0.5f)
    }
    private fun widthDp(tag: String): Dp = with(rule.density) { rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().size.width.toDp() }
    private fun heightDp(tag: String): Dp = with(rule.density) { rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().size.height.toDp() }

    /** r1 (Claude MUST 2): 0.7.2 put the label beside the slider, which shrank it 291 → 177 dp with the note and to
     *  91 dp while an hour loaded. Now the slider width (and the block height) is identical in every state. */
    @Test fun windySliderWidthNeverChanges() {
        var label by mutableStateOf("Wind +6 h · Sat 4 PM"); var outside by mutableStateOf(false)
        rule.setContent { Box(Modifier.width(448.dp).background(Color(0xFF0C1016))) { WindyHourSlider(6f, Windy.MAX_FH, {}, {}, label, outside) } }
        val w0 = widthDp(TAG_WINDY_SLIDER); val h0 = heightDp(TAG_WINDY_SLOT)
        // 0.7.4: the slider spans the wind card again (0.7.3 shared one row with a fixed-width label slot)
        assertSliderFills(448)
        val states = listOf("Wind +6 h · Sat 4 PM" to true, "Wind +6 h · loading…" to false, "Wind +6 h · loading…" to true,
            "Wind +17 h · Sun 11 PM (showing +3 h)" to true, "Wind +17 h · Sun 11 PM (showing +3 h)" to false)
        for ((l, o) in states) {
            label = l; outside = o; rule.waitForIdle()
            assertEquals("slider width with \"$l\" outside=$o", w0.value, widthDp(TAG_WINDY_SLIDER).value, 0.01f)
            // 0.7.4 (disclosed): the whole wind card's height is compared (0.7.3: the label line's), since the label line
            // now wraps instead of being cut and the card reserves the worst-case lines
            assertEquals("wind card height with \"$l\" outside=$o", h0.value, heightDp(TAG_WINDY_SLOT).value, 0.01f)
            // r2: the label and the note are separate Texts
            val txt = rule.onNodeWithTag(TAG_WINDY_LABEL, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("")
            assertEquals(l, txt)
            if (o) rule.onNodeWithTag(TAG_WINDY_NOTE, useUnmergedTree = true).assertExists() else rule.onNodeWithTag(TAG_WINDY_NOTE, useUnmergedTree = true).assertDoesNotExist()
        }
        label = "Wind +17 h · Sun 11 PM (showing +3 h)"; outside = true; rule.waitForIdle(); save("slider-outside-loading.png")
    }

    /** r2 (Claude r1 review #2): mid-drag the label carries "(showing +N h)"; the amber note must still be shown whole.
     *  r1 ellipsized the note: measured with Roboto 12 sp, label + note needs ~449 dp at font ×1.3 and ~346 dp at ×1.0. */
    private fun noteWholeAt(widthDp: Int, font: Float) {
        sliderFont = font
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, sliderFont)) {
                Box(Modifier.width(widthDp.dp).background(Color(0xFF0C1016))) {
                    WindyHourSlider(12f, Windy.MAX_FH, {}, {}, "Wind +18 h · Wed 12 PM CT (showing +11 h)", true) } }
        }
        val out = mutableListOf<TextLayoutResult>()
        rule.onNodeWithTag(TAG_WINDY_NOTE, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
        val natural = out.single().multiParagraph.intrinsics.maxIntrinsicWidth
        val node = rule.onNodeWithTag(TAG_WINDY_NOTE, useUnmergedTree = true).fetchSemanticsNode().size.width
        assertTrue("note clipped at $widthDp dp, font ×$font: needs ${natural}px, has ${node}px", natural <= node + 0.5f)
        save("slider-note-${widthDp}dp-font$font.png")
    }
    @Test fun windyNoteWholeWhileDragging448Font13() = noteWholeAt(448, 1.3f)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun windyNoteWholeWhileDragging360Font10() = noteWholeAt(360, 1.0f)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun windyNoteWholeWhileDragging360Font13() = noteWholeAt(360, 1.3f)

    /** r1 (Claude #2 test): the Windy block at 448 dp and 360 dp, font ×1.3: identical slider width for an inside and an
     *  outside hour, and the block's height (the bottom panel) does not change either. */
    private var sliderFont by mutableStateOf(1.3f)
    private fun sliderAt(widthDp: Int, outsideState: () -> Boolean) = rule.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, sliderFont)) {
            Box(Modifier.width(widthDp.dp).background(Color(0xFF0C1016))) {
                WindyHourSlider(6f, Windy.MAX_FH, {}, {}, "Wind +6 h · Sat 6 AM (showing +3 h)", outsideState()) } }
    }
    private fun insideVsOutside(widthDp: Int) {
        var outside by mutableStateOf(false); sliderAt(widthDp) { outside }
        val w0 = widthDp(TAG_WINDY_SLIDER); val h0 = rule.onRoot().fetchSemanticsNode().size.height
        outside = true; rule.waitForIdle()
        assertEquals("slider width at $widthDp dp, font ×1.3", w0.value, widthDp(TAG_WINDY_SLIDER).value, 0.01f)
        assertEquals("panel height at $widthDp dp, font ×1.3", h0, rule.onRoot().fetchSemanticsNode().size.height)
        // 0.7.4: slider spans the card again (0.7.3: slider + fixed slot filled the row)
        assertSliderFills(widthDp)
        save("slider-outside-${widthDp}dp-font1.3.png")
    }
    @Test fun windySliderSameWidthInsideOutside448Font13() = insideVsOutside(448)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun windySliderSameWidthInsideOutside360Font13() = insideVsOutside(360)

    private val bar = listOf(BarBtn("▶", 1f) {}, BarBtn("◎", 1f) {}, BarBtn("KTLX ▾", 1.5f) {}, BarBtn("Layers", 1.5f) {},
        BarBtn("3D", 1f, active = true) {}, BarBtn("☀", 1f) {}, BarBtn("⟳", 1f) {})   // the widest case: 3D offered
    private fun layout(text: String): TextLayoutResult {
        val out = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
        return out.single()
    }
    /** The label's natural one-line width (from the laid-out paragraph) plus Btn's 2 dp padding each side fits the
     *  button. (TextLayoutResult.hasVisualOverflow is not usable here: for softWrap = false text Compose reports the
     *  paragraph at the constraint width, so it flags every short label.) */
    private fun assertFits(text: String, where: String) {
        val natural = layout(text).multiParagraph.intrinsics.maxIntrinsicWidth
        val btn = rule.onNodeWithText(text).fetchSemanticsNode().size.width
        val pad = with(rule.density) { 4.dp.toPx() }
        assertTrue("$text clipped $where: label ${natural}px + padding > button ${btn}px", natural + pad <= btn + 0.5f)
    }
    private var fontScale by mutableStateOf(1f)
    private fun barAt(widthDp: Int) = rule.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
            Box(Modifier.width(widthDp.dp).background(Color(0xFF0C1016))) { BottomBar(bar) } }
    }
    private fun scrollable() = rule.onNodeWithTag(TAG_BOTTOM_BAR).fetchSemanticsNode().config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)

    /** r1 (Claude minor): the Pixel 11 Pro XL at normal text keeps the 0.7.2 weighted layout, no scrolling. */
    @Test fun bottomBarKeepsWeightsOnPixel() {
        barAt(448)
        assertNull("no sideways scroll on the Pixel", scrollable())
        val share = barShares(448.dp, 6.dp, bar.map { it.weight })
        for ((i, b) in bar.withIndex()) {
            assertFits(b.text, "")
            val w = with(rule.density) { rule.onAllNodes(hasClickAction())[i].fetchSemanticsNode().size.width.toDp() }
            assertEquals("${b.text} width", share[i].value, w.value, 1f)
        }
        save("bottom-bar-448dp-font1.0.png")
    }

    /** r1 (Claude minor): a narrow phone with the largest text: no label is clipped; the row scrolls instead. */
    @Test @Config(qualifiers = "w320dp-h640dp-xhdpi") fun bottomBarNeverClipsOnNarrowPhoneWithLargeText() {
        barAt(320)
        for (fs in listOf(1.3f, 2.0f)) {
            fontScale = fs; rule.waitForIdle()
            for (b in bar) assertFits(b.text, "at 320 dp, font ×$fs")
            val r = scrollable(); assertNotNull("scrolls at font ×$fs", r); assertTrue("content wider than the screen at font ×$fs", r!!.maxValue() > 0f)
            if (fs == 2.0f) save("bottom-bar-320dp-font2.0.png")
        }
    }
}
