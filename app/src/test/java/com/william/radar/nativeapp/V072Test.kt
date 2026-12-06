package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.*
import kotlin.math.abs

/** 0.7.2 beta: Sun & Moon card. Reference values are the raw USNO API responses (aa.usno.navy.mil/api/rstt/oneday,
 *  Yukon OK 35.5067 N 97.7625 W, fetched Nov 21 2026) in src/test/resources/usno: `<date>.json` at tz=-6 (CST all
 *  day), `<date>-dst.json` with dst=true. Tolerances: sun 1 min, moon 1.5 min (r1, tightened from William's 2 / 5: measured
 *  max 0.53 / 0.82 min); printed minutes are checked in [printedMinutesMatchUsno]. */
class V072Test {
    private val LAT = 35.5067; private val LON = -97.7625
    private val CST: ZoneId = ZoneOffset.ofHours(-6); private val CHI: ZoneId = ZoneId.of("America/Chicago")
    private val dir = File("src/test/resources/usno")

    /** phen → "HH:MM" for sundata and moondata, plus fracillum, curphase and closestphase (date, name). */
    private class Usno(val sun: Map<String, String>, val moon: Map<String, String>, val frac: Int, val cur: String, val closest: Pair<LocalDate, String>)
    private fun usno(name: String): Usno {
        val t = File(dir, "$name.json").readText()
        fun block(k: String) = Regex("\"$k\":\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL).find(t)!!.groupValues[1]
        fun pairs(b: String) = Regex("\"phen\":\\s*\"([^\"]+)\",\\s*\"time\":\\s*\"(\\d\\d:\\d\\d)").findAll(b).associate { it.groupValues[1] to it.groupValues[2] }
        val cp = Regex("\"closestphase\":\\s*\\{(.*?)}", RegexOption.DOT_MATCHES_ALL).find(t)!!.groupValues[1]
        fun num(k: String, s: String) = Regex("\"$k\":\\s*(\\d+)").find(s)!!.groupValues[1].toInt()
        val ph = Regex("\"phase\":\\s*\"([^\"]+)\"").find(cp)!!.groupValues[1]
        return Usno(pairs(block("sundata")), pairs(block("moondata")), Regex("\"fracillum\":\\s*\"(\\d+)%").find(t)!!.groupValues[1].toInt(),
            Regex("\"curphase\":\\s*\"([^\"]+)\"").find(t)!!.groupValues[1], LocalDate.of(num("year", cp), num("month", cp), num("day", cp)) to ph)
    }
    private fun mins(ms: Long, zone: ZoneId): Double { val z = Instant.ofEpochMilli(ms).atZone(zone); return z.hour * 60 + z.minute + z.second / 60.0 }
    private fun mins(hhmm: String) = hhmm.substring(0, 2).toInt() * 60 + hhmm.substring(3, 5).toInt()
    private fun near(what: String, ms: Long?, ref: String, zone: ZoneId, tolMin: Double) {
        assertNotNull("$what: expected $ref, got none", ms)
        val d = mins(ms!!, zone) - mins(ref); assertTrue("$what: ${SunMoon.hm(ms, zone)} vs USNO $ref (${"%.1f".format(d)} min)", abs(d) <= tolMin)
    }
    private val days = dir.listFiles()!!.map { it.name.removeSuffix(".json") }.filter { !it.endsWith("-dst") }.sorted()

    @Test fun versionIs072() {   // 0.7.3: at least 0.7.2 (exact version in V073Test), as the older version tests do
        assertTrue("versionCode ${BuildConfig.VERSION_CODE} must be ≥ 32", BuildConfig.VERSION_CODE >= 32)
        assertTrue(BuildConfig.VERSION_NAME, Ver.atLeast(BuildConfig.VERSION_NAME, "0.7.2"))
    }

    @Test fun sunMatchesUsnoEveryDay() {
        assertTrue("${days.size} reference days", days.size >= 60)
        for (name in days) {
            val u = usno(name); val s = SunMoon.sunDay(LocalDate.parse(name), CST, LAT, LON)
            near("$name first light", s.firstLight, u.sun.getValue("Begin Civil Twilight"), CST, 1.0)
            near("$name sunrise", s.rise, u.sun.getValue("Rise"), CST, 1.0)
            near("$name transit", s.transit, u.sun.getValue("Upper Transit"), CST, 1.0)
            near("$name sunset", s.set, u.sun.getValue("Set"), CST, 1.0)
            near("$name last light", s.lastLight, u.sun.getValue("End Civil Twilight"), CST, 1.0)
            assertFalse(s.upAllDay || s.downAllDay)
        }
    }
    @Test fun solsticesAndDaylight() {
        val jun = SunMoon.sunDay(LocalDate.of(2026, 6, 21), CHI, LAT, LON); val dec = SunMoon.sunDay(LocalDate.of(2026, 12, 21), CHI, LAT, LON)
        val uj = usno("2026-06-21-dst"); near("Jun 21 sunrise (CDT)", jun.rise, uj.sun.getValue("Rise"), CHI, 1.0); near("Jun 21 sunset (CDT)", jun.set, uj.sun.getValue("Set"), CHI, 1.0)
        val ud = usno("2026-12-21"); near("Dec 21 sunrise", dec.rise, ud.sun.getValue("Rise"), CHI, 1.0); near("Dec 21 sunset", dec.set, ud.sun.getValue("Set"), CHI, 1.0)
        // daylight = USNO set − rise (r1: ±2 min, was ±4)
        assertEquals((mins(uj.sun.getValue("Set")) - mins(uj.sun.getValue("Rise"))).toDouble(), jun.daylightMs / 60_000.0, 2.0)
        assertEquals((mins(ud.sun.getValue("Set")) - mins(ud.sun.getValue("Rise"))).toDouble(), dec.daylightMs / 60_000.0, 2.0)
        assertTrue("longest vs shortest", jun.daylightMs > dec.daylightMs + 4 * 3_600_000L)
        assertEquals("14h 34m", SunMoon.dur(14 * 3_600_000L + 34 * 60_000L))
    }
    @Test fun dstChangeoverDaysInCentralTime() {
        // Mar 8 2026 (spring forward at 2 AM): the local day is 23 h; every sun event is after 2 AM → CDT wall times
        val m = SunMoon.sunDay(LocalDate.of(2026, 3, 8), CHI, LAT, LON); val um = usno("2026-03-08-dst")
        near("Mar 8 first light", m.firstLight, um.sun.getValue("Begin Civil Twilight"), CHI, 1.0); near("Mar 8 sunrise", m.rise, um.sun.getValue("Rise"), CHI, 1.0)
        near("Mar 8 sunset", m.set, um.sun.getValue("Set"), CHI, 1.0); near("Mar 8 last light", m.lastLight, um.sun.getValue("End Civil Twilight"), CHI, 1.0)
        // r1 (Claude minor): 0.7.2's check here could not fail (it replaced any value within a minute by the expected
        // string). Now the PRINTED sunrise must equal USNO's printed CDT sunrise exactly.
        assertEquals(printed(um.sun.getValue("Rise")), SunMoon.hm(m.riseShown, CHI))   // r2: the card prints riseShown
        // Nov 1 2026 (fall back at 2 AM): 25 h day; events after 2 AM are CST
        val n = SunMoon.sunDay(LocalDate.of(2026, 11, 1), CHI, LAT, LON); val un = usno("2026-11-01-dst")
        near("Nov 1 sunrise", n.rise, un.sun.getValue("Rise"), CHI, 1.0); near("Nov 1 sunset", n.set, un.sun.getValue("Set"), CHI, 1.0)
        near("Nov 1 last light", n.lastLight, un.sun.getValue("End Civil Twilight"), CHI, 1.0)
        // the day before/after keeps the right offset (Oct 31 is still CDT: sunrise ≈ an hour "later" on the clock than Nov 1)
        val o = SunMoon.sunDay(LocalDate.of(2026, 10, 31), CHI, LAT, LON)
        assertEquals(60.0, mins(o.rise!!, CHI) - mins(n.rise!!, CHI), 3.0)
        // moon on the DST days: USNO CST tables (converted to Chicago time). Mar 7 moonrise 23:04 CST stays on Mar 7, so
        // Mar 8 has NO moonrise; Mar 9 rise 00:04 CST = 1:04 AM CDT. Oct 31 rise 22:54 CST = 11:54 PM CDT (Oct 31), so Nov 1 has none.
        val mm = SunMoon.moonDay(LocalDate.of(2026, 3, 8), CHI, LAT, LON)
        assertNull("Mar 8: no moonrise", mm.rise); near("Mar 8 moonset (10:14 CDT)", mm.set, usno("2026-03-08-dst").moon.getValue("Set"), CHI, 1.5)
        near("Mar 9 moonrise 1:04 AM CDT", SunMoon.moonDay(LocalDate.of(2026, 3, 9), CHI, LAT, LON).rise, "01:04", CHI, 1.5)
        val nm = SunMoon.moonDay(LocalDate.of(2026, 11, 1), CHI, LAT, LON)
        assertNull("Nov 1: no moonrise", nm.rise); near("Nov 1 moonset", nm.set, un.moon.getValue("Set"), CHI, 1.5)
        near("Oct 31 moonrise 11:54 PM CDT", SunMoon.moonDay(LocalDate.of(2026, 10, 31), CHI, LAT, LON).rise, "23:54", CHI, 1.5)
    }
    @Test fun moonMatchesUsnoEveryDayIncludingNoRiseNoSet() {
        var noRise = 0; var noSet = 0
        for (name in days) {
            val u = usno(name); val m = SunMoon.moonDay(LocalDate.parse(name), CST, LAT, LON)
            if ("Rise" in u.moon) near("$name moonrise", m.rise, u.moon.getValue("Rise"), CST, 1.5) else { assertNull("$name: USNO has no moonrise", m.rise); noRise++ }
            if ("Set" in u.moon) near("$name moonset", m.set, u.moon.getValue("Set"), CST, 1.5) else { assertNull("$name: USNO has no moonset", m.set); noSet++ }
            assertEquals("$name illumination", u.frac.toDouble(), m.illum * 100, 1.0)
            // phase: the USNO principal phase on its date; otherwise the waxing/waning word agrees with USNO
            val (cd, cname) = u.closest
            if (cd == LocalDate.parse(name)) assertEquals("$name phase", cname, m.phase)
            else if (u.cur.startsWith("Wax") || u.cur.startsWith("Wan")) assertEquals("$name ${u.cur} vs ${m.phase}", u.cur.substringBefore(' '), m.phase.substringBefore(' '))
        }
        assertTrue("no-moonrise days covered: $noRise", noRise >= 2); assertTrue("no-moonset days covered: $noSet", noSet >= 2)
    }

    @Test fun shootingHoursAreHalfAnHourEachSide() {
        val d = LocalDate.of(2026, 11, 21); val s = SunMoon.sunDay(d, CHI, LAT, LON); val sh = SunMoon.shootingHours(s)!!
        // r1 (Claude MUST 1): whole minutes. r2 (Claude r1 review #1): exactly the PRINTED sunrise − 30 / sunset + 30
        // (r1 asserted start ≥ raw rise − 30 / end ≤ raw set + 30; the "never outside USNO's window" property is now
        // asserted on every reference day in printedMinutesMatchUsno instead)
        assertEquals(0L, sh.first % 60_000L); assertEquals(0L, sh.second % 60_000L)
        assertEquals(s.riseShown!! - 30 * 60_000L, sh.first); assertEquals(s.setShown!! + 30 * 60_000L, sh.second)
        // r2 spot check (Claude r1 review): Nov 22 2026 Yukon prints Sunset 5:21 PM (USNO 17:21) and shooting ends 5:51 PM (r1 showed 5:50)
        SunMoon.sunDay(LocalDate.of(2026, 11, 22), CHI, LAT, LON).let { n22 ->
            assertEquals("5:21 PM", SunMoon.hm(n22.setShown, CHI)); assertEquals("5:51 PM", SunMoon.hm(SunMoon.shootingHours(n22)!!.second, CHI)) }
        // guard band: within 6 s of a half minute sunrise rounds up and sunset down; elsewhere both round to nearest
        assertEquals(0L, SunMoon.riseMin(23_999L)); assertEquals(60_000L, SunMoon.riseMin(24_000L)); assertEquals(60_000L, SunMoon.riseMin(30_000L))
        assertEquals(60_000L, SunMoon.riseMin(36_000L)); assertEquals(60_000L, SunMoon.riseMin(37_000L))
        assertEquals(0L, SunMoon.setMin(36_000L)); assertEquals(60_000L, SunMoon.setMin(36_001L)); assertEquals(0L, SunMoon.setMin(24_000L)); assertEquals(0L, SunMoon.setMin(23_000L))
        assertEquals(SunMoon.roundMin(10_000L), SunMoon.riseMin(10_000L)); assertEquals(SunMoon.roundMin(50_000L), SunMoon.setMin(50_000L))
        assertEquals(SunMoon.ceilMin(123_456L), 180_000L); assertEquals(SunMoon.ceilMin(120_000L), 120_000L); assertEquals(SunMoon.floorMin(179_999L), 120_000L)
        assertEquals(SunMoon.roundMin(149_999L), 120_000L); assertEquals(SunMoon.roundMin(150_000L), 180_000L)
        assertEquals(SunMoon.ceilMin(-90_000L), -60_000L); assertEquals(SunMoon.floorMin(-90_000L), -120_000L)
        val u = usno("2026-11-21"); near("start = USNO sunrise − 30", sh.first, "%02d:%02d".format((mins(u.sun.getValue("Rise")) - 30) / 60, (mins(u.sun.getValue("Rise")) - 30) % 60), CHI, 1.0)
        near("end = USNO sunset + 30", sh.second, "%02d:%02d".format((mins(u.sun.getValue("Set")) + 30) / 60, (mins(u.sun.getValue("Set")) + 30) % 60), CHI, 1.0)
        assertEquals(true, SunMoon.inShootingHours(sh.first, CHI, LAT, LON)); assertEquals(true, SunMoon.inShootingHours(sh.second, CHI, LAT, LON))
        assertEquals(false, SunMoon.inShootingHours(sh.first - 60_000L, CHI, LAT, LON)); assertEquals(false, SunMoon.inShootingHours(sh.second + 60_000L, CHI, LAT, LON))
        assertEquals(true, SunMoon.inShootingHours(s.transit!!, CHI, LAT, LON))
        assertEquals("midnight", false, SunMoon.inShootingHours(d.atStartOfDay(CHI).toInstant().toEpochMilli() + 60_000L, CHI, LAT, LON))
        assertNull("no rise/set → unknown", SunMoon.shootingHours(SunMoon.SunDay(null, null, null, null, null, true, false)))
        assertEquals("outside shooting hrs", SunMoon.OUTSIDE_SHOOTING)
    }
    @Test fun placeFallsBackFromGoodFixToLastFixToSite() {
        val ktlx = Site("TLX", "OK", 35.333, -97.278, "Oklahoma City")
        assertEquals("your location", SunMoon.place(Logic.SiteFix(35.5, -97.7, 20f, 1_000), 36.0 to -98.0, ktlx).label)
        assertEquals(35.5, SunMoon.place(Logic.SiteFix(35.5, -97.7, 20f, 1_000), 36.0 to -98.0, ktlx).lat, 0.0)
        // r1 (Claude minor): a fresh but rough fix is used as "your approximate location", not "last known location"
        // (0.7.2 asserted "last known location" here, though the stored fix was that same rough fix)
        val poor = Logic.SiteFix(35.5, -97.7, 9_000f, 1_000); val stale = Logic.SiteFix(35.5, -97.7, 20f, 40 * 60_000L)
        SunMoon.place(poor, 36.0 to -98.0, ktlx).let { assertEquals("your approximate location", it.label); assertEquals(35.5, it.lat, 0.0) }
        SunMoon.place(poor, null, ktlx).let { assertEquals("poor fix, nothing stored → still the fix", "your approximate location", it.label) }
        // stale (> 30 min) fix: honestly "last known location", at that fix
        SunMoon.place(stale, 36.0 to -98.0, ktlx).let { assertEquals("last known location", it.label); assertEquals(35.5, it.lat, 0.0) }
        SunMoon.place(Logic.SiteFix(35.5, -97.7, 9_000f, 40 * 60_000L), null, ktlx).let { assertEquals("stale and rough", "last known location", it.label) }
        // no fix this session: the stored fix is the fallback, labelled so
        SunMoon.place(null, 36.0 to -98.0, ktlx).let { assertEquals("last known location", it.label); assertEquals(36.0, it.lat, 0.0); assertEquals(-98.0, it.lon, 0.0) }
        val noGps = SunMoon.place(null, null, ktlx); assertEquals("KTLX radar site", noGps.label); assertEquals(35.333, noGps.lat, 0.0)
        // boundary: exactly 30 min old and 5 km is still usable
        assertEquals("your location", SunMoon.place(Logic.SiteFix(35.5, -97.7, 5_000f, 30 * 60_000L), null, ktlx).label)
    }

    /** r1 (Claude MUST 1): what the card PRINTS, against what USNO prints, on every reference day. */
    @Test fun printedMinutesMatchUsno() {
        val miss = linkedMapOf("first light" to 0, "sunrise" to 0, "sunset" to 0, "last light" to 0, "moonrise" to 0, "moonset" to 0)
        var checked = 0
        for (name in days) {
            val u = usno(name); val d = LocalDate.parse(name); val s = SunMoon.sunDay(d, CST, LAT, LON); val m = SunMoon.moonDay(d, CST, LAT, LON)
            fun cmp(k: String, ms: Long?, ref: String?) {
                if (ref == null) return
                val p = SunMoon.hm(ms, CST); val r = printed(ref); checked++
                val off = (LocalTime.parse(p, FMT).toSecondOfDay() - LocalTime.parse(r, FMT).toSecondOfDay()) / 60
                assertTrue("$name $k printed $p vs USNO $r", abs(off) <= 1)
                if (p != r) miss[k] = miss.getValue(k) + 1
            }
            cmp("first light", s.firstLight, u.sun["Begin Civil Twilight"]); cmp("sunrise", s.riseShown, u.sun["Rise"])
            cmp("sunset", s.setShown, u.sun["Set"]); cmp("last light", s.lastLight, u.sun["End Civil Twilight"])
            cmp("moonrise", m.rise, u.moon["Rise"]); cmp("moonset", m.set, u.moon["Set"])
            // r2: a printed sunrise that differs from USNO is LATER, a printed sunset EARLIER (the shorter window)
            val pr = LocalTime.parse(SunMoon.hm(s.riseShown, CST), FMT); val ps = LocalTime.parse(SunMoon.hm(s.setShown, CST), FMT)
            assertFalse("$name sunrise $pr earlier than USNO", pr.isBefore(LocalTime.parse(u.sun.getValue("Rise"))))
            assertFalse("$name sunset $ps later than USNO", ps.isAfter(LocalTime.parse(u.sun.getValue("Set"))))
            // the printed shooting window is never wider than USNO's sunrise − 30 … sunset + 30
            val sh = SunMoon.shootingHours(s)!!
            val start = LocalTime.parse(SunMoon.hm(sh.first, CST), FMT); val end = LocalTime.parse(SunMoon.hm(sh.second, CST), FMT)
            assertFalse("$name start $start early vs USNO ${u.sun["Rise"]}", start.isBefore(LocalTime.parse(u.sun.getValue("Rise")).minusMinutes(30)))
            assertFalse("$name end $end late vs USNO ${u.sun["Set"]}", end.isAfter(LocalTime.parse(u.sun.getValue("Set")).plusMinutes(30)))
            // r2 (Claude r1 review #1): and it always agrees with the card's own Sunrise / Sunset lines
            assertEquals("$name start = printed sunrise − 30", pr.minusMinutes(30), start); assertEquals("$name end = printed sunset + 30", ps.plusMinutes(30), end)
        }
        println("printed-minute mismatches vs USNO over ${days.size} days ($checked times): $miss")
        // r2: ≤ 2 → ≤ 3 / ≤ 5. The extra days are the coin-flip ones within 6 s of a half minute, where the card now
        // rounds toward the shorter window on purpose (direction asserted above); each is still off by exactly 1 min.
        assertTrue("sunrise printed ≠ USNO on ${miss["sunrise"]} days", miss.getValue("sunrise") <= 3)
        assertTrue("sunset printed ≠ USNO on ${miss["sunset"]} days", miss.getValue("sunset") <= 5)
        assertTrue("checked $checked", checked >= days.size * 5)
    }
    /** r1 (Claude #1): the printed daylight equals printed sunset − printed sunrise on every reference day. */
    @Test fun printedDaylightEqualsPrintedSunsetMinusSunrise() {
        var n = 0
        for (name in days + listOf("2026-03-08-dst", "2026-11-01-dst", "2026-06-21-dst")) {
            val dst = name.endsWith("-dst"); val z = if (dst) CHI else CST
            val s = SunMoon.sunDay(LocalDate.parse(name.removeSuffix("-dst")), z, LAT, LON)
            val m = (LocalTime.parse(SunMoon.hm(s.setShown, z), FMT).toSecondOfDay() - LocalTime.parse(SunMoon.hm(s.riseShown, z), FMT).toSecondOfDay()) / 60
            assertEquals("$name daylight", "${m / 60}h ${m % 60}m", SunMoon.dur(s.daylightMs)); n++
        }
        assertEquals(days.size + 3, n)
    }
    /** r1 (Claude #1): hm rounds to the nearest minute (half a minute rounds up). */
    @Test fun hmRoundsToNearestMinute() {
        val d = LocalDate.of(2026, 11, 21)
        fun at(h: Int, m: Int, sec: Int) = d.atTime(h, m, sec).atZone(CHI).toInstant().toEpochMilli()
        assertEquals("7:12 AM", SunMoon.hm(at(7, 12, 29), CHI))
        assertEquals("7:13 AM", SunMoon.hm(at(7, 12, 30), CHI))
        assertEquals("12:00 AM", SunMoon.hm(at(23, 59, 45), CHI))   // next day's wall clock, fine for display
        assertEquals("7:12 AM", SunMoon.hm(at(7, 12, 29) + 999, CHI))
        assertEquals("13h 0m", SunMoon.dur(13 * 3_600_000L - 30_000L)); assertEquals("12h 59m", SunMoon.dur(13 * 3_600_000L - 30_001L))
    }
    private val FMT = java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US)
    private fun printed(hhmm: String) = LocalTime.parse(hhmm).format(FMT)

