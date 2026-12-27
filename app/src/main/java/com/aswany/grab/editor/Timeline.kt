package com.aswany.grab.editor

import android.os.SystemClock
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aswany.grab.Brand
import com.aswany.grab.BrandLight
import com.aswany.grab.Muted
import com.aswany.grab.Surface2
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val RULER = 22.dp
private val CLIP_H = 56.dp
private val LANE_H = 30.dp
private val LANE_GAP = 6.dp
private val HANDLE = 15.dp
private const val MIN_MS = 200L

private val TextLane = Color(0xFFB4762E)
private val PictureLane = Color(0xFF3D7A6A)
private val SongLane = Color(0xFF35608F)

/** A bar under the clips: a picture, a text or a song. */
private class Bar(val sel: Sel, val lane: Int, val start: Long, val end: Long, val label: String, val color: Color)

/** Bars that overlap in time go to different lanes. */
private fun bars(p: Project): List<Bar> {
    val out = ArrayList<Bar>()
    fun place(ends: ArrayList<Long>, base: Int, start: Long, end: Long): Int {
        var l = ends.indexOfFirst { it <= start }
        if (l < 0) { l = ends.size; ends += end } else ends[l] = end
        return base + l
    }
    val top = ArrayList<Long>()
    p.overlays.sortedBy { it.startMs }.forEach {
        out += Bar(Sel(Kind.OVERLAY, it.id), place(top, 0, it.startMs, it.endMs), it.startMs, it.endMs,
            if (it.isText) it.text.replace('\n', ' ').ifBlank { "نص" } else "صورة", if (it.isText) TextLane else PictureLane)
    }
    val low = ArrayList<Long>()
    p.music.sortedBy { it.startMs }.forEach {
        out += Bar(Sel(Kind.MUSIC, it.id), place(low, top.size, it.startMs, it.endMs), it.startMs, it.endMs, it.name, SongLane)
    }
    return out
}

private enum class Grab { NONE, LEFT, RIGHT, BODY }
private enum class Mode { WAIT, SCROLL, LANES, PINCH, TRIM, MOVE }

