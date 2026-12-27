package com.aswany.grab.editor

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

fun newId(): String = UUID.randomUUID().toString().take(10)

/** Colors of a clip: a named filter plus manual adjustments, each from -1 to 1. */
data class Look(
    val filter: String = "none",
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val warmth: Float = 0f,
) {
    val isPlain get() = filter == "none" && brightness == 0f && contrast == 0f && saturation == 0f && warmth == 0f
}

data class Clip(
    val id: String = newId(),
    val uri: String,
    val image: Boolean,
    /** Size as the viewer sees it, after the phone's rotation flag. */
    val w: Int,
    val h: Int,
    val srcMs: Long,
    val inMs: Long = 0,
    val outMs: Long,
    val hasAudio: Boolean = false,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val rot: Int = 0,
    val flip: Boolean = false,
    /** 1 = the whole picture fits inside the canvas. */
    val scale: Float = 1f,
    val dx: Float = 0f,
    val dy: Float = 0f,
    val look: Look = Look(),
    /** Fade between this clip and the next: none, black or white. */
    val transition: String = "none",
) {
    val lenMs: Long get() = max(1, ((outMs - inMs) / speed).roundToLong())
    val aspect: Float get() = if (rot % 180 == 0) w.toFloat() / h else h.toFloat() / w
}

data class TextLook(
    val font: String = "cairo",
    val color: Int = 0xFFFFFFFF.toInt(),
    /** Box behind the text; 0 = none. */
    val box: Int = 0,
    /** Outline; 0 = none. */
    val stroke: Int = 0,
    val shadow: Boolean = true,
)

/** A picture or a text placed over the video. */
data class Overlay(
    val id: String = newId(),
    /** Picture file, or null for text. */
    val path: String? = null,
    val text: String = "",
    val look: TextLook = TextLook(),
    /** Center, as a fraction of the canvas. */
    val cx: Float = .5f,
    val cy: Float = .5f,
    val scale: Float = 1f,
    /** Clockwise. */
    val rot: Float = 0f,
    val alpha: Float = 1f,
    val startMs: Long = 0,
    val endMs: Long = 3000,
    /** How it enters and leaves: none, fade, up, pop. */
    val anim: String = "none",
) {
    val isText get() = path == null
}

data class Music(
    val id: String = newId(),
    val uri: String,
    val name: String,
    val srcMs: Long,
    val inMs: Long = 0,
    val startMs: Long = 0,
    val lenMs: Long,
    val volume: Float = 1f,
    val fadeInMs: Long = 0,
    val fadeOutMs: Long = 0,
) {
    val endMs get() = startMs + lenMs

    /** Volume at [t] on the timeline, fades included. */
    fun gainAt(t: Long): Float {
        val p = t - startMs
        if (p < 0 || p > lenMs) return 0f
        var g = volume
        if (fadeInMs > 0) g *= min(1f, p.toFloat() / fadeInMs)
        if (fadeOutMs > 0) g *= min(1f, (lenMs - p).toFloat() / fadeOutMs)
        return g
    }
}

const val TRANSITION_MS = 400L

