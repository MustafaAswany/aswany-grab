package com.aswany.grab.editor

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

enum class Kind { CLIP, OVERLAY, MUSIC }
data class Sel(val kind: Kind, val id: String)

enum class Panel { SPEED, VOLUME, FILTER, ADJUST, RATIO, TRANSITION, OPACITY, ANIM, TEXT, FADE, AUDIO, EXPORT }

/** Everything the editor screen knows. Every change goes through here, so undo and saving always work. */
class Editor(val ctx: Context, private val scope: CoroutineScope, start: Project, val say: (String) -> Unit) {
    var project by mutableStateOf(start)
        private set
    var sel by mutableStateOf<Sel?>(null)
        private set
    var panel by mutableStateOf<Panel?>(null)
    /** Clip whose fade into the next one is being chosen. */
    var fadeClip by mutableStateOf<String?>(null)
    var busy by mutableStateOf<String?>(null)

    val preview = Preview(ctx, say)
    val thumbs = Thumbs(ctx, scope)

    /** Timeline scale, in dp per second. */
    var zoom by mutableFloatStateOf(60f)
    /** While an edge is dragged the timeline scrolls on its own; otherwise it follows the preview. */
    var viewMs by mutableStateOf<Float?>(null)
    var laneScroll by mutableFloatStateOf(0f)

    /** Size of each overlay at scale 1, as fractions of the canvas width. */
    val artSize = mutableStateMapOf<String, Size>()

    private val undo = ArrayDeque<Project>()
    private val redo = ArrayDeque<Project>()
    var steps by mutableIntStateOf(0)
        private set
    private var before: Project? = null
    private var saving: Job? = null

    val canUndo get() = steps >= 0 && undo.isNotEmpty()
    val canRedo get() = steps >= 0 && redo.isNotEmpty()

    val clip get() = project.clips.firstOrNull { it.id == sel?.id }
    val overlay get() = project.overlays.firstOrNull { it.id == sel?.id }
    val song get() = project.music.firstOrNull { it.id == sel?.id }

    init {
        preview.set(start)
        start.clips.forEach(thumbs::request)
        val seconds = max(1f, start.lenMs / 1000f)
        zoom = (420f / seconds).coerceIn(14f, 70f)
    }

    // ------------------------------------------------------------ changes

    private fun show(p: Project) {
        project = p
        preview.set(p)
    }

    fun change(p: Project?) {
        if (p == null || p == project) return
        remember(project)
        show(p)
        save()
    }

    /** A drag or a slider: many small changes that count as one step for undo. */
    fun live(p: Project) {
        if (before == null) before = project
        show(p)
    }

    /** Same, for an edge being trimmed: the preview shows the source frame instead. */
    fun liveTrim(p: Project) {
        if (before == null) before = project
        project = p
    }

    fun settle() {
        val b = before ?: return
        before = null
        if (b != project) {
            remember(b)
            preview.set(project)
            save()
        } else preview.set(project)
    }

    private fun remember(p: Project) {
        undo.addLast(p)
        if (undo.size > 60) undo.removeFirst()
        redo.clear()
        steps++
    }

    fun undo() = step(undo, redo)
    fun redo() = step(redo, undo)

    private fun step(from: ArrayDeque<Project>, to: ArrayDeque<Project>) {
        val p = from.removeLastOrNull() ?: return
        to.addLast(project)
        steps++
        panel = null
        show(p)
        val s = sel
        if (s != null && clip == null && overlay == null && song == null) sel = null
        save()
    }

    private fun save() {
        saving?.cancel()
        saving = scope.launch {
            delay(400)
            val p = project.copy(updated = System.currentTimeMillis())
            withContext(Dispatchers.IO) { Projects.save(ctx, p) }
        }
    }

    fun saveNow() {
        if (project.clips.isNotEmpty()) Projects.save(ctx, project.copy(updated = System.currentTimeMillis()))
    }

