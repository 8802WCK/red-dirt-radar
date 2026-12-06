package com.william.radar.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.clickable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** v0.7.4 (William's 0.7.3 field video, KAMA, Nov 23): the wind controls are their OWN block: a rounded dark scrim
 *  card ([WINDY_SCRIM]) holding the wind line at the full card width and the hour slider under it at the full width,
 *  with [WINDY_GAP] before the loop scrubber. In 0.7.3 the line sat in a half-width slot beside the slider, had no
 *  backing of its own, read as floating over the scrubber and its frame dots right under it, and was ellipsized
 *  ("+1 h Mon 9 PM · SSE 10 …").
 *  - The line is never cut: no ellipsis, no maxLines; the amber "outside shooting hrs" note follows it on the same line
 *    when the worst-case line plus the note fits, else on its own line.
 *  - The block's height never changes with the text or the note: the text area is [windyLines] lines tall, worked out
 *    from the worst-case wind line ([Windy.WORST_LINES]) at this width and font scale, never from the current text.
 *  History: 0.7.2 label beside the slider (slider shrank); 0.7.3 r1/r2 label under it; 0.7.3 final one row with a
 *  fixed half-width slot (Claude MUST 2) — superseded here. */
@OptIn(ExperimentalLayoutApi::class)
@Composable fun WindyHourSlider(value: Float, max: Int, onChange: (Float) -> Unit, onFinished: () -> Unit, label: String, outside: Boolean) =
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = WINDY_GAP)) {
        val tm = rememberTextMeasurer(); val dens = LocalDensity.current
        val style = LocalTextStyle.current.merge(fontSize = WINDY_FONT, lineHeight = WINDY_LINE)
        val textW = maxWidth - WINDY_PAD_H * 2
        val px = with(dens) { textW.roundToPx() }
        // r1 (Claude nit): wrapped lines counted by laying the text out at the real width (word-wrap waste included);
        // 0.7.4 divided the one-line width by the width, which under-reserved at e.g. 320 dp ×2.0
        val oneLine = { t: String -> tm.measure(t, style, softWrap = false, maxLines = 1).size.width }
        val wrapped = { t: String -> tm.measure(t, style, constraints = Constraints(maxWidth = maxOf(1, px))).lineCount }
        val lines = remember(px, dens.fontScale, dens.density) { windyLines(oneLine, wrapped, px) }
        // r1 (Claude nit): the note's "·" only when the note shares the label's line (it does when the label is one line
        // and label + note fit the width; FlowRow then keeps them together)
        val noteShares = remember(label, px, dens.fontScale, dens.density) { noteSharesLine(oneLine, wrapped, label, px) }
        // whole pixels per line: each wrapped Text row is laid out at a whole-pixel height, so a fractional reserve
        // (15 sp × 1.3 = 58.5 px at xxhdpi) let a two-row state grow the card by 1 px
        // r1 (found by the new 320 dp ×2.0 test): the height of one laid-out line, not WINDY_LINE.toPx(). At 320 dp ×2.0
        // the reserve came to 27 dp a line while the Text laid its lines out 30 dp apart, so the 3-line state (2-line
        // label + note) grew the card by 9 dp
        val lineDp = with(dens) { remember(px, dens.fontScale, dens.density) { tm.measure("0", style, maxLines = 1).size.height }.toDp() }
        Column(Modifier.fillMaxWidth().testTag(TAG_WINDY_SLOT).background(WINDY_SCRIM, RoundedCornerShape(10.dp))
            .padding(horizontal = WINDY_PAD_H, vertical = 3.dp)) {
            // label + note as two items: the note follows on the label's line when it fits there, else on the next
            // line; the reserved height (lines) already holds the worst case, so the block never grows or shrinks
            FlowRow(Modifier.fillMaxWidth().heightIn(min = lineDp * lines)) {
                Text(label, Modifier.testTag(TAG_WINDY_LABEL), style = style, color = Color(0xFFB8F0C8), softWrap = true)
                if (outside) Text(windyNote(noteShares), Modifier.testTag(TAG_WINDY_NOTE), style = style,
                    color = AMBER, maxLines = 1, softWrap = false)
            }
            Slider(value, onChange, Modifier.fillMaxWidth().height(28.dp).testTag(TAG_WINDY_SLIDER), valueRange = 1f..max.toFloat(), steps = max - 2,
                onValueChangeFinished = onFinished)
        }
    }
