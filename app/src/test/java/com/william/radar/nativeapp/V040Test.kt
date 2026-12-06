package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** v0.4.0: places store, alert parse/match, dedupe, storm mode, header index, archive-key adoption. */
class V040Test {

    @Test fun versionIs040() {
        val g = File("build.gradle").readText()
        val vc = Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt()
        assertTrue("lineage vc=$vc", vc >= 21)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.4.0"))
    }

    @Test fun placeStoreRoundTripAndCap() {
        val empty = AlertWatch.parsePlaces(null)
        assertTrue(empty.isEmpty())
        var list = empty
        val a = AlertWatch.addPlace(list, "Home", 35.506, -97.747, "p1")!!
        assertEquals(1, a.size); assertEquals("Home", a[0].name)
        val json = AlertWatch.placesJson(a)
        assertEquals(a, AlertWatch.parsePlaces(json))
        assertEquals("Work", AlertWatch.nextName(a))
        var cur = a
        repeat(AlertWatch.MAX_PLACES - 1) { i ->
            cur = AlertWatch.addPlace(cur, "P$i", 35.5, -97.7, "x$i")!!
        }
        assertEquals(AlertWatch.MAX_PLACES, cur.size)
        assertNull("cap", AlertWatch.addPlace(cur, "Too many", 35.5, -97.7, "z"))
        val cut = AlertWatch.removePlace(cur, "p1")
        assertEquals(AlertWatch.MAX_PLACES - 1, cut.size)
        assertTrue(cut.none { it.id == "p1" })
        assertNull(AlertWatch.addPlace(empty, "Bad", 91.0, 0.0, "b"))
    }

    @Test fun pointsIncludeGpsAndPlaces() {
        val pls = listOf(AlertWatch.Place("h", "Home", 35.5, -97.7))
        val pts = AlertWatch.points(35.51 to -97.75, pls)
        assertEquals(listOf("gps", "h"), pts.map { it.id })
        assertEquals("My location", pts[0].name)
        assertTrue(AlertWatch.points(null, emptyList()).isEmpty())
    }

    private fun poly(lon: List<Double>, lat: List<Double>): JSONObject {
        val ring = JSONArray()
        for (i in lon.indices) ring.put(JSONArray().put(lon[i]).put(lat[i]))
        ring.put(JSONArray().put(lon[0]).put(lat[0]))
        return JSONObject().put("type", "Polygon").put("coordinates", JSONArray().put(ring))
    }
    private fun feat(id: String, event: String, g: JSONObject, vtec: String? = null, expires: String? = "2099-01-01T00:00:00Z", msg: String = "Alert"): JSONObject {
        val p = JSONObject().put("id", id).put("event", event).put("headline", "$event for test").put("messageType", msg)
        if (expires != null) p.put("expires", expires)
        if (vtec != null) p.put("parameters", JSONObject().put("VTEC", JSONArray().put("/O.NEW.KOUN.TO.W.$vtec.261111T0000Z-261111T0200Z/")))
        return JSONObject().put("type", "Feature").put("geometry", g).put("properties", p)
    }

    // A box around Yukon, OK (~35.506, -97.747)
    private val yukonBox = poly(listOf(-97.80, -97.80, -97.70, -97.70), listOf(35.48, 35.53, 35.53, 35.48))
    private val tulsaBox = poly(listOf(-96.10, -96.10, -95.80, -95.80), listOf(36.05, 36.25, 36.25, 36.05))

    @Test fun polygonMatchYukonNotTulsa() {
        val f = feat("urn:tor-1", "Tornado Warning", yukonBox, vtec = "0123")
        val yukon = AlertWatch.Point("h", "Home", 35.506, -97.747)
        val tulsa = AlertWatch.Point("w", "Work", 36.15, -95.99)
        val ev = AlertWatch.notifyEvents(true)
        val s = AlertWatch.scan(listOf(f), listOf(yukon, tulsa), 1_000L, ev)
        assertEquals(1, s.notify.size)
        assertEquals("Home", s.notify[0].placeName)
        assertEquals("urn:tor-1", s.notify[0].alertId)
        assertTrue(s.notify[0].loud)
        assertTrue(s.stormNear)
        val miss = AlertWatch.scan(listOf(f), listOf(tulsa), 1_000L, ev)
        assertTrue(miss.notify.isEmpty()); assertFalse(miss.stormNear)
    }

