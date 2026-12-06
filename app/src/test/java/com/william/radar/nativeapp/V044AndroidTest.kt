package com.william.radar.nativeapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** v0.4.4 Android-side behavior on Robolectric: the alarm tornado channel and its migration (D3 / BLK-4), the safe
 *  startForeground, the crossfade default, and RadarVm on a recorded TOKC replay (P0-7: replaces a source-text grep). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V044AndroidTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val nm: NotificationManager get() = ctx.getSystemService(NotificationManager::class.java)

    @Test fun tornadoChannelIsANewAlarmChannel() {
        assertEquals("tornado-alarm", AlertBg.CH_TOR)
        assertNotEquals("new ID: a channel's sound type cannot change after creation", AlertBg.CH_TOR_OLD, AlertBg.CH_TOR)
        AlertBg.createChannels(ctx)
        val ch = nm.getNotificationChannel(AlertBg.CH_TOR)
        assertNotNull(ch)
        assertEquals(AudioAttributes.USAGE_ALARM, ch.audioAttributes.usage)
        assertEquals(AudioAttributes.USAGE_ALARM, AlertBg.tornadoAudio().usage)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, ch.importance)
        assertTrue("asks to override Do Not Disturb", ch.canBypassDnd())
        assertNotNull("has a sound", ch.sound)
        assertNotNull(nm.getNotificationChannel(AlertBg.CH_WARN)); assertNotNull(nm.getNotificationChannel(AlertBg.CH_STORM))
        assertTrue(AlertBg.tornadoBypassesDnd(ctx))
    }

    @Test fun oldTornadoChannelRetiredOnlyWhenNothingShowsOnIt() {
        nm.createNotificationChannel(NotificationChannel(AlertBg.CH_TOR_OLD, "Tornado warnings", NotificationManager.IMPORTANCE_HIGH))
        val n = Notification.Builder(ctx, AlertBg.CH_TOR_OLD).setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle("Tornado Warning").build()
        nm.notify(7, n)
        AlertBg.createChannels(ctx)
        assertNotNull("an active warning notice keeps its channel", nm.getNotificationChannel(AlertBg.CH_TOR_OLD))
        assertNotNull(nm.getNotificationChannel(AlertBg.CH_TOR))
        nm.cancel(7)
        AlertBg.createChannels(ctx)
        assertNull("old channel deleted once nothing shows on it", nm.getNotificationChannel(AlertBg.CH_TOR_OLD))
        assertTrue("idempotent", AlertBg.retireOldTornadoChannel(nm))
    }

    /** Layers → "Tornado alarm sound settings" and the setup card's Do Not Disturb button open the NEW channel. */
    @Test fun dndButtonOpensTheNewChannel() {
        val i = AlertBg.tornadoChannelSettingsIntent(ctx)
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, i.action)
        assertEquals("tornado-alarm", i.getStringExtra(Settings.EXTRA_CHANNEL_ID))
        assertEquals(ctx.packageName, i.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test fun startForegroundFailureIsRecordedNotACrash() {
        val p = Prefs.get(ctx)
        val ok = AlertBg.startForegroundSafely(ctx, now = 1_762_900_000_000L) { throw IllegalStateException("ForegroundServiceStartNotAllowedException: app is in background") }
        assertFalse(ok)
        assertTrue(Prefs.stormBlocked(p))
        val why = Prefs.stormStartError(p)
        assertTrue(why, why.contains("IllegalStateException") && why.contains("ForegroundServiceStartNotAllowedException") && why.contains(" CT: "))
        var ran = false
        assertTrue(AlertBg.startForegroundSafely(ctx) { ran = true })
        assertTrue(ran); assertEquals("cleared after a good start", "", Prefs.stormStartError(p))
    }

    /** v0.4.4-r2 (MF-2): the caller-side start (the 15-min worker's background start on Android 12+) records the reason
     *  too, and it survives the blocked flag being cleared (what ON_RESUME does when battery-exempt). */
    @Test fun callerSideStartFailureIsRecorded() {
        val p = Prefs.get(ctx); Prefs.setStormStartError(p, ""); Prefs.setStormBlocked(p, false)
        StormService.start(ctx) { _, _ -> throw IllegalStateException("ForegroundServiceStartNotAllowedException: startForegroundService() not allowed") }
        assertTrue(Prefs.stormBlocked(p))
        val why = Prefs.stormStartError(p)
        assertTrue(why, why.contains("IllegalStateException") && why.contains("not allowed") && why.contains(" CT: "))
        Prefs.setStormBlocked(p, false)   // as ON_RESUME does with the battery exemption
        assertEquals("Last start failure: $why", Logic.stormStartNotice(Prefs.stormStartError(p)))
        var launched = 0
        StormService.start(ctx) { _, _ -> launched++ }
        assertEquals(1, launched); assertFalse(Prefs.stormBlocked(p))
    }

    /** v0.4.4-r2 (MF-1): the data-rate baseline is taken when the view model is created, not on the first Share. */
    @Test fun meterStartsWhenViewModelIsCreated() {
        val vm = RadarVm()
        assertTrue(vm.meter.started)
    }

    @Test fun crossfadeOnByDefaultOnceThenUserChoiceKept() {
        val p = Prefs.get(ctx)
        assertTrue("fresh install: on", Prefs.loopFade(p))
        p.edit().clear().putBoolean("l2Fade", false).apply()       // a 0.4.3 install saved "off" on every launch
        assertTrue("upgrade: turned on once", Prefs.loopFade(p))
        p.edit().putBoolean("l2Fade", false).apply()               // William turns it off after the upgrade
        assertFalse("his choice is kept", Prefs.loopFade(p))
        assertFalse(Prefs.loopFade(p))
    }

    @Test fun prefsDefaults() {
        val p = Prefs.get(ctx); p.edit().clear().apply()
        assertTrue("interference filter on by default", Prefs.spikeFilter(p))
        assertEquals(0L, Prefs.lastPollAt(p)); Prefs.setLastPollAt(p, 123L); assertEquals(123L, Prefs.lastPollAt(p))
        assertFalse(Prefs.setupCardDone(p)); Prefs.setSetupCardDone(p); assertTrue(Prefs.setupCardDone(p))
    }

    // ---------------------------------------------------------------- RadarVm on a recorded TOKC replay
    private fun idleUntil(timeoutMs: Long, done: () -> Boolean): Boolean =
        TestIdle.until(timeoutMs, tick = { shadowOf(Looper.getMainLooper()).idle() }, done = done)

    /** Was V0363Test's grep of RadarVm.kt for "loopGridStep = pick.step": run the real RadarVm poll on the Nov 3 TOKC
     *  tgftp files (complete, listed) and check the published loop: frames and grid step published together, no false
     *  gap marks, the interference filter and readout wired, and the diagnostic lines filled. */
    @Test fun publishesStepWithFramesNoFalseGaps() {
        val dir = File(Fix.L2, "v037/tgftp"); Fix.require("TOKC tgftp Nov 3 2026 (v037)", dir.isDirectory)
        val files = dir.listFiles()!!.filter { it.name.endsWith(".bz2") }.sortedBy { it.name }
        val bytes = files.associate { it.name to it.readBytes() }
        val now = V0362Replay.ms(files.last().name.removePrefix("TOKC_").removeSuffix(".bz2")) + 8 * 60_000L
        val vm = RadarVm()
        vm.liveFactory = { icao, tilt, log ->
            L2Live(icao, tilt, { throw HttpError(404) }, { _ -> bytes.entries.joinToString("\n") { "${it.value.size} ${it.key}" } },
                { u, a, b -> val f = bytes[u.substringAfterLast('/')] ?: throw HttpError(404)
                    if (a >= f.size) ByteArray(0) to a else f.copyOfRange(a.toInt(), minOf(f.size.toLong(), b + 1).toInt()) to f.size.toLong() },
                clock = { now }, log = log) }
        val n = 6
        try {
            vm.configureL2(true, "TOKC", 35.276, -97.510, L2.REF, 0.5f, n, true, null, Logic.Loop.STEP_MS, Logic.TDWR_SCANS_LONG, spikeFilter = true)
            assertTrue("loop published (${vm.l2Frames.size} frames, status '${vm.l2Status}')",
                idleUntil(120_000) { vm.l2Frames.size >= n && vm.l2Loading == null && vm.logTail.isNotEmpty() })
            val scans = vm.l2Frames.map { it.scan }
            assertEquals(scans.sorted(), scans)
            assertTrue("Long: all but the newest are long-range scans", vm.l2Frames.dropLast(1).all { Logic.tdwrLongRange(it.cut) })
            assertEquals("no false gap marks with the published step", emptyList<Float>(), Logic.Loop.gapMarks(scans, vm.loopGridStep))
            assertTrue("no gaps reported (${vm.loopGaps})", vm.loopGaps.isEmpty())
            assertTrue(vm.l2Frames.all { it.filter })
            val f = vm.l2Frame!!
            assertTrue(vm.l2Sample(f.lat + 0.3, f.lon, f)!!.contains("from TOKC"))
            val d = vm.diagLines()
            assertEquals(4, d.size)
            assertTrue(d[0], d[0].startsWith("Heap: ")); assertTrue(d[1], d[1].startsWith("GPU textures: n/a (CPU"))
            assertTrue(d[2], d[2].startsWith("Render: last ") && d[2].contains("frames (CPU)"))
        } finally {
            vm.configureL2(false, "TOKC", 35.276, -97.510, L2.REF, 0.5f, n, true, null)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
