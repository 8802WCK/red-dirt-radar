package com.william.radar.nativeapp

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.sin

/** v0.7.2: the Sun & Moon card (opened from the ☀ button; a compact sheet, ~230 dp tall). */
@Composable fun SunMoonCard(place: SunMoon.Place, zone: ZoneId, now: Long) {
    var moonTab by remember { mutableStateOf(false) }
    val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val sd = remember(date, place, zone) { SunMoon.sunDay(date, zone, place.lat, place.lon) }
    val md = remember(date, place, zone) { SunMoon.moonDay(date, zone, place.lat, place.lon) }
    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp).navigationBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!moonTab, { moonTab = false }, { Text("Sun") }, Modifier.height(40.dp))
            FilterChip(moonTab, { moonTab = true }, { Text("Moon") }, Modifier.height(40.dp))
            Text("for ${place.label}", fontSize = 12.sp, color = Color(0xFF9AA7B8), maxLines = 1)
        }
        if (!moonTab) Row(verticalAlignment = Alignment.CenterVertically) {
            SunDial(sd, zone, now, Modifier.size(120.dp))
            Spacer(Modifier.width(14.dp))
            Column {
                Line("First light", SunMoon.hm(sd.firstLight, zone)); Line("Sunrise", SunMoon.hm(sd.riseShown, zone))   // r2: same minutes as the shooting window
                Line("Sunset", SunMoon.hm(sd.setShown, zone)); Line("Last light", SunMoon.hm(sd.lastLight, zone))
                Line("Daylight", SunMoon.dur(sd.daylightMs))
                val sh = SunMoon.shootingHours(sd)
                Text("Legal shooting hours (OK)", fontSize = 12.sp, color = Color(0xFFFFD84A), modifier = Modifier.padding(top = 4.dp))
                Text(sh?.let { "${SunMoon.hm(it.first, zone)} – ${SunMoon.hm(it.second, zone)}" } ?: "—", fontSize = 15.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        } else MoonTab(md, place, zone, now)
    }
}

/** v0.7.4 (William): the compact moon tab, same height as the sun tab: a moon disc lit as it is now (waxing = right
 *  side lit, as seen from the northern hemisphere), and rise / set today, phase, illumination now, up or down now, and
 *  the next full and new moon (SunMoon.nextPhase). All from the existing Schlyter positions; nothing is downloaded. */
@Composable fun MoonTab(md: SunMoon.MoonDay, place: SunMoon.Place, zone: ZoneId, now: Long) {
    val minute = now / 60_000L
    val (il, wax) = remember(minute) { SunMoon.illumination(now) }
    val up = remember(minute, place) { SunMoon.moonUp(now, place.lat, place.lon) }
    // r1 (Claude nit): keyed on the minute (0.7.4: the hour), so a phase that just passed is never shown; ~150 cheap
    // position evaluations each, once a minute
    val nextFull = remember(minute) { SunMoon.nextPhase(now, 180.0) }
    val nextNew = remember(minute) { SunMoon.nextPhase(now, 0.0) }
    Row(Modifier.padding(top = 8.dp).testTag(TAG_MOON_TAB), verticalAlignment = Alignment.CenterVertically) {
        MoonDisc(il, wax, Modifier.size(84.dp))
        Spacer(Modifier.width(14.dp))
        Column {
            // r1 (Claude nit): an 80 dp key column (sun tab keeps 96 dp), so "Waxing Gibbous" and "Nov 24, 9:02 AM" stay
            // on one line at 360 dp ×1.3
            Line("Phase", md.phase, MOON_KEY_W)
            Line("Lit now", "${kotlin.math.round(il * 100).toInt()} %" + if (up) " · up now" else " · down now", MOON_KEY_W)
            Line("Moonrise", md.rise?.let { SunMoon.hm(it, zone) } ?: "none today", MOON_KEY_W)
            Line("Moonset", md.set?.let { SunMoon.hm(it, zone) } ?: "none today", MOON_KEY_W)
            Line("Full moon", SunMoon.dayHm(nextFull, zone), MOON_KEY_W)
            Line("New moon", SunMoon.dayHm(nextNew, zone), MOON_KEY_W)
        }
    }
}
const val TAG_MOON_TAB = "moonTab"
val MOON_KEY_W = 80.dp

