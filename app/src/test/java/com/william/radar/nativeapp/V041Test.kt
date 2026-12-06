package com.william.radar.nativeapp

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** v0.4.1: office-qualified VTEC, threat escalation, point queries, durable seen, fix age, single-flight poll. */
class V041Test {

    @Test fun versionIs041() {
        val g = File("build.gradle").readText()
        val vc = Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt()
        assertTrue("lineage vc=$vc", vc >= 22)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.4.1"))
    }

    private fun poly(lon: List<Double>, lat: List<Double>): JSONObject {
        val ring = JSONArray()
        for (i in lon.indices) ring.put(JSONArray().put(lon[i]).put(lat[i]))
        ring.put(JSONArray().put(lon[0]).put(lat[0]))
        return JSONObject().put("type", "Polygon").put("coordinates", JSONArray().put(ring))
    }
    private val yukonBox = poly(listOf(-97.80, -97.80, -97.70, -97.70), listOf(35.48, 35.53, 35.53, 35.48))
    private val tulsaBox = poly(listOf(-96.10, -96.10, -95.80, -95.80), listOf(36.05, 36.25, 36.25, 36.05))
    private val yukon = AlertWatch.Point("h", "Home", 35.506, -97.747)
    private val tulsa = AlertWatch.Point("w", "Work", 36.15, -95.99)
    private val ev = AlertWatch.notifyEvents(true)

    private fun feat(
        id: String, event: String, g: JSONObject?, vtec: String? = null, office: String = "KOUN",
        expires: String? = "2099-01-01T00:00:00Z", msg: String = "Alert",
        threats: Map<String, String> = emptyMap(),
    ): JSONObject {
        val p = JSONObject().put("id", id).put("event", event).put("headline", "$event for test").put("messageType", msg)
        if (expires != null) p.put("expires", expires)
        val par = JSONObject()
        if (vtec != null) par.put("VTEC", JSONArray().put("/O.NEW.$office.TO.W.$vtec.261111T0000Z-261111T0200Z/"))
        for ((k, v) in threats) par.put(k, JSONArray().put(v))
        if (par.length() > 0) p.put("parameters", par)
        val f = JSONObject().put("type", "Feature").put("properties", p)
        if (g != null) f.put("geometry", g) else f.put("geometry", JSONObject.NULL)
        return f
    }

    @Test fun vtecKeyStillOfficeLessForWatchDissolve() {
        val p = feat("w", "Tornado Watch", null, vtec = "0701", office = "KTSA").getJSONObject("properties")
        assertEquals("TO.W.0701", Alerts.vtecKey(p))
        assertEquals("KTSA.TO.W.0701.2026", Alerts.vtecOfficeKey(p))
    }

    /** Repro: Norman #12 and Tulsa #12 must both ring loud (office is part of the key). */
    @Test fun twoOfficesSameNumberBothRingLoud() {
        val norman = feat("urn:koun-12", "Tornado Warning", yukonBox, vtec = "0012", office = "KOUN")
        val tulsaW = feat("urn:ktsa-12", "Tornado Warning", tulsaBox, vtec = "0012", office = "KTSA")
        assertEquals("KOUN.TO.W.0012.2026", Alerts.vtecOfficeKey(norman.getJSONObject("properties")))
        assertEquals("KTSA.TO.W.0012.2026", Alerts.vtecOfficeKey(tulsaW.getJSONObject("properties")))
        val pts = listOf(yukon, tulsa)
        val s1 = AlertWatch.scan(listOf(norman), pts, 10_000L, ev)
        val v1 = AlertWatch.decide(s1, AlertWatch.Seen(), 10_000L, 0L)
        assertEquals(listOf("urn:koun-12"), v1.ring.map { it.alertId })
        assertTrue(v1.ring[0].loud)
        val s2 = AlertWatch.scan(listOf(norman, tulsaW), pts, 20_000L, ev)
        val v2 = AlertWatch.decide(s2, v1.seen, 20_000L, v1.stormUntil)
        assertEquals("Tulsa #12 must ring, not a silent update of Norman #12", listOf("urn:ktsa-12"), v2.ring.map { it.alertId })
        assertTrue(v2.ring[0].loud)
        assertTrue(v2.refresh.isEmpty())
    }

    @Test fun radarIndicatedToObservedRingsLoudAgain() {
        val a = feat("id-a", "Tornado Warning", yukonBox, vtec = "0088", threats = mapOf("tornadoDetection" to "RADAR INDICATED"))
        val b = feat("id-b", "Tornado Warning", yukonBox, vtec = "0088", threats = mapOf("tornadoDetection" to "OBSERVED"))
        val pt = listOf(yukon)
        val v1 = AlertWatch.decide(AlertWatch.scan(listOf(a), pt, 10_000L, ev), AlertWatch.Seen(), 10_000L, 0L)
        assertEquals(1, v1.ring.size)
        val v2 = AlertWatch.decide(AlertWatch.scan(listOf(b), pt, 20_000L, ev), v1.seen, 20_000L, v1.stormUntil)
        assertEquals(listOf("id-b"), v2.ring.map { it.alertId })
        assertTrue("upgrade must ring loud", v2.ring[0].loud)
        assertTrue(v2.refresh.isEmpty())
    }

