package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** 0.8.4-beta hotfix: KAMA field bug (Dec 4 2026, 0.8.3): the real-time chunk bucket held a stopped feed plus leftover
 *  folders from Dec 2-3; the circular order picked folder 583 (Dec 3 14:43 UTC) and the app showed a day-old loop. */
class V084bTest {
    private fun ms(s: String) = java.time.LocalDateTime.parse(s, java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
    private fun bucket(start: String) = V036Test.FakeBuckets("KAMA").apply { vols[583] = start to listOf(ByteArray(64)); avail[583] = 1 }

    @Test fun aStaleChunkFeedFallsBackToTheArchiveAtStart() {
        val fb = bucket("20261203_144305"); val now = ms("20261205_050000")
        val lv = L2Live("KAMA", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        runCatching { runBlocking { lv.step() } }   // the archive here is empty, so the archive step throws after the switch
        assertEquals("archive", lv.mode)
        assertTrue(lv.log.view(50).toString(), lv.log.view(50).toString().contains("stale"))
        assertTrue("no chunk of the day-old folder was fetched", fb.chunkVolsFetched.isEmpty())
    }
    @Test fun aLiveChunkFeedStaysOnChunks() {
        val now = ms("20261205_050000"); val fb = bucket("20261205_045600")
        val lv = L2Live("KAMA", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        runCatching { runBlocking { lv.step() } }
        assertEquals("chunks", lv.mode)
    }
    @Test fun chunkKeyTimes() {
        assertEquals(ms("20261203_144305"), L2Live.chunkKeyMs("KAMA/583/20261203-144305-001-S"))
        assertNull(L2Live.chunkKeyMs("KAMA/583/garbage"))
        assertTrue("unknown time counts as live", L2Live.chunkKeyLive("x", 0L))
        assertFalse(L2Live.chunkKeyLive("KAMA/583/20261203-144305-001-S", ms("20261205_050000")))
        assertTrue(L2Live.chunkKeyLive("KAMA/9/20261205-043100-001-S", ms("20261205_050000")))   // 29 min
    }
    @Test fun aRadarFrameOlderThan30MinGetsALoudNote() {
        val now = ms("20261205_050000")
        assertNull(Logic.staleRadarNote(now - 30 * 60_000L, now)); assertNull(Logic.staleRadarNote(null, now))
        assertEquals("Radar data is 31 min old", Logic.staleRadarNote(now - 31 * 60_000L, now))
        assertEquals("Radar data is 20 h old", Logic.staleRadarNote(ms("20261204_083800"), now))
    }
}
