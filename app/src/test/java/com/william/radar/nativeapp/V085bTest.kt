package com.william.radar.nativeapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** 0.8.5: results of the old site never reach the new site's loop (rules the RadarVm publish / merge / save use), and
 *  finished TDWR tgftp files are served from the disk cache. */
class V085bTest {
    private data class F(val icao: String, val scan: Long)
    private val L = Logic.Loop

    @Test fun switchTokcToKtlxMidBackfillDropsLateTokcFrames() {
        // a TOKC pass started at generation 3; the user switched to KTLX (generation 4) before it finished
        assertTrue(L.staleSite(3, 4, "TOKC", "KTLX"))
        val published = L.forSite(listOf(F("KTLX", 1), F("TOKC", 2), F("TOKC", 3), F("KTLX", 4)), "KTLX") { it.icao }
        assertEquals(listOf(F("KTLX", 1), F("KTLX", 4)), published)
        assertFalse("its own site and generation is fine", L.staleSite(4, 4, "KTLX", "KTLX"))
    }
    @Test fun switchKtlxToTokcDropsLateKtlxFrames() {
        assertTrue(L.staleSite(7, 8, "KTLX", "TOKC"))
        assertTrue("same generation but another site's frames", L.staleSite(8, 8, "KTLX", "TOKC"))
        assertEquals(listOf(F("TOKC", 5)), L.forSite(listOf(F("KTLX", 4), F("TOKC", 5)), "TOKC") { it.icao })
    }
    @Test fun aSwitchDuringTheSavedLoopRestoreDiscardsTheOldSitesSnapshot() {
        // loadSnap read KTLX's file at generation 10; the user moved to TOKC meanwhile (generation 11)
        assertTrue(L.staleSite(10, 11, "KTLX", "TOKC"))
        // the saved frames are checked by site again when merged with the live ones
        val snap = listOf(F("KTLX", 1), F("KTLX", 2)); assertTrue(L.forSite(snap, "TOKC") { it.icao }.isEmpty())
    }
    @Test fun rapidRepeatedSwitchesOnlyTheLastSiteAndGenerationSurvive() {
        val sites = listOf("TOKC", "KTLX", "TOKC", "KTLX", "KFDR", "TOKC", "KTLX")
        var gen = 0; val started = ArrayList<Pair<Int, String>>()
        for (s in sites) { gen++; started += gen to s }
        val survivors = started.filter { (g, s) -> !L.staleSite(g, gen, s, sites.last()) }
        assertEquals(listOf(7 to "KTLX"), survivors)
    }

    @Test fun finishedTdwrFilesComeFromTheDiskCacheButGrowingOnesDoNot() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("v085").toFile()
        val now = java.time.Instant.parse("2026-12-05T22:40:00Z").toEpochMilli()
        val dc = DiskCache(dir, 50_000_000L, 4 * 3_600_000L) { now }
        var net = 0; val data = ByteArray(5000) { it.toByte() }
        val cr = CachedRange(dc, Dispatchers.IO) { _, a, b -> net++; data.copyOfRange(a.toInt(), minOf(b + 1, data.size.toLong()).toInt()) to data.size.toLong() }
        cr.clock = { now }
        val old = L2Live.TGFTP + "TOKC/TOKC_20261205_220157.bz2"      // started 38 min ago: final
        cr.range(old, 0, 1_499_999); cr.range(old, 0, 1_499_999)
        assertEquals("second read of a finished file is from disk", 1, net)
        val fresh = L2Live.TGFTP + "TOKC/TOKC_20261205_223157.bz2"    // started 9 min ago: may still be growing
        cr.range(fresh, 0, 1_499_999); cr.range(fresh, 0, 1_499_999)
        assertEquals("a file that may still grow always goes to the network", 3, net)
        assertEquals(1L, cr.hits.get())
        dir.deleteRecursively(); Unit
    }
}
