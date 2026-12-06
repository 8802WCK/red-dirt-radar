package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test

/** 0.7.5: play-during-backfill, Radar Omega frame counts, 15 dBZ clear-air floor, N1 labels and schedule-during-load. */
class V075Test {
    @Test fun versionIs075() {
        assertTrue("versionCode ${BuildConfig.VERSION_CODE} must be ≥ 35", BuildConfig.VERSION_CODE >= 35)
        assertTrue(BuildConfig.VERSION_NAME, Ver.atLeast(BuildConfig.VERSION_NAME, "0.7.5"))
    }

    @Test fun omegaCountsDefaultAndMigrations() {
        assertEquals(listOf(7, 14, 21, 30, 50, 75), LoopLen.COUNTS)
        assertEquals(listOf(1, 7, 14, 21, 30, 50, 75), LoopLen.CHOICES)
        assertEquals(14, LoopLen.DEFAULT)
        assertEquals(75, LoopLen.MAX)
        assertEquals("saved Off stays Off", 1, LoopLen.normalize(1))
        assertEquals("old default 10 maps to 14, not nearest 7", 14, LoopLen.normalize(10))
        assertEquals(7, LoopLen.normalize(6)); assertEquals(7, LoopLen.normalize(8))
        assertEquals("25 → nearest 21", 21, LoopLen.normalize(25))
        assertEquals("100 dropped → 75", 75, LoopLen.normalize(100))
        assertEquals("200 dropped → 75", 75, LoopLen.normalize(200))
        assertEquals(14, LoopLen.normalize(14))
        assertEquals("TDWR still caps at 25", 25, LoopLen.forSite(30, true))
        assertEquals(75, LoopLen.forSite(75, false))
    }

    // 0.7.11: renamed from playStartsOnceTwoFramesExistEvenWhileLoading; playerIdle(true, true) flipped false -> true
    // (the player holds the newest frame until the loop has loaded; William's 0.7.10 video-1201c)
    @Test fun playerHoldsNewestWhileLoadingAndPlaysOnceLoaded() {
        assertTrue(Logic.Loop.playerIdle(false, true))
        assertTrue(Logic.Loop.playerIdle(false, false))
        assertTrue("loading: hold the newest frame", Logic.Loop.playerIdle(true, true))
        assertFalse(Logic.Loop.playerIdle(true, false))
    }

    @Test fun playerDwellMsForSkipsTheHoldWhileLoadingThenAppliesAfter() {
        assertEquals(0L, Logic.Loop.dwellMsFor(true))
        assertEquals(1500L, Logic.Loop.dwellMsFor(false))
        val times = (0 until 5).map { it * Logic.Loop.STEP_MS }
        val frameMs = Logic.Loop.speedMs(1) // Normal 300
        // the same call MainActivity's player makes: schedule(..., dwellMs = dwellMsFor(loading))
        val during = Logic.Loop.schedule(times, frameMs, Logic.Loop.STEP_MS, dwellMs = Logic.Loop.dwellMsFor(true))
        assertEquals("during load the newest frame uses the step, not the 1.5 s hold", frameMs, during.last())
        assertTrue(during.dropLast(1).all { it <= 2 * frameMs })
        val after = Logic.Loop.schedule(times, frameMs, Logic.Loop.STEP_MS, dwellMs = Logic.Loop.dwellMsFor(false))
        assertEquals("after load the newest frame is held 1.5 s", 1500L, after.last())
        assertEquals("Loop speed (newest frame held 1.5 s)", Logic.Loop.dwellHeading())
    }

    @Test fun speedChipLabelsUseActualFrameMs() {
        // N1: chip text is frameMsFor(n, base), not the base ms, so a 50-frame loop shows 150 ms at Normal
        assertEquals(300L, Logic.Loop.frameMsFor(14, 300L))
        assertEquals(300L, Logic.Loop.frameMsFor(7, 300L))
        assertEquals(listOf(300L, 150L, 90L), Logic.Loop.SPEEDS.map { Logic.Loop.frameMsFor(50, it.second) })
        assertEquals(listOf(200L, 100L, 80L), Logic.Loop.SPEEDS.map { Logic.Loop.frameMsFor(75, it.second) })
    }