    @Test fun cancelReplacedExpiredNotHits() {
        val ev = AlertWatch.notifyEvents(true)
        val pt = listOf(AlertWatch.Point("h", "Home", 35.506, -97.747))
        val cancel = feat("c", "Tornado Warning", yukonBox).also { it.getJSONObject("properties").put("messageType", "Cancel") }
        val replaced = feat("r", "Tornado Warning", yukonBox).also { it.getJSONObject("properties").put("replacedBy", "https://api.weather.gov/alerts/x") }
        val expired = feat("e", "Tornado Warning", yukonBox, expires = "2020-01-01T00:00:00Z")
        val live = feat("ok", "Tornado Warning", yukonBox)
        val s = AlertWatch.scan(listOf(cancel, replaced, expired, live), pt, 1_700_000_000_000L, ev)
        assertEquals(listOf("ok"), s.notify.map { it.alertId })
    }

    @Test fun dedupeSameIdDoesNotRering() {
        val ev = AlertWatch.notifyEvents(true)
        val pt = listOf(AlertWatch.Point("h", "Home", 35.506, -97.747))
        val f = feat("id-1", "Tornado Warning", yukonBox, vtec = "0444")
        val s = AlertWatch.scan(listOf(f), pt, 10_000L, ev)
        val v1 = AlertWatch.decide(s, AlertWatch.Seen(), 10_000L, 0L)
        assertEquals(1, v1.ring.size); assertTrue(v1.storm); assertEquals(10_000L + AlertWatch.STORM_HOLD_MS, v1.stormUntil)
        val v2 = AlertWatch.decide(s, v1.seen, 11_000L, v1.stormUntil)
        assertTrue("no second ring", v2.ring.isEmpty()); assertTrue(v2.refresh.isEmpty())
    }

    @Test fun sameVtecUpdateIsSilentRefresh() {
        val ev = AlertWatch.notifyEvents(true)
        val pt = listOf(AlertWatch.Point("h", "Home", 35.506, -97.747))
        val a = feat("id-a", "Tornado Warning", yukonBox, vtec = "0444")
        val b = feat("id-b", "Tornado Warning", yukonBox, vtec = "0444")
        val s1 = AlertWatch.scan(listOf(a), pt, 10_000L, ev)
        val v1 = AlertWatch.decide(s1, AlertWatch.Seen(), 10_000L, 0L)
        val s2 = AlertWatch.scan(listOf(b), pt, 20_000L, ev)
        val v2 = AlertWatch.decide(s2, v1.seen, 20_000L, v1.stormUntil)
        assertTrue(v2.ring.isEmpty())
        assertEquals(listOf("id-b"), v2.refresh.map { it.alertId })
        assertTrue("old id cancelled", "id-a" in v2.cancelIds)
    }

    @Test fun svrAndFfwOptional() {
        val pt = listOf(AlertWatch.Point("h", "Home", 35.506, -97.747))
        val svr = feat("s", "Severe Thunderstorm Warning", yukonBox)
        val onlyTor = AlertWatch.scan(listOf(svr), pt, 1L, AlertWatch.notifyEvents(false))
        assertTrue(onlyTor.notify.isEmpty())
        val both = AlertWatch.scan(listOf(svr), pt, 1L, AlertWatch.notifyEvents(true))
        assertEquals(1, both.notify.size); assertFalse(both.notify[0].loud)
    }

    @Test fun tornadoWatchStartsStormModeWithoutNotification() {
        val pt = listOf(AlertWatch.Point("h", "Home", 35.506, -97.747))
        val w = feat("w", "Tornado Watch", yukonBox)
        val s = AlertWatch.scan(listOf(w), pt, 1L, AlertWatch.notifyEvents(true))
        assertTrue(s.notify.isEmpty()); assertTrue(s.stormNear)
        val v = AlertWatch.decide(s, AlertWatch.Seen(), 1L, 0L)
        assertTrue(v.ring.isEmpty()); assertTrue(v.storm)
    }

