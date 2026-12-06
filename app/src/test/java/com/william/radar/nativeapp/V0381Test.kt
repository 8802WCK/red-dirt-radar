package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** v0.3.8.1: CompGate lifecycle, archive↔chunks probe / N-fail fallback, 404 backoff, play dwell. */
class V0381Test {

    // ---------------- CompGate (items 1–2) ----------------
    @Test fun gateSkippedWhileLooping() {
        var st = Logic.CompGate.State(looping = true)
        st = Logic.CompGate.created(st, "new", 0L)
        assertFalse(Logic.CompGate.shouldGate(st, "new", 100L))
        val sh = Logic.CompGate.show(st, "new", 100L, setOf("old", "new"))
        assertEquals(setOf("new"), sh.full)
        assertNull(sh.state.gateId)
    }

    @Test fun gateOnlyWhenCold() {
        var st = Logic.CompGate.State(shownId = "old", looping = false)
        st = Logic.CompGate.created(st, "new", 0L)
        val cold = Logic.CompGate.show(st, "new", 100L, setOf("old", "new"))
        assertEquals("old", cold.state.gateId)
        assertEquals(setOf("new", "old"), cold.full)
        val warm = Logic.CompGate.show(st, "new", 5_000L, setOf("old", "new"))
        assertNull(warm.state.gateId)
        assertEquals(setOf("new"), warm.full)
    }

    @Test fun tickRemovesOrphans() {
        val st = Logic.CompGate.State(
            shownId = "cur", gateId = "orphan", gateUntil = 100L,
            deferred = setOf("orphan"), createdAt = mapOf("orphan" to 0L, "cur" to 0L))
        val t = Logic.CompGate.tick(st, 200L, keepIds = setOf("cur"))
        assertTrue("orphan" in t.remove)
        assertNull(t.state.gateId)
        assertFalse("orphan" in t.state.deferred)
        assertFalse("orphan" in t.state.createdAt)
    }

    @Test fun hideClearsDeferredAndGate() {
        val st = Logic.CompGate.State(
            shownId = "a", gateId = "b", deferred = setOf("b", "c"), looping = true)
        val (cleared, rem) = Logic.CompGate.hide(st)
        assertNull(cleared.shownId); assertNull(cleared.gateId)
        assertTrue(cleared.deferred.isEmpty())
        assertTrue(rem.containsAll(setOf("a", "b", "c")))
        assertTrue(cleared.looping)
    }

    @Test fun offWhileLoopingHides() {
        val st = Logic.CompGate.State(shownId = "drawn", looping = true, deferred = setOf("x"))
        val (cleared, rem) = Logic.CompGate.afterKeep(st, keepIds = emptySet(), on = false)
        assertNull(cleared.shownId); assertTrue("drawn" in rem); assertTrue("x" in rem)
    }

    @Test fun noDoubleDrawDuringLoopSteps() {
        var st = Logic.CompGate.State(looping = true)
        val keep = setOf("m0", "m5", "m10")
        var now = 0L
        for (id in keep) { st = Logic.CompGate.created(st, id, now) }
        now = 100L
        for (id in listOf("m10", "m5", "m0", "m10", "m5")) {
            val sh = Logic.CompGate.show(st, id, now, keep); st = sh.state
            assertEquals("exactly one full while looping", 1, sh.full.size)
            assertEquals(id, sh.full.single())
            now += 500L
        }
    }