data class Project(
    val id: String = newId(),
    val name: String = "مشروع جديد",
    val clips: List<Clip> = emptyList(),
    val overlays: List<Overlay> = emptyList(),
    val music: List<Music> = emptyList(),
    /** orig, 9:16, 1:1, 4:5 or 16:9 */
    val ratio: String = "orig",
    /** Silences the sound of all the clips. */
    val muted: Boolean = false,
    val updated: Long = System.currentTimeMillis(),
) {
    val lenMs: Long get() = clips.sumOf { it.lenMs }

    val aspect: Float
        get() = when (ratio) {
            "9:16" -> 9f / 16; "1:1" -> 1f; "4:5" -> 4f / 5; "16:9" -> 16f / 9
            else -> clips.firstOrNull()?.aspect?.coerceIn(.4f, 2.5f) ?: (9f / 16)
        }

    fun startOf(index: Int): Long = clips.take(index).sumOf { it.lenMs }

    /** Which clip shows at [t], and how far into it (in timeline time). */
    fun at(t: Long): Pair<Int, Long> {
        var left = t.coerceAtLeast(0)
        clips.forEachIndexed { i, c ->
            if (left < c.lenMs) return i to left
            left -= c.lenMs
        }
        return clips.lastIndex to (clips.lastOrNull()?.lenMs ?: 0)
    }

    /** Fade color and strength at [t]: 0 = nothing, 1 = fully covered. */
    fun fadeAt(t: Long): Pair<Int, Float> {
        var edge = 0L
        for (i in 0 until clips.size - 1) {
            edge += clips[i].lenMs
            val kind = clips[i].transition
            if (kind == "none") continue
            val far = kotlin.math.abs(t - edge)
            if (far < TRANSITION_MS) {
                return (if (kind == "white") 0xFFFFFFFF.toInt() else 0xFF000000.toInt()) to 1f - far.toFloat() / TRANSITION_MS
            }
        }
        return 0 to 0f
    }

    /** Output size for a short side of [short] pixels; encoders want even numbers. */
    fun size(short: Int): Pair<Int, Int> {
        val a = aspect
        fun even(v: Float) = (v / 2).roundToInt() * 2
        return if (a >= 1) even(short * a) to even(short.toFloat()) else even(short.toFloat()) to even(short / a)
    }

    // ------------------------------------------------------------ edits

    fun edit(clip: String, f: (Clip) -> Clip) = copy(clips = clips.map { if (it.id == clip) f(it) else it })
    fun editOverlay(id: String, f: (Overlay) -> Overlay) = copy(overlays = overlays.map { if (it.id == id) f(it) else it })
    fun editMusic(id: String, f: (Music) -> Music) = copy(music = music.map { if (it.id == id) f(it) else it })

    /** Cuts the clip under [t] in two; null when that's too close to an edge. */
    fun splitClip(t: Long): Project? {
        val (i, into) = at(t)
        val c = clips.getOrNull(i) ?: return null
        if (into < 100 || c.lenMs - into < 100) return null
        val cut = c.inMs + (into * c.speed).roundToLong()
        val a = c.copy(outMs = cut, transition = "none")
        val b = c.copy(id = newId(), inMs = cut)
        return copy(clips = clips.take(i) + a + b + clips.drop(i + 1))
    }

    fun splitMusic(id: String, t: Long): Project? {
        val m = music.firstOrNull { it.id == id } ?: return null
        val into = t - m.startMs
        if (into < 100 || m.lenMs - into < 100) return null
        val a = m.copy(lenMs = into, fadeOutMs = 0)
        val b = m.copy(id = newId(), inMs = m.inMs + into, startMs = t, lenMs = m.lenMs - into, fadeInMs = 0)
        return copy(music = music.flatMap { if (it.id == id) listOf(a, b) else listOf(it) })
    }

    // ------------------------------------------------------------ saving

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("ratio", ratio); put("muted", muted); put("updated", updated)
        put("clips", JSONArray(clips.map { c ->
            JSONObject().put("id", c.id).put("uri", c.uri).put("image", c.image).put("w", c.w).put("h", c.h)
                .put("src", c.srcMs).put("in", c.inMs).put("out", c.outMs).put("audio", c.hasAudio)
                .put("speed", c.speed.toDouble()).put("vol", c.volume.toDouble()).put("rot", c.rot).put("flip", c.flip)
                .put("scale", c.scale.toDouble()).put("dx", c.dx.toDouble()).put("dy", c.dy.toDouble()).put("tr", c.transition)
                .put("look", JSONObject().put("f", c.look.filter).put("b", c.look.brightness.toDouble())
                    .put("c", c.look.contrast.toDouble()).put("s", c.look.saturation.toDouble()).put("w", c.look.warmth.toDouble()))
        }))
        put("overlays", JSONArray(overlays.map { o ->
            JSONObject().put("id", o.id).put("path", o.path ?: "").put("text", o.text)
                .put("font", o.look.font).put("color", o.look.color).put("box", o.look.box).put("stroke", o.look.stroke).put("shadow", o.look.shadow)
                .put("cx", o.cx.toDouble()).put("cy", o.cy.toDouble()).put("scale", o.scale.toDouble()).put("rot", o.rot.toDouble())
                .put("alpha", o.alpha.toDouble()).put("start", o.startMs).put("end", o.endMs).put("anim", o.anim)
        }))
        put("music", JSONArray(music.map { m ->
            JSONObject().put("id", m.id).put("uri", m.uri).put("name", m.name).put("src", m.srcMs).put("in", m.inMs)
                .put("start", m.startMs).put("len", m.lenMs).put("vol", m.volume.toDouble()).put("fi", m.fadeInMs).put("fo", m.fadeOutMs)
        }))
    }

    companion object {
        private fun JSONObject.f(k: String, d: Float = 0f) = optDouble(k, d.toDouble()).toFloat()
        private fun <T> JSONArray?.items(f: (JSONObject) -> T): List<T> =
            if (this == null) emptyList() else (0 until length()).map { f(getJSONObject(it)) }

        fun fromJson(o: JSONObject) = Project(
            id = o.getString("id"), name = o.optString("name"), ratio = o.optString("ratio", "orig"),
            muted = o.optBoolean("muted"), updated = o.optLong("updated"),
            clips = o.optJSONArray("clips").items { c ->
                val l = c.optJSONObject("look") ?: JSONObject()
                Clip(
                    c.getString("id"), c.getString("uri"), c.optBoolean("image"), c.getInt("w"), c.getInt("h"), c.getLong("src"),
                    c.getLong("in"), c.getLong("out"), c.optBoolean("audio"), c.f("speed", 1f), c.f("vol", 1f), c.optInt("rot"),
                    c.optBoolean("flip"), c.f("scale", 1f), c.f("dx"), c.f("dy"),
                    Look(l.optString("f", "none"), l.f("b"), l.f("c"), l.f("s"), l.f("w")), c.optString("tr", "none"),
                )
            },
            overlays = o.optJSONArray("overlays").items { v ->
                Overlay(
                    v.getString("id"), v.optString("path").ifBlank { null }, v.optString("text"),
                    TextLook(v.optString("font", "cairo"), v.optInt("color"), v.optInt("box"), v.optInt("stroke"), v.optBoolean("shadow", true)),
                    v.f("cx", .5f), v.f("cy", .5f), v.f("scale", 1f), v.f("rot"), v.f("alpha", 1f),
                    v.getLong("start"), v.getLong("end"), v.optString("anim", "none"),
                )
            },
            music = o.optJSONArray("music").items { m ->
                Music(m.getString("id"), m.getString("uri"), m.optString("name"), m.getLong("src"), m.getLong("in"), m.getLong("start"),
                    m.getLong("len"), m.f("vol", 1f), m.optLong("fi"), m.optLong("fo"))
            },
        )
    }
}

