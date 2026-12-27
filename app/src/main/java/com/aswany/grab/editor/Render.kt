@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.aswany.grab.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.aswany.grab.Downloads
import com.aswany.grab.Saver
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// The preview and the exported file both take their colors, text and motion from this file, so they match.

// ------------------------------------------------------------------ colors

val FILTERS = listOf(
    "none" to "أصلي", "vivid" to "ألوان قوية", "warm" to "دافي", "cool" to "بارد", "cinema" to "سينما",
    "bw" to "أبيض وأسود", "vintage" to "قديم", "fade" to "باهت", "night" to "ليلي", "rose" to "وردي",
)

private fun scaleShift(r: Float, g: Float, b: Float, dr: Float = 0f, dg: Float = 0f, db: Float = 0f) = ColorMatrix(
    floatArrayOf(r, 0f, 0f, 0f, dr, 0f, g, 0f, 0f, dg, 0f, 0f, b, 0f, db, 0f, 0f, 0f, 1f, 0f)
)

private fun saturation(s: Float) = ColorMatrix().apply { setSaturation(max(0f, 1 + s)) }

private fun contrast(c: Float): ColorMatrix {
    val k = if (c >= 0) 1 + c * .8f else 1 + c * .6f
    val d = 127.5f * (1 - k)
    return scaleShift(k, k, k, d, d, d)
}

private fun warmth(w: Float) = scaleShift(1 + .16f * w, 1 + .02f * w, 1 - .18f * w)

fun Look.matrix(): ColorMatrix {
    val steps = when (filter) {
        "vivid" -> listOf(saturation(.45f), contrast(.14f))
        "warm" -> listOf(warmth(.6f), saturation(.12f))
        "cool" -> listOf(warmth(-.6f), saturation(-.05f))
        "cinema" -> listOf(saturation(-.12f), contrast(.22f), scaleShift(1.07f, 1f, .93f, -8f, 0f, 14f))
        "bw" -> listOf(saturation(-1f), contrast(.16f))
        "vintage" -> listOf(saturation(-.35f), contrast(-.16f), scaleShift(1.06f, 1f, .86f, 14f, 6f, 0f))
        "fade" -> listOf(contrast(-.3f), saturation(-.25f), scaleShift(1f, 1f, 1f, 18f, 18f, 20f))
        "night" -> listOf(saturation(-.15f), scaleShift(.78f, .86f, 1.05f, -8f, -6f, 4f), contrast(.1f))
        "rose" -> listOf(scaleShift(1.08f, .95f, 1.02f, 8f, 0f, 6f), saturation(.05f))
        else -> emptyList()
    }
    val m = ColorMatrix()
    steps.forEach { m.postConcat(it) }
    if (saturation != 0f) m.postConcat(saturation(saturation))
    if (warmth != 0f) m.postConcat(warmth(warmth))
    if (contrast != 0f) m.postConcat(contrast(contrast))
    if (brightness != 0f) m.postConcat(scaleShift(1f, 1f, 1f, 75f * brightness, 75f * brightness, 75f * brightness))
    return m
}

/** Android keeps colors as 5-column rows with offsets out of 255; OpenGL wants columns with offsets out of 1. */
private class LookEffect(look: Look) : RgbMatrix {
    private val gl = FloatArray(16).also { g ->
        val a = look.matrix().array
        for (row in 0..2) {
            for (col in 0..2) g[col * 4 + row] = a[row * 5 + col]
            g[12 + row] = a[row * 5 + 4] / 255f
        }
        g[15] = 1f
    }

    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean) = gl
}

// ------------------------------------------------------------------ text and pictures

val FONTS = listOf(
    "cairo" to "كايرو", "tajawal" to "تجوال", "changa" to "تشانجا", "marhey" to "مرحى", "lemonada" to "ليمونادة",
    "lalezar" to "لاله زار", "rakkas" to "رقاص", "ruqaa" to "رقعة", "amiri" to "أميري",
)

object Art {
    private val faces = HashMap<String, Typeface>()

    @Synchronized
    fun face(ctx: Context, id: String): Typeface = faces.getOrPut(id) {
        runCatching { Typeface.createFromAsset(ctx.assets, "fonts/$id.ttf") }.getOrDefault(Typeface.DEFAULT_BOLD)
    }

