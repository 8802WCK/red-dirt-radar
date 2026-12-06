package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test

/** 0.7.11: William's 0.7.10 KTLX video-1201c asked 21 frames and settled at 20/20 (6:10p–8:21p, no hole shown).
 *  Logic.Loop.pickEven on a clear-air cadence (~6.9 min, slower than the 4.5 min step) skipped one grid slot. */
class V0711Test {
    private val L = Logic.Loop
    private val newest = java.time.Instant.parse("2026-12-02T02:21:00Z").toEpochMilli()   // 8:21 PM CST Dec 1

    /** 22 volumes 413 s apart (6:46–8:21 PM CST, KTLX VCP 35 cadence), as backfill(20) + the live pair hands them over. */
    private fun ktlx(count: Int = 22, gapS: Long = 413) = (count - 1 downTo 0).map { newest - it * gapS * 1000 }

    @Test fun clearAirCadenceGivesEveryAskedFrame() {
        val ts = ktlx()
        val sel = L.pickEven(ts, 21, L.STEP_MS).map { ts[it] }
        assertEquals("21 asked, 22 scans held: 21 frames (0.7.10 returned 20)", 21, sel.size)
        assertEquals("the newest 21 scans, oldest → newest", ts.takeLast(21), sel)
    }

    @Test fun clearAirCadenceNeverShortAcrossPhasesAndCadences() {
        // every second of grid phase and 6.3–7.2 min cadences: 0.7.10 came back short on a large share of these
        var short = 0; var cases = 0
        for (phaseS in 0 until 60) for (gapS in 378L..432L step 6) {
            val ts = (21 downTo 0).map { newest + phaseS * 1000L - it * gapS * 1000 }
            cases++; if (L.pickEven(ts, 21, L.STEP_MS).size < 21) short++
        }
        assertEquals("short loops out of $cases", 0, short)
    }

    @Test fun sparseStillSkipsNearDuplicatesAndKeepsRealHoles() {
        // a re-sent volume 40 s after another is not a second frame (same 0.6-step rule as the grid)
        val ts = ktlx(10).toMutableList().apply { add(this[5] + 40_000L) }.sorted()
        val sel = L.pickEven(ts, 21, L.STEP_MS).map { ts[it] }
        assertEquals(10, sel.size); assertEquals(sel.distinct(), sel); assertEquals(sel.sorted(), sel)
        // a 40-min outage stays a hole (gap mark), the loop just reaches further back for its frames
        val gap = ktlx(12).filterIndexed { i, _ -> i !in 4..8 }
        val g = L.pickEven(gap, 5, L.STEP_MS).map { gap[it] }
        assertEquals(gap.takeLast(5), g)
        assertEquals(1, L.gaps(gap, L.stepFor(gap, L.STEP_MS)).size)
    }

    @Test fun denseCadenceStillUsesTheEvenGrid() {
        // NEXRAD ~4.3 min and 1-min TDWR are not sparse: the 0.3.3 grid (V033Test) is untouched
        val nexrad = (11 downTo 0).map { newest - it * 258_000L }
        assertFalse(L.sparse(nexrad, L.STEP_MS))
        assertFalse(L.sparse((60 downTo 0).map { newest - it * 60_000L }, L.STEP_MS))
        assertTrue(L.sparse(ktlx(), L.STEP_MS))
    }

    @Test fun versionIs0711() {
        assertTrue(BuildConfig.VERSION_CODE >= 41)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.7.11"))
        assertEquals(Int.MAX_VALUE, RadarVm().fastStartMinFrames)
    }

    @Test fun sparsePhaseSweepAllSizesAndCadences() {
        for (n in listOf(7, 14, 21, 30, 50)) {
            for (gapS in listOf(330L, 413L, 540L)) {
                var short = 0
                for (phaseS in 0 until 60) {
                    val ts = (n + 3 downTo 0).map { newest + phaseS * 1000L - it * gapS * 1000L }
                    if (L.pickEven(ts, n, L.STEP_MS).size != n) short++
                }
                assertEquals("n=$n gap=${gapS}s short phases", 0, short)
            }
        }
    }
}