    @Test fun considerableToCatastrophicRingsLoudAgainSameId() {
        val a = feat("id-1", "Tornado Warning", yukonBox, vtec = "0099",
            threats = mapOf("tornadoDetection" to "OBSERVED", "tornadoDamageThreat" to "CONSIDERABLE"))
        val b = feat("id-1", "Tornado Warning", yukonBox, vtec = "0099",
            threats = mapOf("tornadoDetection" to "OBSERVED", "tornadoDamageThreat" to "CATASTROPHIC"))
        val pt = listOf(yukon)
        val v1 = AlertWatch.decide(AlertWatch.scan(listOf(a), pt, 10_000L, ev), AlertWatch.Seen(), 10_000L, 0L)
        val v2 = AlertWatch.decide(AlertWatch.scan(listOf(b), pt, 20_000L, ev), v1.seen, 20_000L, v1.stormUntil)
        assertEquals(listOf("id-1"), v2.ring.map { it.alertId })
        assertTrue(v2.ring[0].loud)
    }

    @Test fun threatTagsRoundTripInSeen() {
        val tags = AlertWatch.ThreatTags(tornadoDetection = "RADAR INDICATED", tornadoDamageThreat = "CONSIDERABLE")
        val s = AlertWatch.Seen(listOf(AlertWatch.SeenEntry("x", "KOUN.TO.W.0001", 5L, tags, missed = 1, expiresMs = 9L)))
        assertEquals(s, AlertWatch.parseSeen(AlertWatch.seenJson(s)))
        assertFalse(AlertWatch.threatEscalated(tags, tags))
        assertTrue(AlertWatch.threatEscalated(tags, tags.copy(tornadoDetection = "OBSERVED")))
        assertTrue(AlertWatch.threatEscalated(tags, tags.copy(tornadoDamageThreat = "CATASTROPHIC")))
        assertFalse(AlertWatch.threatEscalated(tags.copy(tornadoDetection = "OBSERVED"), tags))
    }

    @Test fun zoneOnlyTornadoWarningNotifiesAndStartsStormMode() {
        val f = feat("urn:zone-tor", "Tornado Warning", g = null, vtec = "0100")
        val s = AlertWatch.scanPoint(listOf(f), yukon, 1_000L, ev)
        assertEquals(1, s.notify.size)
        assertTrue(s.notify[0].loud)
        assertTrue(s.stormNear)
        val v = AlertWatch.decide(s, AlertWatch.Seen(), 1_000L, 0L)
        assertEquals(1, v.ring.size); assertTrue(v.storm)
    }

    @Test fun zoneOnlyTornadoWatchStartsStormModeWithoutNotification() {
        val f = feat("urn:zone-watch", "Tornado Watch", g = null, vtec = "0701", office = "KOUN")
        val s = AlertWatch.scanPoint(listOf(f), yukon, 1_000L, ev)
        assertTrue(s.notify.isEmpty())
        assertTrue("watch with geometry null must start storm mode", s.stormNear)
        val v = AlertWatch.decide(s, AlertWatch.Seen(), 1_000L, 0L)
        assertTrue(v.ring.isEmpty()); assertTrue(v.storm)
    }

    @Test fun pointUrlFormatAndMaxPoints() {
        val u = AlertWatch.pointUrl(35.506, -97.747)
        assertTrue(u.startsWith("https://api.weather.gov/alerts/active?point="))
        assertTrue(u.contains("35.50600,-97.74700"))
        assertTrue(u.contains("status=actual"))
        assertTrue(u.contains("message_type=alert,update"))
        val places = (1..8).map { AlertWatch.Place("p$it", "P$it", 35.0 + it * 0.01, -97.0) }
        val pts = AlertWatch.points(35.5 to -97.7, places)
        assertEquals(AlertWatch.MAX_POINTS, pts.size)
        assertEquals(9, pts.size)
    }

    @Test fun emptyPollThenSameAlertDoesNotRering() {
        val f = feat("id-1", "Tornado Warning", yukonBox, vtec = "0444")
        val pt = listOf(yukon)
        val v1 = AlertWatch.decide(AlertWatch.scan(listOf(f), pt, 10_000L, ev), AlertWatch.Seen(), 10_000L, 0L)
        assertEquals(1, v1.ring.size)
        val empty = AlertWatch.Scan(emptyList(), false)
        val v2 = AlertWatch.decide(empty, v1.seen, 20_000L, v1.stormUntil, complete = true)
        assertTrue("one empty poll must not re-ring", v2.ring.isEmpty())
        assertTrue("one miss does not cancel yet", "id-1" !in v2.cancelIds)
        assertTrue("seen kept", v2.seen.ids.contains("id-1"))
        val v3 = AlertWatch.decide(AlertWatch.scan(listOf(f), pt, 30_000L, ev), v2.seen, 30_000L, v2.stormUntil)
        assertTrue("same alert after one empty poll must not re-ring", v3.ring.isEmpty())
        assertTrue(v3.refresh.isEmpty())
    }

