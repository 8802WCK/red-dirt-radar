package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** v0.3.8: port of patched 0.3.7.3 fixes + cleanup. */
class V038Test {
    private val dir = File(Fix.L2, "v037/tgftp")
    private val ktlx = File(Fix.L2, "v036")

    @Test fun versionIs038() {
        val g = File("build.gradle").readText()
        assertTrue(Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt() >= 19)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.3.8"))
    }

    @Test fun compFrameForNoLongAheadRule() {
        val cv = V0362Replay.at("20:40:00")
        val mins = listOf(30, 15, 0)
        // v0.3.8.1: no 20-min ahead rule — +7 min is outside 5-min tol → null (hold is in compFrameHold)
        assertNull(Logic.compFrameFor(cv, cv + 7 * 60_000L, minutes = mins))
        assertEquals(2, Logic.compFrameFor(cv, cv - 60_000L, minutes = mins))
        assertEquals(0, Logic.compFrameHold(cv, cv + 7 * 60_000L, listOf(0)))
    }

    @Test fun compKeepNullValidDoesNotWipe() {
        val mins = (30 downTo 0 step 5).toList()
        assertEquals(mins.filter { it <= 30 }, Logic.compKeep(mins, null, listOf(1L), looping = true))
        assertEquals(mins.filter { it <= 30 }, Logic.compKeep(mins, null, emptyList(), looping = false))
    }

    @Test fun pickEvenEmptySlotRetryFillsGap() {
        // 6-min grid with one missing slot: times at 0,6,18,24 min (12 missing)
        val t0 = 1_700_000_000_000L
        val times = listOf(0, 6, 18, 24).map { t0 + it * 60_000L }
        val idx = Logic.Loop.pickEven(times, 4, 6 * 60_000L)
        assertTrue("got ${idx.size}: $idx", idx.size >= 3)
        assertEquals(times.last(), times[idx.last()])
    }

    @Test fun pickLoopKeeps0372LongPlusShort() {
        Fix.require("v037", dir.isDirectory)
        val all = ArrayList<Triple<String, Volume, Cut>>()
        for (f in dir.listFiles()!!.filter { it.name.endsWith(".bz2") }.sortedBy { it.name }) {
            val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(f.readBytes())
            for (c in L2.sweepsNear(p.vol, 0.5f, L2.REF)) all += Triple("${c.t1}", p.vol, c)
        }
        all.sortBy { it.third.t1 }
        val want = V0362Replay.at("20:42:00")
        val avail = all.filter { it.third.t1 <= want }
        val pick = Logic.pickLoop(avail, Logic.TDWR_SCANS_LONG, L2.REF, true, 10, Logic.Loop.STEP_MS)
        val freshestLong = avail.filter { Logic.tdwrLongRange(it.third) }.maxByOrNull { it.third.t1 }!!
        assertTrue(pick.frames.any { it.third.t1 == freshestLong.third.t1 })
        assertFalse(Logic.tdwrLongRange(pick.frames.last().third))
    }

    @Test fun histDoneForTargetUsesVcpWheneverPresent() {
        // Synthetic: Message 5 says two 0.5° cuts; first complete → not done; both → done
        val v = Volume(); v.vcpEl = floatArrayOf(0.5f, 0.5f, 1.3f)
        val c1 = Cut(1).also { it.addEl(0.5f); it.complete = true; v.cuts[1] = it }
        assertFalse(L2Live.targetDone(v, 0.5f))
        val c2 = Cut(2).also { it.addEl(0.5f); it.complete = true; v.cuts[2] = it }
        assertTrue(L2Live.targetDone(v, 0.5f))
    }

