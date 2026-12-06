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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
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
import java.time.ZoneId

/** 0.7.4: the two field bugs from William's 0.7.3 video (KAMA, Dumas TX, Nov 23) and the new UI, rendered with the real
 *  composables at 448 dp (Pixel 11 Pro XL) and 360 dp, font ×1.0 and ×1.3. Screenshots → /workspace/radar/prove-074/.
 *  The bottom panel harness repeats MainActivity's order and padding: wind card, loop scrubber (slider + yellow time,
 *  tagged as in MainActivity), bottom bar. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
class V074AndroidTest {
    @get:Rule val rule = createComposeRule()
    private val out = File("/workspace/radar/prove-074")
    private fun save(name: String) {
        if (!out.isDirectory) return
        rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, File(out, name).outputStream())
    }
    private val panel = Color(0xD90C1016)   // MainActivity's Panel (translucent)
    private var font by mutableStateOf(1f)
    private var outside by mutableStateOf(false)
    private var label by mutableStateOf("")
    /** The hour in William's video: "+1 h Mon 9 PM · SSE 10 …" (the rest was cut off; a gust is added as the long case). */
    private val video = "+1 h Mon 9 PM · SSE 10 G18 kt"
    private val bar = listOf(BarBtn("⏸", 1f) {}, BarBtn("◎", 1f) {}, BarBtn("KAMA ▾", 1.5f) {}, BarBtn("Layers", 1.5f) {},
        BarBtn("☀", 1f) {}, BarBtn("⟳", 1f) {})

    @Composable private fun Scrubber() = Row(Modifier.testTag(TAG_LOOP_SCRUBBER), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(32.dp)) { Slider(1f, {}, Modifier.fillMaxSize(), valueRange = 0f..9f, steps = 8) }   // frame dots, as in the video
        Text(Logic.Loop.scrubLabel(newest - 72 * 60_000L, 72 * 60_000L, now), fontSize = 12.sp, color = Color(0xFFFFD84A), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
    @Composable private fun Bottom() = Column(Modifier.fillMaxWidth().background(panel, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
        .padding(horizontal = 8.dp, vertical = 6.dp)) {
        WindyHourSlider(1f, Windy.MAX_FH, {}, {}, label, outside)
        Scrubber(); BottomBar(bar)
    }
    private fun show(widthDp: Int, content: @Composable () -> Unit) = rule.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, font)) {
            Box(Modifier.width(widthDp.dp).background(Color(0xFF05070A))) { content() } }
    }
    private fun node(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    private fun layout(tag: String): TextLayoutResult { val l = mutableListOf<TextLayoutResult>()
        node(tag).config[SemanticsActions.GetTextLayoutResult].action!!.invoke(l); return l.single() }
    /** The text is drawn whole: no ellipsis, no clipped line, and its node is at least as wide as the widest line. */
    private fun assertWhole(tag: String, what: String) {
        val l = layout(tag)
        // every line ends inside the Text node's own drawn size (Compose's semantics layout reports paragraph width =
        // the max constraint here, so hasVisualOverflow is not usable; the node's size is what is drawn and clipped)
        val sz = node(tag).size
        for (i in 0 until l.lineCount) assertTrue("$what line $i cut: right ${l.getLineRight(i)} > node ${sz.width} px", l.getLineRight(i) <= sz.width + 0.5f)
        assertTrue("$what cut at the bottom: ${l.getLineBottom(l.lineCount - 1)} > node ${sz.height} px", l.getLineBottom(l.lineCount - 1) <= sz.height + 0.5f)
        val rootW = rule.onRoot().fetchSemanticsNode().size.width
        assertTrue("$what runs off the screen: right ${node(tag).boundsInRoot.right} > $rootW px", node(tag).boundsInRoot.right <= rootW + 0.5f)
        for (i in 0 until l.lineCount) assertFalse("$what line $i ellipsized", l.isLineEllipsized(i))
        val text = node(tag).config[SemanticsProperties.Text].joinToString("")
        assertEquals("$what: every character laid out", text.length, l.getLineEnd(l.lineCount - 1))
    }
    private fun hDp(tag: String): Dp = with(rule.density) { node(tag).size.height.toDp() }

    // ---------------------------------------------------------------- field bug 1: the wind line
    /** Field bug 1 at one width and font: the wind card ends WINDY_GAP above the scrubber (never over it or its frame
     *  dots), the line and the note are never cut, for the video's hour, every worst-case line, loading, with and
     *  without the amber note; the card's height never changes. */
    private fun windAt(widthDp: Int, fs: Float) {
        font = fs; outside = false; label = video
        show(widthDp) { Bottom() }
        val h0 = hDp(TAG_WINDY_SLOT)
        save("bottom-074-${widthDp}dp-font$fs.png")
        val states = (listOf(video, "+5 h · loading…", "+3 h Tue 2 AM · calm") + Windy.WORST_LINES).flatMap { listOf(it to false, it to true) }
        for ((l, o) in states) {
            label = l; outside = o; rule.waitForIdle()
            val w = node(TAG_WINDY_SLOT).boundsInRoot; val t = node(TAG_LOOP_SCRUBBER).boundsInRoot
            val gap = with(rule.density) { (t.top - w.bottom).toDp() }
            assertTrue("\"$l\" note=$o at $widthDp dp ×$fs: wind card overlaps the scrubber (gap $gap)", gap.value >= WINDY_GAP.value - 0.5f)
            assertWhole(TAG_WINDY_LABEL, "\"$l\" at $widthDp dp ×$fs")
            assertEquals("label text exact", l, node(TAG_WINDY_LABEL).config[SemanticsProperties.Text].joinToString(""))
            if (o) { assertWhole(TAG_WINDY_NOTE, "note with \"$l\" at $widthDp dp ×$fs")
                // r1 (Claude nit): the " · " separator only when the note shares the label's line
                val own = node(TAG_WINDY_NOTE).boundsInRoot.top > node(TAG_WINDY_LABEL).boundsInRoot.top + 1f
                assertEquals("note text for \"$l\" at $widthDp dp ×$fs (own line=$own)", windyNote(!own), node(TAG_WINDY_NOTE).config[SemanticsProperties.Text].joinToString("")) }
            // the label and note stay inside the card
            val lb = node(TAG_WINDY_LABEL).boundsInRoot; assertTrue("label inside the card", lb.bottom <= w.bottom + 0.5f && lb.right <= w.right + 0.5f)
            val why = with(rule.density) { "label ${layout(TAG_WINDY_LABEL).lineCount} lines ${node(TAG_WINDY_LABEL).boundsInRoot.let { "${it.top.toDp()}..${it.bottom.toDp()}" }}" +
                (if (o) ", note ${layout(TAG_WINDY_NOTE).lineCount} lines ${node(TAG_WINDY_NOTE).boundsInRoot.let { "${it.top.toDp()}..${it.bottom.toDp()} left ${it.left.toDp()}" }}" else "") +
                ", card top ${w.top.toDp()}" }
            assertEquals("card height fixed (\"$l\" note=$o; $why)", h0.value, hDp(TAG_WINDY_SLOT).value, 0.01f)
        }
        label = video; outside = true; rule.waitForIdle(); save("bottom-074-${widthDp}dp-font$fs-note.png")
        println("V074 wind card $widthDp dp ×$fs: ${h0.value} dp; slider ${with(rule.density) { node(TAG_WINDY_SLIDER).size.width.toDp().value }} dp")
    }
    @Test fun windLineNeverOverlapsOrTruncates448Font10() = windAt(448, 1.0f)
    @Test fun windLineNeverOverlapsOrTruncates448Font13() = windAt(448, 1.3f)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun windLineNeverOverlapsOrTruncates360Font10() = windAt(360, 1.0f)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun windLineNeverOverlapsOrTruncates360Font13() = windAt(360, 1.3f)
    /** r1 (Claude): the narrowest case, 320 dp at font ×2.0 (the worst lines wrap; lineCount-based reservation). */
    @Test @Config(qualifiers = "w320dp-h700dp-xxhdpi") fun windLineNeverOverlapsOrTruncates320Font20() = windAt(320, 2.0f)
    /** The compact Pixel layout: at 448 dp ×1.0 the video's line and the note share one text line (one-line card). */
    @Test fun windCardIsOneLineOnThePixel() {
        font = 1f; outside = true; label = video
        show(448) { Bottom() }
        assertEquals("one text line + slider", 1, layout(TAG_WINDY_LABEL).lineCount)
        val lb = node(TAG_WINDY_LABEL).boundsInRoot; val nb = node(TAG_WINDY_NOTE).boundsInRoot
        assertEquals("note on the label's line", lb.top, nb.top, 1f)
        assertTrue("card ≤ 60 dp at 448 ×1.0: ${hDp(TAG_WINDY_SLOT)}", hDp(TAG_WINDY_SLOT).value <= 60f)
    }

    // ---------------------------------------------------------------- field bug 2: the header age line
    private val newest = java.time.ZonedDateTime.of(2026, 11, 23, 21, 12, 0, 0, ZoneId.of("America/Chicago")).toInstant().toEpochMilli()
    private val now = newest + 5 * 60_000L
    private fun header(frame: Long, idx: Int) = HeaderState("KAMA", "Amarillo, TX · nearest site (auto)", "REF 0.5°", frame, newest, idx, 10, 0,
        emptyList(), 0, 0, emptyList(), emptyList(), now, hint = Logic.clearAirHint(34, 537_000L))
    private fun headerAt(widthDp: Int, fs: Float) {
        font = fs; var s by mutableStateOf(header(newest, 9)); var exp by mutableStateOf(false)
        show(widthDp) { StatusHeader(s, exp, false, {}, {}, Modifier.padding(8.dp)) }
        // 0.7.6: collapsed front line removes age/newest/hint, keeps them in TalkBack contentDescription and expanded dropdown
        rule.onNodeWithTag(TAG_HEADER_AGE, useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag(TAG_HEADER_NEWEST, useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag(TAG_HEADER_HINT, useUnmergedTree = true).assertDoesNotExist()
        val barDesc0 = node(TAG_HEADER_BAR).config[SemanticsProperties.ContentDescription].joinToString("")
        assertTrue("TalkBack includes age: $barDesc0", barDesc0.contains("5 min old"))
        exp = true; rule.waitForIdle()
        assertEquals("5 min old", node(TAG_HEADER_AGE).config[SemanticsProperties.Text].joinToString(""))
        rule.onNodeWithTag(TAG_HEADER_NEWEST, useUnmergedTree = true).assertDoesNotExist()
        assertWhole(TAG_HEADER_AGE, "age (newest) at $widthDp dp ×$fs"); assertWhole(TAG_HEADER_HINT, "hint at $widthDp dp ×$fs")
        rule.onNodeWithText("clear-air · ~9 min scans", useUnmergedTree = true).assertExists()
        save("header-074-newest-${widthDp}dp-font$fs.png")
        // older frame (2/10, as in the video): the age of the frame on screen first, then the newest scan's time and age
        s = header(newest - 67 * 60_000L, 1); rule.waitForIdle()
        val barDesc1 = node(TAG_HEADER_BAR).config[SemanticsProperties.ContentDescription].joinToString("")
        assertTrue("TalkBack includes age & newest: $barDesc1", barDesc1.contains("1 h 12 min old") && barDesc1.contains("newest 9:12 PM (5 min old)"))
        assertEquals("1 h 12 min old", node(TAG_HEADER_AGE).config[SemanticsProperties.Text].joinToString(""))
        assertEquals("· newest 9:12 PM (5 min old)", node(TAG_HEADER_NEWEST).config[SemanticsProperties.Text].joinToString(""))
        assertWhole(TAG_HEADER_AGE, "age (older) at $widthDp dp ×$fs"); assertWhole(TAG_HEADER_NEWEST, "newest at $widthDp dp ×$fs")
        assertTrue("age comes before newest", node(TAG_HEADER_AGE).boundsInRoot.let { a -> node(TAG_HEADER_NEWEST).boundsInRoot.let { n -> n.top > a.top + 1 || n.left > a.left } })
        rule.onNodeWithText("clear-air · ~9 min scans", useUnmergedTree = true).assertExists()
        save("header-074-older-${widthDp}dp-font$fs.png")
        // r1 (Claude fix A): a frame 20 h old (a 200-frame clear-air loop) carries its date in the header
        s = header(newest - 20 * 3_600_000L, 0); rule.waitForIdle()
        val tm = node(TAG_HEADER_TIME).config[SemanticsProperties.Text].joinToString("")
        assertEquals("compact dated header time: \"$tm\"", "Mon 1:12a", tm)
        val barDesc20 = node(TAG_HEADER_BAR).config[SemanticsProperties.ContentDescription].joinToString("")
        assertTrue("TalkBack dated time: $barDesc20", barDesc20.contains("Nov 23 1:12 AM CT"))
        assertWhole(TAG_HEADER_TIME, "dated time at $widthDp dp ×$fs"); assertWhole(TAG_HEADER_AGE, "age (20 h) at $widthDp dp ×$fs")
        assertWhole(TAG_HEADER_NEWEST, "newest (20 h) at $widthDp dp ×$fs")
        save("header-074r1-20h-${widthDp}dp-font$fs.png")
    }
    @Test fun headerAgeBothStates448Font10() = headerAt(448, 1.0f)
    @Test fun headerAgeBothStates448Font13() = headerAt(448, 1.3f)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun headerAgeBothStates360Font10() = headerAt(360, 1.0f)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun headerAgeBothStates360Font13() = headerAt(360, 1.3f)

    // ---------------------------------------------------------------- r2: William's 0.7.4 KAMA video, header while loading
    /** r2: "loading 10/10… 5 min old" plus the clear-air hint pushed the hint and ▾ onto a THIRD header line (video,
     *  Pixel 11 Pro XL). While the loop loads the header is at most two lines: dot / site / product / time, then the
     *  loading count, the age and ▾ (the hint comes back once the loop is complete). Rows are counted from the items'
     *  tops (FlowRow), and every item stays whole. */
    private fun loadingHeaderAt(widthDp: Int, fs: Float) {
        font = fs
        fun st(ld: Pair<Int, Int>?) = HeaderState("KAMA", "Amarillo, TX · nearest site (auto)", "REF 0.5°", newest, newest, 9, 10, 0,
            emptyList(), 0, 0, emptyList(), emptyList(), now, loading = ld, hint = Logic.clearAirHint(34, 420_000L))
        var s by mutableStateOf(st(10 to 10)); var exp by mutableStateOf(false)
        show(widthDp) { StatusHeader(s, exp, false, {}, {}, Modifier.padding(8.dp)) }
        val barH0 = node(TAG_HEADER_BAR).size.height
        fun rows(): Int { val tops = listOf(TAG_HEADER_TIME, TAG_HEADER_COUNT, TAG_HEADER_CHEVRON).map { with(rule.density) { node(it).boundsInRoot.top.toDp().value } }.sorted()
            return 1 + tops.zipWithNext().count { (a, b) -> b - a > 6f } }
        for (ld in listOf(2 to 10, 10 to 10, 37 to 200, 200 to 200)) {
            s = st(ld); rule.waitForIdle()
            val what = "loading ${ld.first}/${ld.second} at $widthDp dp ×$fs"
            rule.onNodeWithTag(TAG_HEADER_LOADING, useUnmergedTree = true).assertDoesNotExist()
            rule.onNodeWithTag(TAG_HEADER_PROGRESS, useUnmergedTree = true).assertExists()
            assertEquals("header is 1 line, $what", 1, rows())
            assertEquals("no height change while loading ($what)", barH0, node(TAG_HEADER_BAR).size.height)
            rule.onNodeWithTag(TAG_HEADER_HINT, useUnmergedTree = true).assertDoesNotExist()
            assertWhole(TAG_HEADER_TIME, what); assertWhole(TAG_HEADER_COUNT, what)
            if (ld.first == ld.second) save("header-074r2-loading-${ld.second}-${widthDp}dp-font$fs.png")
        }
        // loop complete: progress bar gone, height unchanged, hint in dropdown
        s = st(null); rule.waitForIdle()
        rule.onNodeWithTag(TAG_HEADER_PROGRESS, useUnmergedTree = true).assertDoesNotExist()
        assertEquals("zero height jiggle between loading and loaded", barH0, node(TAG_HEADER_BAR).size.height)
        exp = true; rule.waitForIdle()
        rule.onNodeWithText("clear-air · ~7 min scans", useUnmergedTree = true).assertExists()
    }
    @Test fun headerWhileLoading448Font10() = loadingHeaderAt(448, 1.0f)
    @Test fun headerWhileLoading448Font13() = loadingHeaderAt(448, 1.3f)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun headerWhileLoading360Font10() = loadingHeaderAt(360, 1.0f)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun headerWhileLoading360Font13() = loadingHeaderAt(360, 1.3f)
    @Test @Config(qualifiers = "w320dp-h700dp-xxhdpi") fun headerWhileLoading320Font10() = loadingHeaderAt(320, 1.0f)

    // ---------------------------------------------------------------- (c) the Tracks menu
    /** Claude's fix (c): open the menu, start the loop (pill hidden), stop it (pill back): the menu stays closed. */
    @Test fun tracksMenuDoesNotReopenAfterTheLoop() {
        var playing by mutableStateOf(false); val picks = ArrayList<Int>()
        rule.setContent { Box(Modifier.size(448.dp, 400.dp)) {
            if (Logic.Tracks.pillVisible(1, playing)) TracksPill(1, true, Modifier.align(Alignment.BottomEnd)) { picks += it } } }
        rule.onNodeWithTag(TAG_TRACKS_PILL).performClick()
        rule.onNodeWithTag("${TAG_TRACKS_ITEM}0").assertExists()
        save("tracks-074-menu-open.png")
        playing = true; rule.waitForIdle()
        rule.onNodeWithTag(TAG_TRACKS_PILL).assertDoesNotExist(); rule.onNodeWithTag("${TAG_TRACKS_ITEM}0").assertDoesNotExist()
        playing = false; rule.waitForIdle()
        rule.onNodeWithTag(TAG_TRACKS_PILL).assertExists()
        rule.onNodeWithTag("${TAG_TRACKS_ITEM}0").assertDoesNotExist()
        save("tracks-074-after-loop.png")
        // the menu still works, and picking the current mode does nothing
        rule.onNodeWithTag(TAG_TRACKS_PILL).performClick(); rule.onNodeWithTag("${TAG_TRACKS_ITEM}1").performClick()
        assertEquals(emptyList<Int>(), picks)
        rule.onNodeWithTag(TAG_TRACKS_PILL).performClick(); rule.onNodeWithTag("${TAG_TRACKS_ITEM}2").performClick()
        assertEquals(listOf(2), picks); rule.onNodeWithTag("${TAG_TRACKS_ITEM}0").assertDoesNotExist()
    }

    // ---------------------------------------------------------------- moon tab
    private fun moonAt(widthDp: Int, fs: Float) {
        font = fs
        val yukon = SunMoon.Place(35.5067, -97.7625, "your location"); val chi = ZoneId.of("America/Chicago")
        val t = java.time.ZonedDateTime.of(2026, 11, 23, 21, 15, 0, 0, chi).toInstant().toEpochMilli()
        show(widthDp) { SunMoonCard(yukon, chi, t) }
        val hSun = with(rule.density) { rule.onRoot().fetchSemanticsNode().size.height.toDp() }
        rule.onNodeWithText("Moon").performClick()
        rule.onNodeWithTag(TAG_MOON_TAB, useUnmergedTree = true).assertExists()
        for (k in listOf("Phase", "Lit now", "Moonrise", "Moonset", "Full moon", "New moon")) rule.onNodeWithText(k, useUnmergedTree = true).assertExists()
        val md = SunMoon.moonDay(java.time.LocalDate.of(2026, 11, 23), chi, yukon.lat, yukon.lon)
        rule.onNodeWithText(md.phase, useUnmergedTree = true).assertExists()
        rule.onNodeWithText(SunMoon.dayHm(SunMoon.nextPhase(t, 180.0), chi), useUnmergedTree = true).assertExists()
        rule.onNodeWithText(SunMoon.dayHm(SunMoon.nextPhase(t, 0.0), chi), useUnmergedTree = true).assertExists()
        val (il, _) = SunMoon.illumination(t)
        rule.onNodeWithText("${kotlin.math.round(il * 100).toInt()} %" + if (SunMoon.moonUp(t, yukon.lat, yukon.lon)) " · up now" else " · down now", useUnmergedTree = true).assertExists()
        val hMoon = with(rule.density) { rule.onRoot().fetchSemanticsNode().size.height.toDp() }
        println("V074 moon tab $widthDp dp ×$fs: ${hMoon.value} dp (sun tab ${hSun.value} dp)")
        // r1 (Claude nit, 80 dp key column): the phase name and both dates stay on one line
        for (v in listOf(md.phase, SunMoon.dayHm(SunMoon.nextPhase(t, 180.0), chi), SunMoon.dayHm(SunMoon.nextPhase(t, 0.0), chi))) {
            val l = mutableListOf<TextLayoutResult>()
            rule.onNodeWithText(v, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(l)
            assertEquals("\"$v\" one line at $widthDp dp ×$fs", 1, l.single().lineCount)
        }
        if (fs == 1f) assertTrue("moon tab compact (≤ 240 dp, as the sun tab's bound): $hMoon", hMoon <= 240.dp)
        save("moon-074-${widthDp}dp-font$fs.png")
    }
    @Test fun moonTab448Font10() = moonAt(448, 1.0f)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun moonTab360Font13() = moonAt(360, 1.3f)

    // ---------------------------------------------------------------- long loops on the map seam
    private fun liteFrame(): RadarVm.L2Frame {
        val t = LoopTiers.liteTile(35.333, -97.278)
        val px = IntArray(t.w * t.h) { if (it % 640 in 300..340) 0xFF33CC33.toInt() else 0 }
        return RadarVm.L2Frame(emptyList(), "KTLX", L2.REF, 0.5f, 1L, 0f, 212, Cut(1), 35.333, -97.278, IntArray(0), "", "lite", false, "",
            lite = LiteImage.encode(px, t.w, t.h), liteTile = t, rangeKmIn = 460.0)
    }
    /** Archive frames stream through ONE map slot: decoded into the pooled bitmap (same object every step), the detail
     *  slots go transparent; a detail frame hides the slot again; uploadLoop never gives the map an archive frame.
     *  r1: showL2Frame suspends (decode off the main thread); the fake map shows a detail frame at once (uploaded). */
    private class LitePort : MapPort by V045MapSeamTest.FakePort() {
        val lites = ArrayList<Pair<L2.Tile?, Bitmap?>>(); val shown = ArrayList<String?>(); val uploaded = ArrayList<List<String>>(); var drops = 0
        var uploadedKeys = setOf<String>()
        override fun showL2Lite(tile: L2.Tile?, bmp: Bitmap?) { lites += tile to bmp }
        override fun showL2(key: String?) { shown += key; displayedL2Key = key?.takeIf { it in uploadedKeys } }
        override var displayedL2Key: String? = null
        override fun dropL2Lite() { drops++ }
        override fun setL2Loop(all: List<Pair<String, List<Pair<L2.Tile, Bitmap>>>>?, shown: String?): Pair<List<String>, List<String>> {
            uploaded += all.orEmpty().map { it.first }; return all.orEmpty().map { it.first } to emptyList() }
    }
    private fun mapWith(port: MapPort, on: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Default): MapController {
        val h = V045MapSeamTest.FakeHost(); val mc = MapController(h, on); mc.start(0.0, 0.0, {}, {}, {}); h.onReady!!(port); return mc }
    private fun detailFrame() = RadarVm.L2Frame(emptyList(), "KTLX", L2.REF, 0.5f, 2L, 0f, 212, Cut(1), 35.3, -97.3, IntArray(0), "", "d", true, "")
    @Test fun archiveFramesStreamThroughOneSlot() = kotlinx.coroutines.runBlocking {
        val port = LitePort(); val mc = mapWith(port)
        val a = liteFrame(); val b = liteFrame(); val detail = detailFrame(); port.uploadedKeys = setOf(detail.key)
        assertEquals(a.key, mc.showL2Frame(a)); assertEquals(b.key, mc.showL2Frame(b))
        assertEquals(2, port.lites.size); assertSame("one bitmap reused", port.lites[0].second, port.lites[1].second)
        val bm = port.lites[1].second!!; assertEquals(LoopTiers.LITE_PX, bm.width)
        val lp = LoopTiers.LITE_PX; val px = IntArray(lp * lp); bm.getPixels(px, 0, lp, 0, 0, lp, lp)
        assertArrayEquals(b.lite!!.decodeInto(IntArray(lp * lp)), px)
        assertEquals(listOf<String?>(null, null), port.shown)
        assertEquals(detail.key, mc.showL2Frame(detail))
        assertEquals(null to null, port.lites.last()); assertEquals(detail.key, port.shown.last())
        mc.uploadLoop(V045MapSeamTest.FakeSink(), listOf(a, b, detail), true, detail.key)
        assertEquals(listOf(listOf(detail.key)), port.uploaded)
    }
    /** r1 (second 0.7.4 review HIGH 1): the frame already in the slot is not decoded again (the effect re-runs on every
     *  frame-list update), a hidden slot forgets it, and decoding runs on the decode dispatcher, not the caller's thread. */
    @Test fun archiveFrameDecodedOnceAndOffTheMainThread() = kotlinx.coroutines.runBlocking {
        val port = LitePort(); val mc = mapWith(port)
        val a = liteFrame(); val b = liteFrame(); val detail = detailFrame(); port.uploadedKeys = setOf(detail.key)
        repeat(5) { assertEquals(a.key, mc.showL2Frame(a)) }
        assertEquals("same archive frame, five list updates: one decode", 1, mc.liteDecodes)
        assertTrue("decoded off the caller's thread: ${mc.liteDecodeThread}", mc.liteDecodeThread != Thread.currentThread().name && mc.liteDecodeThread!!.contains("DefaultDispatcher"))
        mc.showL2Frame(b); assertEquals(2, mc.liteDecodes)
        mc.showL2Frame(detail); assertEquals(null, mc.liteKey)
        // 0.7.5 (N3): the pool still holds b after the detail frame hides the streaming slot, so showing b again
        // is a reuse, not a third decode (0.7.4 expected 3). Disclose: expectation updated, not loosened.
        assertEquals(b.key, mc.showL2Frame(b))
        assertEquals("N3: same archive key after a detail frame is not decoded again", 2, mc.liteDecodes)
    }
    /** r1 (second 0.7.4 review MEDIUM 8): archive → a detail frame the map has not uploaded yet: the archive frame stays on
     *  screen (0.7.4 hid it first: a blank map); it goes once the detail frame is displayed. */
    @Test fun noBlankAtTheArchiveToDetailStep() = kotlinx.coroutines.runBlocking {
        val port = LitePort(); val mc = mapWith(port)
        val a = liteFrame(); val detail = detailFrame()
        mc.showL2Frame(a); val n = port.lites.size
        assertEquals("archive frame still on screen", a.key, mc.showL2Frame(detail))
        assertEquals("archive slot not hidden", n, port.lites.size); assertEquals(detail.key, port.shown.last())
        port.uploadedKeys = setOf(detail.key)
        assertEquals(detail.key, mc.showL2Frame(detail)); assertEquals(null to null, port.lites.last())
        assertEquals(null, mc.showL2Frame(null)); assertEquals(null to null, port.lites.last())
    }
    /** r1 (second 0.7.4 review LOW 11): Level II off / destroy release the pooled pixels and bitmap and drop the map's
     *  archive source; the next archive frame works again. */
    @Test fun archivePoolReleasedOnLevelTwoOffAndDestroy() = kotlinx.coroutines.runBlocking {
        val port = LitePort(); val mc = mapWith(port)
        val a = liteFrame()
        mc.showL2Frame(a); val bm = port.lites.last().second!!
        mc.releaseLite()
        assertEquals(1, port.drops); assertNull(mc.liteKey); assertTrue("bitmap recycled", bm.isRecycled)
        assertEquals(a.key, mc.showL2Frame(a)); assertFalse(port.lites.last().second!!.isRecycled)
        val bm2 = port.lites.last().second!!
        mc.onLifecycle(androidx.lifecycle.Lifecycle.Event.ON_DESTROY, V045MapSeamTest.FakeSink())
        assertEquals(2, port.drops); assertTrue(bm2.isRecycled)
    }
    /** The tap readout on an archive frame says what it is instead of sampling a stub sweep. */
    @Test fun archiveFrameTapReadout() {
        val vm = RadarVm(); val f = liteFrame()
        val txt = vm.l2Sample(35.4, -97.3, f)!!
        assertTrue(txt, txt.startsWith("Archive frame") && txt.contains("newest ${LoopTiers.DETAIL} frames"))
        assertEquals(460.0, f.rangeKm, 0.0); assertTrue(f.isLite); assertTrue(f.released)
    }
}
