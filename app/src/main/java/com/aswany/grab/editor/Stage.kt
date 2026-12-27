package com.aswany.grab.editor

import android.graphics.Bitmap
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.aswany.grab.BrandLight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private enum class Corner { DELETE, EDIT, COPY, RESIZE }

/** The picture area: what the exported video will look like, plus the fingers that arrange it. */
@Composable
fun Stage(ed: Editor, frame: Boolean, modifier: Modifier = Modifier) {
    val haptic = LocalHapticFeedback.current
    var guideX by remember { mutableStateOf(false) }
    var guideY by remember { mutableStateOf(false) }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
            val density = LocalDensity.current
            val fullW = constraints.maxWidth.toFloat(); val fullH = constraints.maxHeight.toFloat()
            val aspect = ed.project.aspect
            val cw = min(fullW, fullH * aspect); val ch = cw / aspect

            Box(Modifier.size(with(density) { cw.toDp() }, with(density) { ch.toDp() }).clipToBounds().background(Color.Black), Alignment.Center) {
                val c = ed.project.clips.getOrNull(ed.preview.shown)
                if (c != null) Picture(ed, c, cw, ch)
                val t = ed.preview.position
                val (color, strength) = ed.project.fadeAt(t)
                if (strength > 0f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = strength }.background(Color(color)))
                ed.project.overlays.forEach { o -> key(o.id) { OverlayArt(ed, o, t, cw, ch) } }
                if (guideX) Box(Modifier.width(1.dp).fillMaxHeight().background(BrandLight))
                if (guideY) Box(Modifier.height(1.dp).fillMaxWidth().background(BrandLight))
            }

            // The frame is drawn outside the canvas so its corners can be reached at the edges
            val o = ed.overlay
            val size = o?.let { ed.artSize[it.id] }
            if (frame && o != null && size != null && ed.preview.position in o.startMs until o.endMs) Frame(o, size, cw, ch)

            Box(
                Modifier.fillMaxSize().pointerInput(ed, cw, ch) {
                    val left = (this.size.width - cw) / 2; val top = (this.size.height - ch) / 2
                    fun center(o: Overlay) = Offset(left + o.cx * cw, top + o.cy * ch)
                    fun half(o: Overlay): Offset {
                        val s = ed.artSize[o.id] ?: Size(.3f, .1f)
                        return Offset(s.width * o.scale * cw / 2, s.height * o.scale * cw / 2)
                    }
                    /** The point as the overlay sees it, with its center at zero and no rotation. */
                    fun local(o: Overlay, p: Offset): Offset {
                        val a = -o.rot * PI.toFloat() / 180; val d = p - center(o)
                        return Offset(d.x * cos(a) - d.y * sin(a), d.x * sin(a) + d.y * cos(a))
                    }
                    fun corner(o: Overlay, p: Offset): Corner? {
                        val l = local(o, p); val h = half(o); val r = 20.dp.toPx()
                        fun near(x: Float, y: Float) = (l - Offset(x, y)).getDistance() < r
                        return when {
                            near(h.x, h.y) -> Corner.RESIZE
                            near(-h.x, -h.y) -> Corner.DELETE
                            near(h.x, -h.y) && o.isText -> Corner.EDIT
                            near(-h.x, h.y) -> Corner.COPY
                            else -> null
                        }
                    }
                    fun inside(o: Overlay, p: Offset): Boolean {
                        val l = local(o, p); val h = half(o); val pad = 6.dp.toPx()
                        return abs(l.x) <= h.x + pad && abs(l.y) <= h.y + pad
                    }

                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val now = ed.preview.position
                        val picked = ed.overlay?.takeIf { now in it.startMs until it.endMs }
                        val corner = picked?.let { corner(it, down.position) }
                        val under = if (corner != null) picked else picked?.takeIf { inside(it, down.position) }
                            ?: ed.project.overlays.lastOrNull { now in it.startMs until it.endMs && inside(it, down.position) }
                        // A finger anywhere moves what's selected, unless it lands on something else
                        val moving = under ?: picked
                        var moved = Offset.Zero
                        var started = false
                        var was = Pair(guideX, guideY)
                        var x = moving?.cx ?: 0f; var y = moving?.cy ?: 0f; var turn = moving?.rot ?: 0f

                        while (true) {
                            val ev = awaitPointerEvent()
                            val fingers = ev.changes.filter { it.pressed }
                            if (fingers.isEmpty()) { ev.changes.forEach { it.consume() }; break }
                            moved += fingers.first().positionChange()
                            if (!started) {
                                if (fingers.size < 2 && moved.getDistance() < viewConfiguration.touchSlop) continue
                                if (corner != null && corner != Corner.RESIZE) continue
                                started = true
                                ed.preview.pause()
                                if (moving != null && moving.id != ed.sel?.id) ed.select(Sel(Kind.OVERLAY, moving.id))
                            }
                            val p = ed.project
                            val o = moving?.let { m -> p.overlays.firstOrNull { it.id == m.id } }
                            val clip = ed.clip
                            if (o != null && corner == Corner.RESIZE) {
                                val f = fingers.first(); val mid = center(o)
                                val a = f.previousPosition - mid; val b = f.position - mid
                                val k = b.getDistance() / a.getDistance().coerceAtLeast(1f)
                                turn += (atan2(b.y, b.x) - atan2(a.y, a.x)) * 180 / PI.toFloat()
                                ed.live(p.editOverlay(o.id) { it.copy(scale = (it.scale * k).coerceIn(.1f, 6f), rot = level(turn)) })
                            } else if (o != null) {
                                val pan = if (fingers.size > 1) ev.calculatePan() else fingers.first().positionChange()
                                x = (x + pan.x / cw).coerceIn(0f, 1f); y = (y + pan.y / ch).coerceIn(0f, 1f)
                                turn += ev.calculateRotation()
                                guideX = abs(x - .5f) * cw < 7.dp.toPx(); guideY = abs(y - .5f) * ch < 7.dp.toPx()
                                if ((guideX && !was.first) || (guideY && !was.second)) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                was = guideX to guideY
                                ed.live(p.editOverlay(o.id) {
                                    it.copy(cx = if (guideX) .5f else x, cy = if (guideY) .5f else y,
                                        scale = (it.scale * ev.calculateZoom()).coerceIn(.1f, 6f), rot = level(turn))
                                })
                            } else if (clip != null) {
                                val pan = if (fingers.size > 1) ev.calculatePan() else fingers.first().positionChange()
                                ed.live(p.edit(clip.id) {
                                    it.copy(scale = (it.scale * ev.calculateZoom()).coerceIn(.2f, 8f),
                                        dx = (it.dx + pan.x / cw).coerceIn(-1f, 1f), dy = (it.dy + pan.y / ch).coerceIn(-1f, 1f))
                                })
                            }
                            ev.changes.forEach { it.consume() }
                        }
                        guideX = false; guideY = false
                        if (started) ed.settle()
                        else when (corner) {
                            Corner.DELETE -> ed.delete()
                            Corner.COPY -> ed.duplicate()
                            Corner.EDIT -> { ed.preview.pause(); ed.panel = Panel.TEXT }
                            else -> when {
                                under == null -> ed.select(if (ed.sel == null && ed.project.clips.isNotEmpty()) Sel(Kind.CLIP, ed.project.clips[ed.preview.shown.coerceIn(ed.project.clips.indices)].id) else null)
                                // A second tap on a text opens it for writing
                                under.id == ed.sel?.id && under.isText -> { ed.preview.pause(); ed.panel = Panel.TEXT }
                                else -> { ed.preview.pause(); ed.select(Sel(Kind.OVERLAY, under.id)) }
                            }
                        }
                    }
                }
            )
        }
    }
}

