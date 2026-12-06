package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

/** 0.7.14: weak-link loop cap (item 8), saved loop (item 1), detail volumes read to the end of the tilt only (item 3). */
class V0714Test {
    @get:Rule val tmp = TemporaryFolder()
    @After fun reset() { LoopSnap.resetForTests() }

    @Test fun versionIs0714AndFastStartOff() {
        assertTrue(BuildConfig.VERSION_CODE >= 44)   // 0.7.15: was assertEquals(44, …) + assertEquals("0.7.14", VERSION_NAME)
        assertEquals(Int.MAX_VALUE, RadarVm().fastStartMinFrames)
    }

    // ---------- item 8
    @Test fun weakEstimateAloneNoLongerCapsTheLoop() {
        val auto = LightData.Mode.AUTO
        val weak = LightData.decide(auto, LightData.Net(false, false, 900))
        assertTrue("still light data (30 s poll etc.)", weak.active && weak.weak)
        assertEquals("weak alone: all 21", 21, LightData.loopFor(21, weak))
        assertEquals(21, LoopLen.forData(21, weak))
        assertEquals("Data Saver still caps", 6, LightData.loopFor(21, LightData.decide(auto, LightData.Net(false, true, 900))))
        assertEquals("Always still caps", 6, LightData.loopFor(21, LightData.decide(LightData.Mode.ON, null)))
        assertNull("no note when not shortened", LightData.capNote(weak, 21, 21))
        assertEquals("Light data (Data Saver is on): loading 6 of 21 frames",
            LightData.capNote(LightData.decide(auto, LightData.Net(false, true, 9_000)), 6, 21))
    }
    @Test fun chipSaysSixOfTwentyOneWhenCapped() {
        assertEquals("6/21f ▾", frameCountBarBtn(6, {}, asked = 21) {}.text)
        assertTrue(frameCountBarBtn(6, {}, asked = 21) {}.desc!!.contains("6 of 21"))
        assertEquals("not capped: as 0.7.13", "21f ▾", frameCountBarBtn(21, {}, asked = 21) {}.text)
        assertEquals("loading, not capped: as 0.7.13", "4f ▾", frameCountBarBtn(21, {}, loaded = 4, asked = 21) {}.text)
        assertEquals("TDWR 30 asked = 25: not 'capped'", "25f ▾", frameCountBarBtn(25, {}, tdwr = true, asked = 30) {}.text)
    }

    // ---------- item 1
    private fun img(seed: Int): LiteImage { val px = IntArray(64 * 64) { if ((it + seed) % 7 == 0) 0xFF33CC33.toInt() else 0 }; return LiteImage.encode(px, 64, 64) }
    private val now = 1_796_275_740_000L
    private fun snap(key: String = LoopSnap.key("KTLX", L2.REF, 0.5f), sig: String = "sigA", scans: List<Long> = (20 downTo 0).map { now - 60_000L - it * 270_000L }) =
        LoopSnap.Snap(key, sig, 35.333, -97.278, now, scans.mapIndexed { i, s -> LoopSnap.Frame(s, 0.48f, 0.5f, 1, 26.5f, 212, 460.0, img(i)) })
    @Test fun savedLoopRoundTripsExactly() {
        val d = tmp.newFolder(); val s = snap()
        assertTrue(LoopSnap.write(d, s))
        val r = LoopSnap.read(d, s.key, "sigA", now, 2 * 3_600_000L)!!
        assertEquals(s.frames.map { it.scan }, r.frames.map { it.scan })
        for (i in s.frames.indices) assertArrayEquals(s.frames[i].img.decodeInto(IntArray(4096)), r.frames[i].img.decodeInto(IntArray(4096)))
        assertEquals(0.5f, r.frames[0].cmdEl); assertEquals(212, r.frames[0].vcp)
        assertFalse("no temp file left", d.listFiles()!!.any { it.name.endsWith(".tmp") })
    }
    @Test fun staleFramesAreDroppedNeverShown() {
        val d = tmp.newFolder(); val s = snap(); LoopSnap.write(d, s)
        val r = LoopSnap.read(d, s.key, "sigA", now, 30 * 60_000L)!!
        assertTrue("only the last 30 min: ${r.frames.size}", r.frames.all { it.scan >= now - 30 * 60_000L } && r.frames.size in 6..7)
        assertNull("a day later nothing is left", LoopSnap.read(d, s.key, "sigA", now + 86_400_000L, 2 * 3_600_000L))
    }
    @Test fun damagedOrOtherVersionFileIsIgnoredAndDeleted() {
        val d = tmp.newFolder(); val s = snap(); LoopSnap.write(d, s)
        val f = File(d, "${s.key}.snap")
        RandomAccessFile(f, "rw").use { it.seek(f.length() / 2); val b = it.read(); it.seek(f.length() / 2); it.write(b xor 0x55) }
        assertNull("flipped byte", LoopSnap.read(d, s.key, "sigA", now, 7_200_000L)); assertFalse("deleted", f.exists())
        LoopSnap.write(d, s); RandomAccessFile(f, "rw").use { it.setLength(f.length() - 100) }
        assertNull("truncated", LoopSnap.read(d, s.key, "sigA", now, 7_200_000L)); assertFalse(f.exists())
        LoopSnap.write(d, s); LoopSnap.versionCode = BuildConfig.VERSION_CODE + 1   // 0.7.15: was = 45
        assertNull("another app version", LoopSnap.read(d, s.key, "sigA", now, 7_200_000L))
        LoopSnap.init(d); assertFalse("init clears files of another version", f.exists())
    }
    @Test fun otherSiteProductOrSettingsNeverGetThisLoop() {
        val d = tmp.newFolder(); val s = snap(); LoopSnap.write(d, s)
        assertNull("other site", LoopSnap.read(d, LoopSnap.key("KINX", L2.REF, 0.5f), "sigA", now, 7_200_000L))
        assertNull("other product", LoopSnap.read(d, LoopSnap.key("KTLX", L2.VEL, 0.5f), "sigA", now, 7_200_000L))
        assertNull("other tilt", LoopSnap.read(d, LoopSnap.key("KTLX", L2.REF, 0.9f), "sigA", now, 7_200_000L))
        assertNull("other render settings", LoopSnap.read(d, s.key, "sigB", now, 7_200_000L))
        assertNotNull(LoopSnap.read(d, s.key, "sigA", now, 7_200_000L))
    }
    @Test fun mergeKeepsLiveFramesAndFillsOlderOnly() {
        val saved = (20 downTo 0).map { now - 60_000L - it * 270_000L }
        val live = listOf(saved[19] + 5_000L, saved[20] + 270_000L)   // same scan as saved[19] (5 s apart) + a newer one
        val m = LoopSnap.merge(saved, live, 21) { it }
        assertEquals(21, m.size); assertEquals(m.sorted(), m)
        assertTrue("both live frames kept", m.containsAll(live))
        assertFalse("no saved frame within 60 s of a live one", m.any { it == saved[19] || it == saved[20] })
        assertEquals("live loop alone once no saved frames", live, LoopSnap.merge(emptyList(), live, 21) { it })
    }

