package com.william.radar.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * v0.4.2: upgrade compare vs highest announced threat; cancel old on upgrade;
 * SVR/FFW stay on their channel; silent re-post after a 2-miss cancel; VTEC year.
 * Four repros must fail on 0.4.1 decide() and pass after the patch.
 */
class V042Test {

    @Test fun versionIs042() {
        val g = File("build.gradle").readText()
        val vc = Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt()
        assertTrue("lineage vc=$vc", vc >= 23)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.4.2"))
    }

    private fun poly(lon: List<Double>, lat: List<Double>): JSONObject {
        val ring = JSONArray()
        for (i in lon.indices) ring.put(JSONArray().put(lon[i]).put(lat[i]))
        ring.put(JSONArray().put(lon[0]).put(lat[0]))
        return JSONObject().put("type", "Polygon").put("coordinates", JSONArray().put(ring))
    }
    private val yukonBox = poly(listOf(-97.80, -97.80, -97.70, -97.70), listOf(35.48, 35.53, 35.53, 35.48))
    private val yukon = AlertWatch.Point("h", "Home", 35.506, -97.747)
    private val ev = AlertWatch.notifyEvents(true)

    /** VTEC begin 11 Nov 2026 so the year is in the key after 0.4.2. */
    private fun feat(
        id: String, event: String, g: JSONObject? = yukonBox, etn: String = "0088", office: String = "KOUN",
        phen: String = "TO", sig: String = "W",
        expires: String? = "2099-01-01T00:00:00Z",
        threats: Map<String, String> = emptyMap(),
        begin: String = "261111T0000Z",
        end: String = "261111T0200Z",
    ): JSONObject {
        val p = JSONObject().put("id", id).put("event", event).put("headline", "$event for test").put("messageType", "Alert")
        if (expires != null) p.put("expires", expires)
        val par = JSONObject()
        par.put("VTEC", JSONArray().put("/O.NEW.$office.$phen.$sig.$etn.$begin-$end/"))
        for ((k, v) in threats) par.put(k, JSONArray().put(v))
        p.put("parameters", par)
        val f = JSONObject().put("type", "Feature").put("properties", p)
        if (g != null) f.put("geometry", g) else f.put("geometry", JSONObject.NULL)
        return f
    }

    private fun decide(features: List<JSONObject>, prev: AlertWatch.Seen, now: Long, until: Long = 0L, complete: Boolean = true) =
        AlertWatch.decide(AlertWatch.scan(features, listOf(yukon), now, ev), prev, now, until, complete)

    /** Repro 1 (HIGH): TOR #88 must not re-ring on routine OBSERVED follow-ups. */
    @Test fun tornado88FollowUpAfterUpgradeIsSilentThenCatastrophicRings() {
        val v1 = decide(listOf(feat("id-1", "Tornado Warning", etn = "0088", threats = mapOf("tornadoDetection" to "RADAR INDICATED"))), AlertWatch.Seen(), 10_000L)
        assertEquals(listOf("id-1"), v1.ring.map { it.alertId })
        assertTrue(v1.ring[0].loud)

        val v2 = decide(listOf(feat("id-2", "Tornado Warning", etn = "0088", threats = mapOf("tornadoDetection" to "OBSERVED"))), v1.seen, 20_000L, v1.stormUntil)
        assertEquals("first OBSERVED upgrade rings", listOf("id-2"), v2.ring.map { it.alertId })
        assertTrue(v2.ring[0].loud)

        val v3 = decide(listOf(feat("id-3", "Tornado Warning", etn = "0088", threats = mapOf("tornadoDetection" to "OBSERVED"))), v2.seen, 30_000L, v2.stormUntil)
        assertTrue("second OBSERVED update must be silent", v3.ring.isEmpty())

        val v4 = decide(listOf(feat("id-4", "Tornado Warning", etn = "0088", threats = mapOf("tornadoDetection" to "OBSERVED"))), v3.seen, 40_000L, v3.stormUntil)
        assertTrue("third OBSERVED update must be silent", v4.ring.isEmpty())

        val v5 = decide(listOf(feat("id-5", "Tornado Warning", etn = "0088",
            threats = mapOf("tornadoDetection" to "OBSERVED", "tornadoDamageThreat" to "CATASTROPHIC"))), v4.seen, 50_000L, v4.stormUntil)
        assertEquals(listOf("id-5"), v5.ring.map { it.alertId })
        assertTrue(v5.ring[0].loud)
    }

    /** Repro 2: an upgrade must cancel older notifications for the same warning. */
    @Test fun upgradeCancelsOlderNotification() {
        val v1 = decide(listOf(feat("id-a", "Tornado Warning", etn = "0088", threats = mapOf("tornadoDetection" to "RADAR INDICATED"))), AlertWatch.Seen(), 10_000L)
        val v2 = decide(listOf(feat("id-b", "Tornado Warning", etn = "0088", threats = mapOf("tornadoDetection" to "OBSERVED"))), v1.seen, 20_000L, v1.stormUntil)
        assertEquals(listOf("id-b"), v2.ring.map { it.alertId })
        assertTrue("old RADAR INDICATED notice must be cancelled", "id-a" in v2.cancelIds)
    }