    @Test fun failedPollKeepsNotificationsAndSeen() {
        val f = feat("id-1", "Tornado Warning", yukonBox, vtec = "0444")
        val pt = listOf(yukon)
        val v1 = AlertWatch.decide(AlertWatch.scan(listOf(f), pt, 10_000L, ev), AlertWatch.Seen(), 10_000L, 0L)
        val failed = AlertWatch.Scan(emptyList(), false)
        val v2 = AlertWatch.decide(failed, v1.seen, 20_000L, v1.stormUntil, complete = false)
        assertTrue(v2.ring.isEmpty())
        assertTrue("failed poll must not cancel notifications", v2.cancelIds.isEmpty())
        assertEquals(v1.seen.ids, v2.seen.ids)
        val v3 = AlertWatch.decide(AlertWatch.scan(listOf(f), pt, 30_000L, ev), v2.seen, 30_000L, v2.stormUntil)
        assertTrue("same alert after a failed poll must not re-ring", v3.ring.isEmpty())
    }

    @Test fun twoMissesThenCancelButSeenKept24h() {
        val f = feat("id-1", "Tornado Warning", yukonBox, vtec = "0444")
        val pt = listOf(yukon)
        val v1 = AlertWatch.decide(AlertWatch.scan(listOf(f), pt, 10_000L, ev), AlertWatch.Seen(), 10_000L, 0L)
        val empty = AlertWatch.Scan(emptyList(), false)
        val v2 = AlertWatch.decide(empty, v1.seen, 20_000L, v1.stormUntil, complete = true)
        assertTrue("id-1" !in v2.cancelIds)
        val v3 = AlertWatch.decide(empty, v2.seen, 30_000L, v2.stormUntil, complete = true)
        assertTrue("second miss cancels the notification", "id-1" in v3.cancelIds)
        assertTrue("seen still kept for 24h", v3.seen.ids.contains("id-1"))
        val v4 = AlertWatch.decide(AlertWatch.scan(listOf(f), pt, 40_000L, ev), v3.seen, 40_000L, v3.stormUntil)
        assertTrue("must not re-ring while seen is kept", v4.ring.isEmpty())
    }

    @Test fun endedOrExpiredCancelsImmediately() {
        val live = feat("ok", "Tornado Warning", yukonBox, vtec = "0444")
        val pt = listOf(yukon)
        val v1 = AlertWatch.decide(AlertWatch.scan(listOf(live), pt, 10_000L, ev), AlertWatch.Seen(), 10_000L, 0L)
        val ended = AlertWatch.Scan(emptyList(), false, endedIds = listOf("ok"))
        val v2 = AlertWatch.decide(ended, v1.seen, 20_000L, v1.stormUntil, complete = true)
        assertTrue("ok" in v2.cancelIds)
        assertTrue(v2.seen.ids.contains("ok"))
    }

    @Test fun parseFeatureCollectionEmptyIsEmptyNotFailed() {
        val empty = AlertBg.parseFeatureCollection("""{"type":"FeatureCollection","features":[]}""")
        assertNotNull(empty)
        assertTrue(empty!!.isEmpty())
        val bad = AlertBg.parseFeatureCollection("not-json")
        assertNull("malformed body is no information", bad)
    }

    @Test fun fixAgeThirtyMinutes() {
        val now = 1_700_000_000_000L
        assertTrue(AlertWatch.fixIsFresh(now - 29 * 60_000L, now))
        assertTrue(AlertWatch.fixIsFresh(now, now))
        assertFalse("31 min is stale", AlertWatch.fixIsFresh(now - 31 * 60_000L, now))
        assertFalse("exactly over 30 min is stale", AlertWatch.fixIsFresh(now - AlertWatch.FIX_MAX_AGE_MS - 1, now))
        assertTrue(AlertWatch.fixIsFresh(now - AlertWatch.FIX_MAX_AGE_MS, now))
        assertFalse("missing time is stale", AlertWatch.fixIsFresh(0L, now))
    }

    @Test fun pollIsSingleFlight() = runBlocking {
        var concurrent = 0
        var max = 0
        val jobs = (1..3).map {
            launch {
                AlertWatch.singleFlight {
                    concurrent++
                    max = maxOf(max, concurrent)
                    delay(40)
                    concurrent--
                }
            }
        }
        jobs.forEach { it.join() }
        assertEquals("polls must not overlap", 1, max)
    }
}
