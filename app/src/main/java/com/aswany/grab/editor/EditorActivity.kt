package com.aswany.grab.editor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Opacity
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoFilter
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Rotate90DegreesCw
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.aswany.grab.Bg
import com.aswany.grab.Brand
import com.aswany.grab.BrandLight
import com.aswany.grab.CopyDetail
import com.aswany.grab.Downloads
import com.aswany.grab.GrabTheme
import com.aswany.grab.Muted
import com.aswany.grab.Surface1
import com.aswany.grab.Surface2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The video editor. Opens a saved project, or starts one from the given files (also when another app shares a video). */
class EditorActivity : ComponentActivity() {
    private var editor by mutableStateOf<Editor?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(savedInstanceState)
        Downloads.load(this)
        setContent {
            GrabTheme {
                CompositionLocalProvider(LocalContentColor provides Color.White) {
                    Box(Modifier.fillMaxSize().background(Bg)) {
                        val ed = editor
                        if (ed == null) Waiting("بيفتح المشروع…") else EditorScreen(ed) { finish() }
                    }
                }
            }
        }
        lifecycleScope.launch { open(savedInstanceState?.getString("project")) }
    }

    private suspend fun open(restored: String?) {
        val app = applicationContext
        val saved = restored ?: intent.getStringExtra("project")
        val project = withContext(Dispatchers.IO) {
            if (saved != null) Projects.load(app, saved)?.let { p ->
                val lost = p.clips.count { !Media.readable(app, it.uri) }
                val ok = p.copy(clips = p.clips.filter { Media.readable(app, it.uri) }, music = p.music.filter { Media.readable(app, it.uri) })
                if (lost > 0) withContext(Dispatchers.Main) { say(if (ok.clips.isEmpty()) "فيديوهات المشروع ده اتمسحت من الموبايل" else "فيه مقاطع اتمسحت من الموبايل، فشيلتها من المشروع") }
                ok
            } else {
                val fresh = Project(name = "فيديو " + java.text.SimpleDateFormat("d-M h:mm", java.util.Locale.US).format(java.util.Date()))
                val (clips, bad) = Editor.open(app, fresh.id, incoming())
                if (bad > 0) withContext(Dispatchers.Main) { say("فيه ملف ماقدرتش أفتحه") }
                fresh.copy(clips = clips).also { if (clips.isNotEmpty()) Projects.save(app, it) else Projects.delete(app, it.id) }
            }
        }
        if (project == null || project.clips.isEmpty()) { finish(); return }
        editor = Editor(app, lifecycleScope, project, ::say)
    }

    @Suppress("DEPRECATION")
    private fun incoming(): List<Uri> {
        val one = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM).takeIf { intent.action == Intent.ACTION_SEND }
        val many = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).takeIf { intent.action == Intent.ACTION_SEND_MULTIPLE }
        return listOfNotNull(one) + many.orEmpty() + intent.getStringArrayListExtra("uris").orEmpty().map(Uri::parse)
    }

    private fun say(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        editor?.let { outState.putString("project", it.project.id) }
    }

    override fun onStop() {
        editor?.let { it.preview.pause(); it.settle(); it.saveNow() }
        super.onStop()
    }

    override fun onDestroy() {
        editor?.release()
        super.onDestroy()
    }

    companion object {
        fun create(ctx: Context, uris: List<String>) = ctx.startActivity(Intent(ctx, EditorActivity::class.java).putStringArrayListExtra("uris", ArrayList(uris)))
        fun open(ctx: Context, project: String) = ctx.startActivity(Intent(ctx, EditorActivity::class.java).putExtra("project", project))
    }
}