@Composable
fun Timeline(ed: Editor, onAdd: () -> Unit, modifier: Modifier = Modifier) {
    val p = ed.project
    val bars = remember(p) { bars(p) }
    val current by rememberUpdatedState(bars)
    val text = rememberTextMeasurer(cacheSize = 64)
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val fling = remember { arrayOfNulls<Job>(1) }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(modifier.clipToBounds()) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    .pointerInput(ed) {
                        val clipTop = RULER.toPx(); val clipH = CLIP_H.toPx()
                        val laneTop = clipTop + clipH + 10.dp.toPx()
                        val laneStep = (LANE_H + LANE_GAP).toPx()
                        fun scale() = ed.zoom.dp.toPx() / 1000f // pixels per millisecond
                        fun view() = ed.viewMs ?: ed.preview.position.toFloat()
                        fun x(t: Long) = size.width / 2f + (t - view()) * scale()

                        /** The bar or clip under the finger, and whether it's one of the edges of the selected one. */
                        fun find(o: Offset): Pair<Sel?, Grab> {
                            val reach = 13.dp.toPx(); val edge = HANDLE.toPx()
                            fun edges(s: Sel, a: Float, b: Float): Pair<Sel?, Grab>? = when {
                                s != ed.sel -> null
                                o.x in (a - edge - reach)..(a + min(reach / 2, (b - a) / 4)) -> s to Grab.LEFT
                                o.x in (b - min(reach / 2, (b - a) / 4))..(b + edge + reach) -> s to Grab.RIGHT
                                else -> null
                            }
                            if (o.y in clipTop..(clipTop + clipH)) {
                                var t = 0L
                                val spans = ed.project.clips.map { c -> Triple(c, x(t), x(t + c.lenMs)).also { t += c.lenMs } }
                                spans.forEach { (c, a, b) -> edges(Sel(Kind.CLIP, c.id), a, b)?.let { return it } }
                                spans.firstOrNull { (_, a, b) -> o.x in a..b }?.let { return Sel(Kind.CLIP, it.first.id) to Grab.BODY }
                            } else if (o.y >= laneTop - LANE_GAP.toPx()) {
                                val lane = ((o.y - laneTop + ed.laneScroll) / laneStep).toInt()
                                val row = current.filter { it.lane == lane }
                                row.forEach { b -> edges(b.sel, x(b.start), x(b.end))?.let { return it } }
                                row.firstOrNull { o.x in x(it.start)..x(it.end) }?.let { return it.sel to Grab.BODY }
                            }
                            return null to Grab.NONE
                        }

                        /** The small square between two clips. */
                        fun seam(o: Offset): String? {
                            if (o.y !in clipTop..(clipTop + clipH)) return null
                            var t = 0L
                            for (c in ed.project.clips.dropLast(1)) {
                                t += c.lenMs
                                if (abs(o.x - x(t)) < 14.dp.toPx()) return c.id
                            }
                            return null
                        }

                        awaitEachGesture {
                            val down = awaitFirstDown()
                            fling[0]?.cancel()
                            val (hit, grab) = find(down.position)
                            val speed = VelocityTracker()
                            speed.addPosition(down.uptimeMillis, down.position)
                            var mode = Mode.WAIT
                            var moved = Offset.Zero
                            val p0 = ed.project
                            val view0 = ed.preview.position
                            var at = view0.toFloat()
                            var snapped = false
                            val snaps by lazy { snapPoints(p0, view0, hit) }

                            fun drag(dMs: Float) {
                                val near = 7.dp.toPx() / scale()
                                fun snap(t: Long): Long {
                                    val s = snaps.minByOrNull { abs(it - t) }
                                    val on = s != null && abs(s - t) < near
                                    if (on && !snapped) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    snapped = on
                                    return if (on) s!! else t
                                }
                                if (mode == Mode.MOVE) moveBar(ed, p0, hit!!, dMs, ::snap)
                                else trim(ed, p0, view0, hit!!, grab == Grab.LEFT, dMs, ::snap)
                            }

                            while (true) {
                                val held = mode == Mode.WAIT && grab == Grab.BODY && hit?.kind != Kind.CLIP
                                val left = viewConfiguration.longPressTimeoutMillis - (SystemClock.uptimeMillis() - down.uptimeMillis)
                                val ev = if (held) withTimeoutOrNull(max(1, left)) { awaitPointerEvent() } else awaitPointerEvent()
                                if (ev == null) {
                                    // Held still on a bar: now it moves with the finger
                                    mode = Mode.MOVE
                                    ed.preview.pause()
                                    ed.select(hit)
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    moved = Offset.Zero
                                    continue
                                }
                                val fingers = ev.changes.filter { it.pressed }
                                if (fingers.isEmpty()) {
                                    ev.changes.forEach { it.consume() }
                                    break
                                }
                                if (fingers.size >= 2 && mode in setOf(Mode.WAIT, Mode.SCROLL, Mode.PINCH)) {
                                    mode = Mode.PINCH
                                    ed.preview.pause()
                                    ed.zoom = (ed.zoom * ev.calculateZoom()).coerceIn(4f, 400f)
                                    ev.changes.forEach { it.consume() }
                                    continue
                                }
                                if (mode == Mode.PINCH) { ev.changes.forEach { it.consume() }; continue }
                                val f = fingers.first()
                                val d = f.positionChange()
                                moved += d
                                speed.addPosition(f.uptimeMillis, f.position)
                                if (mode == Mode.WAIT) {
                                    if (moved.getDistance() < viewConfiguration.touchSlop) continue
                                    val sideways = abs(moved.x) >= abs(moved.y)
                                    mode = when {
                                        grab == Grab.LEFT || grab == Grab.RIGHT -> Mode.TRIM
                                        sideways && grab == Grab.BODY && hit == ed.sel && hit?.kind != Kind.CLIP -> Mode.MOVE
                                        sideways -> Mode.SCROLL
                                        else -> Mode.LANES
                                    }
                                    ed.preview.pause()
                                    if (mode == Mode.TRIM || mode == Mode.MOVE) moved = Offset.Zero
                                }
                                when (mode) {
                                    Mode.SCROLL -> {
                                        at = (at - d.x / scale()).coerceIn(0f, ed.project.lenMs.toFloat())
                                        ed.preview.seek(at.roundToLong(), scrubbing = true)
                                    }
                                    Mode.LANES -> {
                                        val lanes = (current.maxOfOrNull { it.lane } ?: -1) + 1
                                        val room = size.height - laneTop
                                        ed.laneScroll = (ed.laneScroll - d.y).coerceIn(0f, max(0f, lanes * laneStep + 8.dp.toPx() - room))
                                    }
                                    Mode.TRIM, Mode.MOVE -> drag(moved.x / scale())
                                    else -> Unit
                                }
                                f.consume()
                            }

                            when (mode) {
                                Mode.WAIT -> {
                                    val s = seam(down.position)
                                    if (s != null && grab != Grab.LEFT && grab != Grab.RIGHT) {
                                        ed.preview.pause()
                                        ed.select(null)
                                        ed.fadeClip = s
                                        ed.panel = Panel.TRANSITION
                                    } else ed.select(if (hit == ed.sel) (if (grab == Grab.BODY) null else ed.sel) else hit)
                                }
                                Mode.SCROLL -> {
                                    val v = -speed.calculateVelocity().x / scale()
                                    if (abs(v) * scale() > 500) fling[0] = scope.launch {
                                        try {
                                            AnimationState(at, v).animateDecay(splineBasedDecay(density)) {
                                                val t = value.coerceIn(0f, ed.project.lenMs.toFloat())
                                                ed.preview.seek(t.roundToLong(), scrubbing = true)
                                                if (t != value) cancelAnimation()
                                            }
                                        } finally {
                                            if (!ed.preview.playing) ed.preview.seek(ed.preview.position)
                                        }
                                    } else ed.preview.seek(at.roundToLong())
                                }
                                Mode.TRIM, Mode.MOVE -> {
                                    val v = ed.viewMs
                                    ed.viewMs = null
                                    ed.settle()
                                    ed.preview.seek((v?.roundToLong() ?: ed.preview.position).coerceIn(0, ed.project.lenMs))
                                }
                                else -> Unit
                            }
                        }
                    }
            ) {
                draw(ed, bars, text)
            }
            // Always within reach, wherever the timeline is
            Column(Modifier.offset(y = RULER + 8.dp).padding(start = 6.dp)) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xE6232327))
                        .clickable { ed.change(p.copy(muted = !p.muted)) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (p.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        if (p.muted) "شغّل صوت الفيديو" else "اكتم صوت الفيديو", tint = if (p.muted) BrandLight else Color.White, modifier = Modifier.size(20.dp))
                }
            }
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(y = RULER + 8.dp)
                    .padding(end = 6.dp)
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White)
                    .clickable(onClick = onAdd),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Add, "ضيف فيديو أو صورة", tint = Color.Black) }
        }
    }
}

