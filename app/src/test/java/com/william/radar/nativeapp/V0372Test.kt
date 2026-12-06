package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** v0.3.7.2: newest long-range kept under short-newest; hideComposite COMP_HIDDEN; hold via tolMs; short-range cue for REF only. */
class V0372Test {
    private val dir = File(Fix.L2, "v037/tgftp")

    private fun loadAll(moment: Int = L2.REF): List<Triple<String, Volume, Cut>> {
        val all = ArrayList<Triple<String, Volume, Cut>>()
        for (f in dir.listFiles()!!.filter { it.name.endsWith(".bz2") }.sortedBy { it.name }) {
            val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(f.readBytes())
            for (c in L2.sweepsNear(p.vol, 0.5f, moment)) all += Triple("${c.t1}@${c.elNum}", p.vol, c)
        }
        return all.sortedBy { it.third.t1 }
    }

    private fun cut(gatesRef: Int, el: Float = 0.5f) = Cut(1).also {
        it.maxGates[L2.REF] = gatesRef; it.addEl(el); it.complete = true
    }

    /** MUST FIX 1: when a short sweep is newest, the freshest long-range cut stays in the picked loop (8:40 at 8:42 fixture). */
    @Test fun newestLongRangeKeptWhenShortFollows() {
        Fix.require("v037 tgftp", dir.isDirectory)
        val ref = loadAll(L2.REF)
        val want = V0362Replay.at("20:42:00")
        val avail = ref.filter { it.third.t1 <= want }
        val newest = avail.maxByOrNull { it.third.t1 }!!
        assertFalse("8:42 fixture newest should be short-range", Logic.tdwrLongRange(newest.third))
        val longCuts = avail.filter { Logic.tdwrLongRange(it.third) }
        val freshestLong = longCuts.maxByOrNull { it.third.t1 }!!
        // 8:40 CT volume ≈ 02:40 UTC Nov 3
        val eightForty = V0362Replay.at("20:40:00")
        assertTrue("freshest long should be the 8:40 cut (t1=${Logic.ct(freshestLong.third.t1)})",
            kotlin.math.abs(freshestLong.third.t1 - eightForty) < 90_000L)

        // Old path (merge then pickEven) drops the freshest long — document the bug this release fixes
        val merged = TestLoop.loopFrames(avail, Logic.TDWR_SCANS_LONG, L2.REF, true)
        val oldView = Logic.Loop.view(merged.map { it.third.t1 }, 10, Logic.Loop.STEP_MS)
        val oldPicked = oldView.idx.map { merged[it] }
        assertFalse("0.3.7.1 pickEven path drops 8:40 under 8:42 short",
            oldPicked.any { it.third.t1 == freshestLong.third.t1 })

        val pick = Logic.pickLoop(avail, Logic.TDWR_SCANS_LONG, L2.REF, true, 10, Logic.Loop.STEP_MS)
        assertTrue("pickLoop must include freshest long ${Logic.ct(freshestLong.third.t1)}",
            pick.frames.any { it.third.t1 == freshestLong.third.t1 })
        assertEquals(newest.third.t1, pick.frames.last().third.t1)
        assertTrue(pick.frames.dropLast(1).all { Logic.tdwrLongRange(it.third) })
        assertTrue("step=${pick.step}", pick.step in 300_000L..420_000L)
        assertTrue(pick.frames.size >= 9)
    }

    /** MUST FIX 1: VEL/SRV/SW stay unfiltered under LONG (0.3.7.1 fix preserved). */
    @Test fun velSrvSwUnfilteredUnderLong() {
        Fix.require("v037", dir.isDirectory)
        for (m in listOf(L2.VEL, L2.SW)) {
            val all = loadAll(m)
            val pick = Logic.pickLoop(all, Logic.TDWR_SCANS_LONG, m, true, 10, Logic.Loop.STEP_MS)
            assertTrue("moment $m empty", pick.frames.isNotEmpty())
            assertEquals(L2.VEL, L2.momentOf(L2.P_SRV))
            // unfiltered path: pick from all frames, not REF long-range grid
            val fromAll = Logic.Loop.view(all.map { it.third.t1 }, 10, Logic.Loop.STEP_MS)
            assertEquals(fromAll.idx.map { all[it].third.t1 }, pick.frames.map { it.third.t1 })
        }
    }