@Composable
private fun Waiting(text: String) {
    Column(Modifier.fillMaxSize().background(Color(0xCC0E0E10)).clickable(enabled = false) {}, Arrangement.Center, Alignment.CenterHorizontally) {
        CircularProgressIndicator(color = BrandLight)
        Spacer(Modifier.height(14.dp))
        Text(text, color = Color.White)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(ed: Editor, onClose: () -> Unit) {
    val export by Exporter.state.collectAsState()
    val exporting = export.let {
        (it is Exporter.State.Running && it.project == ed.project.id) || (it is Exporter.State.Done && it.project == ed.project.id) || (it is Exporter.State.Failed && it.project == ed.project.id)
    }
    val addClips = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(30)) { if (it.isNotEmpty()) ed.addClips(it) }
    val addPicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { if (it != null) ed.addPicture(it) }

    val typing = WindowInsets.isImeVisible && ed.panel == Panel.TEXT
    BackHandler {
        when {
            exporting && export is Exporter.State.Running -> onClose() // goes on in the background
            exporting -> { Exporter.reset(); ed.preview.wake() }
            ed.panel != null -> { ed.settle(); ed.panel = null; ed.dropEmptyText() }
            ed.sel != null -> ed.select(null)
            else -> onClose()
        }
    }
    LaunchedEffect(ed.preview.playing) { while (ed.preview.playing) withFrameNanos { ed.preview.tick() } }
    val view = LocalView.current
    LaunchedEffect(ed.preview.playing, exporting) { view.keepScreenOn = ed.preview.playing || exporting }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(Icons.Rounded.Close, "اقفل") }
            Text(ed.project.name, Modifier.weight(1f), textAlign = TextAlign.Center, color = Muted, fontSize = 13.sp, maxLines = 1)
            Box(
                Modifier.clip(RoundedCornerShape(12.dp)).background(Brand).clickable { ed.preview.pause(); ed.select(null); ed.panel = Panel.EXPORT }.padding(horizontal = 18.dp, vertical = 9.dp)
            ) { Text("تصدير", fontWeight = FontWeight.Bold, fontSize = 14.sp) }
            Spacer(Modifier.width(6.dp))
        }
        Stage(ed, frame = !typing, Modifier.fillMaxWidth().weight(1f).padding(horizontal = 10.dp, vertical = 4.dp))

        Box(Modifier.fillMaxWidth().imePadding()) {
            // While typing, the keyboard and the text box leave room for the picture only if the timeline steps aside
            if (!typing) Column {
                Transport(ed)
                Timeline(ed, onAdd = { addClips.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                    Modifier.fillMaxWidth().height(186.dp).background(Color(0xFF131316)))
                Tools(ed) { addPicture.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            }
            val panel = ed.panel
            var last by remember { mutableStateOf(Panel.SPEED) }
            if (panel != null) last = panel
            androidx.compose.animation.AnimatedVisibility(panel != null, Modifier.align(Alignment.BottomCenter), enter = slideInVertically { it }, exit = slideOutVertically { it }) {
                ToolPanel(ed, panel ?: last)
            }
        }
    }
    ed.busy?.let { Waiting(it) }
    if (exporting) ExportScreen(ed, export, onClose)
}

@Composable
private fun Transport(ed: Editor) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {
            Text("${clock(ed.preview.position)} / ${clock(ed.project.lenMs)}", Modifier.align(Alignment.CenterStart), fontSize = 12.sp, color = Muted)
            IconButton({ if (ed.preview.playing) ed.preview.pause() else { ed.panel = null; ed.preview.play() } }, Modifier.align(Alignment.Center)) {
                Icon(if (ed.preview.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (ed.preview.playing) "وقّف" else "شغّل", Modifier.size(32.dp))
            }
            Row(Modifier.align(Alignment.CenterEnd)) {
                IconButton({ ed.preview.pause(); ed.undo() }, enabled = ed.canUndo) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, "ارجع خطوة", tint = if (ed.canUndo) Color.White else Color(0xFF4A4A52))
                }
                IconButton({ ed.preview.pause(); ed.redo() }, enabled = ed.canRedo) {
                    Icon(Icons.AutoMirrored.Rounded.Redo, "رجّع الخطوة", tint = if (ed.canRedo) Color.White else Color(0xFF4A4A52))
                }
            }
        }
    }
}