    @Test fun tokcAllMomentsLongAndAll() = runBlocking {
        Fix.require("v037", dir.isDirectory)
        val fs = dir.listFiles()!!.filter { it.name.endsWith(".bz2") }.sortedBy { it.name }.map { f ->
            val b = f.readBytes(); val recs = V036Test.split(b); val p = L2.Parser(L2Live.keepFor(0.5f)); var off = 0
            val ends = ArrayList<Int>(); val ts = ArrayList<Long>()
            for (r in recs) { p.feed(r); off += r.size; ends += off; ts += (p.vol.cuts.values.maxOfOrNull { it.t1 } ?: 0L) }
            V0362Replay.F(f.name, V0362Replay.ms(f.name.removePrefix("TOKC_").removeSuffix(".bz2")), b, ends, ts)
        }
        suspend fun at(mode: Int, moment: Int): Int {
            var now = V0362Replay.at("20:05:00"); val end = V0362Replay.at("20:42:30")
            fun size(f: V0362Replay.F): Int { var n = 24; for (j in f.recEnd.indices) if (f.recT[j] + 20_000L <= now) n = f.recEnd[j]; return n }
            fun listed() = fs.filter { it.start + 24_000L <= now }
            val text: suspend (String) -> String = { _ -> now += 300; listed().joinToString("\n") { "${size(it)} ${it.name}" } }
            val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
                val f = fs.first { it.name == u.substringAfterLast('/') }; if (f !in listed()) throw HttpError(404)
                val sz = size(f); now += 400
                if (a >= sz) ByteArray(0) to a else f.bytes.copyOfRange(a.toInt(), minOf(sz.toLong(), b + 1).toInt()) to sz.toLong()
            }
            val lv = L2Live("TOKC", 0.5f, { throw HttpError(404) }, text, range, clock = { now })
            var n = 0; var lastCur = -1; var lastSpan = 0L; var first = true
            while (now < end) {
                lv.step()
                val pick = Logic.pickLoop(lv.frames(moment), mode, moment, true, 10, Logic.Loop.STEP_MS)
                val span = Logic.Loop.backfillSpan(10, pick.step); lv.loopSpanMs = span + pick.step
                if (lv.cur?.num != lastCur || first || span > lastSpan) {
                    lv.backfill(9, spanMs = span); first = false; lastCur = lv.cur?.num ?: -1; lastSpan = span
                }
                n = Logic.pickLoop(lv.frames(moment), mode, moment, true, 10, Logic.Loop.STEP_MS).frames.size
                now += RadarVm.L2_MS
            }
            return n
        }
        assertTrue(at(Logic.TDWR_SCANS_LONG, L2.REF) >= 8)
        assertTrue(at(Logic.TDWR_SCANS_ALL, L2.REF) >= 9)
        assertTrue(at(Logic.TDWR_SCANS_LONG, L2.VEL) >= 8)
        assertTrue(at(Logic.TDWR_SCANS_LONG, L2.SW) >= 8)
        assertEquals(L2.VEL, L2.momentOf(L2.P_SRV))
    }

    @Test fun ktlxChunksReplayFillsLoop() = runBlocking {
        val d = File(ktlx, "chunks_KTLX_40")
        val volFile = File(ktlx, "KTLX20261102_111314_V06")
        Fix.require("KTLX chunks 40 + archive", d.isDirectory && volFile.isFile)
        val ch = d.listFiles()!!.sortedBy { it.name }.map { it.readBytes() }
        Fix.require("chunk files", ch.isNotEmpty())
        // Real chunks must concatenate to the archive file
        assertArrayEquals(volFile.readBytes(), ch.reduce { a, b -> a + b })
        val fb = V036Test.FakeBuckets("KTLX")
        fb.vols[40] = "20261102_111314" to ch
        fb.archive[fb.archiveKey("20261102_111314")] = volFile.readBytes()
        var now = java.time.LocalDateTime.parse("20261102_111700",
            java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
            .toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        fb.avail[40] = ch.size
        lv.step()
        assertEquals("chunks", lv.mode)
        assertEquals(40, lv.cur!!.num)
        lv.backfill(3, spanMs = 3 * 270_000L)
        for (i in 0 until 3) { lv.step(); now += RadarVm.L2_MS }
        val frames = lv.frames(L2.REF)
        assertTrue("KTLX chunks replay produced no REF frames", frames.isNotEmpty())
        val pick = Logic.pickLoop(frames, Logic.TDWR_SCANS_LONG, L2.REF, false, 8, Logic.Loop.STEP_MS)
        assertTrue("KTLX loop empty after chunk replay", pick.frames.isNotEmpty())
    }

    @Test fun readinessConstantAndHidden() {
        assertEquals(3_000L, RadarMap.COMP_READY_MS)
        assertEquals(0.001f, Logic.COMP_HIDDEN, 0f)
    }
}
