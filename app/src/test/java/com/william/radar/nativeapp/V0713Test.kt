package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test

/** 0.7.13: pure rules for the play prefix (start the loop at 10 loaded frames, fill older frames behind it). */
class V0713Test {
    @Test fun versionIs0713() {
        assertTrue("0.7.14: at least vc 43", BuildConfig.VERSION_CODE >= 43)
        assertTrue("0.7.14: at least 0.7.13", BuildConfig.VERSION_NAME >= "0.7.13")
    }

    @Test fun playPrefixIsTheDetailTierNeverTwo() {
        val p = LoopTiers.DETAIL
        assertEquals(p, Logic.Loop.PLAY_PREFIX_FRAMES)
        assertEquals(p, Logic.Loop.playPrefix(21))
        assertEquals(p, Logic.Loop.playPrefix(200))
        assertEquals("short loop: its own length", p - 1, Logic.Loop.playPrefix(p - 1))
        assertEquals(2, Logic.Loop.playPrefix(1))
    }

    @Test fun loadHoldOnlyBelowThePrefixWhileLoading() {
        val p = LoopTiers.DETAIL
        assertFalse("no load running", Logic.Loop.loadHold(null, 2))
        for (k in 0 until p) assertTrue("21-frame load, $k loaded: hold newest", Logic.Loop.loadHold(k to 21, k))
        for (k in p..21) assertFalse("21-frame load, $k loaded: play", Logic.Loop.loadHold(k to 21, k))
        assertTrue(Logic.Loop.loadHold((p - 1) to p, p - 1)); assertFalse(Logic.Loop.loadHold(p to p, p))
        assertFalse("span-change reload above the prefix: never parks again", Logic.Loop.loadHold(12 to 21, 12))
    }

    @Test fun fillLabelIsNonBlocking() {
        assertEquals("0.8.5: the fill row shows its progress", "Older frames 12/21", loopFillLabel(12, 21))
        assertEquals("Older frames 21/21", loopFillLabel(25, 21))
        assertEquals("Loading 9/21", loopLoadingLabel(9, 21, playing = false))
    }

    /** r2 (Claude F5): all four MainActivity loop decisions, below / at / above the prefix, idle, Level II off. */
    @Test fun loopUiCoversHoldActivePlayLoopPlayingFilling() {
        val p = LoopTiers.DETAIL
        fun ui(on: Boolean, play: Boolean, ld: Pair<Int, Int>?, f: Int) = Logic.Loop.loopUi(on, play, ld, f)
        assertEquals("below prefix: hold, nothing plays, no fill", Logic.Loop.LoopUi(true, false, false, false), ui(true, true, (p - 1) to 21, p - 1))
        assertEquals("at prefix: plays and fills", Logic.Loop.LoopUi(false, true, true, true), ui(true, true, p to 21, p))
        assertEquals("above prefix: plays and fills", Logic.Loop.LoopUi(false, true, true, true), ui(true, true, 15 to 21, 15))
        assertEquals("load done: plays, no fill", Logic.Loop.LoopUi(false, true, true, false), ui(true, true, null, 21))
        assertEquals("paused at prefix: no active play, still filling", Logic.Loop.LoopUi(false, false, false, true), ui(true, false, p to 21, p))
        assertEquals("one frame: no loop playing", Logic.Loop.LoopUi(false, true, false, false), ui(true, true, null, 1))
        assertEquals("Level II off: never hold/fill", Logic.Loop.LoopUi(false, true, false, false), ui(false, true, 3 to 21, 3))
        assertEquals("short loop $p: hold until $p", Logic.Loop.LoopUi(true, false, false, false), ui(true, true, (p - 1) to p, p - 1))
    }
}