    fun select(s: Sel?) {
        if (s != sel) panel = null
        dropEmptyText()
        sel = s
    }

    /** A text box that was opened and left blank shouldn't stay behind. */
    fun dropEmptyText() {
        val o = overlay ?: return
        if (o.isText && o.text.isBlank()) {
            project = project.copy(overlays = project.overlays - o)
            undo.removeLastOrNull()
            steps++
            sel = null
            save()
        }
    }

    // ------------------------------------------------------------ adding

    private fun loading(what: String, work: suspend () -> Unit) {
        if (busy != null) return
        busy = what
        preview.pause()
        scope.launch {
            try {
                work()
            } catch (e: Media.Unreadable) {
                say(e.message ?: "")
            } catch (e: Exception) {
                say("ماقدرتش أفتح الملف ده")
            } finally {
                busy = null
            }
        }
    }

    fun addClips(uris: List<Uri>) = loading("بيجهّز الملفات…") {
        val p = project
        val (made, bad) = withContext(Dispatchers.IO) { open(ctx, p.id, uris) }
        if (made.isNotEmpty()) {
            made.forEach(thumbs::request)
            // New clips go after the one being watched
            val (i, into) = project.at(preview.position)
            val at = if (project.clips.isEmpty()) 0 else if (into < project.clips[i].lenMs / 2) i else i + 1
            val end = preview.position >= project.lenMs - 50
            val where = if (end) project.clips.size else at
            val next = project.copy(clips = project.clips.take(where) + made + project.clips.drop(where))
            change(next)
            preview.seek(next.startOf(where))
            select(null)
        }
        if (bad > 0) say(if (bad == 1) "فيه ملف ماقدرتش أفتحه" else "فيه $bad ملفات ماقدرتش أفتحها")
    }

    /** Where something new starts: at the line, or a little earlier when the line is already at the end. */
    private fun place(len: Long): Long {
        val t = preview.position
        if (project.lenMs - t >= 500) return t
        return max(0, project.lenMs - len).also { preview.seek(it) }
    }

    private fun until(start: Long, len: Long) = min(start + len, max(project.lenMs, start + 300))

    fun addPicture(uri: Uri) = loading("بيجهّز الصورة…") {
        val f = withContext(Dispatchers.IO) { Media.picture(ctx, project.id, uri, 1600) }
        val at = place(4000)
        val o = Overlay(path = f.path, startMs = at, endMs = until(at, 4000))
        change(project.copy(overlays = project.overlays + o))
        sel = Sel(Kind.OVERLAY, o.id)
    }

    fun addText() {
        preview.pause()
        val at = place(3000)
        val o = Overlay(text = "", startMs = at, endMs = until(at, 3000), cy = .5f)
        change(project.copy(overlays = project.overlays + o))
        sel = Sel(Kind.OVERLAY, o.id)
        panel = Panel.TEXT
    }

    fun addMusic(uri: Uri, name: String?) = loading("بيجهّز الصوت…") {
        val at = place(project.lenMs)
        val m = withContext(Dispatchers.IO) { Media.music(ctx, project.id, uri, name, at, project.lenMs - at) }
        change(project.copy(music = project.music + m))
        panel = null
        sel = Sel(Kind.MUSIC, m.id)
    }

    // ------------------------------------------------------------ tools

    fun split() {
        preview.pause()
        val t = preview.position
        val m = song
        val next = if (m != null) project.splitMusic(m.id, t) else project.splitClip(t)
        if (next == null) {
            say(if (m != null) "حرّك الخط لنص الأغنية الأول" else "حرّك الخط لمكان القص الأول")
            return
        }
        change(next)
        if (m == null && sel?.kind == Kind.CLIP) sel = Sel(Kind.CLIP, next.clips[next.at(t).first].id)
    }

    /** Selects the clip under the line, for tools that need one. */
    fun clipHere(): Clip? = project.clips.getOrNull(project.at(preview.position).first)?.also { sel = Sel(Kind.CLIP, it.id) }