/** Moments worth sticking to: the line, the ends of the clips and of the other bars. */
private fun snapPoints(p: Project, line: Long, moving: Sel?): List<Long> = buildList {
    add(0); add(line); add(p.lenMs)
    var t = 0L
    p.clips.forEach { t += it.lenMs; add(t) }
    p.overlays.filter { it.id != moving?.id }.forEach { add(it.startMs); add(it.endMs) }
    p.music.filter { it.id != moving?.id }.forEach { add(it.startMs); add(it.endMs) }
}

private fun moveBar(ed: Editor, p0: Project, s: Sel, dMs: Float, snap: (Long) -> Long) {
    fun place(start: Long, len: Long): Long {
        val t = (start + dMs).roundToLong()
        val a = snap(t)
        if (a != t) return max(0, a)
        val e = snap(t + len)
        return max(0, e - len)
    }
    when (s.kind) {
        Kind.OVERLAY -> p0.overlays.first { it.id == s.id }.let { o ->
            val a = place(o.startMs, o.endMs - o.startMs)
            ed.live(p0.editOverlay(s.id) { it.copy(startMs = a, endMs = a + o.endMs - o.startMs) })
        }
        Kind.MUSIC -> p0.music.first { it.id == s.id }.let { m -> ed.live(p0.editMusic(s.id) { it.copy(startMs = place(m.startMs, m.lenMs)) }) }
        Kind.CLIP -> Unit
    }
}