    @Test fun dialAndFormatting() {
        val d = LocalDate.of(2026, 11, 21)
        assertEquals(0f, SunMoon.dialDeg(d.atStartOfDay(CHI).toInstant().toEpochMilli(), CHI), 0.01f)
        assertEquals(180f, SunMoon.dialDeg(d.atTime(12, 0).atZone(CHI).toInstant().toEpochMilli(), CHI), 0.01f)
        assertEquals(270f, SunMoon.dialDeg(d.atTime(18, 0).atZone(CHI).toInstant().toEpochMilli(), CHI), 0.01f)
        assertEquals("7:05 AM", SunMoon.hm(d.atTime(7, 5).atZone(CHI).toInstant().toEpochMilli(), CHI)); assertEquals("—", SunMoon.hm(null, CHI))
        // a polar day/night never crashes and reports the right state (Utqiaġvik, Alaska)
        val polarNight = SunMoon.sunDay(LocalDate.of(2026, 12, 21), ZoneId.of("America/Anchorage"), 71.29, -156.79)
        assertTrue(polarNight.downAllDay); assertNull(polarNight.rise); assertEquals(0L, polarNight.daylightMs)
        val polarDay = SunMoon.sunDay(LocalDate.of(2026, 6, 21), ZoneId.of("America/Anchorage"), 71.29, -156.79)
        assertTrue(polarDay.upAllDay); assertEquals(86_400_000L, polarDay.daylightMs)
    }
}
