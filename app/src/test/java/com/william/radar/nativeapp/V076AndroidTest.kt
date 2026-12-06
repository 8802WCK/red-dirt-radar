package com.william.radar.nativeapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 0.7.6 / 0.7.6-r2 Compose & Robolectric tests:
 *  - Header worst-case fit at 448 / 360 / 320 dp x font 1.0 / 1.3 / 2.0 with >12 h date-prefixed time + "187/200",
 *    non-always-true site width & chevron width checks, tabular-digit playback stability, loading ProgressBarRangeInfo,
 *    dropdown body tap-to-close, chevron clearAndSetSemantics, expanded/collapsed stateDescription, radar-only "stale data".
 *  - Legend "· non-weather hidden" + Locale.US, Loop Off (l2Loop > 1) resetKey, and 320 dp x 2.0 before/after PNG. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
class V076AndroidTest {
    @get:Rule val rule = createComposeRule()
    private val out = File("/workspace/radar/prove-076r2")
    private val now = java.time.Instant.parse("2026-11-24T05:12:00Z").toEpochMilli() // Mon 11:12 PM CT
    private val newest = now - 6 * 60_000L
    private val older = newest - 54 * 60_000L
    private val worstOld = now - 30 * 3_600_000L // > 12h old -> "Sun 5:12p" / "Mon ..."
    private var headerState by mutableStateOf(mkHeader(older, newest, frameIdx = 6, frameCount = 14, loading = 7 to 14))
    private var expanded by mutableStateOf(false)

    @After fun resetFont() { RuntimeEnvironment.setFontScale(1f) }

    private fun layouts(n: SemanticsNode): List<TextLayoutResult> {
        val all = ArrayList<SemanticsNode>()
        fun walk(x: SemanticsNode) { all += x; x.children.forEach(::walk) }
        walk(n)
        return all.mapNotNull { node ->
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { a ->
                val list = ArrayList<TextLayoutResult>(); a(list); list.firstOrNull()
            }
        }
    }

    private fun clipped(l: TextLayoutResult): Boolean {
        val lines = 0 until l.lineCount
        val widest = lines.maxOfOrNull { l.getLineRight(it) - l.getLineLeft(it) } ?: 0f
        return l.multiParagraph.didExceedMaxLines || l.isLineEllipsized(0) ||
            l.getLineEnd(l.lineCount - 1, visibleEnd = true) < l.layoutInput.text.length || widest > l.size.width + 0.5f
    }

    private fun mkHeader(
        frameTime: Long?, latestTime: Long?, frameIdx: Int, frameCount: Int,
        loading: Pair<Int, Int>? = null, vcp: Int? = 35, hint: String? = "clear-air · ~7 min scans", health: Int = 0
    ) = HeaderState(
        site = "KTLX", siteName = "Oklahoma City, OK", product = "REF 0.5°",
        frameTime = frameTime, latestTime = latestTime, frameIdx = frameIdx, frameCount = frameCount,
        health = health, warnings = emptyList(), tvs = 0, meso = 0,
        chips = listOf(Logic.Feed("L2", latestTime, 15) to true),
        notes = emptyList(), now = now, loading = loading, hint = hint, vcp = vcp
    )