private fun trim(ed: Editor, p0: Project, view0: Long, s: Sel, left: Boolean, dMs: Float, snap: (Long) -> Long) {
    when (s.kind) {
        Kind.CLIP -> {
            val c = p0.clips.first { it.id == s.id }
            val d = (dMs * c.speed).roundToLong()
            val shortest = (MIN_MS * c.speed).roundToLong()
            val n = when {
                c.image -> c.copy(outMs = (c.outMs + if (left) -d else d).coerceIn(MIN_MS, c.srcMs))
                left -> c.copy(inMs = (c.inMs + d).coerceIn(0, max(0, c.outMs - shortest)))
                else -> c.copy(outMs = (c.outMs + d).coerceIn(min(c.srcMs, c.inMs + shortest), c.srcMs))
            }
            ed.liveTrim(p0.edit(c.id) { n })
            // The far edge stays put on screen, so the edge being dragged stays under the finger
            ed.viewMs = if (left) view0 - (c.lenMs - n.lenMs).toFloat() else view0.toFloat()
            ed.preview.showSource(n, if (left) n.inMs else n.outMs - 1)
        }
        Kind.OVERLAY -> {
            val o = p0.overlays.first { it.id == s.id }
            ed.live(p0.editOverlay(s.id) {
                if (left) it.copy(startMs = snap((o.startMs + dMs).roundToLong()).coerceIn(0, o.endMs - MIN_MS))
                else it.copy(endMs = max(o.startMs + MIN_MS, snap((o.endMs + dMs).roundToLong())))
            })
        }
        Kind.MUSIC -> {
            val m = p0.music.first { it.id == s.id }
            ed.live(p0.editMusic(s.id) {
                if (left) {
                    val a = snap((m.startMs + dMs).roundToLong()).coerceIn(max(0, m.startMs - m.inMs), m.endMs - MIN_MS)
                    it.copy(startMs = a, inMs = m.inMs + a - m.startMs, lenMs = m.endMs - a)
                } else it.copy(lenMs = (snap((m.endMs + dMs).roundToLong()) - m.startMs).coerceIn(MIN_MS, max(MIN_MS, m.srcMs - m.inMs)))
            })
        }
    }
}

// ------------------------------------------------------------------ drawing

