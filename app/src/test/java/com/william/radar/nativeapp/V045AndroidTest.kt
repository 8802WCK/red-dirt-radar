package com.william.radar.nativeapp

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** v0.4.5 parked items on Robolectric: the poll result is on disk before a notice is posted ("setSeen before notify"),
 *  alarm polish on the warning notice, and the GPU probe on a machine with no GPU. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V045AndroidTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private fun hit(loud: Boolean, id: String = "urn:oid:tor1") = AlertWatch.Hit(id, "KOUN.TO.W.0042.2026", if (loud) "Tornado Warning" else "Severe Thunderstorm Warning",
        "Tornado Warning issued for Canadian County", null, 35.5, -97.76, "gps", "Yukon", loud)

    @Test fun pollResultIsCommittedBeforeAnyNotice() {
        val p = Prefs.get(ctx); p.edit().clear().commit()
        val v = AlertWatch.Verdict(listOf(hit(true)), emptyList(), emptyList(),
            AlertWatch.Seen(listOf(AlertWatch.SeenEntry("urn:oid:tor1", "KOUN.TO.W.0042.2026", 1_000L))), storm = true, stormUntil = 9_999L)
        var seenAtNotify: AlertWatch.Seen? = null; var untilAtNotify = -1L; var pollAtNotify = -1L; var notified = 0
        val ok = AlertBg.persistThenNotify(p, v, 5_000L) {
            notified++
            // read back through a fresh handle: what a process restarted right now would load
            val q = ctx.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
            seenAtNotify = Prefs.seen(q); untilAtNotify = Prefs.stormUntil(q); pollAtNotify = Prefs.lastPollAt(q)
        }
        assertTrue("commit succeeded", ok); assertEquals(1, notified)
        assertEquals("seen list already saved when the notice goes up", v.seen, seenAtNotify)
        assertEquals(9_999L, untilAtNotify); assertEquals(5_000L, pollAtNotify)
    }

    @Test fun noticeStillPostedWhenTheWriteFails() {
        val v = AlertWatch.Verdict(listOf(hit(true)), emptyList(), emptyList(), AlertWatch.Seen(), true, 1L)
        val broken = object : android.content.SharedPreferences by Prefs.get(ctx) {
            override fun edit(): android.content.SharedPreferences.Editor = throw IllegalStateException("disk full") }
        var notified = 0
        assertFalse(AlertBg.persistThenNotify(broken, v, 1L) { notified++ })
        assertEquals("a repeat ring beats a missed one", 1, notified)
    }

    @Test fun warningNoticePolish() {
        val loud = AlertBg.alertNotification(ctx, hit(true), silent = false)
        assertEquals(AlertBg.CH_TOR, loud.channelId)
        assertEquals(Notification.CATEGORY_ALARM, loud.category)
        assertEquals("tornado text visible on the lock screen", NotificationCompat.VISIBILITY_PUBLIC, loud.visibility)
        assertEquals("app's own warning icon (was Android's stock dialog icon)", R.drawable.ic_stat_alert, loud.smallIcon.resId)
        assertEquals("Tornado Warning · Yukon", loud.extras.getString(Notification.EXTRA_TITLE))
        assertNotNull(loud.contentIntent)
        val svr = AlertBg.alertNotification(ctx, hit(false, "urn:oid:svr1"), silent = true)
        assertEquals(AlertBg.CH_WARN, svr.channelId); assertEquals(Notification.CATEGORY_EVENT, svr.category)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, svr.visibility)
        assertTrue("silent refresh only alerts once", svr.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    @Test fun gpuProbeOnRobolectricIsNotSuitableNotACrash() {
        GpuProbe.resetForTest()
        val v = GpuProbe.verdict()
        assertTrue("no real GPU here → No, never a crash: ${v.line}", v is GpuProbe.Verdict.No)
        GpuProbe.resetForTest()
        assertFalse("GPU check is off by default", Prefs.gpuCheck(Prefs.get(ctx).also { it.edit().clear().commit() }))
        assertFalse("startup notification prompt not yet shown", Prefs.notifyAsked(Prefs.get(ctx)))
        Prefs.setNotifyAsked(Prefs.get(ctx)); assertTrue(Prefs.notifyAsked(Prefs.get(ctx)))
    }
}