/** v0.7.4: text lines the wind block reserves at a text width of [widthPx]: 1 when the worst-case wind line and the note
 *  fit on one line ([oneLine] = one-line width in px), else the most lines any worst-case line wraps to at that width
 *  ([wrapped] = line count laid out at [widthPx]; r1: word-wrap waste included) plus the note's line. Depends on width
 *  and font scale only, never on the current text. */
fun windyLines(oneLine: (String) -> Int, wrapped: (String) -> Int, widthPx: Int): Int {
    if (Windy.WORST_LINES.maxOf { oneLine(it) } + oneLine(windyNote(true)) <= widthPx) return 1
    return Windy.WORST_LINES.maxOf { wrapped(it) } + 1
}
/** r1: the note shares the label's line: the label is one line and label + " · note" fit [widthPx]. */
fun noteSharesLine(oneLine: (String) -> Int, wrapped: (String) -> Int, label: String, widthPx: Int): Boolean =
    wrapped(label) == 1 && oneLine(label) + oneLine(windyNote(true)) <= widthPx
/** r1 (Claude nit): " · outside shooting hrs" after the label; "outside shooting hrs" on its own line. */
fun windyNote(sharesLine: Boolean): String = (if (sharesLine) " · " else "") + SunMoon.OUTSIDE_SHOOTING
val WINDY_FONT = 12.sp
val WINDY_LINE = 15.sp
val WINDY_PAD_H = 8.dp
/** Space between the wind block and the loop scrubber under it. */
val WINDY_GAP = 6.dp
val WINDY_SCRIM = Color(0xF0151B24)
const val TAG_WINDY_SLOT = "windySlot"
const val TAG_WINDY_SLIDER = "windySlider"; const val TAG_WINDY_LABEL = "windyLabel"; const val TAG_WINDY_NOTE = "windyNote"
/** v0.7.4: the loop scrubber row (layout tests: the wind block never overlaps it). */
const val TAG_LOOP_SCRUBBER = "loopScrubber"
/** v0.7.4: the loop-length chips row. */
const val TAG_LOOP_CHIPS = "loopChips"
val AMBER = Color(0xFFFFCC80)

/** One bottom-row button: label, share of the row, highlighted, action. [onLongClick] / [menu] are 0.7.5 (Play frame picker). */
class BarBtn(val text: String, val weight: Float, val active: Boolean = false, val onLongClick: (() -> Unit)? = null, val menu: (@Composable () -> Unit)? = null, val tag: String? = null,
             /** 0.7.5-r3: spoken name and long-press label (TalkBack). */ val desc: String? = null, val longLabel: String? = null, val onClick: () -> Unit)

/** r1 (Claude minor): the bottom row. When every label fits its weighted share (the Pixel 11 Pro XL at normal text,
 *  i.e. the 0.7.2 layout) the buttons split the width by weight as before. When a label would be clipped (a narrow
 *  phone or large text), each button gets at least its label's measured width and the row scrolls sideways instead. */
@Composable fun BottomBar(buttons: List<BarBtn>, modifier: Modifier = Modifier, gap: Dp = 6.dp) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val tm = rememberTextMeasurer(); val style = LocalTextStyle.current.merge(fontSize = 16.sp); val dens = LocalDensity.current
    val need = buttons.map { b -> with(dens) { tm.measure(b.text, style, maxLines = 1, softWrap = false).size.width.toDp() } + BTN_PAD }
    val share = barShares(maxWidth, gap, buttons.map { it.weight })
    val fits = need.indices.all { need[it] <= share[it] }
    Row(Modifier.fillMaxWidth().then(if (fits) Modifier else Modifier.horizontalScroll(rememberScrollState())).testTag(TAG_BOTTOM_BAR),
        horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
        buttons.forEachIndexed { i, b ->
            val m = Modifier.width(if (fits) share[i] else maxOf(share[i], need[i])).then(if (b.tag != null) Modifier.testTag(b.tag!!) else Modifier)
            if (b.menu != null) Box { Btn(b.text, m, b.active, b.onLongClick, b.desc, b.longLabel, b.onClick); b.menu.invoke() }
            else Btn(b.text, m, b.active, b.onLongClick, b.desc, b.longLabel, b.onClick)
        }
    }
}
/** The weighted width of each button in [total] with [gap] between them. */
fun barShares(total: Dp, gap: Dp, weights: List<Float>): List<Dp> {
    val free = (total - gap * (weights.size - 1).coerceAtLeast(0)).coerceAtLeast(0.dp); val sum = weights.sum()
    return weights.map { free * (it / sum) }
}
/** Btn's horizontal content padding (2 dp each side) plus 2 dp of slack. */
val BTN_PAD = 6.dp
const val TAG_BOTTOM_BAR = "bottomBar"