    /** MUST FIX 2 / item 3–4: hold uses COMP_HOLD_MS match; compKeep is mapped-only with same tol. */
    @Test fun holdAndKeepUseSameToleranceMappedOnly() {
        val cv = V0362Replay.at("20:45:00")
        val mins = (90 downTo 0 step 5).toList()
        // 7 min behind: no 5-min match on [0], but COMP_HOLD_MS holds
        assertEquals(0, Logic.compFrameHold(cv, cv - 7 * 60_000L, listOf(0)))
        assertNull(Logic.compFrameHold(cv, cv - 15 * 60_000L, listOf(0)))
        // independent of held index (scrubbing oldest→newest)
        assertEquals(0, Logic.compFrameHold(cv, cv - 7 * 60_000L, listOf(0), held = -1))
        val scans = (0 until 10).map { cv - (9 - it) * 4 * 60_000L }
        val keep = Logic.compKeep(mins, cv, scans, true)
        val mapped = scans.mapNotNull {
            Logic.compFrameFor(cv, it, minutes = mins)
                ?: Logic.compFrameFor(cv, it, tolMs = Logic.COMP_HOLD_MS, minutes = mins)
        }.toSet()
        assertEquals(mapped.map { mins[it] }.sortedDescending(), keep.sortedDescending())
        assertEquals(RadarMap.COMP_HIDDEN, Logic.COMP_HIDDEN, 0f)
        assertEquals(0.001f, Logic.COMP_HIDDEN, 0f)
    }

    /** Item 5: short-range note/ring only for REF short cuts. */
    @Test fun shortRangeCueRefOnly() {
        val short = cut(590, 0.5f)
        val long = cut(1800, 0.5f)
        val high = cut(400, 2.4f)
        assertEquals("short-range scan (89 km)", Logic.shortRangeNote(L2.REF, short, 89.0, true))
        assertNull(Logic.shortRangeNote(L2.REF, long, 417.0, true))
        assertNull(Logic.shortRangeNote(L2.VEL, short, 89.0, true))
        assertNull(Logic.shortRangeNote(L2.P_SRV, short, 89.0, true))
        assertNull(Logic.shortRangeNote(L2.SW, short, 89.0, true))
        assertNull(Logic.shortRangeNote(L2.REF, high, 80.0, false)) // high NEXRAD tilt
        assertEquals("short-range scan (80 km)", Logic.shortRangeNote(L2.REF, cut(400, 0.5f), 80.0, false))
        assertEquals(89.0, Logic.shortRangeRingKm(L2.REF, short, 89.0, true)!!, 0.01)
        assertNull(Logic.shortRangeRingKm(L2.VEL, short, 89.0, true))
    }

