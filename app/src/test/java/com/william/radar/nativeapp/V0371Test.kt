package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** v0.3.7.1: Claude hold-off review of 0.3.7. */
class V0371Test {
    private val dir = File(Fix.L2, "v037/tgftp")

    private fun loadAll(moment: Int = L2.REF): List<Triple<String, Volume, Cut>> {
        val all = ArrayList<Triple<String, Volume, Cut>>()
        for (f in dir.listFiles()!!.filter { it.name.endsWith(".bz2") }.sortedBy { it.name }) {
            val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(f.readBytes())
            for (c in L2.sweepsNear(p.vol, 0.5f, moment)) all += Triple("${c.t1}@${c.elNum}", p.vol, c)
        }
        return all.sortedBy { it.third.t1 }
    }

    /** Blocker: default LONG mode must still yield VEL/SW frames (no >=1000-gate cut for those products). */
    @Test fun tokcVelSrvSwStillHaveFramesUnderLongDefault() {
        Fix.require("v037 tgftp", dir.isDirectory)
        for (m in listOf(L2.VEL, L2.SW)) {
            val all = loadAll(m)
            assertTrue("moment $m has sweeps", all.isNotEmpty())
            val filtered = TestLoop.loopFrames(all, Logic.TDWR_SCANS_LONG, m, tdwr = true)
            assertEquals("moment $m must be unfiltered under LONG", all.size, filtered.size)
            val view = Logic.Loop.view(filtered.map { it.third.t1 }, 10, Logic.Loop.STEP_MS)
            assertTrue("moment $m pickEven empty", view.idx.isNotEmpty())
        }
        assertEquals(L2.VEL, L2.momentOf(L2.P_SRV))
        val ref = loadAll(L2.REF)
        val long = TestLoop.loopFrames(ref, Logic.TDWR_SCANS_LONG, L2.REF, true)
        assertTrue(long.size < ref.size)
        assertTrue(long.any { Logic.tdwrLongRange(it.third) })
    }

    /** High: filtered 10-frame loop uses ~6 min step; no spurious holes vs that step. */
    @Test fun filteredLoopGetsTenFramesWithoutSpuriousHoles() {
        Fix.require("v037", dir.isDirectory)
        val ref = loadAll(L2.REF)
        val want = V0362Replay.at("20:42:30")
        val avail = ref.filter { it.third.t1 <= want }
        val pick = Logic.pickLoop(avail, Logic.TDWR_SCANS_LONG, L2.REF, true, 10, Logic.Loop.STEP_MS)
        assertTrue("n=${pick.frames.size} step=${pick.step}", pick.frames.size >= 9)
        assertTrue("step=${pick.step}", pick.step in 300_000L..420_000L)
        val picked = pick.frames.map { it.third.t1 }
        assertEquals(emptyList<Float>(), Logic.Loop.gapMarks(picked, pick.step))
        assertTrue(Logic.Loop.holes(picked, pick.step, Long.MAX_VALUE).isEmpty())
        val badStep = Logic.Loop.stepFor(avail.map { it.third.t1 }, Logic.Loop.STEP_MS)
        assertTrue("unfiltered step should be ~4 min, was $badStep", badStep in 200_000L..300_000L)
        assertTrue("filtered step must be coarser than unfiltered", pick.step > badStep + 30_000L)
        assertTrue(Logic.Loop.holes(picked, 200_000L, Long.MAX_VALUE).isNotEmpty())
    }

    /** Medium: hold only within 10 min; next-only preload tighter than +/-1 on a dense loop. */
    @Test fun holdBoundedAndNextOnlyPreloadCanFailOldBound() {
        val cv = V0362Replay.at("20:45:00")
        val mins = (90 downTo 0 step 5).toList()
        val scans = (0 until 10).map { cv - (9 - it) * 4 * 60_000L }
        val mapped = scans.mapNotNull {
            Logic.compFrameFor(cv, it, minutes = mins)
                ?: Logic.compFrameFor(cv, it, tolMs = Logic.COMP_HOLD_MS, minutes = mins)
        }.toSet()
        val keep = Logic.compKeep(mins, cv, scans, true)
        val plusMinus = mapped.flatMap { i -> listOf(i - 1, i, i + 1) }.filter { it in mins.indices }.toSet()
        assertTrue("mapped=${mapped.size} keep=${keep.size} pm=${plusMinus.size}", keep.size < plusMinus.size)
        assertEquals(mapped.size, keep.size)  // v0.3.7.2: mapped-only (COMP_HOLD_MS)
        assertTrue(keep.size < mins.size)
        assertEquals(0, Logic.compFrameHold(cv, cv - 7 * 60_000L, listOf(0), 0))
        assertNull(Logic.compFrameHold(cv, cv - 15 * 60_000L, listOf(0), 0))
    }