/** v0.7.4 (Claude 0.7.3 review): the "Tracks: Smart ▾" pill and its Off / Smart / All menu. The open state lives in
 *  here, so it is dropped with the pill: when a loop starts the pill (and an open menu) goes away, and when it comes
 *  back the menu is closed (0.7.3 kept the flag in the screen, so the menu popped open again when the loop stopped).
 *  [onPick] is called only for a different mode. */
@Composable fun TracksPill(mode: Int, on: Boolean, modifier: Modifier = Modifier, onPick: (Int) -> Unit) = Box(modifier.testTag(TAG_TRACKS_PILL)) {
    var open by remember { mutableStateOf(false) }
    Text("Tracks: ${Logic.Tracks.MODES[mode]} ▾", Modifier.background(Color(0xB30A0E14), RoundedCornerShape(50)).clickable { open = true }
        .padding(horizontal = 12.dp, vertical = 8.dp), fontSize = 13.sp, color = if (on) Color.White else Color(0xFF9AA4B8), fontWeight = FontWeight.SemiBold)
    DropdownMenu(open, { open = false }) {
        Logic.Tracks.MODES.forEachIndexed { i, l -> DropdownMenuItem(text = { Text((if (i == mode) "✓ " else "   ") + l) }, modifier = Modifier.testTag("$TAG_TRACKS_ITEM$i"), onClick = {
            open = false; if (i != mode) onPick(i) }) }
    }
}
const val TAG_TRACKS_PILL = "tracksPill"; const val TAG_TRACKS_ITEM = "tracksItem"

/** 0.7.5 (William, Radar Omega): compact frame-count popup off the Play button. */
const val TAG_LOOP_CAP_NOTE = "loopCapNote"
const val TAG_LOAD_ALL = "loopLoadAll"
const val TAG_SNAP_ROW = "loopSnapRow"
/** 0.7.14: the row shown while last session's saved loop plays (until the live loop has loaded). */
fun snapLabel(newestScan: Long): String = "Saved loop (newest ${Logic.ct(newestScan).removeSuffix(" CT")}) · updating…"
/** 0.8.0-beta (C4): My places: long-press ◎ lists the saved places; one tap jumps there (MyPlace.jump). */
const val TAG_PLACES_MENU = "placesMenu"; const val PLACES_LONG_LABEL = "My places"
@Composable fun PlacesMenu(open: Boolean, onDismiss: () -> Unit, places: List<AlertWatch.Place>, selectedId: String?, onPick: (AlertWatch.Place) -> Unit) {
    DropdownMenu(open, onDismiss, modifier = Modifier.testTag(TAG_PLACES_MENU).widthIn(max = 300.dp)) {
        Text("My places", Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 2.dp), fontSize = 11.sp, color = Color(0xFF9AA4B8))
        if (places.isEmpty()) Text("No saved places yet (Settings › Alerts & Places).", Modifier.padding(horizontal = 12.dp, vertical = 6.dp), fontSize = 12.sp, color = Color(0xFFDDE3EE))
        for (p in places) DropdownMenuItem(text = { Text((if (p.id == selectedId) "✓ " else "📍 ") + p.name, fontSize = 14.sp, maxLines = 1) },
            onClick = { onDismiss(); onPick(p) }, modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp))
    }
}
/** 0.8.0-beta (C4): ◎ = follow me (tap, as before); long-press = My places. */
fun followBarBtn(follow: Boolean, onFollow: () -> Unit, onMenu: () -> Unit, menu: @Composable () -> Unit) =
    BarBtn(if (follow) "◉" else "◎", 1f, active = follow, onLongClick = onMenu, menu = menu, desc = "Follow my location", longLabel = PLACES_LONG_LABEL, onClick = onFollow)