    @Test fun areaParamIncludesNeighbors() {
        val sites = Logic.parseSites(java.io.File("src/main/assets/sites.json").takeIf { it.isFile }?.readText()
            ?: javaClass.classLoader!!.getResourceAsStream("sites.json")?.reader()?.readText()
            ?: File("../main/assets/sites.json").readText())
        val pts = listOf(AlertWatch.Point("h", "Home", 35.506, -97.747))
        val area = AlertWatch.areaParam(pts, sites)
        assertTrue("OK in $area", "OK" in area.split(","))
        assertTrue("neighbors of OK", area.split(",").size >= 2)
        assertTrue(AlertWatch.alertsUrl(area).startsWith("https://api.weather.gov/alerts/active?area="))
        assertTrue(AlertWatch.alertsUrl(area).contains("status=actual"))
    }

    @Test fun uiFrameIndexFollowsShownKey() {
        val keys = listOf("a", "b", "c")
        assertEquals(1, AlertWatch.uiFrameIndex(keys, "b", wantedIdx = 2))
        assertEquals(2, AlertWatch.uiFrameIndex(keys, "missing", wantedIdx = 2))
        assertEquals(2, AlertWatch.uiFrameIndex(keys, null, wantedIdx = 99))
        assertEquals(0, AlertWatch.uiFrameIndex(emptyList(), null, 0))
    }

    @Test fun seenRoundTrip() {
        val s = AlertWatch.Seen(listOf(AlertWatch.SeenEntry("x", "TO.W.1", 5L)))
        assertEquals(s, AlertWatch.parseSeen(AlertWatch.seenJson(s)))
    }

    /** Parked from 0.3.8.1: listed archive key is adopted when the held URL drifted. */
    @Test fun archiveKeyAdoption() = runBlocking {
        val cuts = Synth.nexradCuts(1_700_000_000_000L)
        val recs = Synth.records("KTLX", cuts.take(2), radials = 36, gates = 4, perRecord = 36)
        val liveStart = cuts.first().t0 + 600_000L
        val liveCuts = Synth.nexradCuts(liveStart)
        val liveRecs = Synth.records("KTLX", liveCuts.take(2), radials = 36, gates = 4, perRecord = 36)
        val liveFile = Synth.file("KTLX", liveStart, liveRecs)
        val oldFile = Synth.file("KTLX", cuts.first().t0, recs)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(java.time.ZoneOffset.UTC)
        val liveSt = fmt.format(java.time.Instant.ofEpochMilli(liveStart))
        val oldSt = fmt.format(java.time.Instant.ofEpochMilli(cuts.first().t0))
        val fb = V036Test.FakeBuckets("KTLX")
        fb.vols[1] = liveSt to Synth.chunks("KTLX", liveStart, liveRecs)
        fb.avail[1] = fb.vols[1]!!.second.size
        fb.archive[fb.archiveKey(liveSt)] = liveFile
        val listed = fb.archiveKey(oldSt)
        fb.archive[listed] = oldFile
        var now = liveStart + 300_000L
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        lv.step()
        // Seed history with a drifted key (same start, different filename)
        val drifted = listed.replace("_V06", "_V07")
        val h = lv.Hist(drifted).also { it.data = oldFile.copyOfRange(0, minOf(80, oldFile.size)); it.parser.feed(it.data) }
        lv.hist[h.start] = h
        assertTrue(h.key != listed)
        val urlBefore = h.url
        lv.backfill(3)
        val held = lv.hist.values.first { AlertWatchLetNear(it.start, oldSt) }
        assertEquals(L2Live.ARCHIVE + listed, held.url)
        assertTrue("adopt log", lv.log.lines().any { it.contains("adopt listed key") })
        assertNotEquals(urlBefore, held.url)
    }

    private fun AlertWatchLetNear(start: String, st: String) = kotlin.math.abs(
        (L2Live.startMs(start) ?: 0L) - (L2Live.startMs(st) ?: 0L)
    ) < 90_000L
}
