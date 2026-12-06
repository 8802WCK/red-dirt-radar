package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 0.7.0 beta r2: Claude's review of r1 (#1/#2 an unknown network is not a reading for the light-data tracker; #3 a
 *  saved hour whose gust was refused opens with "gust n/a" when the budget refuses even the inventory). #4 (3D drag)
 *  is in V070r1AndroidTest.threeDDragIsConflatedAndTheDrawerNeverSticks. */
class V070r2Test {
    private val auto = LightData.Mode.AUTO
    private fun weak() = LightData.Net(true, false, 900)

    @Test fun launchNullThenWeakAppliesAtOnce() {
        var now = 0L; val t = LightData.Tracker { now }
        val first = t.decide(auto, null)
        assertFalse("before NetWatch reports: off", first.active); assertEquals("network unknown", first.reason)
        assertNull("no hold started by an unknown network", t.pendingUntil())
        now = 300   // the real (weak) network arrives 0.3 s later
        val d = t.decide(auto, weak())
        assertTrue("weak link at launch: light data on at once", d.active && d.capLoop); assertNull(t.pendingUntil())
        assertEquals("0.7.14: a weak estimate alone no longer cuts the loop to 6", 30, LightData.loopFor(30, d))
    }

    @Test fun weakNullWeakStaysCappedThroughout() {
        var now = 0L; val t = LightData.Tracker { now }
        assertTrue(t.decide(auto, weak()).capLoop)
        for (s in 10..600 step 10) { now = s * 1_000L; assertTrue("weak at ${s}s", t.decide(auto, weak()).capLoop) }
        // a 5-second signal drop at 600 s (Claude's simulation), then the weak link again
        for (s in 601..605) { now = s * 1_000L; val d = t.decide(auto, null); assertTrue("drop at ${s}s keeps the cap", d.active && d.capLoop); assertNull(t.pendingUntil()) }
        for (s in 606..800 step 2) { now = s * 1_000L; assertTrue("back at ${s}s: still capped", t.decide(auto, weak()).capLoop); assertNull(t.pendingUntil()) }
        // a drop does not reset the hold: strong right after a real change is still held from that change
        val t2 = LightData.Tracker { now }; t2.decide(auto, LightData.Net(true, false, 5_000))
        now += 10_000; t2.decide(auto, null); now += 10_000
        assertFalse("weak 20 s after start, through a drop: held as before", t2.decide(auto, weak()).capLoop); assertNotNull(t2.pendingUntil())
        // a mode change with no network known still applies at once, and Auto with none known falls back to "unknown"
        assertTrue(t2.decide(LightData.Mode.ON, null).capLoop)
        assertEquals("network unknown", t2.decide(auto, null).reason)
    }

    @Test fun savedHourWithRefusedGustOpensWhenTheBudgetRefusesTheInventory() = runBlocking {
        val run = V070Fakes.RUN; val now = run + 70 * 60_000L; val src = V070r1Test.GappedHrrr(run)
        val dir = Files.createTempDirectory("v070r2").toFile().also { it.deleteOnExit() }
        val store = DiskCache(dir, Caches.WINDY_MAX_BYTES, Caches.WINDY_MAX_AGE_MS) { now }
        // wind + field fit, the gust does not; afterwards less than the 64 KB inventory estimate is left
        val cap = src.idx.length + src.size("TMP") + src.size("UGRD") + src.size("VGRD") + 1_000
        val budget = NetBudget(clock = { now }, bytesCap = { cap }) { true }
        val o = WindyLoader(src, budget, store = store) { now }.load(Windy.Field.TEMP, 35.47, -97.52)
        assertNull(o.gust)
        assertTrue("under 64 KB left", cap - budget.bytesLastHour() < IdxFetcher.IDX_EST)
        src.ranges.clear(); val used = budget.bytesLastHour()
        // sliding back to that hour (a fresh loader: nothing in memory): shown from disk, gust n/a, nothing downloaded
        val back = WindyLoader(src, budget, store = store) { now }.load(Windy.Field.TEMP, 35.47, -97.52)
        assertNull("gust n/a", back.gust); assertNotNull(back.image); assertEquals(emptyList<GribIdx.Want>(), back.missing)
        assertTrue(back.windText(35.47, -97.52)!!.endsWith("gust n/a"))
        assertEquals("no download", used, budget.bytesLastHour()); assertTrue(src.ranges.isEmpty())
        // a missing REQUIRED message is still an error when refused
        try { WindyLoader(src, budget, store = DiskCache(Files.createTempDirectory("v070r2b").toFile(), Caches.WINDY_MAX_BYTES, Caches.WINDY_MAX_AGE_MS) { now }) { now }
            .load(Windy.Field.TEMP, 35.47, -97.52); fail("wind not held: refusal must surface") } catch (e: NetBudget.Denied) { }
    }
}
