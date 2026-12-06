package com.william.radar.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
class V078AndroidTest {
    @get:Rule val rule = createComposeRule()
    private val now = java.time.Instant.parse("2026-11-29T05:03:00Z").toEpochMilli() // Sat 11:03 PM CT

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
        val widest = (0 until l.lineCount).maxOfOrNull { l.getLineRight(it) - l.getLineLeft(it) } ?: 0f
        return l.multiParagraph.didExceedMaxLines || l.isLineEllipsized(0) ||
            l.getLineEnd(l.lineCount - 1, visibleEnd = true) < l.layoutInput.text.length || widest > l.size.width + 0.5f
    }

    private fun fakeFrames14(): List<RadarVm.L2Frame> {
        val dummyCut = Cut(1).apply { addEl(0.5f); complete = true }
        val liteTile = LoopTiers.liteTile(35.333, -97.278)
        val litePx = IntArray(LoopTiers.LITE_PX * LoopTiers.LITE_PX) { if (it % 97 == 0) 0xFF00FF00.toInt() else 0 }
        val liteImg = LiteImage.encode(litePx, LoopTiers.LITE_PX, LoopTiers.LITE_PX)
        val baseMs = now - 13 * 6 * 60_000L
        return (0 until 14).map { i ->
            val scan = baseMs + i * 6 * 60_000L
            val isLite = i < 4 // frames 0..3 archive (isLite), frames 4..13 detail
            RadarVm.L2Frame(
                tiles = emptyList(), icao = "KTLX", prod = L2.REF, el = 0.5f, scan = scan,
                nyq = 25f, vcp = 35, cut = dummyCut, lat = 35.333, lon = -97.278,
                ai = IntArray(0), stats = "", id = "id$i", full = i == 13,
                sig = "0/0.5/true/0/null/f=true/ca=0/nw=1/e=soft/s=true",
                lite = if (isLite) liteImg else null,
                liteTile = if (isLite) liteTile else null,
                nonWeather = true
            )
        }
    }

    /** Checklist #18 + Scope 0: Sequence across loading prepends (8 -> 12 -> 14) and scrubbing to archive frame 0 (1/14). */
    @Test fun scope0_loadingSequenceAndAll14FramesIncludingLiteReachable() {
        val all14 = fakeFrames14()
        val host = V045MapSeamTest.FakeHost()
        val port = V045MapSeamTest.FakePort()
        val sink = V045MapSeamTest.FakeSink()
        val mc = MapController(host)
        mc.start(35.333, -97.278, {}, {}, {})
        host.onReady!!(port)

        var frames by mutableStateOf(all14.subList(6, 14)) // 8 frames loaded
        var loading by mutableStateOf<Pair<Int, Int>?>(8 to 14)
        var playing by mutableStateOf(true)
        var mapShownKey by mutableStateOf<String?>(null)
        val st = LoopPlayerState()

        rule.mainClock.autoAdvance = false
        rule.setContent {
            val scans = remember(frames) { frames.map { it.scan } }
            val keys = remember(frames) { frames.map { it.key } }
            LoopPlayerEffect(st, scans, playing, frames.size >= 2, true, 300L, Logic.Loop.STEP_MS, loading != null)
            val l2IdxNow = st.idxNow(scans)
            val l2Wanted = st.wanted(frames, scans)
            L2DisplayEffect(mc, sink, true, frames, l2Wanted, st.ahead(frames, scans, playing), playing, mapShownKey) { mapShownKey = it }
            val displayIdx = AlertWatch.uiFrameIndex(keys, mapShownKey, if (l2IdxNow in frames.indices) l2IdxNow else frames.lastIndex)
            val l2Shown = frames[displayIdx]
            val (hdrIdx, hdrCount) = Logic.uiHeaderFrame(displayIdx, frames.size, loading?.second)
            val hdr = HeaderState("KTLX", "Oklahoma City, OK", "REF 0.5°", l2Shown.scan, frames.last().scan,
                hdrIdx, hdrCount, 0, emptyList(), 0, 0, emptyList(), emptyList(), now, loading)
            Column(Modifier.width(448.dp)) {
                StatusHeader(hdr, false, false, {}, {})
                if (loading == null) {
                    Slider(displayIdx.toFloat(), {}, Modifier.testTag("testSlider"), valueRange = 0f..(frames.size - 1).toFloat())
                    Text(Logic.Loop.scrubLabel(l2Shown.scan, frames.last().scan - l2Shown.scan, now), Modifier.testTag("testScrubLbl"))
                }
            }
        }

        rule.mainClock.advanceTimeBy(16); rule.waitForIdle()
        // At 8/14 loaded (newest frame showing): Header must show 14/14 (not 8/8!) and progress bar 8/14!
        assertEquals("14/14", rule.onNodeWithTag(TAG_HEADER_COUNT, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(""))

        // Step to 12/14 loaded
        frames = all14.subList(2, 14); loading = 12 to 14
        Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(16); rule.waitForIdle()
        val prog12 = rule.onNodeWithTag(TAG_HEADER_PROGRESS, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(12f / 14f, prog12.current, 0.01f)

        // Finish loading 14/14, pause, and scrub ALL THE WAY LEFT to frame 0 (isLite archive frame 1/14)
        frames = all14; loading = null; playing = false
        Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(16); rule.waitForIdle()
        st.scrubTo(0, frames.map { it.scan })
        Snapshot.sendApplyNotifications()
        assertTrue("frame 0 decode settled", TestIdle.until(5_000, 10, { rule.mainClock.advanceTimeBy(16); rule.waitForIdle() }) { mapShownKey == all14[0].key })
        rule.mainClock.advanceTimeBy(16); rule.waitForIdle()

        // Frame 0 (isLite!) MUST actually be displayed: Header == 1/14, Slider == 0f, scrubLbl == oldest scan
        assertEquals("frame 0 reachable (1/14, not stuck at 4/14)", "1/14",
            rule.onNodeWithTag(TAG_HEADER_COUNT, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(""))
        val sliderRange = rule.onNodeWithTag("testSlider").fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals("slider all the way left at 0f", 0f, sliderRange.current, 0.01f)
        assertEquals(all14[0].key, mapShownKey)
        val expectedTime = Logic.ctCompact(all14[0].scan, now)
        assertEquals(expectedTime, rule.onNodeWithTag(TAG_HEADER_TIME, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(""))

        // Also check frames 1, 2, 3 (all archive + first detail boundary)
        for (idx in 1..4) {
            st.scrubTo(idx, frames.map { it.scan })
            Snapshot.sendApplyNotifications()
            assertTrue("frame $idx decode settled", TestIdle.until(5_000, 10, { rule.mainClock.advanceTimeBy(16); rule.waitForIdle() }) { mapShownKey == all14[idx].key })
            rule.mainClock.advanceTimeBy(16); rule.waitForIdle()
            assertEquals("${idx + 1}/14", rule.onNodeWithTag(TAG_HEADER_COUNT, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(""))
            assertEquals(all14[idx].key, mapShownKey)
        }
    }

    /** Scope 0(d): Header chevron is a Canvas vector (no text '-' / cut-off glyph) and fits cleanly at 320 dp x 2.0. */
    @Test fun scope0_headerChevronVectorNoDanglingDashAt320Font20() {
        RuntimeEnvironment.setFontScale(2.0f)
        val hdr = HeaderState("KTLX", "Oklahoma City, OK", "REF 0.5°", now - 67 * 60_000L, now,
            3, 14, 0, emptyList(), 0, 0, emptyList(), emptyList(), now, null)
        rule.setContent {
            Box(Modifier.width(320.dp).background(Color(0xFF0C1016)).padding(8.dp)) {
                StatusHeader(hdr, expanded = false, pinned = false, onToggle = {}, onPin = {})
            }
        }
        rule.waitForIdle()
        val chev = rule.onNodeWithTag(TAG_HEADER_CHEVRON, useUnmergedTree = true).fetchSemanticsNode()
        assertTrue("chevron Canvas has positive width", chev.boundsInRoot.width > 0f)
        assertEquals("chevron stays fixed 10dp vector even at 2.0x fontScale", with(rule.density) { 10.dp.toPx() }, chev.boundsInRoot.height, 1.5f)
        assertNull("chevron has no Text semantics (not a '-' text glyph)", chev.config.getOrNull(SemanticsProperties.Text))
        val countNode = rule.onNodeWithTag(TAG_HEADER_COUNT, useUnmergedTree = true).fetchSemanticsNode()
        assertEquals("4/14", countNode.config[SemanticsProperties.Text].joinToString(""))
        assertFalse(clipped(layouts(countNode).first()))
    }

    /** Scope 3 + Scope 4: Compact SettingsSheet has collapsible sections with summaries and Loop frame count entry. */
    @Test fun scope3_and_scope4_compactSettingsSectionsAndLoopFrameCount() {
        RuntimeEnvironment.setFontScale(2.0f)
        var l2Loop by mutableIntStateOf(14)
        val site = Site("KTLX", "OK", 35.333, -97.278, "Oklahoma City")
        rule.setContent {
            Box(Modifier.width(320.dp).background(Color(0xFF0C1016))) {
                SettingsSheetContent(
                    site = site, state = "OK", base = Basemap.DARK, onBase = {},
                    opacity = 1f, onOpacityChange = {}, onOpacityDone = {},
                    l2On = true, onL2On = {}, l2Prod = L2.REF, onL2Prod = {},
                    l2Tilt = 0.5f, onL2Tilt = {}, l2Tilts = listOf(0.5f, 1.5f),
                    l2Loop = l2Loop, l2LoopLast = 14, onL2Loop = { l2Loop = it },
                    loopLoad = l2Loop, loopStep = Logic.Loop.STEP_MS, loopGridStep = Logic.Loop.STEP_MS, loopCapped = 0,
                    l2FramesCount = l2Loop, l2Speed = 1, onL2Speed = {}, l2Fade = true, onL2Fade = {},
                    tdwrScans = Logic.TDWR_SCANS_LONG, onTdwrScans = {}, l2Rapid = false, onL2Rapid = {},
                    l2Dealias = true, onL2Dealias = {}, showClearAir = false, onShowClearAir = {},
                    hideNonWeather = true, onHideNonWeather = {}, smoothWant = true, onSmoothWant = {},
                    smoothFallbackUi = null, renderNote = "Smooth", softWant = true, onSoftWant = {},
                    advanced = false, onAdvanced = {}, spikeFilter = true, onSpikeFilter = {}, gpuCheck = false, onGpuCheck = {},
                    motManual = false, onMotManual = {}, motDir = 240f, onMotDir = {}, motKt = 30f, onMotKt = {},
                    motionAuto = null, l2Frame = null, showComp = true, onShowComp = {}, siteProd = "N0B", onSiteProd = {},
                    windyBeta = false, onWindyBeta = {}, windyField = 0, onWindyField = {}, windyStatus = "",
                    lightMode = 0, onLightMode = {}, lightDec = LightData.Decision(false, false, "unmetered"),
                    showAlerts = true, onShowAlerts = {}, showWatches = true, onShowWatches = {}, showStmt = true, onShowStmt = {},
                    showSpc = true, onShowSpc = {}, trackMode = Logic.Tracks.SMART, onTrackMode = {},
                    trackPast = false, onTrackPast = {}, stormInfo = "", stormSig = emptyList(),
                    warnOn = true, onWarnOn = {}, warnSvr = true, onWarnSvr = {},
                    setupCardVisible = false, ignoreBatt = true, dndOk = true, canNotify = true,
                    hasLoc = true, hasBgLoc = true, stormBlocked = false, stormErr = "",
                    onBatterySettings = {}, onDndSettings = {}, onSetupDone = {}, onRequestNotify = {}, onRequestBgLoc = {},
                    placesUi = PlacesUi(emptyList(), {}, {}, "", {}, {}, {}), versionName = "0.7.8", onShareReport = {}
                )
            }
        }
        rule.waitForIdle()
        // Radar expanded by default; other 4 collapsed
        assertEquals("Expanded", rule.onNodeWithTag(TAG_SEC_RADAR).fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertEquals("Collapsed", rule.onNodeWithTag(TAG_SEC_MAP).fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        rule.onNodeWithText("Not an official warning source.").assertExists()
        assertEquals("Collapsed", rule.onNodeWithTag(TAG_SEC_ALERTS).fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertEquals("Collapsed", rule.onNodeWithTag(TAG_SEC_DATA).fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertEquals("Collapsed", rule.onNodeWithTag(TAG_SEC_ABOUT).fetchSemanticsNode().config[SemanticsProperties.StateDescription])

        // Clearly labeled Loop frame count entry + clickable 30-frame chip
        rule.onNodeWithTag(TAG_SETTINGS_FRAME_COUNT).assertIsDisplayed()
        rule.onNodeWithTag("${TAG_SETTINGS_LOOP_CHIP}30").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(30, l2Loop)

        // Toggle Overlays & Map section open & closed
        rule.onNodeWithTag(TAG_SEC_MAP).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("Expanded", rule.onNodeWithTag(TAG_SEC_MAP).fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        rule.onNodeWithTag(TAG_SEC_MAP).performClick()
        rule.waitForIdle()
        assertEquals("Collapsed", rule.onNodeWithTag(TAG_SEC_MAP).fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    }

    /** Scope 4: Frame-count quick control sits next to Play in BottomBar and opens LoopCountMenu on tap. */
    @Test fun scope4_frameCountQuickControlNextToPlayOpensMenu() {
        var loop by mutableIntStateOf(14)
        var menuOpen by mutableStateOf(false)
        rule.setContent {
            Box(Modifier.width(448.dp)) {
                BottomBar(listOf(
                    playBarBtn(true, true, {}, { menuOpen = true }) {},
                    frameCountBarBtn(loop, { menuOpen = true }) {
                        LoopCountMenu(menuOpen, { menuOpen = false }, loop, false) { loop = it }
                    },
                    BarBtn("KTLX ▾", 1.5f) {},
                    BarBtn("Layers", 1.5f) {}
                ))
            }
        }
        rule.waitForIdle()
        val playNode = rule.onNodeWithTag(TAG_PLAY_BTN, useUnmergedTree = true).fetchSemanticsNode()
        val fcNode = rule.onNodeWithTag(TAG_FRAME_COUNT_BTN, useUnmergedTree = true).fetchSemanticsNode()
        assertTrue("frame-count control right next to Play", fcNode.boundsInRoot.left >= playNode.boundsInRoot.right - 1f)
        assertEquals("Loop frame count: 14 frames", fcNode.config[SemanticsProperties.ContentDescription].joinToString(""))

        rule.onNodeWithTag(TAG_FRAME_COUNT_BTN, useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(TAG_LOOP_MENU, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("${TAG_LOOP_COUNT}50", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals(50, loop)
    }

    /** Scope 2 + Prior-bug check: TalkBack radar-only stale label and worst-case 320dp x 2.0 header + filter note. */
    @Test fun priorRegressions_staleRadarOnlyAndWorstCase320Font20Header() {
        RuntimeEnvironment.setFontScale(2.0f)
        val staleScan = now - 30 * 60_000L // > 15 min radar age -> stale!
        val hdr = HeaderState(
            "KTLX", "Oklahoma City, OK", "REF 0.5°", staleScan, staleScan,
            199, 200, 0, emptyList(), 0, 0, emptyList(),
            listOf(Logic.filterLoadingNote(32, 200) to 0xFF9AD0FFL, "non-weather hidden" to 0L),
            now, null
        )
        rule.setContent {
            Box(Modifier.width(320.dp).background(Color(0xFF0C1016)).padding(8.dp)) {
                StatusHeader(hdr, expanded = true, pinned = false, onToggle = {}, onPin = {})
            }
        }
        rule.waitForIdle()
        val bar = rule.onNodeWithTag(TAG_HEADER_BAR).fetchSemanticsNode()
        val desc = bar.config[SemanticsProperties.ContentDescription].joinToString("")
        assertTrue("TalkBack announces stale data when radar is old ($desc)", desc.contains("stale data"))
        assertEquals("Expanded", bar.config[SemanticsProperties.StateDescription])
        val countNode = rule.onNodeWithTag(TAG_HEADER_COUNT, useUnmergedTree = true).fetchSemanticsNode()
        assertEquals("200/200", countNode.config[SemanticsProperties.Text].joinToString(""))
        assertFalse("200/200 does not clip at 320dp x 2.0", clipped(layouts(countNode).first()))
        val realNote = Logic.filterLoadingNote(32, 200)
        val noteNode = rule.onNodeWithText(realNote, useUnmergedTree = true).fetchSemanticsNode()
        assertFalse("real filter note does not clip at 320dp x 2.0", clipped(layouts(noteNode).first()))
    }

    /** B5: appending/prepending frames while archive frame 1/14 is mid-decode does NOT cancel showL2Frame. */
    @Test fun scope0_backfillPrependDuringSlowArchiveDecodeCompletesNotCancelled() {
        val all14 = fakeFrames14()
        val host = V045MapSeamTest.FakeHost()
        val port = V045MapSeamTest.FakePort()
        val sink = V045MapSeamTest.FakeSink()
        val decodeStarted = java.util.concurrent.CountDownLatch(1)
        val allowFinish = java.util.concurrent.CountDownLatch(1)
        val dispatchCount = java.util.concurrent.atomic.AtomicInteger(0)
        val gateExec = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "v078-slow-decode") }
        val gatedDisp = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                dispatchCount.incrementAndGet()
                gateExec.execute {
                    decodeStarted.countDown()
                    allowFinish.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    block.run()
                }
            }
        }
        val mc = MapController(host, gatedDisp)
        mc.start(35.333, -97.278, {}, {}, {})
        host.onReady!!(port)

        var frames by mutableStateOf(all14.subList(2, 14)) // 12 frames: index 0 is archive lite frame all14[2], newest is all14[13]
        var playing by mutableStateOf(false)
        var mapShownKey by mutableStateOf<String?>(null)
        val st = LoopPlayerState()
        try {
            rule.mainClock.autoAdvance = false
            rule.setContent {
                val scans = remember(frames) { frames.map { it.scan } }
                LoopPlayerEffect(st, scans, playing, frames.size >= 2, true, 300L, Logic.Loop.STEP_MS, false)
                val l2Wanted = st.wanted(frames, scans)
                L2DisplayEffect(mc, sink, true, frames, l2Wanted, st.ahead(frames, scans, playing), playing, mapShownKey) { mapShownKey = it }
            }
            rule.mainClock.advanceTimeBy(16); rule.waitForIdle()
            // Scrub to archive lite frame all14[2] (index 0 of 12); its lite decode starts and blocks on allowFinish
            st.scrubTo(0, frames.map { it.scan })
            Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(16); rule.waitForIdle()
            assertTrue("archive frame decode started", decodeStarted.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertNotEquals("decode still in flight", all14[2].key, mapShownKey)

            // Prepend older backfill frames (12 -> 14) while archive frame all14[2] is still mid-decode!
            frames = all14
            Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(16); rule.waitForIdle()

            // Release decode; if L2DisplayEffect was keyed on l2Frames, the in-flight decode would have been cancelled and restarted!
            allowFinish.countDown()
            assertTrue("in-flight archive decode finished without cancellation",
                TestIdle.until(5_000, 10, { rule.mainClock.advanceTimeBy(16); rule.waitForIdle() }) { mapShownKey == all14[2].key })
            assertEquals("in-flight decode ran exactly once (never cancelled by backfill prepend)", 1, dispatchCount.get())
        } finally {
            allowFinish.countDown()
            gateExec.shutdownNow()
        }
    }
}