@Composable fun LoopCountMenu(open: Boolean, onDismiss: () -> Unit, selected: Int, tdwr: Boolean, capNote: String? = null, onLoadAll: (() -> Unit)? = null, onPick: (Int) -> Unit) {
    DropdownMenu(open, onDismiss, modifier = Modifier.testTag(TAG_LOOP_MENU).widthIn(max = 320.dp)) {
        Text("Frames", Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 2.dp), fontSize = 11.sp, color = Color(0xFF9AA4B8))
        if (capNote != null) {   // 0.7.14: why the chip says 6/21f, and a one-tap way past it for this session
            Text(capNote, Modifier.padding(horizontal = 12.dp).testTag(TAG_LOOP_CAP_NOTE), fontSize = 11.5.sp, color = Color(0xFFFFD84A), maxLines = 3)
            if (onLoadAll != null) DropdownMenuItem(text = { Text("Load all $selected frames", fontSize = 14.sp, maxLines = 1) },
                modifier = Modifier.testTag(TAG_LOAD_ALL).heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                onClick = { onDismiss(); onLoadAll() })
        }
        LoopLen.COUNTS.forEach { n ->
            val mark = if (selected == n) "✓ " else "   "
            val extra = if (tdwr && n > LoopLen.TDWR_MAX) " (TDWR 25)" else ""
            val spoken = "$n frames" + if (extra.isNotEmpty()) ", TDWR shows 25" else ""
            DropdownMenuItem(
                text = { Text(mark + "$n" + extra, Modifier.clearAndSetSemantics {}, fontSize = 14.sp, maxLines = 2, softWrap = true) },
                // 0.7.5-r3 (Claude S9): "14 frames", selected state, not "check mark 14"
                modifier = Modifier.testTag("$TAG_LOOP_COUNT$n").heightIn(min = 48.dp)
                    .semantics(mergeDescendants = true) { contentDescription = spoken; this.selected = selected == n },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                onClick = { onDismiss(); if (n != selected) onPick(n) })
        }
    }
}
const val TAG_LOOP_MENU = "loopMenu"; const val TAG_LOOP_COUNT = "loopCount"
const val TAG_PLAY_BTN = "playBtn"
const val TAG_FRAME_COUNT_BTN = "frameCountBtn"
const val TAG_SETTINGS_LOOP_CHIP = "settingsLoopChip"
const val TAG_LOOP_LOADING = "loopLoading"
const val TAG_LOOP_LOADING_BAR = "loopLoadingBar"
const val TAG_SPEED_CHIPS = "speedChips"
const val TAG_LOOP_OFF = "loopOff"
const val TAG_LOOP_HINT = "loopHint"
const val TAG_SPEED_HEADING = "speedHeading"

/** 0.7.5-r2: "Loading k/n" or "Loading k/n · playing" — no "· showing newest". */
fun loopLoadingLabel(k: Int, n: Int, playing: Boolean) =
    "Loading ${minOf(k, n)}/$n" + if (playing) " · playing" else ""

/** 0.7.12: matches Header.kt's 3 dp flat cyan LinearProgressIndicator (no gap, no stop indicator, same track). */
/** 0.7.13: the loop already plays while older frames load behind it (non-blocking). r2 (Claude minor): no k/n, so the
 *  row never shows a second k/21 next to the header's frame slot; the bar still shows k/n as progress. */
fun loopFillLabel(k: Int, n: Int) = "Older frames ${minOf(k, n)}/$n"

@Composable fun LoopLoadingRow(k: Int, n: Int, playing: Boolean = false, filling: Boolean = false) = Row(verticalAlignment = Alignment.CenterVertically) {
    LinearProgressIndicator(
        progress = { if (n > 0) minOf(k, n).toFloat() / n else 0f },
        modifier = Modifier.weight(1f).padding(horizontal = 10.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).testTag(TAG_LOOP_LOADING_BAR),
        color = Color(0xFF7FD4FF),
        trackColor = Color(0x337FD4FF),
        gapSize = 0.dp,
        drawStopIndicator = {}
    )
    Text(if (filling) loopFillLabel(k, n) else loopLoadingLabel(k, n, playing), Modifier.testTag(TAG_LOOP_LOADING), fontSize = 12.sp, color = Color(0xFF7FD4FF), maxLines = 1, softWrap = false)
}

/** 0.7.5-r2: Slow/Normal/Fast chips, scrollable so they fit at 320/360 dp. */
@Composable fun LoopSpeedChips(frameCount: Int, selected: Int, onPick: (Int) -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()).testTag(TAG_SPEED_CHIPS), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Logic.Loop.SPEEDS.forEachIndexed { i, (l, ms) ->
            val shown = Logic.Loop.frameMsFor(frameCount.coerceAtLeast(2), ms)
            FilterChip(selected == i, { onPick(i) }, { Text("$l ${shown} ms") }, Modifier.height(48.dp).testTag("speedChip$i"))
        }
    }