/** Sticks to straight angles when close. */
private fun level(a: Float): Float {
    val near = Math.round(a / 90f) * 90f
    val v = if (abs(a - near) < 4f) near else a
    return ((v % 360) + 360) % 360
}

@Composable
private fun Picture(ed: Editor, c: Clip, cw: Float, ch: Float) {
    val density = LocalDensity.current
    // Size of the whole picture inside the canvas, before it's turned
    val fit = min(cw / c.aspect, ch).let { h -> Size(h * c.aspect, h) }
    val w = if (c.rot % 180 == 0) fit.width else fit.height
    val h = if (c.rot % 180 == 0) fit.height else fit.width
    val place = Modifier
        .requiredSize(with(density) { w.toDp() }, with(density) { h.toDp() })
        .graphicsLayer {
            scaleX = c.scale * if (c.flip) -1f else 1f
            scaleY = c.scale
            rotationZ = c.rot.toFloat()
            translationX = c.dx * cw
            translationY = c.dy * ch
        }
    val colors = remember(c.look) { c.look.matrix().array }
    AndroidView(
        factory = { TextureView(it).apply { ed.preview.video.setVideoTextureView(this) } },
        modifier = place.graphicsLayer { alpha = if (c.image) 0f else 1f },
        update = { v -> v.setLayerPaint(if (c.look.isPlain) null else Paint().apply { colorFilter = ColorMatrixColorFilter(colors) }) },
        onRelease = { v -> ed.preview.video.clearVideoTextureView(v) },
    )
    if (c.image) AsyncImage(
        c.uri, null, place, contentScale = ContentScale.FillBounds,
        colorFilter = if (c.look.isPlain) null else ColorFilter.colorMatrix(ColorMatrix(colors)),
    )
}

