package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

/** 0.7.4-r1: the second independent 0.7.4 review (SECOND-REVIEW-074.md), the L2Live / cache / decoder items. Plain JUnit
 *  on the real KTLX Nov 2 archive files and TOKC tgftp files. The map, view-model and header items are in
 *  V074AndroidTest / V074r1VmTest. */
class V074r1SecondReviewTest {
    private fun ktlxArchive(): Pair<V036Test.FakeBuckets, Long> {
        val fs = (File(Fix.L2, "today").listFiles() ?: emptyArray()).filter { it.name.startsWith("KTLX") && it.name.endsWith("_V06") }.sortedBy { it.name }
        Fix.require("KTLX Nov 2 2026 volumes (today)", fs.size >= 12)
        val fb = V036Test.FakeBuckets("KTLX")
        for (f in fs) fb.archive[fb.archiveKey(f.name.removePrefix("KTLX").removeSuffix("_V06"))] = f.readBytes()
        return fb to L2Live.startMs(fs.last().name)!! + 10 * 60_000L
    }

    // ---------------------------------------------------------------- HIGH 2: liteOnly follows the tier
    /** Archive tier (first sweep only), compacted, restored, then the same volumes in the detail tier: they are read
     *  through the next tilt again, exactly as a detail-tier volume read fresh. 0.7.4 left restored volumes liteOnly. */
    @Test fun restoredVolumeReenteringTheDetailTierIsReadInFull() = runBlocking {
        val (fb, now) = ktlxArchive()
        val ref = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        ref.backfill(30, spanMs = 0L)                                     // every volume detail tier (0.7.3 reading)
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        lv.backfill(30, spanMs = 0L, detailVols = 0)                      // every volume archive tier
        assertTrue(lv.hist.values.all { it.liteOnly })
        val ids = lv.frames(L2.REF).map { "${it.third.t1}@${it.third.elNum}" }
        assertEquals(lv.hist.size, lv.compact(Long.MAX_VALUE, ids.toSet()))
        assertEquals(lv.hist.size, lv.restore(ids))                       // a loop made shorter / stubbed frames needed
        lv.backfill(30, spanMs = 0L, detailVols = 30)                     // now all in the detail tier
        assertTrue("liteOnly cleared", lv.hist.values.none { it.liteOnly })
        for ((k, h) in lv.hist) assertEquals("$k read like a detail volume", ref.hist.getValue(k).data.size, h.data.size)
        // and back: the tier flag follows the place on every pass
        lv.backfill(30, spanMs = 0L, detailVols = 2)
        assertEquals(lv.hist.size - 2, lv.hist.values.count { it.liteOnly })
    }

    // ---------------------------------------------------------------- HIGH 3: histBytes
    /** histBytes is what is held: a retired live file counts (0.7.4 never added it), compaction and pruning take it out
     *  (0.7.4 subtracted on compaction only, so it went negative after a retired volume was compacted). */
    @Test fun histBytesIsWhatIsHeld() = runBlocking {
        val fs = (File(Fix.L2, "today").listFiles { f -> f.name.startsWith("TOKC_") }?.sortedBy { it.name } ?: emptyList()).take(3)
        Fix.require("3 TOKC files (today)", fs.size == 3)
        val tg = V036Test.FakeTgftp(fs.associate { it.name to it.readBytes() })
        val lv = L2Live("TOKC", 0.5f, tg.fetch, tg.text, tg.range)
        tg.listed += fs[0].name; lv.step()
        tg.listed += fs[1].name; tg.listed += fs[2].name; lv.step()
        val retired = lv.hist.values.filter { it.retired }
        assertTrue("a live file retired into the loop history", retired.isNotEmpty())
        assertTrue(retired.sumOf { it.data.size } > 0)
        assertEquals("retired bytes counted", lv.hist.values.sumOf { it.data.size.toLong() }, lv.histBytes)
        val (fb, now) = ktlxArchive()
        val k = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        k.backfill(30, spanMs = 0L, detailVols = 0); assertEquals(k.hist.values.sumOf { it.data.size.toLong() }, k.histBytes)
        k.compact(Long.MAX_VALUE, emptySet()); assertEquals(0L, k.histBytes)
        k.backfill(30, spanMs = 0L, detailVols = 0); assertTrue(k.histBytes >= 0)
    }

    // ---------------------------------------------------------------- MEDIUM 4: the header note
    @Test fun cappedLoopHeaderNote() {
        assertNull(Logic.Loop.cappedNote(0, 200)); assertNull(Logic.Loop.cappedNote(200, 200))
        assertEquals("Loop shortened to 143 of 200 frames: the older frames' images would not fit this phone's memory.", Logic.Loop.cappedNote(143, 200))
        // the estimate caps a 200-frame loop on a 128 MB heap; measured archive images (≥ the LITE_EST_BYTES / 4 floor) do not
        assertTrue(LoopTiers.cap(200, 128_000_000L, LoopTiers.LITE_EST_BYTES) < 200)
        assertEquals(200, LoopTiers.cap(200, 128_000_000L, LoopTiers.LITE_EST_BYTES / 4))
    }

