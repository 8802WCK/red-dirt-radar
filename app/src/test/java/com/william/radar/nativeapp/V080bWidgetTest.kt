package com.william.radar.nativeapp

import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

/** 0.8.0-beta C3: home-screen widget (cached frame + storm-timer line; no polling). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V080bWidgetTest {
    private val now = Instant.parse("2026-12-04T19:50:00Z").toEpochMilli()
    @Test fun timeLineSaysRadarTimeAndAgeWhenOld() {
        assertEquals("KTLX 1:46 PM CT", RadarWidget.timeLine("KTLX", now - 4 * 60_000L, now))
        assertEquals("KTLX 12:50 PM CT · 60 min old", RadarWidget.timeLine("KTLX", now - 3_600_000L, now))
        assertEquals("KTLX 7:50 AM CT · 6 h old", RadarWidget.timeLine("KTLX", now - 6 * 3_600_000L, now))
        assertEquals("Red Dirt Radar · open the app to load radar", RadarWidget.timeLine("", 0L, now))
    }
    @Test fun timerLineIsMarkedWhenStale() {   // 0.8.2: the line ALWAYS starts with the computed time; "(old)" after 5 min (0.8.1: "As of …: " only when stale)
        assertEquals("1:49 PM CT: Rain at Home (Yukon)", RadarWidget.timerLine(RadarWidget.Companion.Saved("NONE", "Rain at Home (Yukon)", "", 0L, now - 60_000L), now))
        assertEquals("1:00 PM CT (old): X", RadarWidget.timerLine(RadarWidget.Companion.Saved("NONE", "X", "", 0L, now - 50 * 60_000L), now))
        assertEquals("Storm timer: turn on storm tracks", RadarWidget.timerLine(null, now))
    }
    @Test fun thumbnailIsWrittenSmallFromALoopFrame() {
        val w = 800; val h = 600; val px = IntArray(w * h) { i -> if ((i % w) in 300..500) 0xFF33CC33.toInt() else 0 }
        val img = LiteImage.encode(px, w, h)
        val f = File(ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir, "t-thumb.png")
        assertTrue(RadarWidget.writeThumb(img, f)); assertTrue(f.length() > 0)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(f.path, o)
        assertEquals(RadarWidget.THUMB_MAX_PX, o.outWidth); assertEquals(240, o.outHeight)
    }
    @Test fun saveTimerOnlyReportsChanges() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        Prefs.get(ctx).edit().clear().commit()
        val a = StormTimer.Verdict(StormTimer.Kind.NONE, "A"); val b = StormTimer.Verdict(StormTimer.Kind.NONE, "B")   // 0.8.1: verdicts + volume
        assertTrue(RadarWidget.saveTimer(ctx, a, 1L, now)); assertFalse("same text: no redraw", RadarWidget.saveTimer(ctx, a, 1L, now + 1))
        assertTrue(RadarWidget.saveTimer(ctx, b, 1L, now + 2))
    }
    @Test fun viewsBuildWithAndWithoutACachedFrame() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        RadarWidget.thumbFile(ctx.cacheDir).delete()
        Prefs.get(ctx).edit().putString("widgetSite", "KTLX").putLong("widgetScan", now - 4 * 60_000L).putString("widgetTimer", "Rain at OKC in ~40 min").putLong("widgetTimerAt", now).commit()
        val v = RadarWidget.views(ctx, now).apply(ctx, android.widget.FrameLayout(ctx))
        assertEquals("KTLX 1:46 PM CT", v.findViewById<android.widget.TextView>(R.id.widget_time).text.toString())
        assertEquals("1:50 PM CT: Rain at OKC in ~40 min", v.findViewById<android.widget.TextView>(R.id.widget_timer).text.toString())
        RadarWidget.writeThumb(LiteImage.encode(IntArray(16) { 0xFF0000FF.toInt() }, 4, 4), RadarWidget.thumbFile(ctx.cacheDir))
        assertNotNull(RadarWidget.views(ctx, now)); RadarWidget.refresh(ctx)
    }
    // 0.8.1 (Claude r1 Low): noPeriodicPollingIsDeclared (a source grep) replaced by V081bAppTest.drawingTheWidgetUsesNoNetwork
}
