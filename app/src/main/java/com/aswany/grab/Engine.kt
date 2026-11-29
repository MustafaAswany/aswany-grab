package com.aswany.grab

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Wraps yt-dlp (+ffmpeg) bundled by youtubedl-android. */
object Engine {

    sealed interface State {
        data object Loading : State
        data object Ready : State
        data class Updating(val msg: String) : State
        data class Error(val msg: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Loading)
    val state: StateFlow<State> = _state

    @Volatile
    private var ready = false

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "avif")

    suspend fun init(ctx: Context) = withContext(Dispatchers.IO) {
        if (ready) return@withContext
        try {
            YoutubeDL.getInstance().init(ctx)
            FFmpeg.getInstance().init(ctx)
            ready = true
            _state.value = State.Ready
        } catch (e: Throwable) {
            _state.value = State.Error(e.message ?: "تعذّر تشغيل محرك التحميل")
        }
    }

    suspend fun awaitReady() {
        _state.first { it !is State.Loading }
        if (!ready) throw IllegalStateException("محرك التحميل مش جاهز. افتح الإعدادات وجرّب تحديث المحرك.")
    }

    fun version(ctx: Context): String = YoutubeDL.getInstance().versionName(ctx)
        ?: YoutubeDL.getInstance().version(ctx) ?: "—"

    /** Updates yt-dlp itself. Sites change often, so this keeps downloads working. */
    suspend fun update(ctx: Context, nightly: Boolean): String = withContext(Dispatchers.IO) {
        awaitReady()
        _state.value = State.Updating("بيحدّث المحرك…")
        try {
            val channel = if (nightly) YoutubeDL.UpdateChannel.NIGHTLY else YoutubeDL.UpdateChannel.STABLE
            val status = YoutubeDL.getInstance().updateYoutubeDL(ctx, channel)
            Prefs(ctx).lastEngineUpdate = System.currentTimeMillis()
            if (status == YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE) "المحرك محدّث بالفعل (${version(ctx)})"
            else "اتحدّث المحرك لـ ${version(ctx)}"
        } finally {
            _state.value = State.Ready
        }
    }

    suspend fun autoUpdateIfDue(ctx: Context) {
        val prefs = Prefs(ctx)
        if (!prefs.autoUpdateEngine) return
        if (System.currentTimeMillis() - prefs.lastEngineUpdate < 24L * 3600 * 1000) return
        runCatching { update(ctx, prefs.nightlyEngine) }
    }

    private fun YoutubeDLRequest.withCookies(ctx: Context): YoutubeDLRequest {
        val f = Cookies.file(ctx)
        if (f.exists() && f.length() > 40) addOption("--cookies", f.absolutePath)
        return this
    }

    // ---------------------------------------------------------------- analyze

    suspend fun analyze(ctx: Context, url: String): MediaInfo = withContext(Dispatchers.IO) {
        awaitReady()
        val request = YoutubeDLRequest(url)
            .addOption("-J")
            .addOption("--no-playlist")
            .addOption("--no-warnings")
            .addOption("--socket-timeout", "20")
            .withCookies(ctx)
        val result = runCatching {
            val out = YoutubeDL.getInstance().execute(request, null, false, null).out
            parse(url, JSONObject(out.substring(out.indexOf('{'))))
        }
        result.getOrNull()?.takeIf { it.hasVideo || it.hasAudio || it.images.isNotEmpty() }
            ?: scrapeOpenGraph(url) // fallback for image posts (Instagram photos, some pins…)
            ?: throw IllegalStateException(friendlyError(result.exceptionOrNull()?.message))
    }

    private fun JSONObject.headers(): Map<String, String> {
        val h = optJSONObject("http_headers") ?: return emptyMap()
        return h.keys().asSequence().associateWith { h.optString(it) }
    }

    private fun JSONObject.size(): Long {
        val a = optDouble("filesize", 0.0)
        val b = optDouble("filesize_approx", 0.0)
        return (if (a > 0) a else b).toLong()
    }