    /** The overlay as a picture, upright, sized for a canvas [canvasW] pixels wide. */
    fun draw(ctx: Context, o: Overlay, canvasW: Float): Bitmap =
        if (o.isText) text(ctx, o, canvasW * o.scale) else {
            val src = BitmapFactory.decodeFile(o.path) ?: Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            val w = (canvasW * o.scale * IMAGE_W).coerceIn(2f, 4000f)
            val h = (w * src.height / src.width).coerceIn(2f, 4000f)
            Bitmap.createScaledBitmap(src, w.roundToInt(), h.roundToInt(), true)
        }

    /** A new picture takes half of the canvas width. */
    const val IMAGE_W = .5f

    private fun text(ctx: Context, o: Overlay, w: Float): Bitmap {
        val size = max(6f, w * .085f)
        val fill = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = face(ctx, o.look.font)
            textSize = size
            color = o.look.color
        }
        val s = o.text.ifBlank { " " }
        val room = max(10, (w * .86f).toInt())
        val need = s.split('\n').maxOf { ceil(Layout.getDesiredWidth(it, fill)).toInt() } + 2
        val width = min(room, need)
        fun layout(p: TextPaint) = StaticLayout.Builder.obtain(s, 0, s.length, p, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(true).build()

        val l = layout(fill)
        val pad = size * if (o.look.box != 0) .42f else .24f
        val b = Bitmap.createBitmap(ceil(width + pad * 2).toInt(), ceil(l.height + pad * (if (o.look.box != 0) 1f else 2f)).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        if (o.look.box != 0) {
            c.drawRoundRect(RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()), size * .3f, size * .3f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = o.look.box })
        }
        c.translate(pad, (b.height - l.height) / 2f)
        if (o.look.stroke != 0) {
            layout(TextPaint(fill).apply {
                style = Paint.Style.STROKE
                strokeWidth = size * .16f
                strokeJoin = Paint.Join.ROUND
                color = o.look.stroke
                if (o.look.shadow) setShadowLayer(size * .1f, 0f, size * .05f, 0x88000000.toInt())
            }).draw(c)
        } else if (o.look.shadow && o.look.box == 0) fill.setShadowLayer(size * .12f, 0f, size * .05f, 0xAA000000.toInt())
        l.draw(c)
        return b
    }

    fun rotated(b: Bitmap, degrees: Float): Bitmap =
        if (degrees % 360 == 0f) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(degrees) }, true)
}

/** Where an overlay is in its entrance or exit; null while it's not on screen. [dy] is a fraction of the canvas height. */
class Motion(val alpha: Float, val dy: Float, val scale: Float)

private const val ANIM_MS = 380f

fun Overlay.motion(t: Long): Motion? {
    if (t < startMs || t >= endMs) return null
    if (anim == "none") return Motion(alpha, 0f, 1f)
    val k = min(min(1f, (t - startMs) / ANIM_MS), min(1f, (endMs - t) / ANIM_MS))
    val e = 1 - (1 - k) * (1 - k) * (1 - k)
    return when (anim) {
        "up" -> Motion(alpha * e, (1 - e) * .08f, 1f)
        "pop" -> {
            // Goes a little past full size, then settles
            val x = k - 1
            Motion(alpha * min(1f, k * 2.5f), 0f, max(.01f, 1 + 2.7f * x * x * x + 1.7f * x * x))
        }
        else -> Motion(alpha * e, 0f, 1f)
    }
}

private class ArtOverlay(private val o: Overlay, private val art: Bitmap) : BitmapOverlay() {
    override fun getBitmap(presentationTimeUs: Long) = art
    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
        val b = StaticOverlaySettings.Builder()
        val m = o.motion(presentationTimeUs / 1000) ?: return b.setAlphaScale(0f).build()
        return b.setAlphaScale(m.alpha)
            .setBackgroundFrameAnchor((o.cx * 2 - 1).coerceIn(-1f, 1f), (1 - (o.cy + m.dy) * 2).coerceIn(-1f, 1f))
            .setScale(m.scale, m.scale)
            .build()
    }
}

private class FadeOverlay(private val p: Project, private val w: Int, private val h: Int) : BitmapOverlay() {
    private fun flat(color: Int) = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    private val black = flat(0xFF000000.toInt())
    private val white = flat(0xFFFFFFFF.toInt())
    override fun getBitmap(presentationTimeUs: Long) = if (p.fadeAt(presentationTimeUs / 1000).first == -1) white else black
    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = StaticOverlaySettings.Builder()
        .setAlphaScale(p.fadeAt(presentationTimeUs / 1000).second)
        .setScale(w / 16f + .2f, h / 16f + .2f)
        .build()
}