/** Projects live in the app's own folder, one folder each, and are saved after every change. */
object Projects {
    private fun root(ctx: Context) = File(ctx.filesDir, "projects")
    fun dir(ctx: Context, id: String) = File(root(ctx), id).apply { mkdirs() }
    fun cover(ctx: Context, id: String) = File(dir(ctx, id), "cover.jpg")

    fun list(ctx: Context): List<Project> = root(ctx).listFiles().orEmpty()
        .mapNotNull { load(ctx, it.name) }.filter { it.clips.isNotEmpty() }.sortedByDescending { it.updated }

    fun load(ctx: Context, id: String): Project? = runCatching {
        Project.fromJson(JSONObject(File(File(root(ctx), id), "project.json").readText()))
    }.getOrNull()

    @Synchronized
    fun save(ctx: Context, p: Project) {
        val d = dir(ctx, p.id)
        val tmp = File(d, "project.json.tmp")
        tmp.writeText(p.toJson().toString())
        tmp.renameTo(File(d, "project.json"))
        val cover = cover(ctx, p.id)
        if (!cover.exists()) p.clips.firstOrNull()?.let { c ->
            runCatching {
                Media.frame(ctx, c, 480)?.let { b -> cover.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
            }
        }
    }

    fun delete(ctx: Context, id: String) {
        File(root(ctx), id).deleteRecursively()
    }
}

/** Reads what the phone knows about a file. */
object Media {
    class Unreadable(message: String) : Exception(message)

    /** Lets the app open the file again after a restart. Files from other apps may refuse: then it's copied. */
    private fun keepAccess(ctx: Context, uri: Uri): Boolean = uri.scheme == "file" || runCatching {
        ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }.isSuccess || uri.toString().contains("${ctx.packageName}.files") || isOurs(ctx, uri)

    /** Files this app saved to the gallery stay readable without any permission. */
    private fun isOurs(ctx: Context, uri: Uri): Boolean = com.aswany.grab.Downloads.jobs.value.any { uri.toString() in it.savedUris }

