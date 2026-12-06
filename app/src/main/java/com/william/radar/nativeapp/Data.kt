package com.william.radar.nativeapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AlertInfo(val event: String, val headline: String, val severity: String, val area: String,
                     val expires: String, val description: String, val instruction: String, val color: String)

/** v0.3.6 (F1): HTTP failures carry their status so callers can tell a 404 (file rotated out) from a network error. */
class HttpError(val code: Int) : RuntimeException("HTTP $code")

object Net {
    /** v0.4.4 (P0-10 prep): bytes of app HTTP bodies received (Level II, alerts, storms, SPC, motion), for the MB-per-hour
     *  line of the diagnostic report. MapLibre's own tile traffic is not counted. */
    val rxBytes = java.util.concurrent.atomic.AtomicLong()
    /** r3 (Gemini): up to 12 idle connections kept 5 min (OkHttp's default is 5), so 4 chunk GETs + 3 archive Range
     *  reads + alerts / tiles do not open new TLS connections every poll. */
    val pool = okhttp3.ConnectionPool(POOL_IDLE, 5, TimeUnit.MINUTES)
    const val POOL_IDLE = 12
    val http: OkHttpClient = OkHttpClient.Builder().connectionPool(pool).connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    /** Shorter timeouts for background alert point queries so a hung call cannot hold the poll lock for minutes. */
    val alertsHttp: OkHttpClient = http.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    /** NWS asks for contact info in the User-Agent (api.weather.gov docs); this is William's Grok Bot inbox. */
    val UA = "RedDirtRadar/${BuildConfig.VERSION_NAME} (personal storm-spotting app; contact: trey1979@mail.grokbot.com)"
    /** v0.3.2 (review finding 4): runs a blocking OkHttp call on the IO pool, but tied to the coroutine. Cancelling the
     *  caller (site switch, product switch, app leaving the screen) cancels the HTTP call, which aborts a pending connect,
     *  header wait or body read at once (v0.3.1 kept the socket busy until it finished or hit the 30 s read timeout). */
    suspend fun <T> call(req: Request, read: (okhttp3.Response) -> T): T = call(http, req, read)
    suspend fun <T> call(client: OkHttpClient, req: Request, read: (okhttp3.Response) -> T): T = coroutineScope {
        val c = client.newCall(req)
        // watcher child: when this scope is cancelled it runs its finally at once and cancels the socket work
        val watch = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { c.cancel() } }
        try { withContext(Dispatchers.IO) { c.execute().use(read) } }
        catch (e: java.io.IOException) { ensureActive(); throw e }      // a cancel-induced IOException surfaces as CancellationException
        finally { watch.cancel() }
    }
    suspend fun get(url: String, accept: String = "application/json"): String = get(http, url, accept)
    suspend fun getAlert(url: String, accept: String = "application/geo+json"): String = get(alertsHttp, url, accept)
    private suspend fun get(client: OkHttpClient, url: String, accept: String): String =
        call(client, Request.Builder().url(url).header("User-Agent", UA).header("Accept", accept).build()) { r ->
            if (!r.isSuccessful) throw HttpError(r.code); r.body.string().also { rxBytes.addAndGet(r.body.contentLength().takeIf { n -> n >= 0 } ?: it.length.toLong()) } }
    /** HTTP Range GET → (bytes, total object size or null). */
    suspend fun range(url: String, from: Long, to: Long): Pair<ByteArray, Long?> =
        call(Request.Builder().url(url).header("User-Agent", UA).header("Range", "bytes=$from-$to").build()) { r ->
            if (r.code == 416) return@call ByteArray(0) to from
            if (!r.isSuccessful) throw HttpError(r.code)
            // v0.3.6.2: the bytes are appended to what is held, so they must start exactly at `from` (Logic.rangeBody)
            Logic.rangeBody(r.code, r.header("Content-Range"), r.body.bytes().also { rxBytes.addAndGet(it.size.toLong()) }, from) }
    suspend fun bytes(url: String): ByteArray =
        call(Request.Builder().url(url).header("User-Agent", UA).build()) { r -> if (!r.isSuccessful) throw HttpError(r.code); r.body.bytes().also { rxBytes.addAndGet(it.size.toLong()) } }
}

