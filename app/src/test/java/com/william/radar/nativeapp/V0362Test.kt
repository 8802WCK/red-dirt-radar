package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** v0.3.6.2: William's 6:47 PM CT video (Nov 2 2026, TOKC REF 0.5°, 9-frame loop 6:16–6:46 PM CT, frames 5/9 and 7/9
 *  "a tiny wedge near the radar" with no composite under them, red marks at 3/5/7). Regression tests on tonight's real
 *  TOKC tgftp files (V0362Replay). */
class V0362Test {
    private val R = V0362Replay()
    private fun files() = run { Fix.require("TOKC tgftp files Nov 2 2026 (l2/v0362/tgftp)", R.dir.isDirectory); R.load() }
    private fun ctm(c: Cut) = V0362Replay.ct(c.t1) + "#" + c.elNum

    /** The loop the app builds from tonight's files at 6:46:50 PM CT is William's: 9 frames, same scans, every one a
     *  full 360-radial sweep, no gap. Frames 2–8 are TDWR's 0.48° Doppler cuts (592 gates, 89 km): complete sweeps
     *  whose echoes within 89 km sit in a W–NW arc, the "wedge" when no composite is drawn under them. */
    @Test fun loopAt0646IsWilliamsFromRealFiles() {
        val s = R.run(files(), V0362Replay.Cfg(start = "18:30:00", end = "18:46:50"))
        assertEquals(listOf("18:16:26#1", "18:19:51#14", "18:23:44#6", "18:27:49#22", "18:31:50#14", "18:35:44#6", "18:39:49#22", "18:43:50#14", "18:46:25#1"),
            s.atWant.map { ctm(it) })
        for (c in s.atWant) { assertTrue(ctm(c), L2.fullSweep(c)); assertEquals(ctm(c), 360, L2.azCover(c)) }
        val f5 = s.atWant[4]
        assertEquals(592, f5.maxGates[L2.REF])
        val m = f5.radials.first().moms[L2.REF]!!; assertEquals(89.0, m.maxRange / 1000.0, 1.0)
        assertTrue(s.anomalies.toString(), s.anomalies.isEmpty())
    }

    /** Never draw a partial sweep: 6:31 PM CT (#14 of TOKC_20261103_002809) cut short mid-sweep is no frame; with one of
     *  its records lost in the middle (end-of-cut radial still there, so "complete") it is no frame either: 0.3.6.1's rule
     *  (complete && > 100 radials) took that one. With the whole file it is a frame. */
    @Test fun partialSweepIsNeverAFrame() {
        val f = files().first { it.name == "TOKC_20261103_002809.bz2" }
        val recs = V036Test.split(f.bytes)
        // record index where cut 14 starts and where it becomes complete
        val p = L2.Parser(L2Live.keepFor(0.5f)); var first = -1; var done = -1
        recs.forEachIndexed { i, r -> p.feed(r); val c = p.vol.cuts[14]; if (c != null && first < 0) first = i; if (c != null && c.complete && done < 0) done = i }
        assertTrue("cut 14 spans records $first..$done", first in 1 until done)
        fun parse(rs: List<ByteArray>) = L2.Parser(L2Live.keepFor(0.5f)).also { q -> rs.forEach { q.feed(it) } }
        fun has14(q: L2.Parser) = L2.sweepsNear(q.vol, 0.5f, L2.REF).any { it.elNum == 14 }
        // cut short (the file as tgftp served it while the sweep was being scanned)
        val short = parse(recs.subList(0, done)); val c14 = short.vol.cuts[14]!!
        assertFalse(c14.complete); assertFalse(has14(short))
        // middle records lost, end-of-cut radial present
        val n = done - first + 1; val lost = (first + n / 4) until (first + n / 2)       // about a quarter of the sweep
        assertFalse(lost.isEmpty() || done in lost)
        val holey = parse(recs.filterIndexed { i, _ -> i !in lost })
        val h14 = holey.vol.cuts[14]!!
        assertTrue("end radial seen", h14.complete)
        assertTrue("0.3.6.1 rule would have drawn it", h14.radials.size > 100)
        assertTrue("coverage ${L2.azCover(h14)}", L2.azCover(h14) < L2.MIN_AZ_COVER)
        assertFalse(has14(holey)); assertNull(L2.pickCut(holey.vol, 0.5f, L2.REF)?.takeIf { it.elNum == 14 })
        // whole file
        val whole = parse(recs); assertTrue(has14(whole)); assertEquals(360, L2.azCover(whole.vol.cuts[14]!!))
    }

    /** The file that stops being the newest keeps growing: tgftp lists the next file 9–24 s after it starts but finishes
     *  the old one ~18 s after that. 0.3.6/0.3.6.1 marked it ended at the rollover and retired it with a frozen size.
     *  Slow-delivery case (30 s radial-to-bytes latency, next name listed 5 s after it starts; tonight measured 20–24 s and
     *  9–24 s): every retired file must end up byte-complete. 0.3.6.1's rule froze TOKC_20261103_002209 at 3,355,370 of
     *  3,497,446 bytes here (its last ~140 kB, cut 23, never fetched). */
    @Test fun rolledOverFileKeepsGrowingUntilComplete() {
        val fs = files()
        val s = R.run(fs, V0362Replay.Cfg(lat = 30_000L, dirLag = 5_000L, start = "18:20:00", end = "18:50:00"))
        val lv = s.lv
        for (h in lv.hist.values) { val real = fs.first { it.name == h.key }
            assertEquals(h.key, real.bytes.size, h.data.size); assertEquals(real.bytes.size.toLong(), h.total) }
        // and the last cut of each finished volume is in (cut 23, scanned after the 0.48° cut 22)
        for (h in lv.hist.values) if (h.key >= "TOKC_20261103_001609") assertTrue(h.key, h.parser.vol.cuts[22]?.let { L2.fullSweep(it) } == true)
        val done = lv.log.last(200).filter { it.contains("complete (") }
        assertTrue("prev files finished after the rollover: $done", done.size >= 3)
    }