    @Test fun refFloorHidesClearAirByDefaultAndToggleRestoresFive() {
        val t = L2.TABLES[L2.REF]
        assertEquals(15f, L2.refFloor(false))
        assertEquals(5f, L2.refFloor(true))
        assertEquals("5 dBZ hidden at the default 15 dBZ floor", 0, L2.colorOf(t, 5f, L2.refFloor(false)))
        assertEquals("10 dBZ hidden at the default floor", 0, L2.colorOf(t, 10f, L2.refFloor(false)))
        assertEquals("14.9 dBZ hidden", 0, L2.colorOf(t, 14.9f, L2.refFloor(false)))
        val at15 = L2.colorOf(t, 15f, L2.refFloor(false))
        assertTrue("15 dBZ is painted", at15 != 0)
        val shown = L2.colorOf(t, 5f, L2.refFloor(true))
        assertTrue("toggle restores 5 dBZ", shown != 0)
        assertEquals(shown, L2.colorOf(t, 5f)) // table min, hideBelowMin
        // 0.7.5-r2: floorFor is the rule the renderer uses. The 0.7.5 VEL check compared colorOf(vel, 0f)
        // with colorOf(vel, 0f, null) — the same call twice (disclose: that was a weakened assert).
        assertEquals(15f, L2.floorFor(L2.REF, false))
        assertEquals(5f, L2.floorFor(L2.REF, true))
        assertNull("VEL", L2.floorFor(L2.VEL, false))
        assertNull("VEL even if clear-air is on", L2.floorFor(L2.VEL, true))
        assertNull("SRV", L2.floorFor(L2.P_SRV, false))
        assertNull("SW", L2.floorFor(L2.SW, false))
        assertNull("ZDR", L2.floorFor(L2.ZDR, false))
        assertNull("RHO", L2.floorFor(L2.RHO, false))
        val vel = L2.TABLES[L2.VEL]
        assertTrue("VEL 0 kt is not transparent", L2.colorOf(vel, 0f) != 0)
    }

    @Test fun lutHonorsTheRefFloor() {
        // standard 8-bit REF: dBZ = (raw - 66) / 2
        val mo = Moment(1, 0, 250, 2f, 66f, ByteArray(1) { 0 }, null)
        fun raw(dbz: Float) = (dbz * 2f + 66f).toInt()
        val hidden = L2.lut(L2.REF, mo, L2.refFloor(false))
        assertEquals("5 dBZ transparent at the 15 dBZ floor", 0, hidden[raw(5f)])
        assertEquals(0, hidden[raw(10f)])
        assertTrue("15 dBZ painted", hidden[raw(15f)] != 0)
        val shown = L2.lut(L2.REF, mo, L2.refFloor(true))
        assertTrue("toggle paints 5 dBZ", shown[raw(5f)] != 0)
    }

    @Test fun turningOffThenOnRestoresTheLastPickedCount() {
        // The Layers Off chip uses l2LoopLast, not LoopLen.DEFAULT
        assertEquals(30, LoopLen.restoreFromOff(1, last = 30))
        assertEquals(50, LoopLen.restoreFromOff(1, last = 50))
        assertEquals("already on stays", 21, LoopLen.restoreFromOff(21, last = 30))
        assertEquals("empty last falls back to default", 14, LoopLen.restoreFromOff(1, last = 1))
    }

    @Test fun loadingLabelShowsPlayingNotShowingNewest() {
        assertEquals("Loading 9/14", loopLoadingLabel(9, 14, playing = false))
        assertEquals("Loading 9/14 · playing", loopLoadingLabel(9, 14, playing = true))
        assertFalse(loopLoadingLabel(9, 14, true).contains("showing newest"))
    }

    @Test fun holdHeadingReadsOnePointFiveUnderACommaLocale() {
        val was = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("1,5", "%.1f".format(1.5))   // control: this locale really writes a comma
            assertEquals("Loop speed (newest frame held 1.5 s)", Logic.Loop.dwellHeading())
        } finally { java.util.Locale.setDefault(was) }
    }
}