@Composable
private fun Tool(icon: ImageVector, name: String, turned: Boolean = false, onClick: () -> Unit) {
    Column(
        Modifier.width(66.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(23.dp).graphicsLayer { if (turned) rotationZ = 180f })
        Spacer(Modifier.height(4.dp))
        Text(name, fontSize = 11.sp, maxLines = 1, color = Color(0xFFD5D5DA))
    }
}

@Composable
private fun Tools(ed: Editor, onPicture: () -> Unit) {
    fun open(p: Panel) { ed.preview.pause(); ed.panel = p }
    Row(Modifier.fillMaxWidth().height(72.dp).background(Surface1), verticalAlignment = Alignment.CenterVertically) {
        if (ed.sel != null) Box(
            Modifier.padding(start = 6.dp).size(width = 34.dp, height = 52.dp).clip(RoundedCornerShape(10.dp)).background(Surface2).clickable { ed.select(null) }, Alignment.Center,
        ) { Icon(Icons.Rounded.KeyboardArrowDown, "ارجع للأدوات", tint = Muted) }
        // A new scroll position for each set of tools
        val scroll = remember(ed.sel?.kind) { androidx.compose.foundation.ScrollState(0) }
        Row(Modifier.weight(1f).horizontalScroll(scroll).padding(horizontal = 4.dp)) {
            val o = ed.overlay
            when {
                ed.clip != null -> {
                    Tool(Icons.Rounded.ContentCut, "قص") { ed.split() }
                    Tool(Icons.Rounded.Speed, "السرعة") { if (ed.clip?.image == true) ed.say("الصور مالهاش سرعة، شد طرفها عشان تطوّلها") else open(Panel.SPEED) }
                    Tool(Icons.AutoMirrored.Rounded.VolumeUp, "الصوت") { open(Panel.VOLUME) }
                    Tool(Icons.Rounded.PhotoFilter, "فلاتر") { open(Panel.FILTER) }
                    Tool(Icons.Rounded.Tune, "الألوان") { open(Panel.ADJUST) }
                    Tool(Icons.Rounded.ZoomOutMap, "املا الشاشة") { ed.toggleFill() }
                    Tool(Icons.Rounded.Rotate90DegreesCw, "لف") { ed.rotate() }
                    Tool(Icons.Rounded.Flip, "اقلب") { ed.flip() }
                    Tool(Icons.Rounded.ContentCopy, "كرّر") { ed.duplicate() }
                    if (ed.project.clips.size > 1) {
                        val i = ed.project.clips.indexOf(ed.clip)
                        if (i > 0) Tool(Icons.AutoMirrored.Rounded.ArrowBack, "قدّمه", turned = true) { ed.move(-1) }
                        if (i < ed.project.clips.lastIndex) Tool(Icons.AutoMirrored.Rounded.ArrowBack, "أخّره") { ed.move(1) }
                    }
                    Tool(Icons.Rounded.GraphicEq, "افصل الصوت") { ed.detachSound() }
                    Tool(Icons.Rounded.Delete, "امسح") { ed.delete() }
                }
                o != null -> {
                    if (o.isText) Tool(Icons.Rounded.Edit, "عدّل النص") { open(Panel.TEXT) }
                    Tool(Icons.Rounded.Animation, "حركة") { open(Panel.ANIM) }
                    Tool(Icons.Rounded.Opacity, "الشفافية") { open(Panel.OPACITY) }
                    Tool(Icons.Rounded.SwapHoriz, "طول الفيديو") { ed.stretchOverlay() }
                    Tool(Icons.Rounded.ContentCopy, "كرّر") { ed.duplicate() }
                    Tool(Icons.Rounded.Delete, "امسح") { ed.delete() }
                }
                ed.song != null -> {
                    Tool(Icons.Rounded.ContentCut, "قص") { ed.split() }
                    Tool(Icons.AutoMirrored.Rounded.VolumeUp, "الصوت") { open(Panel.VOLUME) }
                    Tool(Icons.Rounded.GraphicEq, "تدريج") { open(Panel.FADE) }
                    Tool(Icons.Rounded.ContentCopy, "كرّر") { ed.duplicate() }
                    Tool(Icons.Rounded.Delete, "امسح") { ed.delete() }
                }
                else -> {
                    Tool(Icons.Rounded.ContentCut, "قص") { ed.split() }
                    Tool(Icons.Rounded.Image, "صورة", onClick = onPicture)
                    Tool(Icons.Rounded.TextFields, "نص") { ed.addText() }
                    Tool(Icons.Rounded.MusicNote, "أغنية") { open(Panel.AUDIO) }
                    Tool(Icons.Rounded.PhotoFilter, "فلاتر") { if (ed.clipHere() != null) open(Panel.FILTER) }
                    Tool(Icons.Rounded.AspectRatio, "المقاس") { open(Panel.RATIO) }
                    Tool(Icons.Rounded.Tune, "الألوان") { if (ed.clipHere() != null) open(Panel.ADJUST) }
                    Tool(Icons.Rounded.Speed, "السرعة") { val c = ed.clipHere(); if (c != null && !c.image) open(Panel.SPEED) }
                }
            }
        }
    }
}