    /** Newest complete sweep of any range is the last frame in LONG mode when it is short-range; freshest long stays. */
    @Test fun longModeNewestCanBeShortRange() {
        Fix.require("v037", dir.isDirectory)
        val ref = loadAll(L2.REF)
        val want = V0362Replay.at("20:42:00")
        val avail = ref.filter { it.third.t1 <= want }
        val newest = avail.maxByOrNull { it.third.t1 }!!
        assertFalse("fixture newest should be short", Logic.tdwrLongRange(newest.third))
        val pick = Logic.pickLoop(avail, Logic.TDWR_SCANS_LONG, L2.REF, true, 10, Logic.Loop.STEP_MS)
        assertEquals(newest.third.t1, pick.frames.last().third.t1)
        assertTrue(pick.frames.dropLast(1).all { Logic.tdwrLongRange(it.third) })
        val freshestLong = avail.filter { Logic.tdwrLongRange(it.third) }.maxByOrNull { it.third.t1 }!!
        assertTrue(pick.frames.any { it.third.t1 == freshestLong.third.t1 })
    }

    /** Evening files through L2Live with injectable clock. */
    @Test fun eveningL2LiveReplayLongMode() = runBlocking {
        Fix.require("v037", dir.isDirectory)
        val fs = dir.listFiles()!!.filter { it.name.endsWith(".bz2") }.sortedBy { it.name }.map { f ->
            val b = f.readBytes(); val recs = V036Test.split(b); val p = L2.Parser(L2Live.keepFor(0.5f)); var off = 0
            val ends = ArrayList<Int>(); val ts = ArrayList<Long>()
            for (r in recs) { p.feed(r); off += r.size; ends += off; ts += (p.vol.cuts.values.maxOfOrNull { it.t1 } ?: 0L) }
            V0362Replay.F(f.name, V0362Replay.ms(f.name.removePrefix("TOKC_").removeSuffix(".bz2")), b, ends, ts)
        }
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
        var atWant: List<Cut>? = null; var lateHoles = 0
        while (now < end) {
            lv.step()
            val m = L2.REF
            val pick = Logic.pickLoop(lv.frames(m), Logic.TDWR_SCANS_LONG, m, true, N, Logic.Loop.STEP_MS)
            val grid = pick.step; val span = Logic.Loop.backfillSpan(N, grid); lv.loopSpanMs = span + grid
            val picked = pick.frames.map { it.third.t1 }
            val holes = Logic.Loop.holes(picked, grid, lv.liveOldestMs() ?: Long.MAX_VALUE)
            if (holes.isNotEmpty() && now >= V0362Replay.at("20:30:00") && pick.frames.size >= N - 1) lateHoles++
            if (lv.cur?.num != lastCur || first || span > lastSpan) {
                lv.backfill(N - 1, spanMs = span); first = false; lastCur = lv.cur?.num ?: -1; lastSpan = span
            }
            if (now >= V0362Replay.at("20:42:00") && atWant == null && pick.frames.size >= 8) {
                atWant = pick.frames.map { it.third }
            }
            now += RadarVm.L2_MS
        }
        assertNotNull(atWant)
        assertTrue("got ${atWant!!.size}", atWant.size >= 8)
        assertEquals(0, lateHoles)
        assertEquals(atWant.maxOf { it.t1 }, atWant.last().t1)
    }

    @Test fun versionIs0371() {
        val g = File("build.gradle").readText()
        assertTrue(Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt() >= 16)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.3.7.1"))
    }
}