/** The moon as lit: a dark disc, the lit half on the sun's side, and the terminator an ellipse whose half-width is
 *  |1 − 2·illuminated| of the radius (bulging into the dark half when gibbous). */
@Composable fun MoonDisc(illum: Double, waxing: Boolean, modifier: Modifier) = Canvas(modifier) {
    val r = size.minDimension / 2f * 0.92f; val c = Offset(size.width / 2f, size.height / 2f)
    drawCircle(Color(0xFF2A3140), r, c)
    val lit = Color(0xFFF2EBD3)
    val path = androidx.compose.ui.graphics.Path()
    val n = 48; val k = (1.0 - 2.0 * illum).toFloat()   // terminator x-scale: +1 new … 0 quarter … −1 full
    val side = if (waxing) 1f else -1f                   // lit limb on the right while waxing
    for (i in 0..n) { val a = Math.PI * i / n - Math.PI / 2   // limb, top → bottom on the lit side
        val x = c.x + side * r * cos(a).toFloat(); val y = c.y + r * sin(a).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
    for (i in n downTo 0) { val a = Math.PI * i / n - Math.PI / 2   // terminator, bottom → top
        path.lineTo(c.x + side * k * r * cos(a).toFloat(), c.y + r * sin(a).toFloat()) }
    path.close()
    drawPath(path, lit)
    drawCircle(Color(0x55FFFFFF), r, c, style = Stroke(1.dp.toPx()))
}

@Composable private fun Line(k: String, v: String, keyW: Dp = 96.dp) = Row(Modifier.padding(vertical = 1.dp)) {
    Text(k, Modifier.width(keyW), fontSize = 13.sp, color = Color(0xFF9AA7B8)); Text(v, fontSize = 14.sp, color = Color.White)
}

/** 24-hour dial: midnight at the top, clockwise; the daylight arc (sunrise → sunset), civil twilight thinner, and a dot
 *  for the sun's position now. */
@Composable private fun SunDial(sd: SunMoon.SunDay, zone: ZoneId, now: Long, modifier: Modifier) = Canvas(modifier) {
    val w = 10.dp.toPx(); val inset = w / 2 + 6.dp.toPx(); val sz = Size(size.width - 2 * inset, size.height - 2 * inset); val tl = Offset(inset, inset)
    fun a(ms: Long) = SunMoon.dialDeg(ms, zone) - 90f   // Compose angles: 0° = 3 o'clock
    fun sweep(x: Long, y: Long) = ((SunMoon.dialDeg(y, zone) - SunMoon.dialDeg(x, zone)) + 360f) % 360f
    drawArc(Color(0xFF1A2130), 0f, 360f, false, tl, sz, style = Stroke(w))
    if (sd.firstLight != null && sd.lastLight != null) drawArc(Color(0xFF6B5A2A), a(sd.firstLight), sweep(sd.firstLight, sd.lastLight), false, tl, sz, style = Stroke(w * 0.5f))
    if (sd.rise != null && sd.set != null) drawArc(Color(0xFFFFC94A), a(sd.rise), sweep(sd.rise, sd.set), false, tl, sz, style = Stroke(w))
    else if (sd.upAllDay) drawArc(Color(0xFFFFC94A), 0f, 360f, false, tl, sz, style = Stroke(w))
    val ang = Math.toRadians(a(now).toDouble()); val r = sz.width / 2; val c = Offset(size.width / 2, size.height / 2)
    drawCircle(Color.White, w * 0.7f, Offset(c.x + r * cos(ang).toFloat(), c.y + r * sin(ang).toFloat()))
}
