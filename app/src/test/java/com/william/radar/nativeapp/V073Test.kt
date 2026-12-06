package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** 0.7.3 (vc33): William's Stratford, TX field test of 0.7.2 (Nov 22, 2026; prove-072-field/DIAG.md). One test (or more)
 *  per new path: elevation label (Q1), composite under fresh Level II (Q2), clear-air hint (Q3), one wind line, amber
 *  note near dawn/dusk only, Tracks pill (Q4). Layout and screenshots: V073AndroidTest. */
class V073Test {
    private val CHI = ZoneId.of("America/Chicago")
    private val RUN = V070Fakes.RUN   // Thu Nov 12 2026, 6 AM CT
    private val H = 3_600_000L

    @Test fun versionIs073() {   // 0.7.4: at least 0.7.3 (exact version in V074Test), as the older version tests do
        assertTrue("versionCode ${BuildConfig.VERSION_CODE} must be ≥ 33", BuildConfig.VERSION_CODE >= 33)
        assertTrue(BuildConfig.VERSION_NAME, Ver.atLeast(BuildConfig.VERSION_NAME, "0.7.3"))
    }

    // ---------------------------------------------------------------- fix 1 (DIAG Q1): commanded angle
    @Test fun elevationLabelIsTheCommandedAngle() {
        // KAMA 0.48° cut, measured means of successive volumes (Nov 22): 0.440 and 0.483 printed "0.4°" / "0.5°" in 0.7.2
        assertEquals("0.5°", Logic.elLabel(0.48f, 0.440f))
        assertEquals("0.5°", Logic.elLabel(0.48f, 0.483f))
        assertEquals("0.9°", Logic.elLabel(0.88f, 0.835f))
        // no Message 5: the measured mean, as before
        assertEquals("0.4°", Logic.elLabel(null, 0.440f))
        // Message 5 disagrees by more than VCP_TRUST (misread): the measurement wins
        assertEquals("0.4°", Logic.elLabel(1.8f, 0.44f))
        // 0.7.4 (Claude 0.7.3 review, disclosed): the tolerance is Logic.EL_LABEL_TOL = 0.25°, not L2.VCP_TRUST (0.5°);
        // 0.7.3 asserted "exactly VCP_TRUST apart still trusts Message 5": 1.0° commanded / 0.5° measured printed "1.0°"
        assertEquals("0.7.4: 0.5° apart is another tilt's angle", "0.5°", Logic.elLabel(1.0f, 0.5f))
        assertEquals("0.7.4 edge: exactly EL_LABEL_TOL apart still trusts Message 5", "0.8°", Logic.elLabel(0.75f, 0.5f))
    }

    /** Real KAMA volumes from the field test (VCP 34): the two measured means print differently, the label does not. */
    @Test fun realKamaVolumesPrintOneTilt() {
        val labels = listOf("l2/kama/KAMA20261122_061745_V06" to 0.483f, "l2/kama/KAMA20261122_064435_V06" to 0.440f).map { (rel, mean) ->
            val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(Fix.file(rel).readBytes()); val v = p.vol
            assertEquals("$rel VCP (KAMA ran VCP 34, the long-pulse clear-air VCP of RPG Build 23)", 34, v.vcp)
            val c = L2.pickCut(v, 0.5f, L2.REF)!!
            assertEquals("$rel measured mean", mean, c.el, 0.002f)
            assertEquals("$rel commanded", 0.48f, v.vcpAngle(c.elNum)!!, 0.01f)
            assertEquals("$rel clear-air hint", "clear-air · ~9 min scans", Logic.clearAirHint(v.vcp, 537_000L))
            "%.1f°".format(c.el) to Logic.elLabel(v.vcpAngle(c.elNum), c.el)
        }
        assertEquals("0.7.2 printed two tilts", listOf("0.5°", "0.4°"), labels.map { it.first })
        assertEquals("0.7.3 prints one", listOf("0.5°", "0.5°"), labels.map { it.second })
    }