    // ---------------- archive ↔ chunks (item 3) ----------------
    @Test fun threeChunkFailsFallBackToArchive() = runBlocking {
        val cuts = Synth.nexradCuts(1_700_000_000_000L, sails = false)
        val recs = Synth.records("KTLX", cuts, radials = 36, gates = 4, perRecord = 36)
        val file = Synth.file("KTLX", cuts.first().t0, recs)
        val st = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
            .withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(cuts.first().t0))
        val fb = V036Test.FakeBuckets("KTLX")
        fb.archive[fb.archiveKey(st)] = file
        fb.vols[1] = st to Synth.chunks("KTLX", cuts.first().t0, recs)
        fb.avail[1] = fb.vols[1]!!.second.size
        var now = cuts.last().t1 + 60_000L
        var gets = 0
        val fetch: suspend (String) -> ByteArray = { u ->
            if (u.startsWith(L2Live.CHUNKS)) { gets++; throw RuntimeException("chunk GET fail") }
            fb.fetch(u)
        }
        val lv = L2Live("KTLX", 0.5f, fetch, fb.text, fb.range, clock = { now })
        var sawArchive = false
        for (i in 0 until 8) {
            try { lv.step() } catch (_: Exception) {}
            if (lv.mode == "archive") { sawArchive = true; break }
            now += RadarVm.L2_MS
        }
        assertTrue("fell back to archive after consecutive chunk fails", sawArchive)
        assertTrue(gets >= 1)
        assertTrue(lv.log.lines().any { it.contains("unusable → archive") || it.contains("archive files") })
    }

    @Test fun probeFetchesChunkAndResetsArchiveSinceOnFail() = runBlocking {
        val cuts = Synth.nexradCuts(1_700_000_000_000L)
        val recs = Synth.records("KTLX", cuts, radials = 36, gates = 4, perRecord = 36)
        val file = Synth.file("KTLX", cuts.first().t0, recs)
        val st = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
            .withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(cuts.first().t0))
        val fb = V036Test.FakeBuckets("KTLX")
        fb.archive[fb.archiveKey(st)] = file
        fb.vols[1] = st to Synth.chunks("KTLX", cuts.first().t0, recs)
        fb.avail[1] = fb.vols[1]!!.second.size
        var now = cuts.last().t1 + 60_000L
        var chunkGets = 0
        val fetch: suspend (String) -> ByteArray = { u ->
            if (u.startsWith(L2Live.CHUNKS)) { chunkGets++; throw RuntimeException("probe GET boom") }
            fb.fetch(u)
        }
        val lv = L2Live("KTLX", 0.5f, fetch, fb.text, fb.range, clock = { now })
        while (lv.mode != "archive" && now < cuts.last().t1 + 120_000L) {
            try { lv.step() } catch (_: Exception) {}; now += RadarVm.L2_MS
        }
        assertEquals("archive", lv.mode)
        val before = chunkGets
        now += L2Live.ARCHIVE_PROBE_MS + 1
        try { lv.step() } catch (_: Exception) {}
        assertTrue("probe must attempt a chunk GET", chunkGets > before)
        assertEquals("archive", lv.mode)
        val mid = chunkGets
        now += RadarVm.L2_MS
        try { lv.step() } catch (_: Exception) {}
        assertEquals("no re-probe until another ARCHIVE_PROBE_MS", mid, chunkGets)
    }

    @Test fun nexradStickinessWhileHealthy() = runBlocking {
        // Stickiness: with a healthy chunks feed, mode stays "chunks" across many polls.
        // FAIL_TO_ARCHIVE only fires after N consecutive failures — transient errors don't bounce.
        // V036SimTest relies on this: flaky injects occasional failures, but consecutive runs of
        // 3 are rare, so the sim stays on chunks (archiveBytes stay near 0 for live volumes).
        val cuts = Synth.nexradCuts(1_700_000_000_000L)
        val recs = Synth.records("KTLX", cuts, radials = 36, gates = 4, perRecord = 36)
        val file = Synth.file("KTLX", cuts.first().t0, recs)
        val chunks = Synth.chunks("KTLX", cuts.first().t0, recs)
        val st = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
            .withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(cuts.first().t0))
        val fb = V036Test.FakeBuckets("KTLX")
        fb.vols[1] = st to chunks
        fb.avail[1] = chunks.size
        fb.archive[fb.archiveKey(st)] = file
        var now = cuts.last().t1 + 30_000L
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        lv.step(); assertEquals("chunks", lv.mode)
        for (i in 0 until 20) { lv.step(); now += RadarVm.L2_MS }
        assertEquals("sticky on chunks while healthy", "chunks", lv.mode)
        assertEquals(0, lv.log.lines().count { it.contains("unusable → archive") })
    }

    // ---------------- 404 backoff log prints delay used ----------------
    @Test fun empty404BackoffLogShowsDelayUsed() = runBlocking {
        val cuts = Synth.nexradCuts(1_700_000_000_000L)
        val recs = Synth.records("KTLX", cuts.take(2), radials = 36, gates = 4, perRecord = 36)
        val liveStart = cuts.first().t0 + 600_000L
        val liveCuts = Synth.nexradCuts(liveStart)
        val liveRecs = Synth.records("KTLX", liveCuts.take(2), radials = 36, gates = 4, perRecord = 36)
        val liveFile = Synth.file("KTLX", liveStart, liveRecs)
        val liveSt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
            .withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(liveStart))
        val oldSt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
            .withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(cuts.first().t0))
        val fb = V036Test.FakeBuckets("KTLX")
        fb.vols[1] = liveSt to Synth.chunks("KTLX", liveStart, liveRecs)
        fb.avail[1] = fb.vols[1]!!.second.size
        fb.archive[fb.archiveKey(liveSt)] = liveFile
        // ghost-list an older key that 404s on range
        val ghostKey = fb.archiveKey(oldSt)
        var now = liveStart + 300_000L
        val text: suspend (String) -> String = { u ->
            when {
                u.startsWith(L2Live.CHUNKS) -> fb.text(u)
                else -> "<Key>$ghostKey</Key><Key>${fb.archiveKey(liveSt)}</Key>"
            }
        }
        val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
            if (u.contains(oldSt.replace("_", "")) || u.contains(oldSt) || u.endsWith("${oldSt}_V06".replaceFirst("202", "202").let { it }) ||
                u.contains(oldSt)) throw HttpError(404)
            if (u.contains(oldSt.substring(0, 8))) throw HttpError(404)
            fb.range(u, a, b)
        }
        // simpler: any range for ghost throws
        val range2: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
            if (u.contains(ghostKey) || u.endsWith(ghostKey.substringAfterLast('/'))) throw HttpError(404)
            fb.range(u, a, b)
        }
        val lv = L2Live("KTLX", 0.5f, fb.fetch, text, range2, clock = { now })
        lv.step()
        lv.backfill(3)
        val lines = lv.log.lines().filter { it.contains("retry in") }
        assertTrue("backoff log should print delay used: ${lv.log.lines()}", lines.any { it.contains("retry in 60s") })
    }

    @Test fun playDwellUsesCurrentFrameFirst() {
        val times = listOf(0L, 60_000L, 120_000L, 180_000L)
        assertEquals(3, Logic.Loop.follow(180_000L, times))
        assertEquals(1, Logic.Loop.follow(60_000L, times))
        val ms = Logic.Loop.schedule(times, frameMs = 500L, stepMs = Logic.Loop.STEP_MS, proportional = false, dwellMs = 2_000L)
        assertEquals(4, ms.size)
        assertTrue("newest dwell ≥ dwellMs", ms.last() >= 2_000L)
    }

    @Test fun versionIs0381() {
        val g = File("build.gradle").readText()
        assertTrue(Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt() >= 20)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.3.8.1"))
    }

    @Test fun compAheadRuleGone() {
        val cv = 1_000_000L
        assertNull(Logic.compFrameFor(cv, cv + 6 * 60_000L))
        assertEquals(0, Logic.compFrameHold(cv, cv + 6 * 60_000L, listOf(0)))
    }

    @Test fun pickEvenRetryOnlyK0() {
        val times = listOf(0L, 60_000L, 120_000L, 600_000L)
        val pick = Logic.Loop.pickEven(times, 4, Logic.Loop.STEP_MS)
        assertTrue(pick.isNotEmpty())
        assertEquals(times.size - 1, pick.last()) // newest always included (sorted ascending)
    }
}