    /** Repro 3: SVR/FFW upgrades stay on their own channel; only FFE (CATASTROPHIC) is loud. */
    @Test fun svrAndFfwUpgradeNotOnTornadoChannel() {
        val svr1 = feat("s1", "Severe Thunderstorm Warning", etn = "0101", phen = "SV", threats = emptyMap())
        val svr2 = feat("s2", "Severe Thunderstorm Warning", etn = "0101", phen = "SV",
            threats = mapOf("thunderstormDamageThreat" to "CONSIDERABLE"))
        val v1 = decide(listOf(svr1), AlertWatch.Seen(), 10_000L)
        assertEquals(1, v1.ring.size); assertFalse(v1.ring[0].loud)
        val v2 = decide(listOf(svr2), v1.seen, 20_000L, v1.stormUntil)
        assertEquals("CONSIDERABLE SVR still rings as an upgrade", listOf("s2"), v2.ring.map { it.alertId })
        assertFalse("SVR upgrade must not use the Tornado / loud channel", v2.ring[0].loud)

        val ff1 = feat("f1", "Flash Flood Warning", etn = "0202", phen = "FF", threats = emptyMap())
        val ff2 = feat("f2", "Flash Flood Warning", etn = "0202", phen = "FF",
            threats = mapOf("flashFloodDamageThreat" to "CONSIDERABLE"))
        val w1 = decide(listOf(ff1), AlertWatch.Seen(), 10_000L)
        val w2 = decide(listOf(ff2), w1.seen, 20_000L, w1.stormUntil)
        assertEquals(listOf("f2"), w2.ring.map { it.alertId })
        assertFalse("ordinary FFW upgrade is not loud", w2.ring[0].loud)

        val ff3 = feat("f3", "Flash Flood Warning", etn = "0202", phen = "FF",
            threats = mapOf("flashFloodDamageThreat" to "CATASTROPHIC"))
        val w3 = decide(listOf(ff3), w2.seen, 30_000L, w2.stormUntil)
        assertEquals(listOf("f3"), w3.ring.map { it.alertId })
        assertTrue("Flash Flood Emergency (CATASTROPHIC) uses the loud channel — judgment call", w3.ring[0].loud)
    }

    /** Repro 4: after two missed polls cancel the notice, a still-in-force warning is re-posted silently once. */
    @Test fun afterTwoMissesStillInForceSilentRepost() {
        val f = feat("id-1", "Tornado Warning", etn = "0444")
        val v1 = decide(listOf(f), AlertWatch.Seen(), 10_000L)
        assertEquals(1, v1.ring.size)
        val empty = AlertWatch.Scan(emptyList(), false)
        val v2 = AlertWatch.decide(empty, v1.seen, 20_000L, v1.stormUntil, complete = true)
        val v3 = AlertWatch.decide(empty, v2.seen, 30_000L, v2.stormUntil, complete = true)
        assertTrue("id-1" in v3.cancelIds)
        val v4 = decide(listOf(f), v3.seen, 40_000L, v3.stormUntil)
        assertTrue("must not ring loud again", v4.ring.isEmpty())
        assertEquals("re-post silently once", listOf("id-1"), v4.refresh.map { it.alertId })
        val v5 = decide(listOf(f), v4.seen, 50_000L, v4.stormUntil)
        assertTrue(v5.ring.isEmpty())
        assertTrue("only once", v5.refresh.isEmpty())
    }

    @Test fun vtecOfficeKeyIncludesYear() {
        val p = feat("x", "Tornado Warning", etn = "0012", office = "KOUN", begin = "261111T0000Z").getJSONObject("properties")
        assertEquals("TO.W.0012", Alerts.vtecKey(p)) // watch dissolve stays office- and year-less
        assertEquals("KOUN.TO.W.0012.2026", Alerts.vtecOfficeKey(p))
        // 0.4.3 takes the key year from the VTEC end time. Only this fixture's end
        // was adjusted (begin stays 270101T0000Z); the assertion is still .2027.
        val late = feat("y", "Tornado Warning", etn = "0012", office = "KOUN", begin = "270101T0000Z", end = "270101T0200Z").getJSONObject("properties")
        assertEquals("KOUN.TO.W.0012.2027", Alerts.vtecOfficeKey(late))
        assertNotEquals(Alerts.vtecOfficeKey(p), Alerts.vtecOfficeKey(late))
    }

    @Test fun pointUrlMatchesOfficialParams() {
        val u = AlertWatch.pointUrl(35.506, -97.747)
        assertEquals("https://api.weather.gov/alerts/active?point=35.50600,-97.74700&status=actual&message_type=alert,update", u)
    }

    @Test fun fixAgeUsesElapsedNanos() {
        val nsPerMin = 60L * 1_000_000_000L
        val now = 60L * nsPerMin
        assertEquals(29 * 60_000L, AlertWatch.fixAgeMs(now - 29L * nsPerMin, now))
        assertTrue(AlertWatch.fixIsFreshAge(29 * 60_000L))
        assertFalse(AlertWatch.fixIsFreshAge(31 * 60_000L))
        assertFalse("missing elapsed is stale", AlertWatch.fixIsFreshAge(AlertWatch.fixAgeMs(0L, now)))
    }
}
