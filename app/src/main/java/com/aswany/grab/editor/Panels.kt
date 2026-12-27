package com.aswany.grab.editor

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aswany.grab.Bg
import com.aswany.grab.Brand
import com.aswany.grab.BrandLight
import com.aswany.grab.Downloads
import com.aswany.grab.Muted
import com.aswany.grab.Pill
import com.aswany.grab.Status
import com.aswany.grab.Surface1
import com.aswany.grab.Surface2
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** The settings of one tool; covers the timeline and leaves the picture visible. */
@Composable
fun ToolPanel(ed: Editor, panel: Panel) {
    val clip = ed.clip
    val over = ed.overlay
    val song = ed.song
    fun close() { ed.settle(); ed.panel = null; ed.dropEmptyText() }
    val title = when (panel) {
        Panel.SPEED -> "السرعة"; Panel.VOLUME -> "الصوت"; Panel.FILTER -> "الفلاتر"; Panel.ADJUST -> "ضبط الألوان"
        Panel.RATIO -> "مقاس الفيديو"; Panel.TRANSITION -> "الانتقال للمقطع اللي بعده"; Panel.OPACITY -> "الشفافية"
        Panel.ANIM -> "الحركة"; Panel.TEXT -> "النص"; Panel.FADE -> "تدريج الصوت"; Panel.AUDIO -> "ضيف صوت"; Panel.EXPORT -> "التصدير"
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
            .background(Surface1)
            .clickable(enabled = false) {}
            .padding(start = 16.dp, end = 8.dp, bottom = 14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), fontWeight = FontWeight.Bold)
            IconButton({ close() }) { Icon(Icons.Rounded.Check, "تمام", tint = BrandLight) }
        }
        Column(Modifier.padding(end = 8.dp)) {
            when (panel) {
                Panel.SPEED -> if (clip != null) SpeedPanel(ed, clip)
                Panel.VOLUME -> {
                    val v = clip?.volume ?: song?.volume ?: 1f
                    Amount("مستوى الصوت", v, 0f..1f, { "${(it * 100).roundToInt()}%" }, ed::settle) { n ->
                        if (clip != null) ed.live(ed.project.edit(clip.id) { it.copy(volume = n) })
                        else if (song != null) ed.live(ed.project.editMusic(song.id) { it.copy(volume = n) })
                    }
                    if (clip != null && ed.project.clips.size > 1) All("نفس المستوى لكل المقاطع") {
                        ed.change(ed.project.copy(clips = ed.project.clips.map { it.copy(volume = clip.volume) }))
                    }
                }
                Panel.FILTER -> if (clip != null) FilterPanel(ed, clip)
                Panel.ADJUST -> if (clip != null) AdjustPanel(ed, clip)
                Panel.RATIO -> RatioPanel(ed)
                Panel.TRANSITION -> TransitionPanel(ed)
                Panel.OPACITY -> if (over != null) Amount("ظهور الصورة", over.alpha, .05f..1f, { "${(it * 100).roundToInt()}%" }, ed::settle) { n ->
                    ed.live(ed.project.editOverlay(over.id) { it.copy(alpha = n) })
                }
                Panel.ANIM -> if (over != null) Scrolling {
                    listOf("none" to "من غير", "fade" to "تلاشي", "up" to "من تحت", "pop" to "نطّة").forEach { (id, name) ->
                        Pill(name, over.anim == id) {
                            ed.change(ed.project.editOverlay(over.id) { it.copy(anim = id) })
                            ed.preview.seek((over.startMs - 200).coerceAtLeast(0))
                            ed.preview.play()
                        }
                    }
                }
                Panel.TEXT -> if (over != null) TextPanel(ed, over)
                Panel.FADE -> if (song != null) {
                    val top = (song.lenMs / 2f).coerceAtMost(8000f)
                    Amount("يعلى في الأول", song.fadeInMs.toFloat().coerceAtMost(top), 0f..top, { "${trimZeros((it / 100).roundToInt() / 10f)} ث" }, ed::settle) { n ->
                        ed.live(ed.project.editMusic(song.id) { it.copy(fadeInMs = n.roundToLong()) })
                    }
                    Amount("يوطى في الآخر", song.fadeOutMs.toFloat().coerceAtMost(top), 0f..top, { "${trimZeros((it / 100).roundToInt() / 10f)} ث" }, ed::settle) { n ->
                        ed.live(ed.project.editMusic(song.id) { it.copy(fadeOutMs = n.roundToLong()) })
                    }
                }
                Panel.AUDIO -> AudioPanel(ed)
                Panel.EXPORT -> ExportPanel(ed)
            }
        }
    }
}