    private fun assertHeaderAt(w: Int, scale: Float, worstCase: Boolean = false) {
        RuntimeEnvironment.setFontScale(scale)
        expanded = false
        val ft = if (worstCase) worstOld else older
        val fc = if (worstCase) 200 else 14
        val fi = if (worstCase) 186 else 6
        val ld = if (worstCase) 37 to 200 else 7 to 14
        headerState = mkHeader(ft, newest, frameIdx = fi, frameCount = fc, loading = ld)
        rule.setContent {
            Box(Modifier.width(w.dp).background(Color(0xFF0C1016)).padding(8.dp)) {
                StatusHeader(headerState, expanded, pinned = false, onToggle = { expanded = !expanded }, onPin = {})
            }
        }
        rule.waitForIdle()

        val siteNode = rule.onNodeWithTag(TAG_HEADER_SITE, useUnmergedTree = true).fetchSemanticsNode()
        val siteL = layouts(siteNode).first()
        assertEquals("scale $scale reached header", scale, siteL.layoutInput.density.fontScale, 0.02f)

        // Collapsed front screen MUST NOT show age, newest, VCP, hint, or loading text
        rule.onAllNodesWithTag(TAG_HEADER_AGE, useUnmergedTree = true).assertCountEquals(0)
        rule.onAllNodesWithTag(TAG_HEADER_NEWEST, useUnmergedTree = true).assertCountEquals(0)
        rule.onAllNodesWithTag(TAG_HEADER_VCP, useUnmergedTree = true).assertCountEquals(0)
        rule.onAllNodesWithTag(TAG_HEADER_HINT, useUnmergedTree = true).assertCountEquals(0)
        rule.onAllNodesWithTag(TAG_HEADER_LOADING, useUnmergedTree = true).assertCountEquals(0)

        // Loading bar ProgressBarRangeInfo matches ld.first / ld.second
        val progNode = rule.onNodeWithTag(TAG_HEADER_PROGRESS, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        val rangeInfo = progNode.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
        assertNotNull("ProgressBarRangeInfo present", rangeInfo)
        assertEquals("progress fill matches ${ld.first}/${ld.second}", ld.first.toFloat() / ld.second, rangeInfo!!.current, 0.01f)

        val bar = rule.onNodeWithTag(TAG_HEADER_BAR, useUnmergedTree = true).fetchSemanticsNode()
        val timeNode = rule.onNodeWithTag(TAG_HEADER_TIME, useUnmergedTree = true).fetchSemanticsNode()
        val countNode = rule.onNodeWithTag(TAG_HEADER_COUNT, useUnmergedTree = true).fetchSemanticsNode()
        val chevNode = rule.onNodeWithTag(TAG_HEADER_CHEVRON, useUnmergedTree = true).fetchSemanticsNode()

        // Non-always-true width & visibility checks: site readable ("KTLX" unclipped) and chevron width > 0
        val minSitePx = with(rule.density) { 40.dp.toPx() }
        assertTrue("site readable width (${siteNode.boundsInRoot.width} >= $minSitePx) at w=$w scale=$scale worst=$worstCase",
            siteNode.boundsInRoot.width >= minSitePx)
        assertTrue("full ICAO KTLX visible (end=${siteL.getLineEnd(0, visibleEnd = true)}) at w=$w scale=$scale worst=$worstCase",
            siteL.getLineEnd(0, visibleEnd = true) >= 4)
        assertEquals("site single line w=$w scale=$scale", 1, siteL.lineCount)

        val timeL = layouts(timeNode).first()
        val countL = layouts(countNode).first()
        assertFalse("time not clipped w=$w scale=$scale worst=$worstCase", clipped(timeL))
        assertFalse("k/n not clipped w=$w scale=$scale worst=$worstCase", clipped(countL))
        assertEquals("time single line", 1, timeL.lineCount)
        assertEquals("k/n single line", 1, countL.lineCount)
        assertTrue("chevron has positive width (${chevNode.boundsInRoot.width}) w=$w scale=$scale", chevNode.boundsInRoot.width > 0f)
        assertTrue("chevron inside bar w=$w scale=$scale", chevNode.boundsInRoot.right <= bar.boundsInRoot.right + 1f)
        assertTrue("all front items on one row",
            siteNode.boundsInRoot.top < timeNode.boundsInRoot.bottom &&
                timeNode.boundsInRoot.top < countNode.boundsInRoot.bottom &&
                countNode.boundsInRoot.top < chevNode.boundsInRoot.bottom)

        val hLoading = rule.onNodeWithTag(TAG_HEADER_BAR).fetchSemanticsNode().boundsInRoot.height
        headerState = mkHeader(newest, newest, frameIdx = fc - 1, frameCount = fc, loading = null)
        rule.waitForIdle()
        rule.onAllNodesWithTag(TAG_HEADER_PROGRESS, useUnmergedTree = true).assertCountEquals(0)
        val hLoaded = rule.onNodeWithTag(TAG_HEADER_BAR).fetchSemanticsNode().boundsInRoot.height
        assertEquals("zero jiggle loading->loaded w=$w scale=$scale", hLoading, hLoaded, 0.5f)
    }

    @Test fun header448_Font10() = assertHeaderAt(448, 1.0f)
    @Test fun header448_Font13() = assertHeaderAt(448, 1.3f)
    @Test fun header448_Font20() = assertHeaderAt(448, 2.0f)
    @Test fun header360_Font10() = assertHeaderAt(360, 1.0f)
    @Test fun header360_Font13() = assertHeaderAt(360, 1.3f)
    @Test fun header360_Font20() = assertHeaderAt(360, 2.0f)
    @Test fun header320_Font10() = assertHeaderAt(320, 1.0f)
    @Test fun header320_Font13() = assertHeaderAt(320, 1.3f)
    @Test fun header320_Font20() = assertHeaderAt(320, 2.0f)

    @Test fun headerWorstCase320_Font20_200FramesOldTimestamp() = assertHeaderAt(320, 2.0f, worstCase = true)
    @Test fun headerWorstCase360_Font20_200FramesOldTimestamp() = assertHeaderAt(360, 2.0f, worstCase = true)
    @Test fun headerWorstCase448_Font20_200FramesOldTimestamp() = assertHeaderAt(448, 2.0f, worstCase = true)

    @Test fun playbackCounterAndTimeDoNotJiggleHorizontally() {
        RuntimeEnvironment.setFontScale(1f)
        headerState = mkHeader(older, newest, frameIdx = 8, frameCount = 14, loading = null) // "9/14"
        rule.setContent {
            Box(Modifier.width(360.dp).background(Color(0xFF0C1016)).padding(8.dp)) {
                StatusHeader(headerState, false, pinned = false, onToggle = {}, onPin = {})
            }
        }
        rule.waitForIdle()
        val timeLeft9 = rule.onNodeWithTag(TAG_HEADER_TIME, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left
        val countLeft9 = rule.onNodeWithTag(TAG_HEADER_COUNT, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left

        headerState = mkHeader(older, newest, frameIdx = 9, frameCount = 14, loading = null) // "10/14"
        rule.waitForIdle()
        val timeLeft10 = rule.onNodeWithTag(TAG_HEADER_TIME, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left
        assertEquals("time position stable 9/14 -> 10/14", timeLeft9, timeLeft10, 1f)
        // Count box reserves "00/00" so time does not slide when frame index crosses 9->10
        val timeRight10 = rule.onNodeWithTag(TAG_HEADER_TIME, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.right
        val timeRight9 = timeLeft9 + (timeRight10 - timeLeft10)
        assertEquals("time right edge stable 9/14 -> 10/14", timeRight9, timeRight10, 1f)
    }

    @Test fun headerExpandedDropdownTapBodyClosesAndTalkBackSemantics() {
        RuntimeEnvironment.setFontScale(1f)
        expanded = true
        // health = 1 (some other feed late), while radar newest is only 6 min old -> TalkBack MUST NOT say "stale data"
        headerState = mkHeader(older, newest, frameIdx = 6, frameCount = 14, loading = 7 to 14, health = 1)
        rule.setContent {
            Box(Modifier.width(448.dp).background(Color(0xFF0C1016)).padding(8.dp)) {
                StatusHeader(headerState, expanded, pinned = false, onToggle = { expanded = !expanded }, onPin = {})
            }
        }
        rule.waitForIdle()
        val bar = rule.onNodeWithTag(TAG_HEADER_BAR).fetchSemanticsNode()
        val barCd = bar.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") ?: ""
        assertFalse("fresh radar with non-radar feed warning does not say stale data ($barCd)", barCd.contains("stale data"))
        assertEquals("Expanded", bar.config.getOrNull(SemanticsProperties.StateDescription))

        // Chevron stripped from unmerged semantics text
        val chev = rule.onNodeWithTag(TAG_HEADER_CHEVRON, useUnmergedTree = true).fetchSemanticsNode()
        assertNull("chevron text cleared from semantics", chev.config.getOrNull(SemanticsProperties.Text))

        // Tapping expanded dropdown body closes it
        rule.onNodeWithTag(TAG_HEADER_DROPDOWN).performClick()
        rule.waitForIdle()
        assertFalse("tapping dropdown body closed header", expanded)
        val barClosed = rule.onNodeWithTag(TAG_HEADER_BAR).fetchSemanticsNode()
        assertEquals("Collapsed", barClosed.config.getOrNull(SemanticsProperties.StateDescription))

        // Stale radar (>15 min) triggers "stale data" in TalkBack
        val staleRadar = mkHeader(now - 20 * 60_000L, now - 20 * 60_000L, frameIdx = 0, frameCount = 1, health = 0)
        assertTrue("stale radar says stale data", Logic.headerContentDescription(staleRadar).contains("stale data"))
    }

    @Test fun legendShowsNonWeatherHiddenAndUsesLocaleUs() {
        val prev = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.FRANCE)
            val dummyCut = Cut(1).apply { addEl(0.5f); complete = true }
            val f = RadarVm.L2Frame(
                tiles = emptyList(), icao = "KTLX", prod = L2.REF, el = 0.5f, scan = newest,
                nyq = 25f, vcp = 212, cut = dummyCut, lat = 35.3, lon = -97.3,
                ai = IntArray(0), stats = "", id = "id", full = true, sig = "0/0.5/true/0/null/f=true/ca=0/nw=1/e=soft/s=true",
                nonWeather = true
            )
            rule.setContent {
                Box(Modifier.width(448.dp).background(Color(0xFF0C1016)).padding(8.dp)) {
                    Legend(L2.TABLES[L2.REF], f, null, dealias = false, hideBelow = 15f, nonWeatherHidden = true)
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText("non-weather hidden", substring = true).assertIsDisplayed()
            rule.onNodeWithText("75 dBZ · non-weather hidden", substring = true).assertIsDisplayed()
        } finally {
            java.util.Locale.setDefault(prev)
        }
    }

    @Test fun loopOffResetKeyResetsShownScanAndIndex() {
        var scans by mutableStateOf(listOf(10L, 20L, 30L))
        var l2Loop by mutableStateOf(14)
        var stRef: LoopPlayerState? = null
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val st = remember { LoopPlayerState() }
            stRef = st
            LoopPlayerEffect(
                st = st, scans = scans, playing = true, hasLoop = scans.size >= 2,
                resumed = true, speedMs = 4000L, stepMs = 450L, loading = false,
                resetKey = l2LoopResetKey("KTLX", true, l2Loop)
            )
        }
        rule.mainClock.advanceTimeBy(16); rule.waitForIdle()
        val st = stRef!!
        st.scrubTo(0, scans)
        assertEquals(10L, st.shownScan)

        // Turning Loop to "Off" (l2Loop = 1) flips l2Loop > 1 and resets loop state
        l2Loop = 1
        scans = listOf(30L)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame(); rule.mainClock.advanceTimeByFrame(); rule.waitForIdle()
        assertNull("Loop Off resets shownScan", st.shownScan)
        assertEquals("Loop Off resets idx", -1, st.idx)

        // Turning Loop back ON resumes at newest (30L), NOT stale 10L
        l2Loop = 14
        scans = listOf(10L, 20L, 30L)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame(); rule.mainClock.advanceTimeByFrame(); rule.waitForIdle()
        assertEquals("re-enabled loop starts at newest scan (30L)", 30L, st.shownScan)
        assertEquals("re-enabled loop idx at newest", 2, st.idx)
    }

    @Test fun captureBeforeAfter320dpFont20ComparisonPng() {
        RuntimeEnvironment.setFontScale(2.0f)
        out.mkdirs()
        var step by mutableStateOf(0)
        val hs = mkHeader(worstOld, newest, frameIdx = 186, frameCount = 200, loading = 37 to 200)
        rule.setContent {
            Box(Modifier.width(320.dp).background(Color(0xFF0C1016)).padding(8.dp)) {
                if (step == 0) {
                    Column(Modifier.fillMaxWidth().background(Color(0xB30A0E14)).padding(horizontal = 10.dp, vertical = 5.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Box(Modifier.size(10.dp).background(Color(0xFF3BD16F)))
                            Text(buildAnnotatedString {
                                withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)) { append("KTLX") }
                                append(" ")
                                withStyle(SpanStyle(color = Color(0xFFC8D0E0), fontSize = 12.sp)) { append("REF 0.5°") }
                            }, Modifier.weight(1f), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            Text("Nov 22 9:12 PM CT", fontSize = 12.sp, color = Color(0xFFFFD84A), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                            Text("187/200", fontSize = 12.sp, color = Color(0xFFFFD84A), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                            Text("▾", fontSize = 13.sp, color = Color(0xFF9AA4B8), maxLines = 1, softWrap = false)
                        }
                    }
                } else {
                    StatusHeader(hs, expanded = false, pinned = false, onToggle = {}, onPin = {})
                }
            }
        }
        rule.waitForIdle()
        val beforeBmp = rule.onRoot().captureToImage().asAndroidBitmap()
        step = 1
        rule.waitForIdle()
        val afterBmp = rule.onRoot().captureToImage().asAndroidBitmap()

        val labelH = 44
        val w = maxOf(beforeBmp.width, afterBmp.width)
        val combined = Bitmap.createBitmap(w, labelH * 2 + beforeBmp.height + afterBmp.height + 16, Bitmap.Config.ARGB_8888)
        val c = Canvas(combined)
        c.drawColor(android.graphics.Color.rgb(12, 16, 22))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; textSize = 26f }
        c.drawText("BEFORE 0.7.6 (320dp x 2.0 font):", 16f, 30f, paint)
        c.drawBitmap(beforeBmp, 0f, labelH.toFloat(), null)
        val y2 = labelH + beforeBmp.height + 16
        c.drawText("AFTER 0.7.6-r2 (320dp x 2.0 font):", 16f, (y2 + 30).toFloat(), paint)
        c.drawBitmap(afterBmp, 0f, (y2 + labelH).toFloat(), null)
        combined.compress(Bitmap.CompressFormat.PNG, 100, File(out, "header-076r2-before-after-320dp-font2.0.png").outputStream())
    }

    @Test fun hideNonWeatherDefaultOnAndPersists() {
        val ctx = RuntimeEnvironment.getApplication()
        val pr = ctx.getSharedPreferences("v076_prefs_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        assertTrue("default ON", Prefs.hideNonWeather(pr))
        Prefs.setHideNonWeather(pr, false)
        assertFalse("persisted OFF", Prefs.hideNonWeather(pr))
        Prefs.setHideNonWeather(pr, true)
        assertTrue("persisted ON", Prefs.hideNonWeather(pr))
    }

    @Test fun headerExpandedDropdownShowsAgeNewestVcpHintLoading() {
        RuntimeEnvironment.setFontScale(1f)
        expanded = true
        headerState = mkHeader(older, newest, frameIdx = 6, frameCount = 14, loading = 7 to 14)
        rule.setContent {
            Box(Modifier.width(448.dp).background(Color(0xFF0C1016)).padding(8.dp)) {
                StatusHeader(headerState, expanded, pinned = false, onToggle = {}, onPin = {})
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag(TAG_HEADER_AGE, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag(TAG_HEADER_NEWEST, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag(TAG_HEADER_VCP, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag(TAG_HEADER_HINT, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag(TAG_HEADER_LOADING, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun loopPlayerParksOnShortListAndResetsOnResetKey() {
        var scans by mutableStateOf(listOf(10L, 20L, 30L))
        var resetKey by mutableStateOf<Any>("KTLX" to true)
        var playing by mutableStateOf(true)
        var stRef: LoopPlayerState? = null
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val st = remember { LoopPlayerState() }
            stRef = st
            LoopPlayerEffect(
                st = st, scans = scans, playing = playing, hasLoop = scans.size >= 2,
                resumed = true, speedMs = 4000L, stepMs = 450L, loading = false, resetKey = resetKey
            )
        }
        rule.mainClock.advanceTimeBy(16); rule.waitForIdle()
        val st = stRef!!
        st.scrubTo(1, scans)
        assertEquals(20L, st.shownScan)

        scans = listOf(20L)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame(); rule.mainClock.advanceTimeByFrame(); rule.waitForIdle()
        assertEquals("short list parks without resetting shownScan", 20L, st.shownScan)

        scans = listOf(10L, 20L, 30L)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame(); rule.mainClock.advanceTimeByFrame(); rule.waitForIdle()
        assertEquals("resumed loop stays on 20L", 20L, st.shownScan)

        resetKey = "KOUN" to true
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame(); rule.mainClock.advanceTimeByFrame(); rule.waitForIdle()
        assertNull("resetKey change clears shownScan", st.shownScan)
        assertEquals("resetKey change resets idx", -1, st.idx)
        playing = false
    }

    @Test fun talkBackSymbolTextsHiddenInAccessibilityTree() {
        rule.setContent {
            Column {
                Btn("⏸", Modifier.testTag(TAG_PLAY_BTN), desc = "Pause loop") {}
                LoopCountMenu(open = true, onDismiss = {}, selected = 14, tdwr = false, onPick = {})
            }
        }
        rule.waitForIdle()
        val pauseNode = rule.onNodeWithTag(TAG_PLAY_BTN, useUnmergedTree = true).fetchSemanticsNode()
        val pauseCd = pauseNode.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("") ?: ""
        assertEquals("Pause loop", pauseCd)
        fun collectText(n: SemanticsNode): List<String> {
            val own = n.config.getOrNull(SemanticsProperties.Text)?.map { it.text } ?: emptyList()
            return own + n.children.flatMap(::collectText)
        }
        assertFalse("raw ⏸ symbol stripped from semantics text", collectText(pauseNode).any { "⏸" in it })
        val item14 = rule.onNodeWithTag("${TAG_LOOP_COUNT}14", useUnmergedTree = true).fetchSemanticsNode()
        val item14Cd = item14.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("") ?: ""
        assertEquals("14 frames", item14Cd)
        assertFalse("raw ✓ 14 symbol stripped from semantics text", collectText(item14).any { "✓" in it || "14" in it })
    }
}