// ------------------------------------------------------------------ sound

/** Volume that can change over time; [gain] gets the position in milliseconds. */
private class GainProcessor(private val gain: (Long) -> Float) : BaseAudioProcessor() {
    private var frames = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT)
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val out = replaceOutputBuffer(inputBuffer.remaining())
        val f = inputAudioFormat
        var g = 0f
        while (inputBuffer.hasRemaining()) {
            if (frames % 64 == 0L || g == 0f) g = gain(frames * 1000 / f.sampleRate)
            repeat(f.channelCount) {
                if (f.encoding == C.ENCODING_PCM_16BIT) out.putShort((inputBuffer.short * g).coerceIn(-32768f, 32767f).toInt().toShort())
                else out.putFloat(inputBuffer.float * g)
            }
            frames++
        }
        out.flip()
    }

    override fun onReset() {
        frames = 0
    }
}

private class SteadySpeed(private val s: Float) : SpeedProvider {
    override fun getSpeed(timeUs: Long) = s
    override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
}

// ------------------------------------------------------------------ putting it together

object Composer {
    fun source(c: Clip): MediaItem {
        val b = MediaItem.Builder().setUri(c.uri)
        if (c.image) b.setMimeType(if (c.uri.endsWith(".png")) MimeTypes.IMAGE_PNG else MimeTypes.IMAGE_JPEG).setImageDurationMs(c.lenMs)
        else b.setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.inMs)
                .setEndPositionMs(if (c.outMs >= c.srcMs) C.TIME_END_OF_SOURCE else c.outMs).build()
        )
        return b.build()
    }

    private fun clip(c: Clip, p: Project, w: Int, h: Int): EditedMediaItem {
        val video = ArrayList<Effect>()
        val silent = c.image || !c.hasAudio || p.muted || c.volume == 0f
        // The usual speed change waits for the sound to lead the picture, so a clip without sound would never show
        if (silent && !c.image && c.speed != 1f) video += SpeedChangeEffect(c.speed)
        if (!c.look.isPlain) video += LookEffect(c.look)
        if (c.rot != 0 || c.flip) video += ScaleAndRotateTransformation.Builder()
            .setScale(if (c.flip) -1f else 1f, 1f).setRotationDegrees(-c.rot.toFloat()).build()
        video += Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT)
        if (c.scale != 1f || c.dx != 0f || c.dy != 0f) {
            val m = Matrix().apply { setScale(c.scale, c.scale); postTranslate(c.dx * 2, -c.dy * 2) }
            video += MatrixTransformation { m }
        }
        val audio = if (silent || c.volume == 1f) emptyList<AudioProcessor>() else listOf(GainProcessor { c.volume })
        val b = EditedMediaItem.Builder(source(c)).setEffects(Effects(audio, video))
            .setRemoveAudio(silent)
        if (c.image) b.setFrameRate(30)
        else if (!silent && c.speed != 1f) b.setSpeed(SteadySpeed(c.speed))
        return b.build()
    }

    fun build(ctx: Context, p: Project, short: Int): Composition {
        val (w, h) = p.size(short)
        val total = p.lenMs
        val sequences = ArrayList<EditedMediaItemSequence>()
        sequences += EditedMediaItemSequence.withAudioAndVideoFrom(p.clips.map { clip(it, p, w, h) })
        for (m in p.music) {
            val len = min(m.lenMs, total - m.startMs)
            if (len < 50 || m.volume == 0f) continue
            val item = MediaItem.Builder().setUri(m.uri).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(m.inMs).setEndPositionMs(m.inMs + len).build()
            ).build()
            val plain = m.volume == 1f && m.fadeInMs == 0L && m.fadeOutMs == 0L
            // A song cut short by the end of the video still fades out there
            val shown = m.copy(lenMs = len)
            val edited = EditedMediaItem.Builder(item).setRemoveVideo(true)
                .setEffects(Effects(if (plain) emptyList() else listOf(GainProcessor { shown.gainAt(shown.startMs + it) }), emptyList()))
                .build()
            val s = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
            if (m.startMs > 0) s.addGap(m.startMs * 1000)
            sequences += s.addItem(edited).build()
        }
        val over = ArrayList<TextureOverlay>()
        if (p.clips.dropLast(1).any { it.transition != "none" }) over += FadeOverlay(p, w, h)
        for (o in p.overlays) {
            if (o.startMs >= total || (o.isText && o.text.isBlank())) continue
            over += ArtOverlay(o, Art.rotated(Art.draw(ctx, o, w.toFloat()), o.rot))
        }
        // Some phones can only mix a few pictures per pass
        val passes = over.chunked(6).map { OverlayEffect(ImmutableList.copyOf(it)) }
        return Composition.Builder(sequences)
            .setEffects(Effects(emptyList(), passes))
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()
    }

    fun bitrate(w: Int, h: Int) = (w.toLong() * h * 30 * 16 / 100).coerceIn(1_500_000, 45_000_000).toInt()
}

