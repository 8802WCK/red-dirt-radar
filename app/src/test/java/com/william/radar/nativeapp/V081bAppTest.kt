package com.william.radar.nativeapp

import android.graphics.BitmapFactory
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

/** 0.8.1-beta: fixes from Claude r1 + Gemini r1 of 0.8.0 (Android: widget, alerts, Settings). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V081bAppTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val now = Instant.parse("2026-12-04T22:00:00Z").toEpochMilli()   // 4:00 PM CT
    private fun saved(kind: String, text: String, head: String = "", eta: Long = 0L, at: Long = now) = RadarWidget.Companion.Saved(kind, text, head, eta, at)

    // ---------- widget timer (Claude H3, Gemini H4 / M2)
    @Test fun h3_theWidgetTimerIsWordedAtDrawTimeShortWithStalenessFirst() {
        val eta = saved("ETA", "long app line", "Heavy rain at Home (Yukon)", now + 12 * 60_000L, now)
        // 0.8.2: the computed time always comes first; clock-time ETAs only ("in ~N min" is gone from the widget)
        assertEquals("4:00 PM CT: Heavy rain at Home (Yukon) ~4:12 PM CT (rough)", RadarWidget.timerLine(eta, now))
        assertEquals("drawn 11 min later: the same clock-time ETA, not due, not old",
            "4:00 PM CT: Heavy rain at Home (Yukon) ~4:12 PM CT (rough)", RadarWidget.timerLine(eta, now + 11 * 60_000L))
        // 0.8.3: before "4:00 PM CT (old): … ~4:12 PM CT (rough)" at +20 min; now the ETA has passed ("was due", Claude r3 S1) and "(old)" needs more than 20 min (r3 M2)
        assertEquals("drawn 21 min later: stamp first, (old), a passed ETA is worded was due",
            "4:00 PM CT (old): Heavy rain at Home (Yukon) was due ~4:12 PM CT (rough)", RadarWidget.timerLine(eta, now + 21 * 60_000L))
        assertFalse(RadarWidget.timerLine(eta, now).contains("in ~"))
        val other = RadarWidget.timerLine(saved("NONE", "No tracked storms near OKC"), now + 26 * 3_600_000L)
        assertTrue("another day carries its date (and its age instead of \"(old)\")", other.startsWith("Dec 4 4:00 PM CT (") && "(old)" !in other)
        assertEquals("4 min old: no (old)", "4:00 PM CT: No tracked storms near OKC", RadarWidget.timerLine(saved("NONE", "No tracked storms near OKC"), now + 4 * 60_000L))
        assertEquals("Storm timer: turn on storm tracks", RadarWidget.timerLine(null, now))
        assertEquals("ETA within 2 min of when it was computed: now", "4:00 PM CT: Heavy rain at Home (Yukon) now (rough)", RadarWidget.timerLine(saved("ETA", "x", "Heavy rain at Home (Yukon)", now + 2 * 60_000L, now), now))
        assertEquals("a tracked window is worded as a clock time", "4:00 PM CT: No tracked storm headed for OKC through ~4:45 PM CT",
            RadarWidget.timerLine(saved("NONE", "No tracked storm headed for OKC in the next ~45 min", "No tracked storm headed for OKC", now + 45 * 60_000L), now))
    }
    @Test fun h3_freshTrackDataReStampsAnUnchangedLine() {
        Prefs.get(ctx).edit().clear().commit()
        val v = StormTimer.Verdict(StormTimer.Kind.NONE, "No tracked storms near OKC")
        assertTrue(RadarWidget.saveTimer(ctx, v, 1000L, now))
        assertFalse("same words, same volume, fresh: no write", RadarWidget.saveTimer(ctx, v, 1000L, now + 60_000L))
        assertTrue("same words, NEW volume, still fresh: re-stamped", RadarWidget.saveTimer(ctx, v, 2000L, now + 2 * 60_000L))
        assertEquals(now + 2 * 60_000L, RadarWidget.loadTimer(ctx)!!.at)
    }
    @Test fun noStartupFlicker() {
        assertFalse("storms wanted, not configured yet: no write", RadarWidget.shouldSave(null, true))   // 0.8.2: 2 args (0.8.1: + hasPlace)
        assertTrue("storm tracks off: write the hint", RadarWidget.shouldSave(null, false))
    }

    // ---------- widget thumbnail (Claude M7 / Low, Gemini H5 / O1 / O3)
    @Test fun m7_theThumbnailIsWrittenWhereTheWidgetReadsIt() {
        assertEquals("the app (Caches.init) gives the widget the cache folder", ctx.cacheDir, RadarWidget.dir)
        RadarWidget.thumbFile(ctx.cacheDir).delete()
        assertTrue(RadarWidget.saveThumb(LiteImage.encode(IntArray(64 * 64) { 0xFF33CC33.toInt() }, 64, 64)))
        assertNotNull("the widget finds it", RadarWidget.loadThumb(ctx))
    }
    @Test fun aFailedThumbnailLeavesNoTmp() {
        val out = File(ctx.cacheDir, "no-such-dir/t.png")
        assertFalse(RadarWidget.writeThumb(LiteImage.encode(IntArray(16) { -1 }, 4, 4), out))
        val ok = File(ctx.cacheDir, "t2.png"); val tmp = File(ok.path + ".tmp")
        assertTrue(RadarWidget.writeThumb(LiteImage.encode(IntArray(16) { -1 }, 4, 4), ok)); assertFalse(tmp.exists())
        // the .tmp is written, then the rename fails (target is a non-empty folder): the .tmp must go
        val busy = File(ctx.cacheDir, "busy.png").apply { mkdirs() }; File(busy, "x").writeText("x"); val bt = File(busy.path + ".tmp")
        assertFalse(RadarWidget.writeThumb(LiteImage.encode(IntArray(16) { -1 }, 4, 4), busy)); assertFalse("no .tmp left after a failed rename", bt.exists())
    }
    @Test fun thumbnailDotsAndRing() {
        assertEquals(160f to 160f, RadarWidget.thumbXY(35.33, -97.28, 35.33, -97.28, 320, 320))
        val (x, y) = RadarWidget.thumbXY(35.33, -97.28 + 50 / (111.32 * Math.cos(Math.toRadians(35.33))), 35.33, -97.28, 320, 320)!!
        assertEquals("50 km east: 50/100 of the half width right", 160f + 160f * 50 / 100, x, 1.5f); assertEquals(160f, y, 1.5f)
        assertNull("off the image", RadarWidget.thumbXY(45.0, -97.28, 35.33, -97.28, 320, 320))
        val (_, yn) = RadarWidget.thumbXY(35.33 + 50 / 111.32, -97.28, 35.33, -97.28, 320, 320)!!
        assertEquals("50 km north: up (smaller y)", 160f - 160f * 50 / 100, yn, 1.5f)
        assertEquals(160f * 40 / 100, RadarWidget.ringPx(320), 0.01f)
    }
    @Test fun noWidgetPlacedMeansNoRedrawAndNoThumbWork() {
        assertFalse(RadarWidget.placed(ctx)); assertFalse("nothing to redraw", RadarWidget.refresh(ctx))
    }
    /** Replaces 0.8.0's source grep (Claude Low): drawing every widget path moves no app HTTP bytes. */
    @Test fun drawingTheWidgetUsesNoNetwork() {
        val rx = Net.rxBytes.get()
        RadarWidget.saveThumb(LiteImage.encode(IntArray(16) { -1 }, 4, 4))
        RadarWidget.views(ctx, now); RadarWidget.refresh(ctx); RadarWidget.saveTimer(ctx, null, null, now)
        RadarWidget().onUpdate(ctx, android.appwidget.AppWidgetManager.getInstance(ctx), intArrayOf())
        assertEquals(rx, Net.rxBytes.get())
        assertTrue("hourly re-read only", "android:updatePeriodMillis=\"3600000\"" in File("src/main/res/xml/radar_widget_info.xml").readText())
    }

    // ---------- alerts (Claude M5, Gemini M3)
    private fun sq(coords: String) = JSONObject("""{"id":"w1","properties":{"id":"w1","event":"Tornado Warning","headline":"x","messageType":"Alert","sent":"${Instant.ofEpochMilli(now - 600_000L)}","expires":"${Instant.ofEpochMilli(now + 1_800_000L)}","ends":"${Instant.ofEpochMilli(now + 1_800_000L)}"},"geometry":{"type":"Polygon","coordinates":$coords}}""")
    private fun hit(f: JSONObject, lat: Double, lon: Double) = AlertWatch.scanPoint(listOf(f), AlertWatch.Point("gps", "My location", lat, lon), now, AlertWatch.notifyEvents(false)).notify.size == 1
    @Test fun m5_theSamePointSentToNwsIsReChecked() {
        val f = sq("[[[-98,35],[-97.5,35],[-97.5,36],[-98,36],[-98,35]]]")
        // 0.43 m east of the east edge: NWS gets -97.50000 (on the edge, inside); the check uses that same point
        assertTrue(hit(f, 35.5, -97.4999952))
        assertFalse("1.1 m outside (beyond the rounding) stays outside", hit(f, 35.5, -97.49999))
    }
    @Test fun m3_aMalformedRingDoesNotBlindThePoint() {
        val f = sq("""[[[-98,35],[-97,35],[-97,36],[-98,36],[-98,35]],[["x"],[1],null]]""")
        assertTrue("valid outer ring still matches", hit(f, 35.5, -97.5))
    }

    // ---------- Settings (Gemini M5)
    @Test fun removeHasAFortyEightDpTarget() {
        rule.setContent { RemoveLink(TAG_REMOVE_STAND) {} }
        rule.onNodeWithTag(TAG_REMOVE_STAND).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
    }
    @Test fun placesSeededOnceByTheAppNotByReading() {
        val p = Prefs.get(ctx)
        assertTrue("RadarApp.onCreate seeded the defaults once", p.getBoolean("placesSeeded080", false))
        p.edit().clear().commit()
        assertTrue("reading does not write", Prefs.places(p).isEmpty() && !p.contains("placesSeeded080"))
        Prefs.seedPlaces(p); assertEquals(listOf("Home (Yukon)", "OKC"), Prefs.places(p).map { it.name })
    }
}
