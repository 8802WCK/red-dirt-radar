package com.william.radar.nativeapp

import android.app.AlarmManager
import android.appwidget.AppWidgetManager
import android.widget.TextView
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant

/** 0.8.2-beta: fixes from Claude r2 + Gemini r2 of 0.8.1 (Android: widget redraw path, saves, place dot, Settings). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V082bAppTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val now = Instant.parse("2026-12-05T04:00:00Z").toEpochMilli()   // 10:00 PM CT, Dec 4
    private val min = 60_000L
    private val VOL1 = now - min; private val VOL2 = now + 30 * min   // 0.8.3: realistic volume times ("(old)" now follows the volume's age)
    private fun eta(etaMs: Long, text: String = "Heavy rain at Home (Yukon) in ~12 min (storm A1, NWS straight-line track, rough)") =
        StormTimer.Verdict(StormTimer.Kind.ETA, text, 12, "A1", etaMs, "Heavy rain at Home (Yukon)")
    @After fun resetClock() { RadarWidget.clock = { System.currentTimeMillis() } }

    // ---------- Gemini r2 M1: unchanged data never rewrites, however old; minute ticks are no change
    @Test fun m1_unchangedDataNeverRewritesOrReStampsAndANewVolumeDoes() {
        Prefs.get(ctx).edit().clear().commit()
        assertTrue(RadarWidget.saveTimer(ctx, eta(now + 12 * min), VOL1, now))
        assertFalse("a minute later, words ticked (in ~11 min): same data", RadarWidget.saveTimer(ctx, eta(now + 12 * min, "Heavy rain at Home (Yukon) in ~11 min (x)"), VOL1, now + min))
        assertFalse("30 min later with the same volume: still no rewrite (0.8.1 re-stamped it as fresh)", RadarWidget.saveTimer(ctx, eta(now + 12 * min), VOL1, now + 30 * min))
        assertEquals("the computed time stayed", now, RadarWidget.loadTimer(ctx)!!.at)
        assertTrue("a new volume re-stamps", RadarWidget.saveTimer(ctx, eta(now + 12 * min), VOL2, now + 31 * min))
        assertEquals(now + 31 * min, RadarWidget.loadTimer(ctx)!!.at)
        assertTrue("a moved ETA is a change", RadarWidget.saveTimer(ctx, eta(now + 20 * min), VOL2, now + 32 * min))
    }
    @Test fun m1_theKeyIgnoresMinuteOnlyTextTicks() {
        assertEquals(RadarWidget.sig(eta(now + 12 * min)), RadarWidget.sig(eta(now + 12 * min, "Heavy rain at Home (Yukon) in ~9 min (x)")))
        assertNotEquals(RadarWidget.sig(eta(now + 12 * min)), RadarWidget.sig(eta(now + 13 * min)))
        val none = { t: String -> StormTimer.Verdict(StormTimer.Kind.UNKNOWN, t) }
        assertNotEquals("no head: the words are the data", RadarWidget.sig(none("unknown (a)")), RadarWidget.sig(none("unknown (b)")))
    }

    // ---------- Claude r2 H1: the redraw happens without the app
    @Test fun h1_whenTheNextRedrawIsDue() {
        val s = RadarWidget.Companion.Saved("ETA", "t", "h", now + 12 * min, now)
        assertEquals("0.8.3: the ETA (12 min) comes before the 20-min old mark", now + 12 * min, RadarWidget.nextRedraw(s, now))
        assertEquals("then the old mark (20 min + 1 s after the stamp, no volume known)", now + 20 * min + 1000L, RadarWidget.nextRedraw(s, now + 13 * min))
        assertNull("nothing left", RadarWidget.nextRedraw(s, now + 21 * min))
        assertNull("no timer", RadarWidget.nextRedraw(null, now))
        assertEquals("a NONE has only the old mark", now + 20 * min + 1000L, RadarWidget.nextRedraw(RadarWidget.Companion.Saved("NONE", "t", "", 0L, now), now))
    }
    @Test fun h1_theAlarmRedrawsAStaleTimerWithoutTheApp() {
        Prefs.get(ctx).edit().clear().commit(); RadarWidget.clock = { now }
        val mgr = AppWidgetManager.getInstance(ctx); val id = shadowOf(mgr).createWidget(RadarWidget::class.java, R.layout.widget_radar)
        assertTrue(RadarWidget.saveTimer(ctx, eta(now + 12 * min), VOL1, now))
        assertTrue(RadarWidget.refresh(ctx))   // what the app does when the timer changes
        fun line() = shadowOf(mgr).getViewFor(id).findViewById<TextView>(R.id.widget_timer).text.toString()
        assertEquals("10:00 PM CT: Heavy rain at Home (Yukon) ~10:12 PM CT (rough)", line())
        val am = shadowOf(ctx.getSystemService(AlarmManager::class.java))
        val alarm = am.nextScheduledAlarm!!
        assertEquals("0.8.3: the first alarm is the ETA", now + 12 * min, alarm.triggerAtTime); assertEquals(AlarmManager.RTC, alarm.type); assertTrue("inexact, idle-friendly", alarm.allowWhileIdle)
        // the app is closed: only the alarm fires, at the ETA
        RadarWidget.clock = { now + 12 * min }
        RadarWidget().onReceive(ctx, shadowOf(alarm.operation).savedIntent)
        assertEquals("10:00 PM CT: Heavy rain at Home (Yukon) was due ~10:12 PM CT (rough)", line())
        assertEquals("the next alarm is the old mark: the volume (1 min before the stamp) + 20 min + 1 s", VOL1 + 20 * min + 1000L, am.nextScheduledAlarm!!.triggerAtTime)
    }
    @Test fun h1_noAlarmWithoutAWidget() {
        Prefs.get(ctx).edit().clear().commit(); RadarWidget.clock = { now }
        assertFalse(RadarWidget.placed(ctx))
        RadarWidget.saveTimer(ctx, eta(now + 12 * min), VOL1, now)
        assertNull(RadarWidget.scheduleRedraw(ctx, now))
        assertNull(shadowOf(ctx.getSystemService(AlarmManager::class.java)).nextScheduledAlarm)
    }

    @Test fun clockAtCarriesTheDateWhenNotToday() {
        assertEquals("10:30 PM CT", RadarWidget.clockAt(now + 30 * min, now))
        assertEquals("Dec 5 1:00 AM CT", RadarWidget.clockAt(now + 180 * min, now))
    }

    // ---------- Claude r2 S2
    @Test fun s2_noPlaceAndNoLocationSaysSo() {
        Prefs.get(ctx).edit().clear().commit()
        assertSame(RadarWidget.NO_PLACE, RadarWidget.toSave(null, true, false))
        assertNull("storm tracks off: the other hint", RadarWidget.toSave(null, false, false))
        val v = eta(now + 12 * min); assertSame(v, RadarWidget.toSave(v, true, false))
        assertTrue(RadarWidget.saveTimer(ctx, RadarWidget.NO_PLACE, null, now))
        assertEquals("10:00 PM CT: Set a place or turn on location", RadarWidget.timerLine(RadarWidget.loadTimer(ctx), now))
    }

    // ---------- Gemini r2 M3 / M2
    @Test fun m3_thePlaceDotMovesOnlyWhenThePlaceDoes() {
        Prefs.get(ctx).edit().clear().commit(); val p = Prefs.get(ctx)
        assertFalse("nothing to clear", RadarWidget.savePlaceDot(ctx, null, null))
        assertTrue(RadarWidget.savePlaceDot(ctx, 35.5067, -97.7625)); assertEquals(35.5067f, p.getFloat("widgetPlaceLat", 0f), 1e-4f)
        assertFalse("a 100 m GPS jitter", RadarWidget.savePlaceDot(ctx, 35.5076, -97.7625))
        assertTrue("moved 5 km", RadarWidget.savePlaceDot(ctx, 35.55, -97.70)); assertEquals(35.55f, p.getFloat("widgetPlaceLat", 0f), 1e-4f)
        assertTrue("all places removed: the ghost dot is cleared", RadarWidget.savePlaceDot(ctx, null, null))
        assertFalse(p.contains("widgetPlaceLat") || p.contains("widgetPlaceLon"))
    }
    @Test fun m2_aThumbnailIsWantedOnlyForAPlacedWidgetWithoutOne() {
        assertTrue(RadarWidget.thumbWanted(true, false)); assertFalse(RadarWidget.thumbWanted(true, true)); assertFalse(RadarWidget.thumbWanted(false, false))
    }

    // ---------- Gemini r2 L1
    @Test fun l1_theStandNameIsFullWidthAboveTheButtonAndBlankFallsBack() {
        val got = ArrayList<String>()
        rule.setContent { androidx.compose.foundation.layout.Column { StandAddRow { got += it } } }
        val f = rule.onNodeWithTag(TAG_STAND_NAME).fetchSemanticsNode().boundsInRoot; val b = rule.onNodeWithTag(TAG_ADD_STAND).fetchSemanticsNode().boundsInRoot
        assertEquals("same width: stacked, not side by side", f.width, b.width, 1f); assertEquals(f.left, b.left, 1f); assertTrue("button below the field", b.top >= f.bottom - 1f)
        rule.onNodeWithTag(TAG_ADD_STAND).performClick()
        rule.onNodeWithTag(TAG_STAND_NAME).performTextInput("Hunt blind"); rule.onNodeWithTag(TAG_ADD_STAND).performClick()
        assertEquals(listOf("", "Hunt blind"), got)
        assertEquals("a blank name is the next free number", "Stand 1", Stands.add(emptyList(), got[0], 35.0, -97.0, "s1")!!.single().name)
    }
}