private fun DrawScope.draw(ed: Editor, bars: List<Bar>, text: TextMeasurer) {
    val p = ed.project
    val pxMs = ed.zoom.dp.toPx() / 1000f
    val view = ed.viewMs ?: ed.preview.position.toFloat()
    val mid = size.width / 2
    fun x(t: Long) = mid + (t - view) * pxMs

    ruler(text, pxMs, view)

    val top = RULER.toPx(); val h = CLIP_H.toPx()
    val r = CornerRadius(7.dp.toPx())
    var t = 0L
    var picked: Rect? = null
    p.clips.forEach { c ->
        val a = x(t) + .75f.dp.toPx(); val b = x(t + c.lenMs) - .75f.dp.toPx()
        t += c.lenMs
        if (b < 0 || a > size.width) return@forEach
        val box = Rect(a, top, max(a + 1, b), top + h)
        clipPath(Path().apply { addRoundRect(RoundRect(box, r)) }) {
            drawRect(Surface2, box.topLeft, box.size)
            val tile = h * (c.w.toFloat() / c.h).coerceIn(.6f, 1.8f)
            var i = max(0, ((-a) / tile).toInt())
            while (a + i * tile < min(b, size.width)) {
                val tx = a + i * tile
                val ms = if (c.image) 0 else c.inMs + (((i + .5f) * tile / pxMs) * c.speed).toLong()
                ed.thumbs.at(c.uri, min(ms, c.srcMs - 1))?.let { img ->
                    // Fills the tile, cutting what doesn't fit
                    val k = max(tile / img.width, h / img.height)
                    val sw = min(img.width, (tile / k).roundToInt()); val sh = min(img.height, (h / k).roundToInt())
                    drawImage(img, IntOffset((img.width - sw) / 2, (img.height - sh) / 2), IntSize(max(1, sw), max(1, sh)),
                        IntOffset(tx.roundToInt(), top.roundToInt()), IntSize(tile.roundToInt() + 1, h.roundToInt()))
                }
                i++
            }
            val tag = buildList {
                if (c.speed != 1f) add("${trimZeros(c.speed)}x")
                if (!c.image && (p.muted || c.volume == 0f || !c.hasAudio)) add("🔇")
                if (Sel(Kind.CLIP, c.id) == ed.sel) add("${trimZeros((c.lenMs / 100) / 10f)}s")
            }.joinToString("  ")
            if (tag.isNotEmpty() && b - a > 34.dp.toPx()) {
                val m = text.measure(tag, TextStyle(color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold))
                val at = Offset(max(a, 0f) + 5.dp.toPx(), top + 4.dp.toPx())
                drawRoundRect(Color(0x99000000), at - Offset(4.dp.toPx(), 1.dp.toPx()), Size(m.size.width + 8.dp.toPx(), m.size.height + 2.dp.toPx()), CornerRadius(4.dp.toPx()))
                drawText(m, topLeft = at)
            }
        }
        if (Sel(Kind.CLIP, c.id) == ed.sel) picked = box
    }
    // Squares between clips
    t = 0
    p.clips.dropLast(1).forEach { c ->
        t += c.lenMs
        val cx = x(t)
        if (cx < -20 || cx > size.width + 20) return@forEach
        val s = 20.dp.toPx()
        val o = Offset(cx - s / 2, top + (h - s) / 2)
        val on = c.transition != "none"
        drawRoundRect(if (on) Brand else Color.White, o, Size(s, s), CornerRadius(5.dp.toPx()))
        val ink = if (on) Color.White else Color(0xFF232327)
        val g = 5.dp.toPx()
        if (on) {
            val path = Path().apply {
                moveTo(o.x + g, o.y + g); lineTo(cx, o.y + s / 2); lineTo(o.x + g, o.y + s - g); close()
                moveTo(o.x + s - g, o.y + g); lineTo(cx, o.y + s / 2); lineTo(o.x + s - g, o.y + s - g); close()
            }
            drawPath(path, ink)
        } else drawLine(ink, Offset(cx, o.y + g), Offset(cx, o.y + s - g), 2.dp.toPx())
    }
    picked?.let { frame(it) }

    // Lanes
    val laneTop = top + h + 10.dp.toPx()
    val step = (LANE_H + LANE_GAP).toPx()
    clipRect(top = laneTop - 3.dp.toPx()) {
        if (bars.isEmpty()) {
            val m = text.measure("دوس على الفيديو وشد طرفه عشان تقصّره\nوضيف صورة أو نص أو أغنية من تحت", TextStyle(color = Muted.copy(alpha = .8f), fontSize = 12.sp, lineHeight = 19.sp, textAlign = TextAlign.Center))
            drawText(m, topLeft = Offset((size.width - m.size.width) / 2, laneTop + 10.dp.toPx()))
        }
        for (b in bars) {
            val y = laneTop + b.lane * step - ed.laneScroll
            val a = x(b.start); val e = x(b.end)
            if (e < 0 || a > size.width || y > size.height || y + step < laneTop) continue
            val box = Rect(a, y, max(a + 3, e), y + LANE_H.toPx())
            drawRoundRect(b.color, box.topLeft, box.size, CornerRadius(6.dp.toPx()))
            val m = p.music.firstOrNull { b.sel.kind == Kind.MUSIC && it.id == b.sel.id }
            if (m != null) fades(box, m, pxMs)
            val from = max(a, 0f) + 8.dp.toPx()
            val room = min(e, size.width) - from - 6.dp.toPx()
            if (room > 14.dp.toPx()) {
                val l = text.measure(b.label, TextStyle(color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                    TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = room.toInt()))
                drawText(l, topLeft = Offset(from, y + (LANE_H.toPx() - l.size.height) / 2))
            }
            if (b.sel == ed.sel) frame(box)
        }
    }
    // The line
    drawLine(Color.White, Offset(mid, RULER.toPx() - 6.dp.toPx()), Offset(mid, size.height), 2.dp.toPx())
}

