package com.william.radar.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Everything the v0.3.1 header shows; built in MainActivity, pure data so it can be rendered in tests. */
data class HeaderState(
    val site: String, val siteName: String, val product: String,
    /** Time of the frame on screen (yellow), and the newest scan available. */
    val frameTime: Long?, val latestTime: Long?, val frameIdx: Int, val frameCount: Int,
    val health: Int, val warnings: List<String>, val tvs: Int, val meso: Int,
    /** Chips for the details panel: feed + whether it is shown. */
    val chips: List<Pair<Logic.Feed, Boolean>>,
    /** Full sentences for the details panel (never truncated), with their colour. */
    val notes: List<Pair<String, Long>>,
    val now: Long,
    /** v0.3.4: (frames on screen, frames wanted) while the loop is still downloading. */
    val loading: Pair<Int, Int>? = null,
    /** v0.3.6 (D3): last data-event lines (Logic.EventLog), shown collapsed under the notes. */
    val log: List<String> = emptyList(),
    /** v0.7.3 (DIAG Q3): clear-air scan hint, e.g. "clear-air · ~9 min scans" (Logic.clearAirHint); shown in dropdown since 0.7.6. */
    val hint: String? = null,
    /** v0.7.6: shown volume VCP number, moved into the header dropdown. */
    val vcp: Int? = null,
)

