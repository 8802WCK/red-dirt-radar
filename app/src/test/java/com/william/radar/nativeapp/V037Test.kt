package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** v0.3.7: composite hold/preload, TDWR long-range-only, gap marks while loading, header index, range note. */
class V037Test {
    private val cv = V0362Replay.at("20:45:00")
    private val scans = listOf("20:07:49", "20:11:42", "20:15:47", "20:19:48", "20:23:42", "20:27:47", "20:31:48", "20:35:42", "20:39:47", "20:41:42")
        .map { V0362Replay.at(it) }

    /** Item 1: hold last composite when no match; mapped keep plus ±1 neighbors still ≤ scans+2. */
    @Test fun compositeHoldNeverBlanksAndNeighborsPreload() {
        assertNull(Logic.compFrameHold(null, scans[0], listOf(10, 5, 0), -1))
        assertNull(Logic.compFrameHold(null, scans[0], listOf(10, 5, 0), 1))  // v0.3.7.1: no valid time → no hold
        assertEquals(2, Logic.compFrameHold(cv, scans.last(), listOf(30, 15, 0), 0))  // exact match for newest → 0 min
        // no match within 5 min and held composite 40 min away → hide (bounded hold)
        assertNull(Logic.compFrameHold(cv, cv - 40 * 60_000L, listOf(10, 5, 0), 1))
        // held within 10 min of scan with no exact match → keep
        assertEquals(0, Logic.compFrameHold(cv, cv - 7 * 60_000L, listOf(0), 0))
        val mins = Logic.compMinutes(cv - scans.first())
        val keep = Logic.compKeep(mins, cv, scans, true)
        assertTrue("keep=${keep.size} mins=${mins.size}", keep.size <= mins.size)
        val mapped = scans.mapNotNull {
            Logic.compFrameFor(cv, it, minutes = mins)
                ?: Logic.compFrameFor(cv, it, tolMs = Logic.COMP_HOLD_MS, minutes = mins)
        }.toSet()
        assertEquals(mapped.size, keep.size)  // v0.3.7.2: mapped-only
        // every scan still maps inside keep
        for (s in scans) {
            val full = Logic.compFrameFor(cv, s, minutes = mins) ?: continue
            assertNotNull(Logic.compFrameFor(cv, s, minutes = keep))
        }
    }

    /** Item 2: long-range-only filters short Doppler cuts; evening Unidata files have clean 6-min spacing. */
    @Test fun tdwrLongRangeOnlyDropsShortCuts() {
        Fix.require("v037 tgftp", File(Fix.L2, "v037/tgftp").isDirectory)
        val all = ArrayList<Triple<String, Volume, Cut>>()
        for (f in File(Fix.L2, "v037/tgftp").listFiles()!!.filter { it.name.endsWith(".bz2") }.sortedBy { it.name }) {
            val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(f.readBytes())
            for (c in L2.sweepsNear(p.vol, 0.5f, L2.REF)) all += Triple("${c.t1}@${c.elNum}", p.vol, c)
        }
        all.sortBy { it.third.t1 }
        val long = TestLoop.loopFrames(all, Logic.TDWR_SCANS_LONG, L2.REF, true)
        assertTrue(long.isNotEmpty())
        assertTrue(long.size < all.size)
        assertTrue(long.dropLast(1).all { Logic.tdwrLongRange(it.third) })
        assertEquals(all.size, TestLoop.loopFrames(all, Logic.TDWR_SCANS_ALL, L2.REF, true).size)
        val want = V0362Replay.at("20:42:30")
        val pick = Logic.pickLoop(all.filter { it.third.t1 <= want }, Logic.TDWR_SCANS_LONG, L2.REF, true, 10, Logic.Loop.STEP_MS)
        val picked = pick.frames.map { it.third.t1 }
        assertEquals(emptyList<Float>(), Logic.Loop.gapMarks(picked, pick.step))
        assertTrue("step=${pick.step}", pick.step in 300_000L..420_000L)
        assertTrue(pick.frames.any { Logic.tdwrLongRange(it.third) && kotlin.math.abs(it.third.t1 - V0362Replay.at("20:40:00")) < 90_000L })
    }

    @Test fun shortRangeNoteAndGapMarksHiddenIdea() {
        val short = Cut(1).also { it.maxGates[L2.REF] = 590; it.addEl(0.5f) }
        val longC = Cut(1).also { it.maxGates[L2.REF] = 1800; it.addEl(0.5f) }
        assertEquals("short-range scan (89 km)", Logic.shortRangeNote(L2.REF, short, 89.0, true))
        assertNull(Logic.shortRangeNote(L2.REF, longC, 417.0, true))
        assertNull(Logic.shortRangeNote(L2.REF, short, 0.0, true))
        // loading suppression is in MainActivity (vm.l2Loading != null → empty marks); ensure gapMarks still works
        assertTrue(Logic.Loop.gapMarks(listOf(0L, 500_000L), 240_000L).isNotEmpty())
    }

    @Test fun versionIs037() {
        val g = File("build.gradle").readText()
        val vc = Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt(); assertTrue(vc >= 15)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.3.7"))
        assertTrue(g.contains("applicationId 'com.william.radar.nativeapp'"))
    }
}