private fun DrawScope.fades(box: Rect, m: Music, pxMs: Float) {
    val dark = Color(0x55000000)
    if (m.fadeInMs > 0) {
        val w = min(box.width, m.fadeInMs * pxMs)
        drawPath(Path().apply { moveTo(box.left, box.top); lineTo(box.left + w, box.top); lineTo(box.left, box.bottom); close() }, dark)
    }
    if (m.fadeOutMs > 0) {
        val w = min(box.width, m.fadeOutMs * pxMs)
        drawPath(Path().apply { moveTo(box.right, box.top); lineTo(box.right - w, box.top); lineTo(box.right, box.bottom); close() }, dark)
    }
}

/** The selected bar: a white frame with a grip on each side. */
private fun DrawScope.frame(box: Rect) {
    val g = HANDLE.toPx(); val line = 2.dp.toPx(); val r = 6.dp.toPx()
    drawRect(Color.White, box.topLeft, box.size, style = Stroke(line))
    drawPath(Path().apply { addRoundRect(RoundRect(Rect(box.left - g, box.top - line / 2, box.left, box.bottom + line / 2), topLeft = CornerRadius(r), bottomLeft = CornerRadius(r))) }, Color.White)
    drawPath(Path().apply { addRoundRect(RoundRect(Rect(box.right, box.top - line / 2, box.right + g, box.bottom + line / 2), topRight = CornerRadius(r), bottomRight = CornerRadius(r))) }, Color.White)
    val m = min(8.dp.toPx(), box.height / 4)
    for (cx in listOf(box.left - g / 2, box.right + g / 2))
        drawLine(Color(0xFF55555C), Offset(cx, box.center.y - m), Offset(cx, box.center.y + m), 2.dp.toPx())
}

private fun DrawScope.ruler(text: TextMeasurer, pxMs: Float, view: Float) {
    val steps = longArrayOf(200, 500, 1000, 2000, 5000, 10_000, 15_000, 30_000, 60_000, 120_000, 300_000, 600_000)
    val step = steps.firstOrNull { it * pxMs >= 58.dp.toPx() } ?: steps.last()
    val from = max(0, ((view - size.width / 2 / pxMs) / step).toLong())
    var n = from
    while (true) {
        val x = size.width / 2 + (n * step - view) * pxMs
        if (x > size.width) break
        val ms = n * step
        val label = if (step < 1000 && ms % 1000 != 0L) "${ms / 1000}.${ms % 1000 / 100}" else clock(ms)
        val m = text.measure(label, TextStyle(color = Muted, fontSize = 9.sp))
        drawText(m, topLeft = Offset(x - m.size.width / 2, 2.dp.toPx()))
        drawCircle(Muted.copy(alpha = .5f), 1.dp.toPx(), Offset(x + step * pxMs / 2, 8.dp.toPx()))
        n++
    }
}

fun clock(ms: Long): String = String.format(java.util.Locale.US, "%d:%02d", ms / 60000, ms / 1000 % 60)

fun trimZeros(v: Float): String = String.format(java.util.Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