    /** REF Long + All, VEL/SW Long: full loops from real TOKC files. */
    @Test fun tokcReplayAllMomentsLongAndAll() = runBlocking {
        Fix.require("v037", dir.isDirectory)
        val fs = dir.listFiles()!!.filter { it.name.endsWith(".bz2") }.sortedBy { it.name }.map { f ->
            val b = f.readBytes(); val recs = V036Test.split(b); val p = L2.Parser(L2Live.keepFor(0.5f)); var off = 0
            val ends = ArrayList<Int>(); val ts = ArrayList<Long>()
            for (r in recs) { p.feed(r); off += r.size; ends += off; ts += (p.vol.cuts.values.maxOfOrNull { it.t1 } ?: 0L) }
            V0362Replay.F(f.name, V0362Replay.ms(f.name.removePrefix("TOKC_").removeSuffix(".bz2")), b, ends, ts)
        }
        suspend fun replay(mode: Int, moment: Int): Logic.LoopPick {
            var now = V0362Replay.at("20:05:00"); val end = V0362Replay.at("20:42:30")
            val lat = 20_000L; val dirLag = 24_000L
            fun size(f: V0362Replay.F): Int { var n = 24; for (j in f.recEnd.indices) if (f.recT[j] + lat <= now) n = f.recEnd[j]; return n }
            fun listed() = fs.filter { it.start + dirLag <= now }
            val text: suspend (String) -> String = { _ -> now += 300; listed().joinToString("\n") { "${size(it)} ${it.name}" } }
            val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
                val f = fs.first { it.name == u.substringAfterLast('/') }; if (f !in listed()) throw HttpError(404)
                val sz = size(f); now += 400
                if (a >= sz) ByteArray(0) to a else f.bytes.copyOfRange(a.toInt(), minOf(sz.toLong(), b + 1).toInt()) to sz.toLong()
            }
            val lv = L2Live("TOKC", 0.5f, { throw HttpError(404) }, text, range, clock = { now })
            val N = 10; var lastCur = -1; var lastSpan = 0L; var first = true
            var last: Logic.LoopPick? = null
            while (now < end) {
                lv.step()
                val pick = Logic.pickLoop(lv.frames(moment), mode, moment, true, N, Logic.Loop.STEP_MS)
                val span = Logic.Loop.backfillSpan(N, pick.step); lv.loopSpanMs = span + pick.step
                if (lv.cur?.num != lastCur || first || span > lastSpan) {
                    lv.backfill(N - 1, spanMs = span); first = false; lastCur = lv.cur?.num ?: -1; lastSpan = span
                }
                last = Logic.pickLoop(lv.frames(moment), mode, moment, true, N, Logic.Loop.STEP_MS)
                now += RadarVm.L2_MS
            }
            return last!!
        }
        val refLong = replay(Logic.TDWR_SCANS_LONG, L2.REF)
        assertTrue("REF LONG n=${refLong.frames.size}", refLong.frames.size >= 8)
        assertTrue(refLong.frames.dropLast(1).all { Logic.tdwrLongRange(it.third) })
        val eightForty = V0362Replay.at("20:40:00")
        assertTrue("8:40 long in REF LONG", refLong.frames.any {
            Logic.tdwrLongRange(it.third) && kotlin.math.abs(it.third.t1 - eightForty) < 90_000L
        })
        val refAll = replay(Logic.TDWR_SCANS_ALL, L2.REF)
        assertTrue("REF ALL n=${refAll.frames.size}", refAll.frames.size >= 9)
        val velLong = replay(Logic.TDWR_SCANS_LONG, L2.VEL)
        assertTrue("VEL LONG n=${velLong.frames.size}", velLong.frames.size >= 8)
        val swLong = replay(Logic.TDWR_SCANS_LONG, L2.SW)
        assertTrue("SW LONG n=${swLong.frames.size}", swLong.frames.size >= 8)
        // SRV resolves to VEL through momentOf — same pick as VEL on the same candidate list
        assertEquals(L2.VEL, L2.momentOf(L2.P_SRV))
        val velAvail = loadAll(L2.VEL).filter { it.third.t1 <= V0362Replay.at("20:42:30") }
        assertEquals(
            Logic.pickLoop(velAvail, Logic.TDWR_SCANS_LONG, L2.VEL, true, 10, Logic.Loop.STEP_MS).frames.map { it.third.t1 },
            Logic.pickLoop(velAvail, Logic.TDWR_SCANS_LONG, L2.momentOf(L2.P_SRV), true, 10, Logic.Loop.STEP_MS).frames.map { it.third.t1 })
    }

    @Test fun versionIs0372() {
        val g = File("build.gradle").readText()
        assertTrue(Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt() >= 17)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.3.7.2"))
        assertTrue(g.contains("applicationId 'com.william.radar.nativeapp'"))
    }
}