@Composable
private fun Amount(name: String, value: Float, range: ClosedFloatingPointRange<Float>, show: (Float) -> String, done: () -> Unit, change: (Float) -> Unit) {
    Column(Modifier.padding(vertical = 2.dp)) {
        Row {
            Text(name, Modifier.weight(1f), fontSize = 13.sp, color = Muted)
            Text(show(value), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Slider(value.coerceIn(range), change, valueRange = range, onValueChangeFinished = done,
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Brand, inactiveTrackColor = Surface2))
    }
}

@Composable
private fun Scrolling(content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { content() }
}

@Composable
private fun All(text: String, onClick: () -> Unit) {
    Text(text, Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 8.dp, horizontal = 4.dp), color = BrandLight, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun SpeedPanel(ed: Editor, c: Clip) {
    fun set(v: Float) = ed.project.edit(c.id) { it.copy(speed = v) }
    Scrolling {
        listOf(.25f, .5f, .75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f).forEach { v ->
            Pill("${trimZeros(v)}x", kotlin.math.abs(c.speed - v) < .01f) { ed.change(set(v)) }
        }
    }
    Amount("سرعة المقطع", c.speed, .25f..4f, { "${trimZeros((it * 20).roundToInt() / 20f)}x" }, ed::settle) { ed.live(set((it * 20).roundToInt() / 20f)) }
}

@Composable
private fun FilterPanel(ed: Editor, c: Clip) {
    val frame = ed.thumbs.at(c.uri, c.inMs)
    Scrolling {
        FILTERS.forEach { (id, name) ->
            val on = c.look.filter == id
            Column(
                Modifier.width(68.dp).clip(RoundedCornerShape(12.dp))
                    .clickable { ed.change(ed.project.edit(c.id) { it.copy(look = it.look.copy(filter = id)) }) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)).background(Surface2).border(2.dp, if (on) BrandLight else Color.Transparent, RoundedCornerShape(12.dp))) {
                    if (frame != null) androidx.compose.foundation.Image(
                        frame, null, Modifier.matchParentSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        colorFilter = androidx.compose.ui.graphics.ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix(Look(id).matrix().array)),
                    )
                }
                Text(name, fontSize = 11.sp, maxLines = 1, color = if (on) Color.White else Muted, modifier = Modifier.padding(vertical = 4.dp))
            }
        }
    }
    if (ed.project.clips.size > 1) All("طبّقه على كل المقاطع") {
        ed.change(ed.project.copy(clips = ed.project.clips.map { it.copy(look = c.look) }))
    }
}

@Composable
private fun AdjustPanel(ed: Editor, c: Clip) {
    fun live(f: (Look) -> Look) = ed.live(ed.project.edit(c.id) { it.copy(look = f(it.look)) })
    val show = { v: Float -> "${(v * 100).roundToInt()}" }
    Column(Modifier.heightIn(max = 250.dp).verticalScroll(rememberScrollState())) {
        Amount("الإضاءة", c.look.brightness, -1f..1f, show, ed::settle) { v -> live { it.copy(brightness = v) } }
        Amount("التباين", c.look.contrast, -1f..1f, show, ed::settle) { v -> live { it.copy(contrast = v) } }
        Amount("قوة الألوان", c.look.saturation, -1f..1f, show, ed::settle) { v -> live { it.copy(saturation = v) } }
        Amount("الدفا", c.look.warmth, -1f..1f, show, ed::settle) { v -> live { it.copy(warmth = v) } }
        Row {
            All("رجّع الأصل") { ed.change(ed.project.edit(c.id) { it.copy(look = Look(it.look.filter)) }) }
            Spacer(Modifier.width(16.dp))
            if (ed.project.clips.size > 1) All("طبّقه على كل المقاطع") { ed.change(ed.project.copy(clips = ed.project.clips.map { it.copy(look = c.look) })) }
        }
    }
}