    // ---------- item 3 (real KTLX volume head, 3 MB of 9.1 MB, 2026-12-03 17:44:52Z)
    private val vol = File("src/test/resources/l2/KTLX20261203_174452_V06.head3m").readBytes()
    private val key = "2026/12/03/KTLX/KTLX20261203_174452_V06"
    private fun feed(): Pair<L2Live, MutableList<Pair<Long, Long>>> {
        val asked = ArrayList<Pair<Long, Long>>()
        val t0 = L2Live.startMs(key)!!
        val lv = L2Live("KTLX", 0.5f, { throw java.io.IOException("no fetch") },
            { u -> if (u.contains("list-type=2")) "<ListBucketResult><Key>$key</Key></ListBucketResult>" else throw java.io.IOException("no list") },
            { _, a, b -> asked += a to b; val e = minOf(b + 1, vol.size.toLong()); vol.copyOfRange(a.toInt(), e.toInt()) to 9_112_017L },
            clock = { t0 + 10 * 60_000L })
        return lv to asked
    }
    @Test fun detailVolumeStopsAtTheEndOfItsTiltSameSweep() = runBlocking {
        val (lv, asked) = feed()
        lv.backfill(1, spanMs = 0L, detailVols = 10)
        val h = lv.hist.values.single()
        val got = L2.sweepsNear(h.parser.vol, 0.5f, L2.REF).first()
        val full = L2.Parser(L2Live.keepFor(0.5f), keepMom = { it == L2.REF || it == L2.RHO }).also { it.feed(vol) }.vol
        val ref = L2.sweepsNear(full, 0.5f, L2.REF).first()
        assertEquals(ref.elNum, got.elNum); assertEquals(ref.radials.size, got.radials.size)
        for (i in ref.radials.indices) { val a = ref.radials[i].moms[L2.REF]!!; val b = got.radials[i].moms[L2.REF]!!
            assertEquals(a.ng, b.ng); for (g in 0 until a.ng) if (a.raw(g) != b.raw(g)) fail("radial $i gate $g differs") }
        assertTrue("0.5° REF + VEL group read: ${lv.archiveBytes} B, requests $asked", lv.archiveBytes in 1_507_012L..2_000_000L)
        val before = lv.archiveBytes
        lv.backfill(1, spanMs = 0L, detailVols = 10)
        assertEquals("next poll fetches nothing more for it", before, lv.archiveBytes)
    }
    /** item 3: the stop rule itself on the real volume: done right at the end of the 0.5° CD cut (byte 1,507,012), not
     *  after only the CS cut (1,099,460), and without waiting for the 0.9° cut to start (the 0.7.13 rule). */
    @Test fun firstGroupDoneAtTheEndOfTheTiltGroup() {
        fun parsed(n: Int) = L2.Parser(L2Live.keepFor(0.5f), keepMom = { it == L2.REF || it == L2.RHO }).also { it.feed(vol.copyOfRange(0, n)) }.vol
        assertEquals(false, L2Live.firstGroupDone(parsed(1_099_460), 0.5f))
        val v = parsed(1_507_012)
        assertEquals(true, L2Live.firstGroupDone(v, 0.5f))
        assertTrue("0.9° not started yet there", v.cuts.values.none { kotlin.math.abs(it.el - 0.5f) >= 0.25f })
    }
}