/** 0.7.5-r3 (Claude S9 / N4): the Play button as MainActivity builds it: spoken "Play loop" / "Pause loop"; the
 *  long-press (frame picker) is offered only with Level II on, labelled "Choose number of frames". */
const val TAG_MODE_2D = "mode2d"
const val TAG_MODE_3D = "mode3d"
/** 0.8.5: compact segmented "2D | 3D" control (like Radar Omega's), always on the map. The selected side is the cyan one. */
@Composable fun Mode3dToggle(is3d: Boolean, on2d: () -> Unit, on3d: () -> Unit, modifier: Modifier = Modifier) = Row(
    modifier.background(Color(0xCC0C1016), RoundedCornerShape(8.dp)).padding(2.dp)) {
    @Composable fun seg(text: String, on: Boolean, tag: String, click: () -> Unit) = Box(
        Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 36.dp).background(if (on) Color(0xFF7FD4FF) else Color.Transparent, RoundedCornerShape(6.dp))
            .clickable(onClick = click).testTag(tag), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (on) Color(0xFF05070A) else Color(0xFFDDE3EE), maxLines = 1, softWrap = false) }
    seg("2D", !is3d, TAG_MODE_2D, on2d); seg("3D", is3d, TAG_MODE_3D, on3d)
}

fun playBarBtn(playing: Boolean, l2On: Boolean, onToggle: () -> Unit, onMenu: () -> Unit, menu: @Composable () -> Unit) =
    BarBtn(if (playing) "⏸" else "▶", 1f, onLongClick = if (l2On) onMenu else null, menu = menu, tag = TAG_PLAY_BTN,
        desc = if (playing) "Pause loop" else "Play loop", longLabel = PLAY_LONG_LABEL, onClick = onToggle)
const val PLAY_LONG_LABEL = "Choose number of frames"

/** 0.7.8 (Scope 4): quick frame-count control right next to Play in the bottom bar. */
fun frameCountBarBtn(loop: Int, onMenu: () -> Unit, tdwr: Boolean = false, loaded: Int? = null, asked: Int? = null, menu: @Composable () -> Unit): BarBtn {
    val shown = if (loop <= 1) 1 else LoopLen.forSite(loop, tdwr)
    val actual = loaded?.takeIf { shown > 1 && it in 1 until shown }
    // 0.7.14: light data shortened the loop (e.g. 6 of the 21 picked): say so on the chip
    val capped = asked?.let { LoopLen.forSite(it, tdwr) }?.takeIf { shown > 1 && it > shown }
    val label = when {
        shown <= 1 -> "Off ▾"
        capped != null -> "$shown/${capped}f ▾"
        actual != null -> "${actual}f ▾"
        else -> "${shown}f ▾"
    }
    val desc = when {
        shown <= 1 -> "Loop frame count: Off, 1 frame"
        capped != null -> "Loop frame count: $shown of $capped frames, shortened by light data"
        actual != null -> "Loop frame count: $actual of $shown frames loaded"
        else -> "Loop frame count: $shown frames"
    }
    return BarBtn(label, 1.1f, menu = menu, tag = TAG_FRAME_COUNT_BTN, desc = desc, onClick = onMenu)
}

/** 0.7.5-r3 / 0.7.8: the Settings frame-count chips (Off + 7/14/21/30/50/75) and wrapping hint line.
 *  Preserves TAG_LOOP_OFF and TAG_LOOP_HINT ("long-press Play") for V075AndroidTest. */
@Composable fun LoopOffAndHint(loop: Int, last: Int, tdwr: Boolean = false, onLoop: (Int) -> Unit) = Column(Modifier.fillMaxWidth()) {
    Row(Modifier.horizontalScroll(rememberScrollState()).testTag(TAG_LOOP_CHIPS), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(loop == 1, { onLoop(if (loop == 1) LoopLen.restoreFromOff(loop, last) else 1) }, { Text("Off") }, Modifier.height(48.dp).testTag(TAG_LOOP_OFF))
        LoopLen.COUNTS.forEach { n ->
            val label = if (tdwr && n > LoopLen.TDWR_MAX) "$n (25)" else "$n"
            FilterChip(loop == n, { onLoop(n) }, { Text(label) }, Modifier.height(48.dp).testTag("$TAG_SETTINGS_LOOP_CHIP$n"))
        }
    }
    if (loop > 1) Text("$loop frames · tap above or long-press Play", Modifier.testTag(TAG_LOOP_HINT).fillMaxWidth(), fontSize = 12.sp, color = Color(0xFF9AA4B8))
}