@Composable
private fun RatioPanel(ed: Editor) {
    Scrolling {
        listOf("orig" to "الأصلي", "9:16" to "ريلز وتيك توك", "1:1" to "مربع", "4:5" to "بوست إنستا", "16:9" to "يوتيوب").forEach { (id, name) ->
            Pill(name, ed.project.ratio == id, sub = if (id == "orig") "زي أول مقطع" else id) { ed.change(ed.project.copy(ratio = id)) }
        }
    }
    All("كبّر كل المقاطع لحد ما تملا الشاشة") {
        ed.change(ed.project.copy(clips = ed.project.clips.map { it.copy(scale = ed.fillScale(it), dx = 0f, dy = 0f) }))
    }
}

@Composable
private fun TransitionPanel(ed: Editor) {
    val c = ed.project.clips.firstOrNull { it.id == ed.fadeClip } ?: return
    Scrolling {
        listOf("none" to "من غير", "black" to "يغمق ويفتح", "white" to "فلاش أبيض").forEach { (id, name) ->
            Pill(name, c.transition == id) {
                ed.change(ed.project.edit(c.id) { it.copy(transition = id) })
                val edge = ed.project.startOf(ed.project.clips.indexOfFirst { it.id == c.id } + 1)
                ed.preview.seek((edge - 900).coerceAtLeast(0))
                if (id != "none") ed.preview.play()
            }
        }
    }
    if (ed.project.clips.size > 2) All("نفس الانتقال بين كل المقاطع") {
        ed.change(ed.project.copy(clips = ed.project.clips.map { it.copy(transition = c.transition) }))
    }
}

private val COLORS = listOf(0xFFFFFFFF, 0xFF000000, 0xFF9E3E39, 0xFFE8483F, 0xFFFF9F1C, 0xFFFFD93D, 0xFF6BCB77, 0xFF1FAB89, 0xFF4D96FF, 0xFF2B4C9B, 0xFFB565D9, 0xFFFF6FB5, 0xFFC9A26B, 0xFF8A8A92).map { it.toInt() }

