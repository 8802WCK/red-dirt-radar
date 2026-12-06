package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 0.7.4-r1: Claude's 0.7.4 review (CLAUDE-REVIEW-074.md), the pure parts: fix A (dates past 12 h), B (TDWR cap and
 *  help line), D (disk cache sized to the loop), and the nits that are plain logic. The view-model parts (B on a real
 *  TOKC feed, C, D wiring, the stored-fix guard) are in V074r1VmTest; T1/T2 in V074HeapProofTest; the UI in
 *  V074AndroidTest / V073AndroidTest. */
class V074r1Test {
    private val ct = java.time.ZoneId.of("America/Chicago")
    private fun ctMs(y: Int, mo: Int, d: Int, h: Int, mi: Int) = java.time.ZonedDateTime.of(y, mo, d, h, mi, 0, 0, ct).toInstant().toEpochMilli()

    // ---------------------------------------------------------------- A
    @Test fun scrubberPrintsTheDateOnceAFrameIs12HoursOld() {
        val now = ctMs(2026, 11, 23, 21, 17); val newest = ctMs(2026, 11, 23, 21, 12)
        val old = newest - 20 * 3_600_000L          // a 200-frame clear-air loop reaches ~30 h back
        val l = Logic.Loop.scrubLabel(old, newest - old, now)
        assertTrue(l, l.contains("Nov 23 1:12 AM"))
        assertTrue(l, l.endsWith("−20 h 0 min"))
        val recent = Logic.Loop.scrubLabel(newest - 45 * 60_000L, 45 * 60_000L, now)
        assertEquals(" 8:27 PM −45 min", recent)        // under 12 h: time only, as 0.7.4
        assertEquals("  newest", Logic.Loop.scrubLabel(null, 0L, now))
        // the header uses the same rule
        assertTrue(Logic.ctDay(old, now).startsWith("Nov 23 1:12 AM")); assertEquals("8:27 PM CT", Logic.ctDay(newest - 45 * 60_000L, now))
    }

    // ---------------------------------------------------------------- B
    @Test fun tdwrLoopsAreCappedAndTheHelpLineSaysSo() {
        assertEquals(25, LoopLen.TDWR_MAX)
        assertEquals(25, LoopLen.forSite(200, true)); assertEquals(25, LoopLen.forSite(50, true)); assertEquals(10, LoopLen.forSite(10, true))
        assertEquals(200, LoopLen.forSite(200, false))
        val h = LoopLen.help(200, 25, 120_000L, true)
        assertTrue(h, h.endsWith(" · TDWR loops stop at 25 frames")); assertTrue(h, h.contains("newest 6 frames full detail"))
        assertFalse(LoopLen.help(25, 25, 120_000L, true).contains("TDWR"))
        assertFalse(LoopLen.help(200, 200, 270_000L, false).contains("TDWR"))
        assertEquals(LoopLen.estimate(5, 270_000L), LoopLen.help(5, 5, 270_000L, false))
    }

    // ---------------------------------------------------------------- D
    @Test fun diskCacheIsSizedToTheLoop() {
        assertEquals(160_000_000L, Caches.l2BytesFor(10)); assertEquals(160_000_000L, Caches.l2BytesFor(50))
        assertEquals(180_000_000L, Caches.l2BytesFor(100)); assertEquals(360_000_000L, Caches.l2BytesFor(200))
        // the 200-frame first load (LoopLen.estimate: ~170 MB) fits
        assertTrue(Caches.l2BytesFor(200) >= (10 * LoopLen.DETAIL_MB + 190 * LoopLen.ARCHIVE_MB) * 1_000_000)
        // a resized store trims to its new bound at the next write
        val d = File(System.getProperty("java.io.tmpdir"), "r1-cache-" + System.nanoTime()); var t = 1_000L
        val c = DiskCache(d, 5_000, 3_600_000L) { t }
        for (i in 0 until 4) { c.put("k$i", ByteArray(1_000)); t += 10 }
        assertEquals(4_000L, c.bytes)
        c.maxBytes = 2_000; c.put("k9", ByteArray(1_000))
        assertTrue("trimmed to the new size: ${c.bytes}", c.bytes <= 2_000)
        assertNotNull("newest kept", c.get("k9"))
        d.deleteRecursively()
    }