@Composable
private fun OverlayArt(ed: Editor, o: Overlay, t: Long, cw: Float, ch: Float) {
    val density = LocalDensity.current
    // Text is redrawn sharper when it gets big; pictures already come in full size
    val detail = if (!o.isText) 1f else if (o.scale <= 1.2f) 1f else if (o.scale <= 2.4f) 2f else 3.5f
    var art by remember { mutableStateOf<Pair<Bitmap, Float>?>(null) }
    LaunchedEffect(o.path, o.text, o.look, detail) {
        val b = withContext(Dispatchers.Default) { Art.draw(ed.ctx, o.copy(scale = detail * if (o.isText) 1f else 1.4f), 1080f) }
        val k = 1080f * detail * if (o.isText) 1f else 1.4f
        art = b to k
        ed.artSize[o.id] = Size(b.width / k, b.height / k)
    }
    val (b, k) = art ?: return
    val m = o.motion(t) ?: return
    Image(
        remember(b) { b.asImageBitmap() }, null,
        Modifier
            .requiredSize(with(density) { (b.width / k * cw).toDp() }, with(density) { (b.height / k * cw).toDp() })
            .graphicsLayer {
                translationX = (o.cx - .5f) * cw
                translationY = (o.cy + m.dy - .5f) * ch
                scaleX = o.scale * m.scale
                scaleY = o.scale * m.scale
                rotationZ = o.rot
                alpha = m.alpha
            },
        contentScale = ContentScale.FillBounds,
    )
}

@Composable
private fun Frame(o: Overlay, s: Size, cw: Float, ch: Float) {
    val density = LocalDensity.current
    val w = with(density) { (s.width * o.scale * cw).toDp() }; val h = with(density) { (s.height * o.scale * cw).toDp() }
    Box(
        Modifier
            .requiredSize(w + 26.dp, h + 26.dp)
            .graphicsLayer {
                translationX = (o.cx - .5f) * cw
                translationY = (o.cy - .5f) * ch
                rotationZ = o.rot
                clip = false
            },
        Alignment.Center,
    ) {
        Box(Modifier.requiredSize(w, h).border(1.5.dp, Color.White))
        Dot(Icons.Rounded.Close, Modifier.align(Alignment.TopStart))
        if (o.isText) Dot(Icons.Rounded.Edit, Modifier.align(Alignment.TopEnd))
        Dot(Icons.Rounded.ContentCopy, Modifier.align(Alignment.BottomStart))
        Dot(Icons.Rounded.OpenInFull, Modifier.align(Alignment.BottomEnd).graphicsLayer { rotationZ = 90f })
    }
}

@Composable
private fun Dot(icon: ImageVector, modifier: Modifier) {
    Box(modifier.size(26.dp).clip(CircleShape).background(Color.White), Alignment.Center) {
        Icon(icon, null, tint = Color(0xFF232327), modifier = Modifier.size(15.dp))
    }
}