    // ---------------------------------------------------------------- fix 2 (DIAG Q2): composite under fresh Level II
    @Test fun compositeStepsAsideUnderFreshLevel2() {
        val now = 1_763_800_000_000L
        assertTrue(Logic.l2Fresh(true, now - 3 * 60_000L, now))
        assertFalse("15 min old is stale", Logic.l2Fresh(true, now - Logic.L2_FRESH_MS, now))
        assertFalse("no frame yet", Logic.l2Fresh(true, null, now))
        assertFalse("Level II off", Logic.l2Fresh(false, now, now))
        assertFalse("fresh Level II: no composite", Logic.compVisible(true, l2Fresh = true))
        assertTrue("stale / off Level II: composite back", Logic.compVisible(true, l2Fresh = false))
        assertFalse("user toggle off wins", Logic.compVisible(false, l2Fresh = false))
    }
    /** MainActivity passes compShown to CompositeSync.set / sync: hidden → the layers are cleared (on = false) and the loop
     *  sync never shows a frame; back → rebuilt and synced (same calls as the composite toggle). */
    @Test fun compositeSyncHonoursCompShown() {
        val calls = ArrayList<String>()
        val fake = object : CompositeTarget {
            var mins = emptyList<Int>()
            override fun setComposite(on: Boolean, bust: Long, minutes: List<Int>, compValid: Long?, newestRelative: Boolean, looping: Boolean) {
                calls += "set(on=$on)"; mins = if (on) minutes else emptyList() }
            override val frameCount get() = mins.size
            override val frameMinutes get() = mins
            override fun hideComposite() { calls += "hide" }
            override fun showFrame(i: Int) { calls += "showFrame($i)" }
        }
        val cs = CompositeSync { fake }
        val valid = 1_763_800_000_000L; val mins = listOf(20, 15, 10, 5, 0); val now = valid + 60_000L
        val shown = Logic.compVisible(true, Logic.l2Fresh(true, valid - 5 * 60_000L, now))
        assertNull(cs.set(shown, 1L, mins, valid, false, looping = true, showComp = shown, shownScan = valid - 5 * 60_000L))
        assertEquals(listOf("set(on=false)"), calls); assertEquals(0, fake.frameCount)
        calls.clear(); assertNull(cs.sync(true, shown, valid, valid)); assertTrue(calls.isEmpty())
        val back = Logic.compVisible(true, Logic.l2Fresh(true, valid - 5 * 60_000L, valid + 30 * 60_000L))
        calls.clear(); cs.set(back, 1L, mins, valid, false, looping = true, showComp = back, shownScan = valid - 5 * 60_000L)
        assertEquals(listOf("set(on=true)", "showFrame(3)"), calls)
    }

    // ---------------------------------------------------------------- fix 3 (DIAG Q4): one wind line
    @Test fun oneWindLineWithTheTimeOnce() {
        val p = Windy.Point(348.0, 8.2, 16.4)
        assertEquals("+5 h Thu 11 AM · NNW 8 G16 kt", Windy.windLine(5, RUN, 5, p))
        assertEquals("+5 h Thu 11 AM · NNW 8 kt", Windy.windLine(5, RUN, 5, p.copy(gustKt = null)))
        assertEquals("+5 h Thu 11 AM · calm", Windy.windLine(5, RUN, 5, Windy.Point(10.0, 1.0, 3.0)))
        assertEquals("no fix: time only", "+5 h Thu 11 AM", Windy.windLine(5, RUN, 5, null))
        assertEquals("other hour on screen: no wind (it would be for +3 h)", "+5 h Thu 11 AM (showing +3 h)", Windy.windLine(5, RUN, 3, p))
        assertEquals("+5 h · loading…", Windy.windLine(5, null, null, p))
        // the time appears once (0.7.2 printed it in the "At you" line and again under the slider)
        val l = Windy.windLine(1, RUN, 1, p); assertEquals(1, Regex("AM|PM").findAll(l).count())
        assertFalse(l.contains("HRRR")); assertFalse(l.contains("At you"))
    }

