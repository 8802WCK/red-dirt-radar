package com.william.radar.nativeapp

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 0.7.3: the new bottom area (one wind row with a fixed slot, scrubber, bottom bar) and the header hint, rendered with
 *  the real composables at 448 dp (Pixel 11 Pro XL) and 360 dp, font ×1.0 and ×1.3. Screenshots → /workspace/radar/prove-073/.
 *  The 0.7.2-r2 wind block (the "At you" text + slider + label line) is rebuilt here from the r2 source, only to measure
 *  and show the height saved. The timeline row repeats MainActivity's (slider + yellow time); the REF legend is not drawn. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
class V073AndroidTest {
    @get:Rule val rule = createComposeRule()
    private val out = File("/workspace/radar/prove-074/v073-tests")   // 0.7.4: was prove-073 (kept as 0.7.3 evidence)
    private fun save(name: String) {
        if (!out.isDirectory) return
        rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, File(out, name).outputStream())
    }
    private val panel = Color(0xE60A0E14)
    private var font by mutableStateOf(1f)
    private var outside by mutableStateOf(false)
    private val line = "+1 h Sun 12 AM · NNW 8 G16 kt"   // the field-test hour (Stratford, Nov 22, 12 AM)
    private val bar = listOf(BarBtn("⏸", 1f) {}, BarBtn("◎", 1f) {}, BarBtn("KAMA ▾", 1.5f) {}, BarBtn("Layers", 1.5f) {},
        BarBtn("☀", 1f) {}, BarBtn("⟳", 1f) {})

    @Composable private fun Timeline() = Row(Modifier.testTag(TAG_LOOP_SCRUBBER), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(32.dp)) { Slider(6f, {}, Modifier.fillMaxSize(), valueRange = 0f..9f) }
        Text(" 12:18 AM −27 min", fontSize = 12.sp, color = Color(0xFFFFD84A), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
    /** MainActivity's bottom panel, 0.7.3: wind row, scrubber, bottom bar (padding as MainActivity: 8 dp sides, 6 dp top/bottom). */
    @Composable private fun Bottom073(label: String) = Column(Modifier.fillMaxWidth().background(panel, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
        .padding(horizontal = 8.dp, vertical = 6.dp)) {
        Box(Modifier.testTag("wind")) { WindyHourSlider(1f, Windy.MAX_FH, {}, {}, label, outside) }
        // r1 (T3): the same measurer and style WindyHourSlider uses, so the test's bound counts the same lines
        measurer = rememberTextMeasurer(); windStyle = LocalTextStyle.current.merge(fontSize = WINDY_FONT, lineHeight = WINDY_LINE)
        Timeline(); BottomBar(bar)
    }
    /** The 0.7.2-r2 wind block, rebuilt from the r2 source (MainActivity "At you" Text + r2 WindyHourSlider). */
    @Composable private fun Wind072r2() = Column(Modifier.testTag("wind")) {
        Text("At you: Sun 12 AM CT (HRRR +1 h): from NNW (348°) 8 kt, gusts 16 kt", fontSize = 12.sp, color = Color(0xFFB8F0C8), maxLines = 2)
        Column(Modifier.fillMaxWidth()) {
            Slider(1f, {}, Modifier.fillMaxWidth().height(32.dp), valueRange = 1f..18f, steps = 16)
            Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Wind +1 h · Sun 12 AM CT", Modifier.weight(1f, fill = false), fontSize = 12.sp, color = Color(0xFFB8F0C8), maxLines = 1, softWrap = false)
                Text(" · ${SunMoon.OUTSIDE_SHOOTING}", fontSize = 12.sp, color = AMBER, maxLines = 1, softWrap = false)
            }
        }
    }
    private fun show(widthDp: Int, content: @Composable () -> Unit) = rule.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, font)) {
            Box(Modifier.width(widthDp.dp).background(Color(0xFF05070A))) { content() } }
    }
    private fun hDp(tag: String): Dp = with(rule.density) { rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().size.height.toDp() }
    private fun wDp(tag: String): Dp = with(rule.density) { rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().size.width.toDp() }
    private fun natural(tag: String): Float {
        val l = mutableListOf<TextLayoutResult>()
        rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(l)
        return l.single().multiParagraph.intrinsics.maxIntrinsicWidth
    }
    private var measurer: TextMeasurer? = null
    private var windStyle: TextStyle? = null
    /** r1 (T3): the lines the wind card reserves at the card's text width, from windyLines (not a constant). */
    private fun reservedLines(): Int {
        val tm = measurer!!; val st = windStyle!!
        val px = rule.onNodeWithTag("wind", useUnmergedTree = true).fetchSemanticsNode().size.width - with(rule.density) { WINDY_PAD_H.roundToPx() } * 2
        return windyLines({ t -> tm.measure(t, st, softWrap = false, maxLines = 1).size.width },
            { t -> tm.measure(t, st, constraints = Constraints(maxWidth = maxOf(1, px))).lineCount }, px)
    }
    private fun labelFits(): Boolean = natural(TAG_WINDY_LABEL) <= rule.onNodeWithTag(TAG_WINDY_LABEL, useUnmergedTree = true).fetchSemanticsNode().size.width + 0.5f

    /** The bottom area at one width and font: the wind block is ONE row (≤ 40 dp, vs ~80 dp in r2), its height and the
     *  slider width do not change with the note, and the screenshot is saved with the note on and off. */
    private fun bottomAt(widthDp: Int, fs: Float) {
        font = fs; outside = false
        show(widthDp) { Bottom073(line) }
        val h0 = hDp("wind"); val w0 = wDp(TAG_WINDY_SLIDER)
        // 0.7.4 (William's 0.7.3 field video; disclosed): 0.7.3 asserted "the wind row is ONE row, ≤ 40 dp". The wind
        // controls are now their own card (line above a full-width slider), so the bound is: the line's reserved text
        // lines (at most 2 at 448 / 360 dp, ×1.0 / ×1.3) + the 28 dp slider + 6 dp card padding + WINDY_GAP, and the card
        // ends above the scrubber
        // r1 (Claude T3): the line count comes from windyLines(…) at this width and font, not the constant 2; each line is
        // reserved in whole pixels (see WindyHourSlider)
        val lines = reservedLines(); val d = rule.density.density
        val lineDp = measurer!!.measure("0", windStyle!!, maxLines = 1).size.height / d
        println("V073 bottom $widthDp dp ×$fs: windyLines = $lines")
        assertTrue("wind card at $widthDp dp ×$fs: $h0 ($lines lines)", h0.value <= lineDp * lines + 28f + 6f + WINDY_GAP.value + 1f)
        val wb = rule.onNodeWithTag(TAG_WINDY_SLOT, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val tb = rule.onNodeWithTag(TAG_LOOP_SCRUBBER, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("wind card ends above the scrubber at $widthDp dp ×$fs", wb.bottom <= tb.top)
        save("bottom-073-${widthDp}dp-font$fs.png")
        outside = true; rule.waitForIdle()
        assertEquals("row height with the note", h0.value, hDp("wind").value, 0.01f)
        assertEquals("slider width with the note", w0.value, wDp(TAG_WINDY_SLIDER).value, 0.01f)
        val n = natural(TAG_WINDY_NOTE); val nw = rule.onNodeWithTag(TAG_WINDY_NOTE, useUnmergedTree = true).fetchSemanticsNode().size.width
        assertTrue("note whole at $widthDp dp ×$fs: $n > $nw", n <= nw + 0.5f)
        save("bottom-073-${widthDp}dp-font$fs-note.png")
        println("V073 bottom $widthDp dp ×$fs: wind card ${h0.value} dp, slider ${w0.value} dp, line fits=${labelFits()}")
    }
    @Test fun bottomArea448Font10() { bottomAt(448, 1.0f); assertTrue("field-test line fits on the Pixel", labelFits()) }
    @Test fun bottomArea448Font13() = bottomAt(448, 1.3f)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun bottomArea360Font10() { bottomAt(360, 1.0f); assertTrue("field-test line fits at 360 dp", labelFits()) }
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun bottomArea360Font13() = bottomAt(360, 1.3f)

    /** Height saved against the r2 wind block at the same width and font (same text, note on in both). */
    @Test fun windBlockPinnedAt448Font10() {
        font = 1f; outside = true
        var old by mutableStateOf(true)
        show(448) { Column(Modifier.background(panel).padding(horizontal = 8.dp, vertical = 6.dp)) { if (old) Wind072r2() else Box(Modifier.testTag("wind")) { WindyHourSlider(1f, Windy.MAX_FH, {}, {}, line, true) } } }
        val hOld = hDp("wind"); save("wind-072r2-448dp-font1.0.png")
        old = false; rule.waitForIdle()
        val hNew = hDp("wind")
        save("wind-073-448dp-font1.0.png")
        println("V073 wind block 448 dp ×1.0: r2 ${hOld.value} dp → 0.7.4 ${hNew.value} dp")
        // 0.7.4 (disclosed): 0.7.3 asserted ≤ 0.6 × the r2 block (its one-row layout). The 0.7.4 card (William's field
        // video: own slot, never cut) is still shorter than r2's block, asserted here, but not by 40 %
        assertTrue("0.7.4 ${hNew.value} dp vs r2 ${hOld.value} dp", hNew.value < hOld.value)
        // r1 (Claude T3): renamed from windBlockMuchShorterThan072r2 and pinned: the Pixel layout (448 dp ×1.0) is ≤ 56 dp
        assertTrue("wind block at 448 dp ×1.0 ≤ 56 dp: ${hNew.value}", hNew.value <= 56f)
    }

    /** Fix 5 under drag: every label state (loading, showing another hour, long gusty line) keeps slider and row size. */
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun windRowNeverResizesAt360Font13() {
        font = 1.3f; var label by mutableStateOf(line)
        show(360) { Box(Modifier.testTag("wind")) { WindyHourSlider(5f, Windy.MAX_FH, {}, {}, label, outside) } }
        val w0 = wDp(TAG_WINDY_SLIDER); val h0 = hDp("wind")
        for (l in listOf("+5 h · loading…", "+18 h Wed 12 PM (showing +11 h)", "+18 h Wed 12 PM · WNW 23 G35 kt", "+5 h Thu 11 AM · calm", line))
            for (o in listOf(false, true)) {
                label = l; outside = o; rule.waitForIdle()
                assertEquals("slider \"$l\" note=$o", w0.value, wDp(TAG_WINDY_SLIDER).value, 0.01f)
                assertEquals("row \"$l\" note=$o", h0.value, hDp("wind").value, 0.01f)
            }
    }

    /** 0.7.6: clear-air hint moved off the front line into the header dropdown (asserted absent collapsed, whole expanded). */
    private fun hintAt(widthDp: Int, name: String) {
        val now = 1_763_793_900_000L
        val s = HeaderState("KAMA", "Amarillo, TX · nearest site (auto)", "REF 0.5°", now - 27 * 60_000L, now - 3 * 60_000L, 6, 10, 0,
            emptyList(), 0, 0, emptyList(), emptyList(), now, hint = Logic.clearAirHint(35, 537_000L))
        var exp by mutableStateOf(false)
        show(widthDp) { StatusHeader(s, exp, false, {}, {}, Modifier.padding(8.dp)) }
        rule.onNodeWithTag(TAG_HEADER_HINT, useUnmergedTree = true).assertDoesNotExist()
        exp = true; rule.waitForIdle()
        rule.onNodeWithText("clear-air · ~9 min scans", useUnmergedTree = true).assertExists()
        assertTrue("hint whole at $widthDp dp", natural(TAG_HEADER_HINT) <= rule.onNodeWithTag(TAG_HEADER_HINT, useUnmergedTree = true).fetchSemanticsNode().size.width + 0.5f)
        save(name)
    }
    @Test fun headerHint448() { font = 1f; hintAt(448, "header-hint-448dp.png") }
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun headerHint360Font13() { font = 1.3f; hintAt(360, "header-hint-360dp-font1.3.png") }
    @Test fun noHintWithoutClearAir() {
        val now = 1_763_793_900_000L
        val s = HeaderState("KTLX", "Oklahoma City, OK", "REF 0.5°", now, now, 9, 10, 0, emptyList(), 0, 0, emptyList(), emptyList(), now,
            hint = Logic.clearAirHint(212, Logic.Loop.STEP_MS))
        show(448) { StatusHeader(s, true, false, {}, {}) }
        rule.onNodeWithTag(TAG_HEADER_HINT, useUnmergedTree = true).assertDoesNotExist()
    }
}