@Composable
private fun ExportScreen(ed: Editor, s: Exporter.State, onClose: () -> Unit) {
    val ctx = ed.ctx
    fun back() { Exporter.reset(); ed.preview.wake() }
    Column(
        Modifier.fillMaxSize().background(Bg).clickable(enabled = false) {}.statusBarsPadding().navigationBarsPadding().padding(28.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        when (s) {
            is Exporter.State.Running -> {
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator({ s.percent / 100f }, Modifier.size(150.dp), color = BrandLight, trackColor = Surface2, strokeWidth = 9.dp)
                    Text("${s.percent}%", fontSize = 32.sp, fontWeight = FontWeight.Black)
                }
                Spacer(Modifier.height(24.dp))
                Text("بيجهّز الفيديو…", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text("تقدر تخرج من هنا، وهيكمّل لوحده ويبعتلك إشعار.", color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(18.dp))
                TextButton({ Exporter.cancel(); ed.preview.wake() }) { Text("الغي التصدير", color = Muted) }
            }
            is Exporter.State.Done -> {
                Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF5BD68A), modifier = Modifier.size(84.dp))
                Spacer(Modifier.height(16.dp))
                Text("الفيديو جاهز", fontWeight = FontWeight.Black, fontSize = 22.sp)
                Text("اتحفظ في الاستوديو، وفي التحميلات جوه التطبيق.", color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(24.dp))
                Big("شارك", true) { Downloads.share(ctx, listOf(s.uri)) }
                Spacer(Modifier.height(10.dp))
                Big("اتفرج عليه", false) { Downloads.open(ctx, s.uri) }
                Spacer(Modifier.height(10.dp))
                Row {
                    TextButton({ back() }) { Text("ارجع للتعديل", color = Muted) }
                    TextButton({ Exporter.reset(); onClose() }) { Text("خلصت", color = BrandLight) }
                }
            }
            is Exporter.State.Failed -> {
                Text("التصدير ماكملش", fontWeight = FontWeight.Black, fontSize = 22.sp)
                Spacer(Modifier.height(8.dp))
                Text(s.message, color = Muted, textAlign = TextAlign.Center)
                Spacer(Modifier.height(20.dp))
                Big("ارجع للتعديل", true) { back() }
                CopyDetail(s.detail)
            }
            Exporter.State.Idle -> Unit
        }
    }
}

@Composable
private fun Big(text: String, main: Boolean, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(16.dp)).background(if (main) Brand else Surface2).clickable(onClick = onClick), Alignment.Center) {
        Text(text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
}