    private fun parse(url: String, json: JSONObject): MediaInfo {
        val entries = json.optJSONArray("entries")
        val items = if (entries != null && entries.length() > 0)
            (0 until entries.length()).mapNotNull { entries.optJSONObject(it) }
        else listOf(json)

        val heights = sortedSetOf<Int>(compareByDescending { it })
        val sizeVideo = HashMap<Int, Long>()
        var bestAudioSize = 0L
        var hasVideo = false
        var hasAudio = false
        val images = ArrayList<ImageItem>()

        for (item in items) {
            val formats = item.optJSONArray("formats")
            var itemVideo = false
            var bestImage: JSONObject? = null
            if (formats != null && formats.length() > 0) {
                for (i in 0 until formats.length()) {
                    val f = formats.optJSONObject(i) ?: continue
                    val ext = f.optString("ext").lowercase()
                    val v = f.optString("vcodec", "")
                    val a = f.optString("acodec", "")
                    val h = f.optInt("height", 0)
                    if (ext in IMAGE_EXT) {
                        if (bestImage == null || f.optInt("width") > bestImage.optInt("width")) bestImage = f
                        continue
                    }
                    if (f.optString("format_note").contains("storyboard", true)) continue
                    if (ext == "mhtml") continue
                    val isVideo = v != "none" && (h > 0 || v.isNotEmpty())
                    val isAudio = a != "none" && (a.isNotEmpty() || v.isEmpty())
                    if (isVideo) {
                        itemVideo = true
                        if (h > 0) {
                            heights += h
                            val s = f.size()
                            if (s > (sizeVideo[h] ?: 0)) sizeVideo[h] = s
                        }
                    }
                    if (isAudio) {
                        hasAudio = true
                        if (v == "none") bestAudioSize = maxOf(bestAudioSize, f.size())
                    }
                }
            } else {
                val ext = item.optString("ext").lowercase()
                if (ext in IMAGE_EXT) bestImage = item
                else if (item.optString("url").isNotEmpty() || item.optString("vcodec").isNotEmpty()) {
                    itemVideo = item.optString("vcodec") != "none"
                    hasAudio = hasAudio || item.optString("acodec") != "none"
                    val h = item.optInt("height")
                    if (itemVideo && h > 0) heights += h
                }
            }
            if (itemVideo) hasVideo = true
            if (!itemVideo && bestImage != null) {
                val u = bestImage.optString("url")
                if (u.isNotEmpty()) images += ImageItem(u, bestImage.optString("ext", "jpg"), bestImage.headers())
            }
        }

        val sizeByHeight = sizeVideo.mapValues { (_, v) -> if (v > 0) v + bestAudioSize else 0L }
        val thumb = json.optString("thumbnail").ifBlank {
            items.firstNotNullOfOrNull { it.optString("thumbnail").ifBlank { null } } ?: ""
        }
        val title = json.optString("title").ifBlank { json.optString("description").take(60) }
            .ifBlank { "بدون عنوان" }

        return MediaInfo(
            url = url,
            title = title,
            uploader = json.optString("uploader").ifBlank { json.optString("channel") }.ifBlank { null },
            thumbnail = thumb.ifBlank { null },
            duration = json.optDouble("duration", 0.0).toInt(),
            site = json.optString("extractor_key").ifBlank { siteOf(url) },
            heights = heights.toList(),
            sizeByHeight = sizeByHeight,
            hasVideo = hasVideo,
            hasAudio = hasAudio || hasVideo,
            images = images,
            itemCount = items.size,
            thumbHeaders = json.headers(),
        )
    }

    fun siteOf(url: String): String {
        val host = runCatching { URL(url).host }.getOrDefault("").removePrefix("www.").removePrefix("m.")
        return when {
            "youtu" in host -> "YouTube"
            "instagram" in host -> "Instagram"
            "facebook" in host || "fb." in host -> "Facebook"
            "pin" in host -> "Pinterest"
            "tiktok" in host -> "TikTok"
            "twitter" in host || host == "x.com" -> "X"
            else -> host
        }
    }