object Alerts {
    private val zoneCache = HashMap<String, JSONObject?>()
    /** Builds a GeoJSON FeatureCollection string of all alerts; alerts without geometry use their zone shapes (cached, capped).
     *  v0.3.6.1: the query asks for actual alerts/updates only (no cancels), and `collection` drops cancelled, replaced
     *  and expired ones on the client as well. Zone shapes of warnings and watches are fetched before any others (the
     *  60-zone cap used to be able to starve a watch), and a failed zone fetch is retried once in the same load. */
    suspend fun load(state: String, now: Long = System.currentTimeMillis()): Pair<String, Int> = withContext(Dispatchers.Default) {
        val j = JSONObject(Net.get(Logic.alertsUrl(state), "application/geo+json"))
        val feats = j.getJSONArray("features")
        val list = (0 until feats.length()).map { feats.getJSONObject(it) }
        val need = zonesToFetch(list, now) { z -> synchronized(zoneCache) { zoneCache.containsKey(z) } }
        val gate = kotlinx.coroutines.sync.Semaphore(8)
        suspend fun fetchAll(zs: List<String>) = coroutineScope { zs.map { z -> async { gate.withPermit {
            try { val g = JSONObject(Net.get(z, "application/geo+json")).optJSONObject("geometry"); synchronized(zoneCache) { zoneCache[z] = g } }
            catch (e: CancellationException) { throw e } catch (_: Exception) { } } } }.awaitAll() }
        fetchAll(need)
        val failed = need.filter { synchronized(zoneCache) { !zoneCache.containsKey(it) } }
        if (failed.isNotEmpty()) { kotlinx.coroutines.delay(1500); fetchAll(failed) }       // one retry; the next refresh retries again
        collection(list, now, { z -> synchronized(zoneCache) { zoneCache.containsKey(z) } }) { z -> synchronized(zoneCache) { zoneCache[z] } } to feats.length()
    }
    /** v0.3.6.1: an alert that is still in force: not a Cancel, not superseded (replacedBy), not past `expires`. */
    fun live(p: JSONObject, now: Long): Boolean {
        if (p.optString("messageType").equals("Cancel", true)) return false
        val rb = p.opt("replacedBy"); if (rb != null && rb != JSONObject.NULL && rb.toString().isNotBlank() && rb.toString() != "[]") return false
        val ex = Logic.isoMs(p.optString("expires")); return ex == null || ex >= now
    }
    /** Zones to fetch, warnings first, then watches, then the rest, capped at `cap` (v0.3.6.1, must-fix 2). */
    fun zonesToFetch(list: List<JSONObject>, now: Long, cap: Int = 60, cached: (String) -> Boolean): List<String> =
        list.filter { it.opt("geometry") !is JSONObject && live(it.getJSONObject("properties"), now) }
            .sortedBy { val ev = it.getJSONObject("properties").optString("event"); when { ev.endsWith("Warning") -> 0; ev.endsWith("Watch") -> 1; else -> 2 } }
            .flatMap { f -> zonesOf(f.getJSONObject("properties")) }.distinct().filter { !cached(it) }.take(cap)
    private fun zonesOf(p: JSONObject): List<String> = p.optJSONArray("affectedZones")?.let { z -> (0 until z.length()).map { z.getString(it) } } ?: emptyList()
    /** VTEC "phenomena.significance.ETN" (e.g. "TO.A.0701"), the same for every office issuing one watch; null if none. */
    fun vtecKey(p: JSONObject): String? {
        val v = p.optJSONObject("parameters")?.optJSONArray("VTEC")?.optString(0) ?: return null
        return Regex("""/[A-Z]\.[A-Z]{3}\.[A-Z]{4}\.([A-Z]{2})\.([A-Z])\.(\d{4})\.""").find(v)?.let { "${it.groupValues[1]}.${it.groupValues[2]}.${it.groupValues[3]}" }
    }
    /** Office- and year-qualified VTEC for warning dedupe, e.g. KTSA.TO.W.0012.2026. vtecKey stays office-less so a watch issued by two offices still dissolves as one outline. ETNs reset on January 1.
     *  v0.4.3: the year comes from the VTEC *end* time. NWS writes the begin time as 000000T0000Z on every
     *  CON/EXT/etc. update once the warning is in effect, so a begin-year key turned the first update into .2000 and it re-rang.
     *  If the end is also zeros, fall back to the begin year, then to sent / effective. */
    fun vtecOfficeKey(p: JSONObject): String? {
        val v = p.optJSONObject("parameters")?.optJSONArray("VTEC")?.optString(0) ?: return null
        val m = Regex("""/[A-Z]\.[A-Z]{3}\.([A-Z]{4})\.([A-Z]{2})\.([A-Z])\.(\d{4})\.(\d{6})T\d{4}Z-(\d{6})T\d{4}Z/""").find(v) ?: return null
        fun yearOf(yymmdd: String): Int? {
            if (yymmdd == "000000" || yymmdd.length < 2) return null
            val yy = yymmdd.take(2).toIntOrNull() ?: return null
            if (yy !in 1..99) return null
            return 2000 + yy
        }
        val year = yearOf(m.groupValues[6]) ?: yearOf(m.groupValues[5]) ?: isoYear(p.optString("sent")).takeIf { it != 0 }
            ?: isoYear(p.optString("effective")).takeIf { it != 0 } ?: return null
        return "${m.groupValues[1]}.${m.groupValues[2]}.${m.groupValues[3]}.${m.groupValues[4]}.$year"
    }
    private fun isoYear(s: String): Int = Regex("""^(\d{4})""").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    /** v0.3.2 (review finding 1): features are written lowest draw priority first and carry "z" (Logic.alertZ), which
     *  the fill and line layers also use as their sort key, so a Tornado Warning always paints on top of an overlapping
     *  watch or advisory (v0.3.1 wrote them most-severe-first, so later watches covered warnings). */
    /** v0.3.6.1 (must-fix 1/2): cancelled, replaced and expired alerts are dropped (`live`). A zone-based alert is
     *  dissolved into one outline only once every one of its zones has loaded; until then each loaded zone is drawn on
     *  its own with "loading" = 1 (a half-loaded dissolve drew a wrong watch outline). Watches with the same VTEC
     *  phenomena/significance/ETN from several offices (Watch 701 from OUN and TSA) are dissolved together, so the
     *  outline has no seam at the office border. `loaded(z)` false = not fetched yet (`zone(z)` null after a load =
     *  no geometry). `now` = Long.MIN_VALUE skips the expiry check (fixtures replayed at any time). */
    fun collection(list: List<JSONObject>, now: Long = Long.MIN_VALUE, loaded: (String) -> Boolean = { true }, zone: (String) -> JSONObject?): String {
        val out = JSONArray()
        val alive = list.filter { live(it.getJSONObject("properties"), now) }
        // one group per watch ETN across offices; everything else is its own group
        val groups = LinkedHashMap<String, MutableList<JSONObject>>()
        for (f in alive) { val p = f.getJSONObject("properties")
            val k = if (f.opt("geometry") !is JSONObject && p.optString("event").endsWith("Watch")) vtecKey(p)?.let { "W:$it" } else null
            groups.getOrPut(k ?: "F:${groups.size}:${p.optString("id")}") { ArrayList() } += f }
        for (g0 in groups.values.sortedBy { Logic.alertZ(it[0].getJSONObject("properties").optString("event")) }) {
            val f = g0[0]; val p = f.getJSONObject("properties"); val ev = p.optString("event")
            val area = g0.map { it.getJSONObject("properties").optString("areaDesc") }.filter { it.isNotBlank() }.distinct().joinToString("; ")
            val props = JSONObject().put("event", ev).put("warn", if (ev.endsWith("Warning")) 1 else 0).put("cls", MapStyle.cls(ev)).put("watch", if (ev.endsWith("Watch")) 1 else 0).put("headline", p.optString("headline"))
                .put("severity", p.optString("severity")).put("area", area)
                .put("expires", g0.map { it.getJSONObject("properties").optString("expires") }.maxOrNull() ?: "").put("description", p.optString("description"))
                .put("instruction", p.optString("instruction")).put("color", Logic.alertColor(ev))
                .put("rank", Logic.alertRank(ev)).put("z", Logic.alertZ(ev)).put("msg", p.optString("messageType"))
            val g = f.opt("geometry")
            if (g is JSONObject) { out.put(JSONObject().put("type", "Feature").put("geometry", g).put("properties", props)); continue }
            val zs = g0.flatMap { zonesOf(it.getJSONObject("properties")) }.distinct()
            if (zs.isEmpty()) continue
            val shapes = zs.filter(loaded).mapNotNull { zone(it) }
            val all = zs.all(loaded)
            // v0.3.6: one dissolved outline per zone-based alert (watches, advisories), not one outline per county
            val one = if (!all) null else if (shapes.size > 1) Dissolve.union(shapes) else shapes.firstOrNull()
            if (one != null) out.put(JSONObject().put("type", "Feature").put("geometry", one).put("properties", props))
            else for (s in shapes) out.put(JSONObject().put("type", "Feature").put("geometry", s).put("properties", JSONObject(props.toString()).put("loading", if (all) 0 else 1)))
        }
        return JSONObject().put("type", "FeatureCollection").put("features", out).toString()
    }
    fun info(p: com.google.gson.JsonObject): AlertInfo {
        fun s(k: String) = p.get(k)?.takeIf { !it.isJsonNull }?.asString ?: ""
        return AlertInfo(s("event"), s("headline"), s("severity"), s("area"), s("expires"), s("description"), s("instruction"), s("color"))
    }
}