    fun delete() {
        val s = sel ?: return
        if (s.kind == Kind.CLIP && project.clips.size == 1) {
            say("ده آخر مقطع في المشروع. ضيف غيره الأول.")
            return
        }
        panel = null
        sel = null
        change(
            when (s.kind) {
                Kind.CLIP -> project.copy(clips = project.clips.filter { it.id != s.id })
                Kind.OVERLAY -> project.copy(overlays = project.overlays.filter { it.id != s.id })
                Kind.MUSIC -> project.copy(music = project.music.filter { it.id != s.id })
            }
        )
    }

    fun duplicate() {
        clip?.let { c ->
            val i = project.clips.indexOf(c)
            val copy = c.copy(id = newId())
            change(project.copy(clips = project.clips.take(i + 1) + copy + project.clips.drop(i + 1)))
            sel = Sel(Kind.CLIP, copy.id)
        }
        overlay?.let { o ->
            val copy = o.copy(id = newId(), cx = (o.cx + .06f).coerceAtMost(.95f), cy = (o.cy + .06f).coerceAtMost(.95f))
            change(project.copy(overlays = project.overlays + copy))
            sel = Sel(Kind.OVERLAY, copy.id)
        }
        song?.let { m ->
            val copy = m.copy(id = newId(), startMs = m.endMs)
            change(project.copy(music = project.music + copy))
            sel = Sel(Kind.MUSIC, copy.id)
        }
    }

    fun move(by: Int) {
        val c = clip ?: return
        val i = project.clips.indexOf(c)
        val j = i + by
        if (j !in project.clips.indices) return
        val l = project.clips.toMutableList().apply { removeAt(i); add(j, c) }
        change(project.copy(clips = l))
        preview.seek(project.startOf(j))
    }

    fun rotate() = clip?.let { c -> change(project.edit(c.id) { it.copy(rot = (it.rot + 90) % 360) }) }

    /** Mirrors what's on screen; for a clip lying on its side that means the other axis. */
    fun flip() = clip?.let { c ->
        change(project.edit(c.id) { it.copy(flip = !it.flip, rot = if (it.rot % 180 != 0) (it.rot + 180) % 360 else it.rot) })
    }

    fun fillScale(c: Clip): Float {
        val a = project.aspect
        return max(a / c.aspect, c.aspect / a)
    }

    fun toggleFill() = clip?.let { c ->
        val full = fillScale(c)
        change(project.edit(c.id) { it.copy(scale = if (kotlin.math.abs(it.scale - full) < .02f && full > 1.02f) 1f else full, dx = 0f, dy = 0f) })
    }

    /** The clip's own sound becomes a separate bar that can be moved and cut. */
    fun detachSound() {
        val c = clip ?: return
        if (!c.hasAudio) { say("المقطع ده مفيهوش صوت"); return }
        if (c.speed != 1f) { say("رجّع السرعة 1x الأول"); return }
        val i = project.clips.indexOf(c)
        val m = Music(uri = c.uri, name = "صوت المقطع", srcMs = c.srcMs, inMs = c.inMs, startMs = project.startOf(i), lenMs = c.lenMs, volume = c.volume)
        change(project.edit(c.id) { it.copy(volume = 0f) }.let { it.copy(music = it.music + m) })
        sel = Sel(Kind.MUSIC, m.id)
    }

    fun stretchOverlay() = overlay?.let { o -> change(project.editOverlay(o.id) { it.copy(startMs = 0, endMs = project.lenMs) }) }

    fun release() {
        thumbs.stop()
        preview.release()
    }

    companion object {
        /** Opens files as clips; returns how many couldn't be opened. */
        fun open(ctx: Context, projectId: String, uris: List<Uri>): Pair<List<Clip>, Int> {
            val made = uris.mapNotNull { u -> runCatching { Media.clip(ctx, projectId, u) }.getOrNull() }
            return made to uris.size - made.size
        }
    }
}