    fun clip(ctx: Context, projectId: String, source: Uri): Clip {
        val type = if (source.scheme == "file") null else ctx.contentResolver.getType(source)
        val image = type?.startsWith("image/") ?: (source.toString().substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp", "heic"))
        if (image) {
            val f = picture(ctx, projectId, source, 2160)
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            return Clip(uri = Uri.fromFile(f).toString(), image = true, w = o.outWidth, h = o.outHeight, srcMs = 600_000, outMs = 3000)
        }
        val uri = if (keepAccess(ctx, source)) source else copyIn(ctx, projectId, source)
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            fun n(key: Int) = r.extractMetadata(key)?.toIntOrNull() ?: 0
            val w = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val h = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val turned = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0
            val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            if (w <= 0 || h <= 0 || ms <= 0) throw Unreadable("الملف ده مش فيديو أعرف أفتحه")
            return Clip(
                uri = uri.toString(), image = false, w = if (turned) h else w, h = if (turned) w else h, srcMs = ms, outMs = ms,
                hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null,
            )
        } catch (e: RuntimeException) {
            throw Unreadable("الملف ده مش فيديو أعرف أفتحه")
        } finally {
            r.release()
        }
    }

    fun music(ctx: Context, projectId: String, source: Uri, name: String?, at: Long, room: Long): Music {
        val uri = if (keepAccess(ctx, source)) source else copyIn(ctx, projectId, source)
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            if (ms <= 0 || r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == null) throw Unreadable("الملف ده مفيهوش صوت")
            val title = name ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: displayName(ctx, uri) ?: "أغنية"
            return Music(uri = uri.toString(), name = title, srcMs = ms, startMs = at, lenMs = min(ms, max(room, 500)))
        } catch (e: RuntimeException) {
            throw Unreadable("الملف ده مفيهوش صوت أعرف أشغّله")
        } finally {
            r.release()
        }
    }

    private fun displayName(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0)?.substringBeforeLast('.') else null
        }
    }.getOrNull()

    private fun copyIn(ctx: Context, projectId: String, source: Uri): Uri {
        val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(ctx.contentResolver.getType(source)) ?: "mp4"
        val f = File(Projects.dir(ctx, projectId), "${newId()}.$ext")
        (ctx.contentResolver.openInputStream(source) ?: throw Unreadable("مش قادر أفتح الملف")).use { i -> f.outputStream().use { i.copyTo(it) } }
        return Uri.fromFile(f)
    }

    /** A copy of the picture inside the project: upright, and no bigger than needed. Keeps transparency. */
    fun picture(ctx: Context, projectId: String, source: Uri, maxSide: Int): File {
        val bytes = (ctx.contentResolver.openInputStream(source) ?: throw Unreadable("مش قادر أفتح الصورة")).use { it.readBytes() }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) throw Unreadable("الملف ده مش صورة أعرف أفتحها")
        var sample = 1
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw Unreadable("الملف ده مش صورة أعرف أفتحها")
        val m = Matrix()
        val exif = runCatching { ExifInterface(bytes.inputStream()) }.getOrNull()
        if (exif != null) {
            if (exif.isFlipped) m.postScale(-1f, 1f)
            m.postRotate(exif.rotationDegrees.toFloat())
        }
        val k = min(1f, maxSide.toFloat() / max(raw.width, raw.height))
        m.postScale(k, k)
        var b = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
        // Video encoders refuse odd sizes
        if (b.width % 2 != 0 || b.height % 2 != 0) b = Bitmap.createBitmap(b, 0, 0, max(2, b.width / 2 * 2), max(2, b.height / 2 * 2))
        val f = File(Projects.dir(ctx, projectId), newId() + if (b.hasAlpha()) ".png" else ".jpg")
        f.outputStream().use { b.compress(if (b.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 93, it) }
        return f
    }

    fun readable(ctx: Context, uri: String): Boolean =
        runCatching { ctx.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { true } ?: false }.getOrDefault(false)

    /** First visible frame of a clip. */
    fun frame(ctx: Context, c: Clip, width: Int): Bitmap? {
        val uri = Uri.parse(c.uri)
        if (c.image) return BitmapFactory.decodeFile(uri.path, BitmapFactory.Options().apply { inSampleSize = max(1, c.w / width) })
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            frameAt(r, c.inMs, width, c.w.toFloat() / c.h)
        } finally {
            r.release()
        }
    }

    fun frameAt(r: MediaMetadataRetriever, ms: Long, width: Int, aspect: Float): Bitmap? {
        val h = max(2, (width / aspect).roundToInt())
        return if (android.os.Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width, h)
        else r.getFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { Bitmap.createScaledBitmap(it, width, h, true) }
    }
}
