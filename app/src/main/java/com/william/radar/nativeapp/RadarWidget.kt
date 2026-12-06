package com.william.radar.nativeapp

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.widget.RemoteViews
import java.io.File

/** 0.8.0-beta (C3): home-screen widget. Battery: it never downloads or polls; the app writes a small thumbnail of the
 *  newest loop frame when it saves the loop (RadarVm.saveSnap, already throttled) and the storm timer when it changes,
 *  then asks the widget to redraw. The system's hourly update only re-reads those files (for the "old" labels).
 *  0.8.1 (Claude r1 + Gemini r1): the timer is stored with an ABSOLUTE ETA and worded when the widget draws (short,
 *  staleness first, "as of" after 5 min with the date when not today); the thumbnail carries a radar-centre dot, the
 *  timer place's dot and one 230 km range ring (drawn locally, nothing downloaded); it is written only when a widget is
 *  placed, into [dir] (the app's cache folder, set by Caches.init); redraws decode once for all widget ids. */
class RadarWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) { if (ids.isNotEmpty()) { mgr.updateAppWidget(ids, views(ctx)); scheduleRedraw(ctx) } }
    /** 0.8.2 (Claude r2 H1): the inexact alarm below redraws the widget without the app (stale marking, passed ETA). */
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ACTION_REDRAW) { super.onReceive(ctx, intent); return }
        val pr = goAsync()
        if (pr == null) refresh(ctx) else Thread { try { refresh(ctx) } finally { pr.finish() } }.start()
    }
    /** 0.8.3 (Gemini r3 M2): the last widget went away: no alarm, and no old thumbnail to greet a re-added widget. */
    override fun onDisabled(ctx: Context) { cancelRedraw(ctx); runCatching { thumbFile(dir ?: ctx.cacheDir).delete() }; super.onDisabled(ctx) }

    companion object {
        const val THUMB = "widget-thumb.png"
        const val THUMB_MAX_PX = 320
        /** Older than this, the time line says how old the frame is. */
        const val OLD_MS = 30 * 60_000L
        /** 0.8.3 (Claude r3 M2): "(old)" when the storm-track volume is older than the app's own track limit (RadarVm.STORM_STALE_MS,
         *  20 min; 0.8.2: 5 min after the stamp, which radar cadence of 4.5–10 min trips on fresh data). */
        const val TIMER_STALE_MS = 20 * 60_000L
        /** 0.8.3 (Claude r3 S2): an untracked "now" from a product older than this says "as of h:mm". */
        const val NEW_CELL_ASOF_MS = 10 * 60_000L
        const val ACTION_REDRAW = "com.william.radar.nativeapp.WIDGET_REDRAW"
        /** 0.8.2: the place dot is rewritten (and the widget redrawn) only when the place moved this far. */
        const val DOT_MOVE_KM = 1.0
        /** 0.8.2: the clock used for drawing and alarms (tests set it). */
        @Volatile internal var clock: () -> Long = { System.currentTimeMillis() }
        /** 0.8.1: the one range ring on the thumbnail (WSR-88D reflectivity reach, km). */
        const val RING_KM = 40.0   // 0.8.5: 40% of the archive tile's ±100 km half width (was 230 = half of ±460)
        /** 0.8.1 (Claude r1 M7): the thumbnail's folder, set from the app's cache folder by Caches.init. */
        @Volatile var dir: File? = null
        fun thumbFile(cacheDir: File) = File(cacheDir, THUMB)
        /** Top line: radar + newest frame time (+ age when old), or a hint before any loop was saved. */
        fun timeLine(site: String, scanMs: Long, now: Long): String {
            if (scanMs <= 0L || site.isEmpty()) return "Red Dirt Radar · open the app to load radar"
            val age = now - scanMs
            val old = if (age > OLD_MS) " · ${if (age < 2 * 3_600_000L) "${age / 60_000L} min" else "${age / 3_600_000L} h"} old" else ""
            return "$site ${Logic.ct(scanMs)}$old"
        }
        /** The saved timer (what the app computed at [at]); [etaMs] / [head] set for an ETA (and for a NONE with a tracked window). */
        data class Saved(val kind: String, val text: String, val head: String, val etaMs: Long, val at: Long, val vol: Long = -1L)
        private val CT_ZONE = java.time.ZoneId.of("America/Chicago")
        /** Clock time of [ms], with the date when it is not today (CT). */
        fun clockAt(ms: Long, now: Long): String {
            val day = java.time.Instant.ofEpochMilli(ms).atZone(CT_ZONE).toLocalDate()
            return if (day == java.time.Instant.ofEpochMilli(now).atZone(CT_ZONE).toLocalDate()) Logic.ct(ms)
            else java.time.format.DateTimeFormatter.ofPattern("MMM d h:mm a", java.util.Locale.US).withZone(CT_ZONE).format(java.time.Instant.ofEpochMilli(ms)) + " CT"
        }
        /** Bottom line, worded at draw time. 0.8.2 (Claude r2 H1): it ALWAYS starts with the time the app computed it
         *  ("9:30 PM CT: …", with the date when not today), uses clock-time ETAs (never "in ~N min"), and says "(old)" after 5 min. */
        fun timerLine(s: Saved?, now: Long): String {
            if (s == null || s.text.isEmpty()) return "Storm timer: turn on storm tracks"
            val st = Logic.pollStamp(s.at, now)
            // 0.8.3: "(old)" by the age of the storm-track volume (stamp when unknown); never on the "set a place" prompt
            val old = s.text != NO_PLACE.text && now - (if (s.vol > 0L) s.vol else s.at) > TIMER_STALE_MS
            val pre = if (old && !st.endsWith(")")) "$st (old): " else "$st: "
            val core = when {
                s.kind == StormTimer.Kind.ETA.name && s.etaMs > 0L && s.head.isNotEmpty() -> when {
                    StormTimer.NO_TRACK_TXT in s.text ->
                        if (s.vol > 0L && now - s.vol > NEW_CELL_ASOF_MS && " at " in s.head) "New cell near ${s.head.substringAfter(" at ")} as of ${clockAt(s.vol, now)}, no track yet"
                        else "${s.head} now, no track yet (rough)"
                    s.etaMs - s.at <= 2 * 60_000L -> "${s.head} now (rough)"
                    now >= s.etaMs -> "${s.head} was due ~${clockAt(s.etaMs, now)} (rough)"   // 0.8.3 (r3 S1): the ETA alarm changes the words
                    else -> "${s.head} ~${clockAt(s.etaMs, now)} (rough)"
                }
                s.kind == StormTimer.Kind.NONE.name && s.etaMs > 0L && s.head.isNotEmpty() -> "${s.head} through ~${clockAt(s.etaMs, now)}"
                else -> s.text
            }
            return pre + core
        }
        fun loadTimer(ctx: Context): Saved? { val p = Prefs.get(ctx); val t = p.getString("widgetTimer", "") ?: ""
            return if (t.isEmpty()) null else Saved(p.getString("widgetTimerKind", "") ?: "", t, p.getString("widgetTimerHead", "") ?: "", p.getLong("widgetTimerEta", 0L), p.getLong("widgetTimerAt", 0L), p.getLong("widgetTimerVol", -1L)) }
        /** 0.8.2 (Claude r2 S2): with storm tracks on but no place and no location the widget says so (0.8.1: "turn on storm tracks"). */
        val NO_PLACE = StormTimer.Verdict(StormTimer.Kind.UNKNOWN, "Set a place or turn on location")
        fun toSave(v: StormTimer.Verdict?, stormsWanted: Boolean, hasPlace: Boolean): StormTimer.Verdict? = v ?: if (stormsWanted && !hasPlace) NO_PLACE else null
        /** No write at startup before storm tracks are configured (0.8.0 wrote "" for a moment). */
        fun shouldSave(v: StormTimer.Verdict?, stormsWanted: Boolean): Boolean = v != null || !stormsWanted
        /** What makes a saved timer "changed" (0.8.2): kind, head, absolute ETA, and the words only when there is no head.
         *  Minute-only text ticks ("in ~N min", the horizon) are not changes. */
        fun sig(v: StormTimer.Verdict?): List<Any>? = v?.let { listOf(it.kind, it.head, minuteOf(it.etaMs ?: 0L), if (it.head.isEmpty()) it.text else "") }
        /** 0.8.3 (Claude r3 M1): ETAs are compared to the minute (GPS nudges move one by seconds). */
        fun minuteOf(ms: Long): Long = (ms + 30_000L) / 60_000L
        /** 0.8.3 (Claude r3 S4): with no saved place and location on, nothing is stored (NO_PLACE, dot cleared) until the first fix attempt resolved. */
        fun hasPlaceOrPending(hasPlace: Boolean, locResolved: Boolean): Boolean = hasPlace || !locResolved
        /** Store the app's timer. [volMs] = the storm-track volume it came from. 0.8.2 (Gemini r2 M1): written (and [Saved.at]
         *  re-stamped) ONLY when kind / head / ETA / volume / words-without-head changed; unchanged data never rewrites Prefs
         *  or asks for a redraw, however old it is. True = redraw. */
        fun saveTimer(ctx: Context, v: StormTimer.Verdict?, volMs: Long?, now: Long = System.currentTimeMillis()): Boolean {
            val p = Prefs.get(ctx); val kind = v?.kind?.name ?: ""; val head = v?.head ?: ""; val eta = v?.etaMs ?: 0L; val text = v?.text ?: ""
            val same = p.getString("widgetTimerKind", "") == kind && p.getString("widgetTimerHead", "") == head && minuteOf(p.getLong("widgetTimerEta", 0L)) == minuteOf(eta) &&
                p.getLong("widgetTimerVol", -1L) == (volMs ?: -1L) && (head.isNotEmpty() || p.getString("widgetTimer", "") == text)
            if (same) return false
            // 0.8.3 (Gemini r3 M1b): the same volume keeps the stamp, so an old volume crossing a verdict boundary never looks fresh
            val keepAt = volMs != null && p.getLong("widgetTimerVol", -1L) == volMs && p.getLong("widgetTimerAt", 0L) > 0L
            p.edit().putString("widgetTimer", text).putString("widgetTimerKind", kind).putString("widgetTimerHead", head)
                .putLong("widgetTimerEta", eta).putLong("widgetTimerAt", if (keepAt) p.getLong("widgetTimerAt", now) else now).putLong("widgetTimerVol", volMs ?: -1L).apply()
            return true
        }
        /** 0.8.2 (Gemini r2 M3): the timer place's dot. Rewritten / cleared only when it moved ≥ [DOT_MOVE_KM] or went away; true = redraw. */
        fun savePlaceDot(ctx: Context, lat: Double?, lon: Double?): Boolean {
            val p = Prefs.get(ctx); val oLat = p.getFloat("widgetPlaceLat", Float.NaN); val oLon = p.getFloat("widgetPlaceLon", Float.NaN)
            val had = !oLat.isNaN() && !oLon.isNaN()
            if (lat == null || lon == null) { if (!had) return false; p.edit().remove("widgetPlaceLat").remove("widgetPlaceLon").apply(); return true }
            if (had && StormTimer.gcKm(oLat.toDouble(), oLon.toDouble(), lat, lon) < DOT_MOVE_KM) return false
            p.edit().putFloat("widgetPlaceLat", lat.toFloat()).putFloat("widgetPlaceLon", lon.toFloat()).apply(); return true
        }
        /** 0.8.2 (Gemini r2 M2): a widget is placed but its thumbnail is missing → one write is allowed on resume. */
        fun thumbWanted(placed: Boolean, thumbExists: Boolean): Boolean = placed && !thumbExists
        /** When the next redraw is due without the app: the volume going "(old)", the ETA passing ("was due"), an untracked cell's "as of" wording. */
        fun nextRedraw(s: Saved?, now: Long): Long? {
            if (s == null || s.text.isEmpty() || s.text == NO_PLACE.text) return null   // 0.8.3: the prompt is never "old"
            val untracked = StormTimer.NO_TRACK_TXT in s.text
            return listOfNotNull((if (s.vol > 0L) s.vol else s.at) + TIMER_STALE_MS + 1_000L,
                s.etaMs.takeIf { s.kind == StormTimer.Kind.ETA.name && it > 0L && it - s.at > 2 * 60_000L && !untracked },   // "was due" wording
                (s.vol + NEW_CELL_ASOF_MS + 1_000L).takeIf { untracked && s.vol > 0L }).filter { it > now }.minOrNull()
        }
        internal fun redrawIntent(ctx: Context) = PendingIntent.getBroadcast(ctx, 1, Intent(ctx, RadarWidget::class.java).setAction(ACTION_REDRAW),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        /** The cheap redraw alarm: INEXACT (no exact-alarm permission), not waking, and only while a widget is placed. Returns its time. */
        fun scheduleRedraw(ctx: Context, now: Long = clock()): Long? {
            val am = ctx.getSystemService(AlarmManager::class.java) ?: return null
            val at = nextRedraw(loadTimer(ctx), now)
            if (at == null || !placed(ctx)) { am.cancel(redrawIntent(ctx)); return null }
            am.setAndAllowWhileIdle(AlarmManager.RTC, at, redrawIntent(ctx)); return at
        }
        fun cancelRedraw(ctx: Context) { ctx.getSystemService(AlarmManager::class.java)?.cancel(redrawIntent(ctx)) }
        /** Pixel of (lat, lon) on a [w]×[h] thumbnail of the lite tile around (rLat, rLon); null = off the image. */
        fun thumbXY(lat: Double, lon: Double, rLat: Double, rLon: Double, w: Int, h: Int): Pair<Float, Float>? {
            val t = LoopTiers.liteTile(rLat, rLon)
            val x = ((lon - t.west) / (t.east - t.west) * w).toFloat(); val y = ((t.north - lat) / (t.north - t.south) * h).toFloat()
            return if (x in 0f..w.toFloat() && y in 0f..h.toFloat()) x to y else null
        }
        fun ringPx(w: Int): Float = (RING_KM / LoopTiers.LITE_KM * w / 2).toFloat()
        /** Decoded thumbnail with the radar dot, ring and place dot (off the main thread; null = none saved). */
        fun loadThumb(ctx: Context): Bitmap? {
            val f = thumbFile(dir ?: ctx.cacheDir); if (!f.isFile) return null
            val b = runCatching { BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inMutable = true }) }.getOrNull() ?: return null
            val p = Prefs.get(ctx); val rLat = p.getFloat("widgetLat", Float.NaN).toDouble(); val rLon = p.getFloat("widgetLon", Float.NaN).toDouble()
            if (rLat.isNaN() || rLon.isNaN()) return b
            runCatching {
                val c = Canvas(b); val w = b.width; val h = b.height
                val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f; color = Color.argb(150, 200, 210, 225) }
                val dot = Paint(Paint.ANTI_ALIAS_FLAG)
                c.drawCircle(w / 2f, h / 2f, ringPx(w), ring)
                dot.color = Color.WHITE; c.drawCircle(w / 2f, h / 2f, 3f, dot)
                val pLat = p.getFloat("widgetPlaceLat", Float.NaN).toDouble(); val pLon = p.getFloat("widgetPlaceLon", Float.NaN).toDouble()
                if (!pLat.isNaN() && !pLon.isNaN()) thumbXY(pLat, pLon, rLat, rLon, w, h)?.let { (x, y) -> dot.color = Color.rgb(255, 216, 74); c.drawCircle(x, y, 4f, dot) }
            }
            return b
        }
        fun views(ctx: Context, now: Long = clock(), thumb: Bitmap? = loadThumb(ctx)): RemoteViews {
            val p = Prefs.get(ctx)
            val rv = RemoteViews(ctx.packageName, R.layout.widget_radar)
            rv.setTextViewText(R.id.widget_time, timeLine(p.getString("widgetSite", "") ?: "", p.getLong("widgetScan", 0L), now))
            rv.setTextViewText(R.id.widget_timer, timerLine(loadTimer(ctx), now))
            if (thumb != null) rv.setImageViewBitmap(R.id.widget_img, thumb) else rv.setImageViewResource(R.id.widget_img, R.mipmap.ic_launcher)
            val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            rv.setOnClickPendingIntent(R.id.widget_root, open)
            return rv
        }
        fun ids(ctx: Context): IntArray = runCatching { AppWidgetManager.getInstance(ctx)?.getAppWidgetIds(ComponentName(ctx, RadarWidget::class.java)) }.getOrNull() ?: IntArray(0)
        /** 0.8.1 (Gemini): is any widget placed? (thumbnail work is skipped when not) */
        fun placed(ctx: Context): Boolean = ids(ctx).isNotEmpty()
        /** Redraw every placed widget with ONE decode (no-op when none is placed). Call off the main thread. */
        fun refresh(ctx: Context): Boolean {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return false
            val ids = ids(ctx); if (ids.isEmpty()) { cancelRedraw(ctx); return false }
            mgr.updateAppWidget(ids, views(ctx)); scheduleRedraw(ctx); return true
        }
        /** 0.8.1: the thumbnail into [dir] (false when the folder is not set yet). */
        fun saveThumb(img: LiteImage): Boolean = dir?.let { writeThumb(img, thumbFile(it)) } ?: false
        /** Thumbnail of a loop frame: decoded, scaled to ≤ [THUMB_MAX_PX] over the app's dark map colour, PNG. 0.8.1
         *  (Claude r1 / Gemini): drawn scaled straight from the source (no third bitmap), both bitmaps recycled and the
         *  .tmp deleted on any failure. */
        fun writeThumb(img: LiteImage, out: File): Boolean {
            var src: Bitmap? = null; var dst: Bitmap? = null; val tmp = File(out.path + ".tmp"); var ok = false
            try {
                val px = img.decodeInto(IntArray(img.w * img.h))
                val sB = Bitmap.createBitmap(px, img.w, img.h, Bitmap.Config.ARGB_8888); src = sB
                val s = minOf(1f, THUMB_MAX_PX.toFloat() / maxOf(img.w, img.h))
                val w = maxOf(1, (img.w * s).toInt()); val h = maxOf(1, (img.h * s).toInt())
                val dB = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); dst = dB
                Canvas(dB).apply { drawColor(Color.rgb(12, 16, 22)); drawBitmap(sB, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG)) }
                tmp.outputStream().use { if (!dB.compress(Bitmap.CompressFormat.PNG, 100, it)) error("png") }
                ok = tmp.renameTo(out)
            } catch (_: Exception) { ok = false
            } finally { src?.recycle(); dst?.recycle(); if (!ok) tmp.delete() }
            return ok
        }
    }
}