/** Turns a project into a video in the gallery. Keeps going when the editor is closed. */
object Exporter {
    sealed interface State {
        data object Idle : State
        data class Running(val project: String, val percent: Int, val name: String) : State
        data class Done(val project: String, val uri: String) : State
        data class Failed(val project: String, val message: String, val detail: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val main = Handler(Looper.getMainLooper())
    private var transformer: Transformer? = null
    private var out: File? = null

    fun start(context: Context, p: Project, short: Int) {
        val ctx = context.applicationContext
        if (_state.value is State.Running) return
        _state.value = State.Running(p.id, 0, p.name)
        ExportService.start(ctx)
        scope.launch {
            try {
                val composition = withContext(Dispatchers.Default) { Composer.build(ctx, p, short) }
                if (_state.value !is State.Running) return@launch
                val dir = File(ctx.cacheDir, "export").apply { deleteRecursively(); mkdirs() }
                val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
                val file = File(dir, "Aswany_$stamp.mp4").also { out = it }
                val (w, h) = p.size(short)
                transformer = Transformer.Builder(ctx)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(
                        DefaultEncoderFactory.Builder(ctx).setEnableFallback(true)
                            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(Composer.bitrate(w, h)).build()).build()
                    )
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) = finished(ctx, p, short, file)
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) =
                            failed(p, exportException)
                    })
                    .build().also { it.start(composition, file.path) }
                poll(p)
            } catch (e: Throwable) {
                failed(p, e)
            }
        }
    }

    private fun poll(p: Project) {
        val t = transformer ?: return
        if (_state.value !is State.Running) return
        val h = ProgressHolder()
        if (t.getProgress(h) == Transformer.PROGRESS_STATE_AVAILABLE) _state.value = State.Running(p.id, h.progress.coerceIn(0, 99), p.name)
        main.postDelayed({ poll(p) }, 300)
    }

    private fun finished(ctx: Context, p: Project, short: Int, file: File) {
        transformer = null
        scope.launch {
            try {
                val uri = withContext(Dispatchers.IO) {
                    Saver.save(ctx, file).toString().also {
                        val cover = Projects.cover(ctx, p.id)
                        Downloads.addMade(ctx, p.name, cover.path.takeIf { cover.exists() }, short, it)
                    }
                }
                _state.value = State.Done(p.id, uri)
            } catch (e: Throwable) {
                failed(p, e)
            }
        }
    }

    private fun failed(p: Project, e: Throwable) {
        transformer = null
        out?.delete()
        val code = (e as? ExportException)?.errorCodeName ?: ""
        val message = when {
            "NO_SPACE" in "$code ${e.message} ${e.cause?.message}" || "ENOSPC" in "${e.message} ${e.cause?.message}" -> "مفيش مساحة كفاية على الموبايل."
            "ENCODER" in code || "ENCODING" in code -> "الموبايل ماقدرش يصدّر بالجودة دي. جرّب جودة أقل."
            "DECOD" in code -> "فيه فيديو في المشروع صيغته مش مدعومة على الموبايل ده."
            "IO_" in code -> "فيه ملف من ملفات المشروع مش موجود أو مش بيتقري."
            else -> "التصدير ماكملش. جرّب تاني، أو جرّب جودة أقل."
        }
        var c: Throwable? = e
        val chain = generateSequence { c.also { c = c?.cause } }.take(5).joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" }
        _state.value = State.Failed(p.id, message, "Aswany Downloader ${com.aswany.grab.BuildConfig.VERSION_NAME} · export $code\n${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.SDK_INT}\n$chain")
    }

    fun cancel() {
        transformer?.cancel()
        transformer = null
        out?.delete()
        _state.value = State.Idle
    }

    fun reset() {
        if (_state.value !is State.Running) _state.value = State.Idle
    }
}