@Composable
private fun Swatches(name: String, value: Int, none: Boolean, onPick: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.width(58.dp), fontSize = 13.sp, color = Muted)
        Scrolling {
            if (none) Box(
                Modifier.size(32.dp).clip(CircleShape).background(Surface2).border(2.dp, if (value == 0) BrandLight else Color.Transparent, CircleShape).clickable { onPick(0) },
                Alignment.Center,
            ) { Icon(Icons.Rounded.Block, "من غير", tint = Muted, modifier = Modifier.size(18.dp)) }
            COLORS.forEach { c ->
                Box(
                    Modifier.size(32.dp).clip(CircleShape).background(Color(c))
                        .border(if (value == c) 3.dp else 1.dp, if (value == c) BrandLight else Color(0xFF3A3A40), CircleShape).clickable { onPick(c) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TextPanel(ed: Editor, o: Overlay) {
    val ctx = LocalContext.current
    val focus = remember { FocusRequester() }
    var text by remember(o.id) { mutableStateOf(o.text) }
    LaunchedEffect(o.id) { if (o.text.isBlank()) runCatching { focus.requestFocus() } }
    fun look(f: (TextLook) -> TextLook) = ed.change(ed.project.editOverlay(o.id) { it.copy(look = f(it.look)) })
    OutlinedTextField(
        text, { text = it; ed.live(ed.project.editOverlay(o.id) { v -> v.copy(text = it) }) },
        Modifier.fillMaxWidth().focusRequester(focus),
        placeholder = { Text("اكتب هنا", color = Muted) }, maxLines = 3, shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Brand, unfocusedBorderColor = Surface2, focusedContainerColor = Bg, unfocusedContainerColor = Bg, cursorColor = BrandLight),
    )
    Spacer(Modifier.height(6.dp))
    Scrolling {
        FONTS.forEach { (id, name) ->
            val family = remember(id) { FontFamily(Font("fonts/$id.ttf", ctx.assets)) }
            val on = o.look.font == id
            Text(
                name, fontFamily = family, fontSize = 17.sp, maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(if (on) Brand else Surface2).clickable { look { it.copy(font = id) } }.padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
    }
    if (WindowInsets.isImeVisible) return
    Swatches("اللون", o.look.color, false) { v -> look { it.copy(color = v) } }
    Swatches("خلفية", o.look.box, true) { v -> look { it.copy(box = v) } }
    Swatches("حدود", o.look.stroke, true) { v -> look { it.copy(stroke = v) } }
}

@Composable
private fun AudioPanel(ed: Editor) {
    val jobs by Downloads.jobs.collectAsState()
    val mine = jobs.filter { it.status == Status.DONE && it.savedUris.isNotEmpty() && it.kind != com.aswany.grab.Kind.IMAGE }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) ed.addMusic(u, null) }
    Line(Icons.Rounded.FolderOpen, "اختار من الموبايل", "أغنية، أو فيديو ناخد صوته") { pick.launch(arrayOf("audio/*", "video/*")) }
    if (mine.isNotEmpty()) Text("من تحميلاتك", fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
    Column(Modifier.heightIn(max = 210.dp).verticalScroll(rememberScrollState())) {
        mine.take(60).forEach { j ->
            val song = j.kind == com.aswany.grab.Kind.AUDIO
            Line(if (song) Icons.Rounded.MusicNote else Icons.Rounded.Movie, j.title, if (song) null else "صوت الفيديو") { ed.addMusic(Uri.parse(j.savedUris.first()), j.title) }
        }
    }
}

@Composable
private fun Line(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(Surface2), Alignment.Center) { Icon(icon, null, tint = BrandLight, modifier = Modifier.size(20.dp)) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            if (sub != null) Text(sub, fontSize = 12.sp, color = Muted)
        }
    }
}

@Composable
private fun ColumnScope.ExportPanel(ed: Editor) {
    val p = ed.project
    val biggest = p.clips.maxOfOrNull { minOf(it.w, it.h) } ?: 1080
    var short by remember { mutableStateOf(if (biggest >= 1000) 1080 else 720) }
    Text("الجودة", fontSize = 13.sp, color = Muted)
    Scrolling {
        buildList {
            add(720 to "720p"); add(1080 to "1080p")
            if (biggest >= 1400) add(1440 to "2K")
            if (biggest >= 2000) add(2160 to "4K")
        }.forEach { (s, name) ->
            val (w, h) = p.size(s)
            val mb = (Composer.bitrate(w, h) + 192_000) / 8.0 * p.lenMs / 1000 / 1_048_576
            Pill(name, short == s, sub = "حوالي ${mb.roundToInt().coerceAtLeast(1)} MB") { short = s }
        }
    }
    Spacer(Modifier.height(10.dp))
    Box(
        Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(16.dp)).background(Brush.horizontalGradient(listOf(Brand, Color(0xFFB4504A))))
            .clickable {
                ed.panel = null
                ed.select(null)
                ed.saveNow()
                ed.thumbs.stop()
                ed.preview.rest()
                Exporter.start(ed.ctx, ed.project, short)
            },
        Alignment.Center,
    ) { Text("صدّر الفيديو", fontWeight = FontWeight.Bold, fontSize = 16.sp) }
}