    // ---------------------------------------------------------------- opt 13: LiteImage scratch reuse
    @Test fun liteImageWithReusedDeflaterAndInflaterIsIdentical() {
        val d = java.util.zip.Deflater(LiteImage.LEVEL); val inf = java.util.zip.Inflater(); val idx = ByteArray(640 * 640)
        try {
            for (seed in 1..4) {
                val r = java.util.Random(seed.toLong())
                val px = IntArray(640 * 640) { i -> if ((i / 7 + seed) % 5 == 0) (0xFF000000.toInt() or (r.nextInt(12) * 0x101010)) else 0 }
                val fresh = LiteImage.encode(px, 640, 640); val pooled = LiteImage.encode(px, 640, 640, d, idx)
                assertEquals(fresh.bytes, pooled.bytes)
                assertArrayEquals(px, pooled.decodeInto(IntArray(px.size), ByteArray(px.size), inf))
                assertArrayEquals(px, fresh.decodeInto(IntArray(px.size)))
            }
            // > 255 colours: the ARGB fallback is unchanged
            val many = IntArray(64 * 64) { 0xFF000000.toInt() or it }
            assertArrayEquals(many, LiteImage.encode(many, 64, 64, d, idx).decodeInto(IntArray(many.size), null, inf))
        } finally { d.end(); inf.end() }
    }

    // ---------------------------------------------------------------- opt 14: DiskCache trims only when needed
    @Test fun diskCacheListsTheStoreOnlyWhenOverBudgetOrDue() {
        val dir = File(System.getProperty("java.io.tmpdir"), "r1-dc-" + System.nanoTime()); var now = 1_000_000L
        try {
            val c = DiskCache(dir, 100_000L, 4 * 3_600_000L) { now }
            repeat(80) { c.put("k$it", ByteArray(1000)) }                   // 80 kB: under the budget
            println("V074r1 disk cache: 80 puts under budget → ${c.trims} directory listing(s) (0.7.4: 80)")
            assertEquals("one listing (the first put learns the total)", 1, c.trims)
            repeat(40) { now += 10; c.put("m$it", ByteArray(1000)) }        // over: trimmed back to the budget
            assertTrue(c.bytes <= 100_000L); assertTrue(c.trims in 2..41)
            assertNotNull("newest kept", c.get("m39")); assertTrue("older blobs dropped", (0 until 80).count { c.get("k$it") != null } <= 60)
            // the age sweep still runs from put (at most every quarter of maxAge / an hour)
            val t0 = c.trims; now += 4 * 3_600_000L + 1; c.put("new", ByteArray(10))
            assertEquals(t0 + 1, c.trims); assertNull("aged out", c.get("m39")); assertNotNull(c.get("new"))
            // shrinking the store trims at the next write (Caches.sizeL2)
            repeat(50) { c.put("z$it", ByteArray(1000)) }; c.maxBytes = 20_000L; c.put("last", ByteArray(1000))
            assertTrue(c.bytes <= 20_000L)
        } finally { dir.deleteRecursively() }
    }

    // ---------------------------------------------------------------- opt 16: decoder
    @Test fun blockTagsMatchedOnBytes() {
        fun tag(s: String): String? { val b = ByteBuffer.wrap(ByteArray(8)); s.forEachIndexed { i, ch -> b.put(i, ch.code.toByte()) }; return L2.blockTag(b, 0) }
        assertEquals("REF", tag("REF")); assertEquals("VEL", tag("VEL")); assertEquals("ZDR", tag("ZDR")); assertEquals("RHO", tag("RHO"))
        assertEquals("SW", tag("SW ")); assertEquals("SW", tag("SW\u0000")); assertEquals("VOL", tag("VOL")); assertEquals("RAD", tag("RAD"))
        assertNull(tag("ELV")); assertNull(tag("PHI")); assertNull(tag("CFP")); assertNull(tag("SWX")); assertNull(tag("ref"))
    }
    @Test fun decodePoolIsBestFit() {
        repeat(DecodePool.MAX + 1) { DecodePool.take(0) }                    // empty the pool
        val a = ByteArray(1000); val b = ByteArray(3000); val c = ByteArray(2000)
        DecodePool.give(a); DecodePool.give(b); DecodePool.give(c)
        assertSame("smallest that fits", c, DecodePool.take(1500))
        DecodePool.give(c); val d = ByteArray(2500); DecodePool.give(d)       // full: the smallest (a) is replaced
        assertSame(c, DecodePool.take(1500)); assertSame(d, DecodePool.take(2100)); assertSame(b, DecodePool.take(2600))
        repeat(DecodePool.MAX + 1) { DecodePool.take(0) }
    }
}
