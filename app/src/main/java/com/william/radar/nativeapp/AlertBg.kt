package com.william.radar.nativeapp

import androidx.core.net.toUri
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.annotation.SuppressLint
import android.location.Location
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.SystemClock
import android.os.CancellationSignal
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** v0.4.2: KEEP one-shot, shorter alert timeouts, fused location, elapsed fix age, battery-intent fallback. */
object AlertBg {
    const val WORK = "warn-watch"
    /** v0.4.4 (D3): tornado warnings (and Flash Flood Emergencies) ring on an ALARM-type channel. A channel's sound type is
     *  fixed once created, so this is a new channel ID; the 0.4.0–0.4.3 "tornado" channel is deleted once it has no
     *  notification showing. William redoes the Do Not Disturb override once on the new channel (setup card). */
    const val CH_TOR = "tornado-alarm"
    const val CH_TOR_OLD = "tornado"
    const val CH_WARN = "warnings"
    const val CH_STORM = "storm-mode"
    const val STORM_NOTE = 42
    const val EXTRA_LAT = "lat"; const val EXTRA_LON = "lon"; const val EXTRA_HEAD = "headline"

    /** v0.4.4: alarm audio (USAGE_ALARM), so Android treats a tornado warning like an alarm clock. */
    fun tornadoAudio(): AudioAttributes =
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    fun tornadoChannel(): NotificationChannel {
        val alarm = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        return NotificationChannel(CH_TOR, "Tornado warnings (alarm)", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Official NWS Tornado Warnings and Flash Flood Emergencies for your location and saved places. Rings like an alarm."
            setSound(alarm, tornadoAudio()); enableVibration(true); vibrationPattern = longArrayOf(0, 600, 200, 600, 200, 800)
            setBypassDnd(true)
        }
    }
    /** v0.4.4: delete the old notification-sound tornado channel once nothing is showing on it, so an active warning
     *  notice is never pulled off the screen by the upgrade. Returns true when the old channel is gone. */
    fun retireOldTornadoChannel(nm: NotificationManager): Boolean {
        if (nm.getNotificationChannel(CH_TOR_OLD) == null) return true
        val showing = runCatching { nm.activeNotifications.any { it.notification.channelId == CH_TOR_OLD } }.getOrDefault(true)
        if (showing) return false
        nm.deleteNotificationChannel(CH_TOR_OLD); return true
    }
    /** v0.4.4: true when the tornado channel exists and may override Do Not Disturb (setup card). */
    fun tornadoBypassesDnd(ctx: Context): Boolean =
        ctx.getSystemService(NotificationManager::class.java)?.getNotificationChannel(CH_TOR)?.canBypassDnd() == true

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(tornadoChannel())
        retireOldTornadoChannel(nm)
        nm.createNotificationChannel(NotificationChannel(CH_WARN, "Severe and flash-flood warnings", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Official NWS Severe Thunderstorm and Flash Flood Warnings"
            enableVibration(true); vibrationPattern = longArrayOf(0, 300, 150, 300)
        })
        nm.createNotificationChannel(NotificationChannel(CH_STORM, "Storm watch", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Quiet notice while the app is checking more often because a warning or tornado watch is nearby"
            setSound(null, null); enableVibration(false)
        })
    }

    private fun wm(ctx: Context): WorkManager? {
        val app = ctx.applicationContext
        return try {
            WorkManager.getInstance(app)
        } catch (_: IllegalStateException) {
            runCatching {
                WorkManager.initialize(app, Configuration.Builder().build())
                WorkManager.getInstance(app)
            }.getOrNull()
        }
    }

    fun ensure(ctx: Context) {
        if (!Prefs.warnAlertsOn(Prefs.get(ctx))) { cancel(ctx); return }
        createChannels(ctx)
        val wm = wm(ctx) ?: return
        val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val periodic = PeriodicWorkRequestBuilder<AlertWorker>(15, TimeUnit.MINUTES)
            .setConstraints(net).build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, periodic)
        val soon = OneTimeWorkRequestBuilder<AlertWorker>().setConstraints(net).build()
        wm.enqueueUniqueWork("$WORK-now", ExistingWorkPolicy.KEEP, soon)
    }
    fun cancel(ctx: Context) {
        wm(ctx)?.cancelUniqueWork(WORK)
        wm(ctx)?.cancelUniqueWork("$WORK-now")
        ctx.stopService(Intent(ctx, StormService::class.java))
    }

    fun locationAgeMs(loc: Location, nowElapsedNanos: Long = SystemClock.elapsedRealtimeNanos()): Long {
        val t = loc.elapsedRealtimeNanos
        return if (t > 0L) AlertWatch.fixAgeMs(t, nowElapsedNanos) else Long.MAX_VALUE
    }
    private fun locIsFresh(loc: Location, nowWall: Long, nowElapsed: Long): Boolean {
        val age = locationAgeMs(loc, nowElapsed)
        return if (age != Long.MAX_VALUE) AlertWatch.fixIsFreshAge(age) else AlertWatch.fixIsFresh(loc.time, nowWall)
    }
    private fun storedIsFresh(fix: AlertWatch.GeoFix, nowWall: Long, nowElapsed: Long): Boolean {
        return if (fix.elapsedNanos > 0L) AlertWatch.fixIsFreshAge(AlertWatch.fixAgeMs(fix.elapsedNanos, nowElapsed))
        else AlertWatch.fixIsFresh(fix.at, nowWall)
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestCurrent(ctx: Context, lm: LocationManager): Location? {
        if (Build.VERSION.SDK_INT < 30) return null
        val providers = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) providers += LocationManager.FUSED_PROVIDER
        providers += listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        val provider = providers.firstOrNull { runCatching { it == LocationManager.FUSED_PROVIDER || lm.isProviderEnabled(it) }.getOrDefault(false) } ?: return null
        return withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine { cont ->
                val sig = CancellationSignal()
                cont.invokeOnCancellation { sig.cancel() }
                try {
                    lm.getCurrentLocation(provider, sig, ContextCompat.getMainExecutor(ctx)) { loc ->
                        if (cont.isActive) cont.resume(loc)
                    }
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    suspend fun currentFix(ctx: Context, now: Long = System.currentTimeMillis()): Pair<Double, Double>? {
        val p = Prefs.get(ctx)
        val nowElapsed = SystemClock.elapsedRealtimeNanos()
        val fine = ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (fine || coarse) {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val fresh = requestCurrent(ctx, lm)
            if (fresh != null && locIsFresh(fresh, now, nowElapsed)) {
                Prefs.setLastFix(p, fresh.latitude, fresh.longitude, fresh.time, fresh.elapsedRealtimeNanos, if (fresh.hasAccuracy()) fresh.accuracy else null)
                return fresh.latitude to fresh.longitude
            }
            // 0.8.1 (Gemini): FUSED only on API 31+ (as currentFix's provider list)
            val best = (if (Build.VERSION.SDK_INT >= 31) listOf(LocationManager.FUSED_PROVIDER) else emptyList<String>()).plus(listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)).mapNotNull { prov ->
                runCatching { lm.getLastKnownLocation(prov) }.getOrNull()
            }.minByOrNull { locationAgeMs(it, nowElapsed) }
            if (best != null && locIsFresh(best, now, nowElapsed)) {
                Prefs.setLastFix(p, best.latitude, best.longitude, best.time, best.elapsedRealtimeNanos, if (best.hasAccuracy()) best.accuracy else null)
                return best.latitude to best.longitude
            }
        }
        val stored = Prefs.lastFix(p) ?: return null
        return if (storedIsFresh(stored, now, nowElapsed)) stored.lat to stored.lon else null
    }

    fun parseFeatureCollection(raw: String): List<JSONObject>? = runCatching {
        val arr = JSONObject(raw).optJSONArray("features") ?: JSONArray()
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }.getOrNull()

    suspend fun poll(ctx: Context): AlertWatch.Verdict? = AlertWatch.singleFlight { pollLocked(ctx) }

    private suspend fun pollLocked(ctx: Context): AlertWatch.Verdict? {
        val prefs = Prefs.get(ctx)
        if (!Prefs.warnAlertsOn(prefs)) return null
        val now = System.currentTimeMillis()
        val places = Prefs.places(prefs)
        val pts = AlertWatch.pollPoints(currentFix(ctx, now), Prefs.lastFix(prefs), places, now)
        Prefs.setLastTry(prefs, now, if (pts.isEmpty()) "skipped: no location and no saved place" else "asked NWS for ${pts.joinToString { it.name }}")
        if (pts.isEmpty()) {
            // No usable location and no saved places: nothing to query. Do not wipe seen.
            return AlertWatch.Verdict(emptyList(), emptyList(), emptyList(), Prefs.seen(prefs), now < Prefs.stormUntil(prefs), Prefs.stormUntil(prefs))
        }
        val events = AlertWatch.notifyEvents(Prefs.includeSvrFfw(prefs))
        val parts = ArrayList<AlertWatch.Scan>()
        var failed = false; val failedAt = ArrayList<String>()
        for (pt in pts) {
            try {
                val raw = Net.getAlert(AlertWatch.pointUrl(pt.lat, pt.lon))
                val feats = parseFeatureCollection(raw)
                if (feats == null) { failed = true; failedAt += pt.name }
                else parts += AlertWatch.scanPoint(feats, pt, now, events)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true; failedAt += pt.name }
        }
        // 0.8.1 (Gemini M4): a partial failure is said in the report's lastTry note
        AlertWatch.tryNote(pts.map { it.name }, failedAt)?.let { Prefs.setLastTry(prefs, now, it) }
        if (parts.isEmpty() && failed) {
            Prefs.setLastTry(prefs, now, "failed: NWS not reached")
            // No information: keep notifications and seen as they are.
            return AlertWatch.Verdict(emptyList(), emptyList(), emptyList(), Prefs.seen(prefs), now < Prefs.stormUntil(prefs), Prefs.stormUntil(prefs))
        }
        val scan = AlertWatch.mergeScans(parts)
        val v = AlertWatch.decide(scan, Prefs.seen(prefs), now, Prefs.stormUntil(prefs), complete = !failed)
        persistThenNotify(prefs, v, now) { notify(ctx, it) }
        if (v.storm) StormService.start(ctx) else StormService.stop(ctx)
        return v
    }

    /** v0.4.5 (parked item): the poll result is committed to disk (Prefs.commitPoll, synchronous) BEFORE any notice is
     *  posted, so a process kill right after the alarm cannot leave the warning "unseen" and ring it again. If the write
     *  fails the notices are still posted (a repeat ring beats a missed one). Returns whether the write succeeded. */
    fun persistThenNotify(prefs: android.content.SharedPreferences, v: AlertWatch.Verdict, now: Long, notify: (AlertWatch.Verdict) -> Unit): Boolean {
        val ok = runCatching { Prefs.commitPoll(prefs, v.seen, v.stormUntil, now) }.getOrDefault(false)
        notify(v)
        return ok
    }

    fun ignoringBattery(ctx: Context): Boolean {
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }
    fun batterySettingsIntent(ctx: Context): Intent {
        val req = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData("package:${ctx.packageName}".toUri())
        return if (req.resolveActivity(ctx.packageManager) != null) req
        else Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    }
    fun openBatterySettings(ctx: Context) {
        try { ctx.startActivity(batterySettingsIntent(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: Exception) {
            try { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (_: Exception) {
                runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData("package:${ctx.packageName}".toUri())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
    }
    fun tornadoChannelSettingsIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, CH_TOR)

    fun notify(ctx: Context, v: AlertWatch.Verdict) {
        val nm = NotificationManagerCompat.from(ctx)
        if (ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            && Build.VERSION.SDK_INT >= 33) {
            // still try on older APIs; on 33+ without permission this is a no-op / throws SecurityException
        }
        for (id in v.cancelIds) runCatching { nm.cancel(id.hashCode()) }
        val torUsable = runCatching { torChannelUsable(ctx) }.getOrDefault(true)
        fun post(h: AlertWatch.Hit, silent: Boolean) {
            try { nm.notify(h.alertId.hashCode(), alertNotification(ctx, h, silent, if (h.loud) torUsable else true)) } catch (_: SecurityException) { }
        }
        for (h in v.ring) post(h, silent = false)
        for (h in v.refresh) post(h, silent = true)
        if (v.ring.any { it.loud }) {
            runCatching {
                val vib = ctx.getSystemService(Vibrator::class.java)
                vib?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 200, 600, 200, 800), -1))
            }
        }
    }

    /** v0.4.5: one warning notice, split out of [notify] so it is unit-tested (V045AndroidTest). Alarm polish: the app's
     *  own monochrome warning icon instead of Android's stock dialog icon, and loud (tornado / FFE) notices are fully
     *  visible on the lock screen (VISIBILITY_PUBLIC) — an official NWS warning is not private. Channel, category,
     *  priority and silent handling are unchanged from 0.4.4. */
    /** 0.8.5 (item 10): the tornado alarm channel when it can sound; if the user (or the system) turned it off or muted it,
     *  the warnings channel, so a Tornado Warning is never posted into a channel that makes no sound or no notice. */
    fun channelFor(loud: Boolean, torChannelUsable: Boolean) = if (loud && torChannelUsable) CH_TOR else CH_WARN
    fun torChannelUsable(ctx: Context): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return true
        var c = nm.getNotificationChannel(CH_TOR)
        if (c == null) { runCatching { createChannels(ctx) }; c = nm.getNotificationChannel(CH_TOR) }
        return c == null || c.importance >= NotificationManager.IMPORTANCE_DEFAULT
    }
    fun alertNotification(ctx: Context, h: AlertWatch.Hit, silent: Boolean, torUsable: Boolean = true): Notification {
        val ch = channelFor(h.loud, torUsable)
        val open = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(EXTRA_LAT, h.focusLat); putExtra(EXTRA_LON, h.focusLon); putExtra(EXTRA_HEAD, h.headline)
        }
        val pi = PendingIntent.getActivity(ctx, h.alertId.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val title = h.event + " · " + h.placeName
        val b = NotificationCompat.Builder(ctx, ch)
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle(title)
            .setContentText(h.headline)
            .setStyle(NotificationCompat.BigTextStyle().bigText(h.headline))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setCategory(if (h.loud) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_EVENT)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(if (h.loud) NotificationCompat.VISIBILITY_PUBLIC else NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(silent)
        if (silent) b.setSilent(true)
        return b.build()
    }

    /** v0.4.4 (BLK-4): run startForeground; on failure (Android 12+ background-start limits, a missing permission, …)
     *  record why and mark storm mode blocked instead of crashing. Returns true when the service is in the foreground. */
    fun startForegroundSafely(ctx: Context, now: Long = System.currentTimeMillis(), start: () -> Unit): Boolean {
        val p = Prefs.get(ctx)
        return try { start(); Prefs.setStormStartError(p, ""); true }
        catch (e: Exception) { recordStormStartFailure(ctx, now, e); false }
    }
    /** v0.4.4-r2 (MF-2): one place that records a storm-mode start failure (service side and caller side). */
    fun recordStormStartFailure(ctx: Context, now: Long, e: Exception) {
        val p = Prefs.get(ctx)
        Prefs.setStormBlocked(p, true)
        Prefs.setStormStartError(p, "${Logic.ct(now)}: ${e.javaClass.simpleName}${e.message?.let { ": " + it.take(120) } ?: ""}")
    }

    fun canNotify(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    fun hasBackgroundLocation(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 29 || ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
}

class AlertWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = try {
        AlertBg.poll(applicationContext); Result.success()
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { Result.retry() }
}

class StormService : Service() {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private var loop: Job? = null
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AlertBg.createChannels(this)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val note: Notification = NotificationCompat.Builder(this, AlertBg.CH_STORM)
            .setSmallIcon(R.drawable.ic_stat_radar)
            .setContentTitle("Watching for warnings")
            .setContentText("Checking official NWS alerts about every minute while a warning or tornado watch is nearby.")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .build()
        // v0.4.4 (BLK-4): a failed startForeground is recorded (Layers shows it), not a crash
        val fg = AlertBg.startForegroundSafely(this) {
            if (Build.VERSION.SDK_INT >= 34) startForeground(AlertBg.STORM_NOTE, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(AlertBg.STORM_NOTE, note)
        }
        if (!fg) { stopSelf(startId); return START_NOT_STICKY }
        if (loop?.isActive != true) loop = scope.launch {
            // v0.4.4 (P0-5): first poll within 2 s, unless the poll that started storm mode ran under 15 s ago
            var wait = AlertWatch.firstPollDelayMs(System.currentTimeMillis() - Prefs.lastPollAt(Prefs.get(this@StormService)))
            while (isActive) {
                delay(wait); wait = AlertWatch.STORM_MS
                val v = try { AlertBg.poll(this@StormService) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                if (v != null && !v.storm) { stop(this@StormService); break }
            }
        }
        return START_STICKY
    }
    override fun onDestroy() { job.cancel(); super.onDestroy() }
    companion object {
        /** [launch] is the platform call (a test passes one that throws, as Android 12+ does for a background start). */
        fun start(ctx: Context, launch: (Context, Intent) -> Unit = { c, i -> ContextCompat.startForegroundService(c, i) }) {
            if (!Prefs.warnAlertsOn(Prefs.get(ctx))) return
            val i = Intent(ctx, StormService::class.java)
            try {
                launch(ctx, i)
                Prefs.setStormBlocked(Prefs.get(ctx), false)
            } catch (e: Exception) {
                // v0.4.4-r2 (MF-2): the likeliest failure (background start from the 15-min worker) is recorded too
                AlertBg.recordStormStartFailure(ctx, System.currentTimeMillis(), e)
            }
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, StormService::class.java)) }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (Prefs.warnAlertsOn(Prefs.get(ctx))) AlertBg.ensure(ctx)
    }
}