    /** A hole is really re-fetched. A history file held short with its size frozen (what 0.3.6.1's early rollover could
     *  leave) makes a hole at ~6:32 PM CT; 0.3.6.1's retry re-ran backfill but requested nothing (doneForTarget was true).
     *  0.3.6.2 re-opens the files around the hole and Range-extends them: the 6:31:50 PM CT frame comes back. */
    @Test fun holeRetryReallyFetches() = runBlocking {
        val fs = files()
        val s = R.run(fs, V0362Replay.Cfg(start = "18:30:00", end = "18:46:50"))
        val lv = s.lv; val h = lv.hist.values.first { it.key == "TOKC_20261103_002809.bz2" }
        val full = h.data.size
        val recs = V036Test.split(h.data); val keep = recs.first().size + recs[1].size      // metadata only: no sweep of 6:28–6:34
        h.data = h.data.copyOf(keep); h.total = keep.toLong(); h.reparse()
        val pk = s.picked().map { it.t1 }; val grid = s.gridStep
        val holes = Logic.Loop.holes(pk, grid, lv.liveOldestMs()!!)
        assertTrue("hole at 6:32: ${holes.map { V0362Replay.ct(it.first) + "–" + V0362Replay.ct(it.second) }}", holes.isNotEmpty())
        val span = Logic.Loop.backfillSpan(9, grid)
        // 0.3.6.1 behaviour: backfill without the hole fetches nothing for it
        val req0 = s.net.requests; lv.backfill(8, spanMs = span)
        assertEquals("the frozen file is not touched without the hole", keep, h.data.size)
        // 0.3.6.2: the retry re-opens the file and fetches the rest
        lv.backfill(8, spanMs = span, hole = holes.first())
        assertTrue(s.net.requests > req0); assertEquals(full, h.data.size); assertEquals(full.toLong(), h.total)
        assertTrue(lv.log.last(20).any { it.contains("loop hole: re-checking TOKC_20261103_002809") })
        val again = s.picked().map { ctm(it) }
        assertTrue(again.toString(), "18:31:50#14" in again)
        assertTrue(Logic.Loop.gaps(s.picked().map { it.t1 }, grid).isEmpty())
    }

    /** Byte ranges are appended only when they start where the held bytes end. */
    @Test fun rangeAnswerMustStartAtFrom() {
        val b = ByteArray(10) { it.toByte() }
        assertEquals(1234L, Logic.rangeBody(206, "bytes 100-109/1234", b, 100).second)
        assertArrayEquals(b, Logic.rangeBody(206, "bytes 100-109/*", b, 100).first)
        try { Logic.rangeBody(206, "bytes 0-9/1234", b, 100); fail("misaligned 206 accepted") } catch (e: java.io.IOException) { }
        try { Logic.rangeBody(206, null, b, 100); fail("206 without Content-Range accepted") } catch (e: java.io.IOException) { }
        // 200 = Range ignored, whole file: only the part from `from`
        val (tail, tot) = Logic.rangeBody(200, null, b, 4); assertEquals(10L, tot); assertArrayEquals(b.copyOfRange(4, 10), tail)
        assertEquals(0, Logic.rangeBody(200, null, b, 10).first.size)
        assertArrayEquals(b, Logic.rangeBody(200, null, b, 0).first)
    }

    /** The composite under the loop: a new composite (every 5 min) adds one layer and keeps every other layer (same id,
     *  same immutable archive URL, tiles stay loaded); 0.3.6.1's relative layers changed every URL with each refresh. */
    @Test fun compositeRefreshKeepsLoadedLayers() {
        val mins = Logic.compMinutes(40 * 60_000L)
        val v1 = V0362Replay.at("18:45:00"); val v2 = V0362Replay.at("18:50:00")
        val a = Logic.compLayers(mins, v1 / 1000, v1); val b = Logic.compLayers(mins, v2 / 1000, v2)
        assertEquals(mins.size, a.size)
        assertEquals(1, b.count { it.id !in a.map { x -> x.id } })               // one new layer
        for (l in b) a.firstOrNull { it.id == l.id }?.let { assertEquals(it.tiles, l.tiles) }   // kept layers: same URL
        assertEquals("comp_202611030030", a.first { it.minutes == 15 }.id)          // 6:30 PM CT = 00:30 UTC Nov 3
        assertTrue(a.all { "ridge::USCOMP-N0Q-" in it.tiles && "_=" !in it.tiles })
        // 0.3.6.1: every relative URL changed on the refresh
        assertTrue(mins.filter { it <= 55 }.all { Logic.compTiles(it, v1 / 1000, v1) != Logic.compTiles(it, v2 / 1000, v2) })
        // unknown valid time: relative layers, keyed by the bust
        assertTrue(Logic.compLayers(listOf(5, 0), 7L, null).all { it.id.endsWith("_7") && "_=7" in it.tiles })
        // hidden composite frames stay drawn (tiles load) but add less than half a colour level
        assertTrue(RadarMap.COMP_HIDDEN > 0f && RadarMap.COMP_HIDDEN * 255 < 0.5f)
    }

    @Test fun versionIs0362() {
        val g = File("build.gradle").readText()
        // v0.3.6.3: later 0.3.6.x builds pass too (V0363Test checks the exact version)
        val vc = Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt(); assertTrue(vc >= 13); assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.3.6.2"))
        assertTrue(g.contains("applicationId 'com.william.radar.nativeapp'"))
    }
}
