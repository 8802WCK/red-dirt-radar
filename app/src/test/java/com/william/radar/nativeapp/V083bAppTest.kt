package com.william.radar.nativeapp

import android.app.AlarmManager
import android.appwidget.AppWidgetManager
import android.os.Looper
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

/** 0.8.3-beta: fixes from Claude r3 + Gemini r3 of 0.8.2 (Android: widget stamp/old/alarm wording, saves, onDisabled). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V083bAppTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val now = Instant.parse("2026-12-05T04:00:00Z").toEpochMilli()   // 10:00 PM CT, Dec 4
    private val min = 60_000L
    private val yLat = 35.5067; private val yLon = -97.7625
    private val kmLon = 1 / (111.32 * Math.cos(Math.toRadians(yLat)))
    private fun eta(etaMs: Long) = StormTimer.Verdict(StormTimer.Kind.ETA, "Heavy rain at Home (Yukon) in ~12 min (storm A1, NWS straight-line track, rough)", 12, "A1", etaMs, "Heavy rain at Home (Yukon)")
    private fun none(etaMs: Long) = StormTimer.Verdict(StormTimer.Kind.NONE, "No tracked storm headed for Home in the next ~45 min", etaMs = etaMs, head = "No tracked storm headed for Home")
    @After fun resetClock() { RadarWidget.clock = { System.currentTimeMillis() } }
    private fun line(mgr: AppWidgetManager, id: Int) = shadowOf(mgr).getViewFor(id).findViewById<TextView>(R.id.widget_timer).text.toString()
    private val am get() = shadowOf(ctx.getSystemService(AlarmManager::class.java))

    // ---------- Claude r3 M1 / Gemini r3 M1a: an overhead storm and GPS nudges do not rewrite or redraw
    @Test fun m1_overheadAtOneAndTwoMinutesIsTheSameKeyAndTheSecondSaveIsNoChange() {
        Prefs.get(ctx).edit().clear().commit()
        val over = StormTimer.Cell("O", (0..3).map { k -> yLat to yLon - (0.0 - 15.0 * k) * kmLon }, 55)
        val v1 = StormTimer.verdict("Home", yLat, yLon, listOf(over), now, now + 67_000L); val v2 = StormTimer.verdict("Home", yLat, yLon, listOf(over), now, now + 127_000L)
        assertEquals(RadarWidget.sig(v1), RadarWidget.sig(v2))
        assertTrue(RadarWidget.saveTimer(ctx, v1, now, now + 67_000L)); assertFalse(RadarWidget.saveTimer(ctx, v2, now, now + 127_000L))
    }
    @Test fun m1_aGpsNudgeOfAFewSecondsIsNoChange() {
        Prefs.get(ctx).edit().clear().commit()
        assertEquals(RadarWidget.sig(eta(now + 12 * min)), RadarWidget.sig(eta(now + 12 * min + 20_000L)))
        assertTrue(RadarWidget.saveTimer(ctx, eta(now + 12 * min), now - min, now)); assertFalse(RadarWidget.saveTimer(ctx, eta(now + 12 * min + 20_000L), now - min, now + 30_000L))
        assertTrue("a 2-minute move is a change", RadarWidget.saveTimer(ctx, eta(now + 14 * min), now - min, now + 40_000L))
    }

    // ---------- Gemini r3 M1b: the same volume keeps its stamp when the verdict changes
    @Test fun m1b_anOldVolumeCrossingAVerdictBoundaryKeepsItsStamp() {
        Prefs.get(ctx).edit().clear().commit()
        val vol = now - 2 * min
        assertTrue(RadarWidget.saveTimer(ctx, eta(now + 12 * min), vol, now))
        assertTrue("ETA -> NONE on the same volume is a change (redraw) ...", RadarWidget.saveTimer(ctx, none(now + 45 * min), vol, now + 41 * min))
        assertEquals("... but the stamp stays", now, RadarWidget.loadTimer(ctx)!!.at)
        assertTrue(RadarWidget.timerLine(RadarWidget.loadTimer(ctx), now + 41 * min), RadarWidget.timerLine(RadarWidget.loadTimer(ctx), now + 41 * min).startsWith("10:00 PM CT (old): "))
        assertTrue("a NEW volume re-stamps", RadarWidget.saveTimer(ctx, none(now + 50 * min), now + 40 * min, now + 42 * min))
        assertEquals(now + 42 * min, RadarWidget.loadTimer(ctx)!!.at)
    }

    // ---------- Claude r3 M2: "(old)" follows the volume (the app's own 20-minute limit), drawn by the alarm
    @Test fun m2_oldFollowsTheVolumeAge_8MinNoMark_21MinMarkedByTheAlarm() {
        assertEquals(RadarVm.STORM_STALE_MS, RadarWidget.TIMER_STALE_MS)
        Prefs.get(ctx).edit().clear().commit(); RadarWidget.clock = { now }
        val mgr = AppWidgetManager.getInstance(ctx); val id = shadowOf(mgr).createWidget(RadarWidget::class.java, R.layout.widget_radar)
        assertTrue(RadarWidget.saveTimer(ctx, none(now + 45 * min), now, now))
        RadarWidget.clock = { now + 8 * min }; assertTrue(RadarWidget.refresh(ctx))
        assertEquals("8 min later: no old mark", "10:00 PM CT: No tracked storm headed for Home through ~10:45 PM CT", line(mgr, id))
        val alarm = am.nextScheduledAlarm!!; assertEquals("the alarm is the old time", now + 20 * min + 1000L, alarm.triggerAtTime)
        RadarWidget.clock = { now + 21 * min }
        RadarWidget().onReceive(ctx, shadowOf(alarm.operation).savedIntent)
        val volOld = RadarWidget.Companion.Saved("NONE", "t", "h", now + 45 * min, now, now - 19 * min)
        assertTrue("stamp 2 min old but the volume 21 min old: old", RadarWidget.timerLine(volOld, now + 2 * min).startsWith("10:00 PM CT (old): "))
        assertEquals("21 min later: drawn old by the alarm", "10:00 PM CT (old): No tracked storm headed for Home through ~10:45 PM CT", line(mgr, id))
    }

    // ---------- Claude r3 S1: the ETA alarm changes the words once the ETA has passed
    @Test fun s1_aPassedEtaIsWordedWasDue() {
        val s = RadarWidget.Companion.Saved("ETA", "t", "Heavy rain at Home (Yukon)", now + 12 * min, now, now - min)
        assertEquals("10:00 PM CT: Heavy rain at Home (Yukon) ~10:12 PM CT (rough)", RadarWidget.timerLine(s, now + 11 * min))
        assertEquals("10:00 PM CT: Heavy rain at Home (Yukon) was due ~10:12 PM CT (rough)", RadarWidget.timerLine(s, now + 12 * min))
    }

    // ---------- NO_PLACE: never old, no alarm; Claude r3 S4: nothing stored before the first fix attempt resolved
    @Test fun s5_noPlaceIsNeverOldAndHasNoAlarm() {
        Prefs.get(ctx).edit().clear().commit(); RadarWidget.clock = { now }
        assertTrue(RadarWidget.saveTimer(ctx, RadarWidget.NO_PLACE, null, now))
        assertEquals("10:00 PM CT: Set a place or turn on location", RadarWidget.timerLine(RadarWidget.loadTimer(ctx), now))
        val later = RadarWidget.timerLine(RadarWidget.loadTimer(ctx), now + 25 * min)
        assertTrue(later, "(old)" !in later && later.endsWith(": Set a place or turn on location"))
        assertNull(RadarWidget.nextRedraw(RadarWidget.loadTimer(ctx), now))
        shadowOf(AppWidgetManager.getInstance(ctx)).createWidget(RadarWidget::class.java, R.layout.widget_radar)
        assertNull(RadarWidget.scheduleRedraw(ctx, now)); assertNull(am.peekNextScheduledAlarm())
    }
    @Test fun s4_aLocationOnlyUserStoresNothingBeforeTheFirstFixAttempt() {
        assertTrue(RadarWidget.hasPlaceOrPending(false, false)); assertFalse("resolved, no place: the hint", RadarWidget.hasPlaceOrPending(false, true))
        assertTrue(RadarWidget.hasPlaceOrPending(true, true))
        val pending = RadarWidget.toSave(null, true, RadarWidget.hasPlaceOrPending(false, false))
        assertNull(pending); assertFalse("nothing is stored", RadarWidget.shouldSave(pending, true))
        assertSame(RadarWidget.NO_PLACE, RadarWidget.toSave(null, true, RadarWidget.hasPlaceOrPending(false, true)))
    }

    // ---------- Claude r3 S2: an untracked "now" from an old product says so
    @Test fun s2_anUntrackedNowSaysAsOfWhenTheProductIsOld() {
        Prefs.get(ctx).edit().clear().commit()
        val cellOn = StormTimer.Cell("N1", listOf(yLat to yLon - 0.5 * kmLon), 55)
        val fresh3 = StormTimer.verdict("Yukon", yLat, yLon, listOf(cellOn), now - 3 * min, now); val old12 = StormTimer.verdict("Yukon", yLat, yLon, listOf(cellOn), now - 12 * min, now)
        assertTrue(RadarWidget.saveTimer(ctx, fresh3, now - 3 * min, now))
        assertEquals("10:00 PM CT: Heavy rain at Yukon now, no track yet (rough)", RadarWidget.timerLine(RadarWidget.loadTimer(ctx), now))
        assertTrue(RadarWidget.saveTimer(ctx, old12, now - 12 * min, now + min))
        assertEquals("10:01 PM CT: New cell near Yukon as of 9:48 PM CT, no track yet", RadarWidget.timerLine(RadarWidget.loadTimer(ctx), now + min))
    }

    // ---------- Claude r3 S3 / Gemini r3 M2: onDisabled, refresh with no widget, allowThumbWrite
    @Test fun s3_onDisabledCancelsTheAlarmAndDeletesTheThumbnail() {
        Prefs.get(ctx).edit().clear().commit(); RadarWidget.clock = { now }
        val thumb = RadarWidget.thumbFile(RadarWidget.dir ?: ctx.cacheDir).also { it.parentFile?.mkdirs(); it.writeBytes(byteArrayOf(1)) }
        shadowOf(AppWidgetManager.getInstance(ctx)).createWidget(RadarWidget::class.java, R.layout.widget_radar)
        RadarWidget.saveTimer(ctx, eta(now + 12 * min), now - min, now); assertNotNull(RadarWidget.scheduleRedraw(ctx, now)); assertNotNull(am.peekNextScheduledAlarm())
        RadarWidget().onDisabled(ctx)
        assertNull("alarm cancelled", am.peekNextScheduledAlarm()); assertFalse("thumbnail deleted", thumb.exists())
    }
    @Test fun s3_refreshWithNoWidgetCancelsTheAlarm() {
        Prefs.get(ctx).edit().clear().commit(); RadarWidget.clock = { now }
        assertFalse(RadarWidget.placed(ctx))
        ctx.getSystemService(AlarmManager::class.java).set(AlarmManager.RTC, now + 10 * min, RadarWidget.redrawIntent(ctx)); assertNotNull(am.peekNextScheduledAlarm())
        assertFalse(RadarWidget.refresh(ctx)); assertNull(am.peekNextScheduledAlarm())
    }
    @Test fun s3_allowThumbWriteRunsTheSaveAtOnceWithTheLastLoopAndNeverWithoutOne() {
        val vm = RadarVm()
        assertNull("no loop handled yet: nothing to run", vm.allowThumbWrite())
        vm.lastSnapArgs = Triple("KTLX", 1, 0.5f); val ran = ArrayList<Triple<String, Int, Float>>()
        vm.snapNow = { i, p, t -> ran += Triple(i, p, t) }
        val job = vm.allowThumbWrite(); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(job!!.isCompleted); assertEquals(listOf(Triple("KTLX", 1, 0.5f)), ran)
    }
}