private val Glass = Color(0xB30A0E14)          // ~70 % opaque: map stays visible behind the bar
private val Yellow = Color(0xFFFFD84A)
fun healthColor(h: Int) = when (h) { 0 -> Color(0xFF3BD16F); 1 -> Color(0xFFFFCC33); else -> Color(0xFFFF4D4D) }

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun StatusHeader(s: HeaderState, expanded: Boolean, pinned: Boolean, onToggle: () -> Unit, onPin: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val dotHealth = Logic.headerHealth(s.health, s.latestTime ?: s.frameTime, s.now)
    val barDesc = Logic.headerContentDescription(s)
    Column(modifier.fillMaxWidth().background(Glass, RoundedCornerShape(12.dp))) {
        // ---- 0.7.6 / r2: strictly one compact line + fixed 3 dp progress bar slot (zero height jiggle loading vs loaded) ----
        Column(
            Modifier.fillMaxWidth().testTag(TAG_HEADER_BAR).clickable(onClick = onToggle)
                .semantics(mergeDescendants = true) {
                    contentDescription = barDesc
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }
                .padding(horizontal = 6.dp, vertical = 5.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Box(Modifier.size(8.dp).background(healthColor(dotHealth), CircleShape).testTag(TAG_HEADER_DOT))
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Color.White, fontSize = 11.5.sp)) { append(s.site) }
                        append(" ")
                        withStyle(SpanStyle(color = Color(0xFFC8D0E0), fontSize = 10.sp)) { append(s.product) }
                    },
                    Modifier.weight(1f).widthIn(min = 52.dp).testTag(TAG_HEADER_SITE),
                    maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis
                )
                val tStyle = TextStyle(fontFeatureSettings = "tnum", fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold)
                if (s.frameTime != null) {
                    val timeTxt = Logic.ctCompact(s.frameTime, s.now)
                    val timePad = when {
                        kotlin.math.abs(s.now - s.frameTime) < 12 * 3_600_000L -> "00:00p"
                        kotlin.math.abs(s.now - s.frameTime) < 6 * 86_400_000L -> "Sat 00:00p"
                        else -> "12/31 00:00p"
                    }
                    Box(contentAlignment = Alignment.CenterEnd) {
                        Text(timePad, Modifier.alpha(0f).clearAndSetSemantics {}, style = tStyle, maxLines = 1, softWrap = false)
                        Text(timeTxt, Modifier.testTag(TAG_HEADER_TIME), color = Yellow, style = tStyle, maxLines = 1, softWrap = false)
                    }
                    if (s.frameCount > 1) {
                        val countPad = when {
                            s.frameCount >= 100 -> "000/000"
                            s.frameCount >= 10 -> "00/00"
                            else -> "0/0"
                        }
                        Box(contentAlignment = Alignment.CenterEnd) {
                            Text(countPad, Modifier.alpha(0f).clearAndSetSemantics {}, style = tStyle, maxLines = 1, softWrap = false)
                            Text("${s.frameIdx + 1}/${s.frameCount}", Modifier.testTag(TAG_HEADER_COUNT), color = Yellow, style = tStyle, maxLines = 1, softWrap = false)
                        }
                    }
                } else {
                    Text("waiting…", Modifier.testTag(TAG_HEADER_TIME), fontSize = 10.sp, color = Color(0xFF9AA4B8), maxLines = 1, softWrap = false)
                }
                androidx.compose.foundation.Canvas(Modifier.size(10.dp).testTag(TAG_HEADER_CHEVRON).clearAndSetSemantics {}) {
                    val p = androidx.compose.ui.graphics.Path().apply {
                        val w = size.width; val h = size.height
                        if (expanded) {
                            moveTo(w * 0.15f, h * 0.68f); lineTo(w * 0.5f, h * 0.28f); lineTo(w * 0.85f, h * 0.68f)
                        } else {
                            moveTo(w * 0.15f, h * 0.32f); lineTo(w * 0.5f, h * 0.72f); lineTo(w * 0.85f, h * 0.32f)
                        }
                    }
                    drawPath(p, Color(0xFF9AA4B8), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.8.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                }
            }
            if (s.warnings.isNotEmpty() || s.tvs > 0 || s.meso > 0) {
                FlowRow(Modifier.fillMaxWidth().padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    for (w in s.warnings) Pill(Logic.warnPill(w) + " HERE", if (w == "Tornado Warning") Color(0xFFE01010) else Color(0xFFE07000))
                    if (s.tvs > 0) Pill("TVS ×${s.tvs}", Color(0xFFE01010))
                    if (s.meso > 0) Pill("MESO ×${s.meso}", Color(0xFFE07000))
                }
            }
            // Fixed 3 dp slot under the front line: bar when loading, empty 3 dp space when loaded (no height jiggle).
            Box(Modifier.fillMaxWidth().padding(top = 3.dp).height(3.dp)) {
                if (s.loading != null) {
                    val p = if (s.loading.second > 0) minOf(s.loading.first, s.loading.second).toFloat() / s.loading.second else 0f
                    LinearProgressIndicator(
                        progress = { p },
                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(2.dp)).testTag(TAG_HEADER_PROGRESS),
                        color = Color(0xFF7FD4FF),
                        trackColor = Color(0x337FD4FF),
                        gapSize = 0.dp,
                        drawStopIndicator = {}
                    )
                }
            }
        }
        if (expanded) {
            Column(Modifier.fillMaxWidth().testTag(TAG_HEADER_DROPDOWN).clickable(onClick = onToggle).padding(start = 10.dp, end = 10.dp, bottom = 5.dp)) {
                Text(s.siteName, fontSize = 12.sp, color = Color(0xFFB8C2D6))
                FlowRow(Modifier.fillMaxWidth().padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (s.frameTime != null) {
                        val latest = s.latestTime == null || s.frameTime == s.latestTime
                        val (ageTxt, newestTxt) = Logic.frameAgeLine(s.frameTime, if (latest) null else s.latestTime, s.now)
                        Text(ageTxt, Modifier.testTag(TAG_HEADER_AGE), fontSize = 12.sp, color = Color(0xFF9AA4B8))
                        newestTxt?.let { Text(it, Modifier.testTag(TAG_HEADER_NEWEST), fontSize = 12.sp, color = Color(0xFF9AA4B8)) }
                    }
                    s.vcp?.takeIf { it > 0 }?.let { Text("VCP $it", Modifier.testTag(TAG_HEADER_VCP), fontSize = 12.sp, color = Color(0xFF7F8AA0)) }
                    s.hint?.let { Text(it, Modifier.testTag(TAG_HEADER_HINT), fontSize = 12.sp, color = Color(0xFF7F8AA0)) }
                    s.loading?.let { ld -> Text("loading ${minOf(ld.first, ld.second)}/${ld.second} frames", Modifier.testTag(TAG_HEADER_LOADING), fontSize = 12.sp, color = Color(0xFF7FD4FF)) }
                }
                FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    for ((f, on) in s.chips) AgeChip(f.name, f.t, f.okMin, s.now, on)
                }
                for ((t, c) in s.notes) Text(t, Modifier.padding(top = 3.dp), fontSize = 12.sp, color = Color(c), lineHeight = 15.sp)
                if (s.log.isNotEmpty()) {
                    var open by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
                    Text((if (open) "▾ " else "▸ ") + "Data log (last ${s.log.size})", Modifier.padding(top = 4.dp).clickable { open = !open },
                        fontSize = 12.sp, color = Color(0xFF7FD4FF))
                    if (open) for (l in s.log) Text(l, fontSize = 10.sp, color = Color(0xFF9AA4B8), lineHeight = 12.sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                }
                Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("All times CT · tap to close" + if (pinned) "" else " (closes by itself in 8 s)", Modifier.weight(1f), fontSize = 11.sp, color = Color(0xFF6F7A8E))
                    Text("Keep open", fontSize = 12.sp, color = Color(0xFFB8C2D6)); Spacer(Modifier.width(6.dp))
                    Switch(pinned, onPin, Modifier.height(28.dp), colors = SwitchDefaults.colors())
                }
            }
        }
    }
}

@Composable fun Pill(t: String, c: Color) =
    Text(t, Modifier.background(c, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 1.dp), fontSize = 12.sp,
        color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)

const val TAG_HEADER_HINT = "headerHint"
const val TAG_HEADER_LOADING = "headerLoading"; const val TAG_HEADER_CHEVRON = "headerChevron"   // r2
const val TAG_HEADER_TIME = "headerTime"; const val TAG_HEADER_AGE = "headerAge"; const val TAG_HEADER_NEWEST = "headerNewest"
const val TAG_HEADER_BAR = "headerBar"; const val TAG_HEADER_DOT = "headerDot"; const val TAG_HEADER_PROGRESS = "headerProgress"
const val TAG_HEADER_COUNT = "headerCount"; const val TAG_HEADER_SITE = "headerSite"; const val TAG_HEADER_VCP = "headerVcp"; const val TAG_HEADER_DROPDOWN = "headerDropdown"