    // ---------------------------------------------------------------- nits
    /** windyLines: wrapped lines are counted at the real width (word-wrap waste), not one-line width ÷ width. */
    @Test fun windyLinesCountWrappedLinesAtTheWidth() {
        val one = { t: String -> t.length * 10 }
        val worst = Windy.WORST_LINES.maxOf { it.length } * 10; val note = windyNote(true).length * 10
        assertEquals(1, windyLines(one, { 1 }, worst + note))
        assertEquals(2, windyLines(one, { 1 }, worst + note - 1))
        // 0.7.4: ceil(worst / width) = 2 lines; word wrap actually needs 3 (the 320 dp ×2.0 case) → 3 + note
        assertEquals(4, windyLines(one, { t -> if (t.length * 10 > 200) 3 else 1 }, 200))
        assertEquals(2, windyLines(one, { 1 }, worst))
    }
    @Test fun amberNoteDropsItsSeparatorOnItsOwnLine() {
        assertEquals(" · outside shooting hrs", windyNote(true)); assertEquals("outside shooting hrs", windyNote(false))
        val one = { t: String -> t.length * 10 }
        val l = "+1 h Mon 9 PM · SSE 10 G18 kt"
        assertTrue(noteSharesLine(one, { 1 }, l, (l.length + windyNote(true).length) * 10))
        assertFalse(noteSharesLine(one, { 1 }, l, (l.length + windyNote(true).length) * 10 - 1))
        assertFalse("a wrapped label never shares", noteSharesLine(one, { 2 }, l, 10_000))
    }
    @Test fun roughFixNeverReplacesAGoodStoredFix() {
        assertFalse(SunMoon.shouldStoreFix(50_000f, 12f, true))         // cell tower over GPS: kept
        assertFalse(SunMoon.shouldStoreFix(50_000f, null, true))        // over a 0.7.3 fix (accuracy unknown = usable)
        assertTrue(SunMoon.shouldStoreFix(50_000f, 80_000f, true))      // rough over rougher
        assertTrue(SunMoon.shouldStoreFix(50_000f, null, false))        // nothing stored yet
        assertTrue(SunMoon.shouldStoreFix(25_000f, 12f, true))          // the 25 km edge is usable
        assertTrue(SunMoon.shouldStoreFix(null, 12f, true)); assertTrue(SunMoon.shouldStoreFix(15f, 12f, true))
    }
    @Test fun archiveSlotCoordinatesOnlyForANewTile() {
        val a = LoopTiers.liteTile(35.333, -97.278)
        assertTrue(liteCoordsChanged(null, a))
        assertFalse(liteCoordsChanged(a, LoopTiers.liteTile(35.333, -97.278)))
        assertTrue(liteCoordsChanged(a, LoopTiers.liteTile(35.276, -97.510)))
    }
    /** The moon tab recomputes the next phase every minute; right after a phase the next one is a month out. */
    @Test fun nextPhaseRightAfterAPhaseIsTheFollowingOne() {
        val full = SunMoon.nextPhase(ctMs(2026, 11, 20, 0, 0), 180.0)
        val after = SunMoon.nextPhase(full + 60_000L, 180.0)
        assertTrue("next full after ${full}: $after", after - full > 25L * 86_400_000L)
        val before = SunMoon.nextPhase(full - 60_000L, 180.0)
        assertTrue(kotlin.math.abs(before - full) <= 60_000L)
    }

    /** pastDays: yesterday's listing is not cached until 00:30 UTC, so a volume listed late is still picked up. */
    @Test fun pastDayListingCachedOnlyAfter30Minutes() = runBlocking {
        val icao = "KTLX"; val fb = V036Test.FakeBuckets(icao)
        val t0 = java.time.Instant.parse("2026-11-22T22:00:00Z").toEpochMilli()
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(java.time.ZoneOffset.UTC)
        val starts = (0..28).map { t0 + it * 270_000L }   // 22:00 → 00:06 UTC
        for (st in starts) fb.archive[fb.archiveKey(fmt.format(java.time.Instant.ofEpochMilli(st)))] =
            Synth.file(icao, st, Synth.records(icao, Synth.nexradCuts(st)))
        val late = starts.last { it < java.time.Instant.parse("2026-11-23T00:00:00Z").toEpochMilli() }   // 23:57 UTC
        val lateKey = fb.archiveKey(fmt.format(java.time.Instant.ofEpochMilli(late)))
        var now = java.time.Instant.parse("2026-11-23T00:10:00Z").toEpochMilli()
        val lateListedFrom = java.time.Instant.parse("2026-11-23T00:15:00Z").toEpochMilli()
        fb.listingFilter = { k, _ -> k != lateKey || now >= lateListedFrom }
        val yPrefix = "2026/11/22/$icao/"; var yListings = 0
        val text: suspend (String) -> String = { u -> if (!u.startsWith(L2Live.CHUNKS) && u.contains("prefix=$yPrefix")) yListings++; fb.text(u) }
        val lv = L2Live(icao, 0.5f, fb.fetch, text, fb.range, clock = { now })
        val lateSt = fmt.format(java.time.Instant.ofEpochMilli(late))
        lv.backfill(24, spanMs = 24 * 270_000L)
        assertEquals(1, yListings); assertFalse("23:57 not listed yet at 00:10", lv.hist.containsKey(lateSt))
        now = java.time.Instant.parse("2026-11-23T00:20:00Z").toEpochMilli(); lv.backfill(24, spanMs = 24 * 270_000L)
        assertEquals("listed again at 00:20 (not cached before 00:30)", 2, yListings)
        assertTrue("the late volume is in the loop: ${lv.hist.keys}", lv.hist.containsKey(lateSt))
        now = java.time.Instant.parse("2026-11-23T00:45:00Z").toEpochMilli(); lv.backfill(24, spanMs = 24 * 270_000L)
        assertEquals(3, yListings)
        now = java.time.Instant.parse("2026-11-23T00:50:00Z").toEpochMilli(); lv.backfill(24, spanMs = 24 * 270_000L)
        assertEquals("cached after 00:30", 3, yListings)
    }
}