    // ---------------------------------------------------------------- fix 4 (DIAG Q4): amber note near dawn / dusk only
    private val YUKON = 35.5067 to -97.7625
    private val STRATFORD = 36.336 to -102.07
    private fun near(ms: Long, at: Pair<Double, Double>) = SunMoon.outsideNearEdge(ms, CHI, at.first, at.second)
    @Test fun noteOnlyWithinTwoHoursOfDawnOrDusk() {
        for (at in listOf(YUKON, STRATFORD)) {
            val d = LocalDate.of(2026, 11, 22)
            val sh = SunMoon.shootingHours(SunMoon.sunDay(d, CHI, at.first, at.second))!!
            val (open, close) = sh
            assertFalse("inside", near(open, at)); assertFalse("inside", near(close, at)); assertFalse("noon", near((open + close) / 2, at))
            assertTrue("dusk +1 min", near(close + 60_000L, at)); assertTrue("dusk +2 h", near(close + 2 * H, at))
            assertFalse("dusk +2 h 1 min", near(close + 2 * H + 60_000L, at))
            assertTrue("dawn −1 min", near(open - 60_000L, at)); assertTrue("dawn −2 h", near(open - 2 * H, at))
            assertFalse("dawn −2 h 1 min", near(open - 2 * H - 60_000L, at))
            val midnight = d.atStartOfDay(CHI).toInstant().toEpochMilli()
            assertFalse("midnight (William's video: 12 AM, note was on)", near(midnight, at))
            assertEquals("0.7.2 rule said outside at midnight", false, SunMoon.inShootingHours(midnight, CHI, at.first, at.second))
        }
        // Nov 22 Yukon spot check (card: Sunset 5:21 PM, shooting ends 5:51 PM): 7:51 PM yes, 7:52 PM no
        val t = { h: Int, m: Int -> LocalDate.of(2026, 11, 22).atTime(h, m).atZone(CHI).toInstant().toEpochMilli() }
        assertTrue(near(t(19, 51), YUKON)); assertFalse(near(t(19, 52), YUKON))
    }
    @Test fun noteOffInTheSmallHoursOnFromDawnMinusTwo() {
        // 1 AM is > 2 h from the previous dusk and from the next dawn: off; 90 min before the window opens: on
        val d = LocalDate.of(2026, 11, 23)
        val open = SunMoon.shootingHours(SunMoon.sunDay(d, CHI, YUKON.first, YUKON.second))!!.first
        assertFalse(near(d.atTime(1, 0).atZone(CHI).toInstant().toEpochMilli(), YUKON))
        assertTrue(near(open - 90 * 60_000L, YUKON))
    }

    // ---------------------------------------------------------------- fix 6 (DIAG Q4): Tracks pill
    @Test fun tracksPillOnlyWhenOnAndNotPlaying() {
        assertTrue(Logic.Tracks.pillVisible(Logic.Tracks.SMART, loopPlaying = false))
        assertTrue(Logic.Tracks.pillVisible(Logic.Tracks.ALL, loopPlaying = false))
        assertFalse("loop playing", Logic.Tracks.pillVisible(Logic.Tracks.SMART, loopPlaying = true))
        assertFalse("tracks off", Logic.Tracks.pillVisible(Logic.Tracks.OFF, loopPlaying = false))
        assertFalse(Logic.Tracks.pillVisible(Logic.Tracks.OFF, loopPlaying = true))
    }

    // ---------------------------------------------------------------- fix 7 (DIAG Q3): clear-air hint
    @Test fun clearAirHintOnlyForClearAirVcps() {
        val nine = 537_000L   // stepFor on 9-min scans: 0.98 × 9 min
        for (v in listOf(31, 32, 34, 35)) assertEquals("VCP $v", "clear-air · ~9 min scans", Logic.clearAirHint(v, nine))
        assertEquals("grid not widened: no minutes", "clear-air scans", Logic.clearAirHint(35, Logic.Loop.STEP_MS))
        for (v in listOf(12, 212, 215, 112, 80, 90, 0)) assertNull("VCP $v", Logic.clearAirHint(v, nine))
        assertEquals("~10 min (VCP 34)", "clear-air · ~10 min scans", Logic.clearAirHint(34, 588_000L))
    }
}