    private fun scrapeOpenGraph(url: String): MediaInfo? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 15000; c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "facebookexternalhit/1.1 (+http://www.facebook.com/externalhit_uatext.php)")
        c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        val html = c.inputStream.bufferedReader().use { it.readText() }
        fun meta(prop: String): String? {
            val r1 = Regex("""<meta[^>]+(?:property|name)=["']$prop["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            val r2 = Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$prop["']""", RegexOption.IGNORE_CASE)
            return (r1.find(html) ?: r2.find(html))?.groupValues?.get(1)?.replace("&amp;", "&")
        }
        val img = meta("og:image") ?: return@runCatching null
        val title = meta("og:title") ?: meta("og:description") ?: "صورة"
        MediaInfo(
            url = url, title = title.take(120), uploader = null, thumbnail = img, duration = 0,
            site = siteOf(url), heights = emptyList(), sizeByHeight = emptyMap(),
            hasVideo = false, hasAudio = false,
            images = listOf(ImageItem(img, img.substringBefore('?').substringAfterLast('.', "jpg").take(4))),
            itemCount = 1, thumbHeaders = emptyMap(),
        )
    }.getOrNull()

    fun friendlyError(raw: String?): String {
        val m = raw ?: ""
        return when {
            m.contains("login", true) || m.contains("cookies", true) || m.contains("private", true) ||
                m.contains("Sign in", true) ->
                "المحتوى ده محتاج تسجيل دخول. ادخل على الإعدادات ← تسجيل الدخول للمواقع، وسجّل حسابك وجرّب تاني."
            m.contains("Unsupported URL", true) -> "اللينك ده مش مدعوم."
            m.contains("rate", true) && m.contains("limit", true) ->
                "الموقع موقّف الطلبات مؤقتًا. استنى شوية أو سجّل دخولك من الإعدادات."
            m.contains("Unable to resolve host", true) || m.contains("Network", true) -> "مفيش إنترنت أو الاتصال ضعيف."
            m.contains("not available", true) -> "المحتوى ده مش متاح."
            else -> "معرفتش أجيب المحتوى. جرّب تحدّث المحرك من الإعدادات.\n\n" + m.lines()
                .lastOrNull { it.contains("ERROR") }.orEmpty().take(300)
        }
    }

    // ---------------------------------------------------------------- download

    /** Runs a yt-dlp download into [dir]. Progress is 0..100. */
    fun download(ctx: Context, job: Job, dir: File, onProgress: (Float, Long) -> Unit) {
        val prefs = Prefs(ctx)
        val req = YoutubeDLRequest(job.url)
            .addOption("--no-playlist")
            .addOption("--no-mtime")
            .addOption("--no-warnings")
            .addOption("--newline")
            .addOption("-o", File(dir, "%(title).70B [%(id)s].%(ext)s").absolutePath)
            .withCookies(ctx)
        when (job.kind) {
            Kind.VIDEO -> {
                val sort = buildList {
                    add(if (job.height > 0) "res:${job.height}" else "res")
                    if (prefs.compatibleVideo) add("vcodec:h264")
                    add("ext:mp4:m4a")
                }.joinToString(",")
                req.addOption("-f", "bv*+ba/b")
                req.addOption("-S", sort)
                req.addOption("--merge-output-format", "mp4")
                req.addOption("--embed-metadata")
            }
            Kind.AUDIO -> {
                req.addOption("-f", "ba/b")
                req.addOption("-x")
                req.addOption("--audio-format", job.audioFormat)
                req.addOption("--audio-quality", "0")
                req.addOption("--embed-metadata")
            }
            Kind.IMAGE -> error("images are downloaded directly")
        }
        YoutubeDL.getInstance().execute(req, job.id, false) { progress, eta, _ ->
            onProgress(progress.coerceIn(0f, 100f), eta)
        }
    }

    /** Direct HTTP download for images. */
    fun downloadImages(job: Job, dir: File, onProgress: (Float, Long) -> Unit) {
        val base = job.title.replace(Regex("""[\\/:*?"<>|\n\r]"""), " ").trim().take(60).ifBlank { "image" }
        job.images.forEachIndexed { i, img ->
            val c = URL(img.url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = true
            c.connectTimeout = 20000; c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36")
            img.headers.forEach { (k, v) -> if (!k.equals("Accept-Encoding", true)) c.setRequestProperty(k, v) }
            val type = c.contentType ?: ""
            val ext = when {
                "png" in type -> "png"; "webp" in type -> "webp"; "gif" in type -> "gif"
                "jpeg" in type || "jpg" in type -> "jpg"
                img.ext.isNotBlank() && img.ext.length <= 4 -> img.ext
                else -> "jpg"
            }
            val name = if (job.images.size > 1) "$base ${i + 1}.$ext" else "$base.$ext"
            c.inputStream.use { input -> File(dir, name).outputStream().use { input.copyTo(it) } }
            onProgress((i + 1) * 100f / job.images.size, 0)
        }
    }

    fun cancel(id: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
    }
}
