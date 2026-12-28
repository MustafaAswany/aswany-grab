package com.aswany.grab

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * [message] is what the user reads; [detail] is the raw reason, for the "copy details" button.
 * [login] is the site to log in to, when that may solve it.
 */
class GrabException(message: String, val detail: String, val kind: ErrorKind, val login: String? = null) : Exception(message)

/** EMPTY: a post without photos or videos. UNKNOWN: a kind of post we don't understand yet. */
enum class ErrorKind { NETWORK, LOGIN, BOT, RATE, GONE, UNSUPPORTED, SPACE, EMPTY, UNKNOWN, OTHER }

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
    private const val INFO_MAX_AGE = 90 * 60 * 1000L // media links expire after a few hours

    /** Sites whose posts can be photos. The add-on (assets/addon/aswany.py) finds the ones yt-dlp doesn't list. */
    private val PHOTO_SITES = setOf("Instagram", "Facebook", "Pinterest", "X", "Reddit", "TikTok")

    /** Ending of a saved analysis that holds the items of one post, not a single video. */
    private const val ITEMS = "-items.json"

    @Volatile
    private var addOn: File? = null

    private val initMutex = Mutex()

    /** Safe to call twice: two at once would unpack the engine over each other. */
    suspend fun init(ctx: Context) = withContext(Dispatchers.IO) { initMutex.withLock { prepare(ctx) } }

    private fun prepare(ctx: Context) {
        if (ready) return
        try {
            runCatching { EngineFiles.ensureInstalled(ctx) }
            YoutubeDL.getInstance().init(ctx)
            FFmpeg.getInstance().init(ctx)
            addOn = EngineFiles.addOn(ctx)
            ready = true
            _state.value = State.Ready
            runCatching { cleanCache(ctx) }
            if (!EngineFiles.isWarm(ctx)) thread(name = "ytdlp-warmup") {
                // First start after an install: compile the engine now, so the user's first link doesn't wait for it
                runCatching { runBlockingly(YoutubeDLRequest(emptyList()).addOption("--version"), "warmup", null) }
            }
        } catch (e: Throwable) {
            _state.value = State.Error(e.message ?: "تعذّر تشغيل محرك التحميل")
        }
    }

    suspend fun awaitReady() {
        _state.first { it !is State.Loading }
        if (!ready) throw IllegalStateException("محرك التحميل مش جاهز. اقفل التطبيق وافتحه تاني.")
    }

    fun version(ctx: Context): String = EngineFiles.version(ctx)
        ?: YoutubeDL.getInstance().versionName(ctx) ?: "—"

    private fun infoDir(ctx: Context) = File(ctx.cacheDir, "info").apply { mkdirs() }

    private fun cleanCache(ctx: Context) {
        val old = System.currentTimeMillis() - 24L * 3600 * 1000
        infoDir(ctx).listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
        ctx.cacheDir.listFiles()?.filter { it.name.startsWith("ck-") && it.lastModified() < old }?.forEach { it.delete() }
    }

    // ---------------------------------------------------------------- engine update

    /** Updates yt-dlp itself. Sites change often, so this keeps downloads working. */
    suspend fun update(ctx: Context, nightly: Boolean): String = withContext(Dispatchers.IO) {
        awaitReady()
        if (updateEngine(ctx, nightly, waitMs = 60_000)) "اتحدّث المحرك لـ ${version(ctx)}"
        else "المحرك محدّث بالفعل (${version(ctx)})"
    }

    private val updateMutex = Mutex()

    @Volatile
    private var repaired = false

    /** Python itself failed, before yt-dlp could say what's wrong: a file of the engine is missing or damaged. */
    private fun isBroken(e: Throwable?): Boolean {
        val m = e?.message.orEmpty()
        return ("Traceback" in m || "can't open file" in m) && m.lines().none { it.trimStart().startsWith("ERROR") }
    }

    /** Puts back the engine that came with the app. Once per run is enough: if that doesn't help, it's something else. */
    private suspend fun repair(ctx: Context): Boolean {
        if (repaired) return false
        repaired = true
        updateMutex.withLock {
            repeat(20) {
                if (EngineFiles.lock.writeLock().tryLock()) {
                    return try { runCatching { EngineFiles.installBundled(ctx) }.isSuccess } finally { EngineFiles.lock.writeLock().unlock() }
                }
                delay(500)
            }
        }
        return false
    }

    /**
     * True if a newer engine was installed. Downloads that are running are never disturbed: the new copy
     * is put in place only while nothing is using the old one, and rolled back if it doesn't start.
     */
    private suspend fun updateEngine(ctx: Context, nightly: Boolean, waitMs: Long): Boolean {
        updateMutex.lock()
        try {
            val latest = EngineFiles.latestVersion(nightly) ?: error("مفيش رد من GitHub")
            if (!EngineFiles.newer(latest, EngineFiles.version(ctx))) {
                Prefs(ctx).lastEngineUpdate = System.currentTimeMillis()
                return false
            }
            val fresh = EngineFiles.unpack(ctx, EngineFiles.downloadLatest(nightly))
            val until = System.currentTimeMillis() + waitMs
            while (true) {
                if (EngineFiles.lock.writeLock().tryLock()) {
                    try {
                        _state.value = State.Updating("بيحدّث المحرك…")
                        val old = EngineFiles.swap(ctx, fresh)
                        val works = runCatching {
                            YoutubeDL.getInstance().execute(YoutubeDLRequest(emptyList()).addOption("--version"), null, false, null)
                        }.isSuccess
                        if (!works && old != null) {
                            EngineFiles.swap(ctx, old)?.deleteRecursively()
                            error("الإصدار الجديد من المحرك مش شغال على الموبايل ده، فرجّعت القديم")
                        }
                        old?.deleteRecursively()
                        Prefs(ctx).lastEngineUpdate = System.currentTimeMillis()
                        return true
                    } finally {
                        _state.value = State.Ready
                        EngineFiles.lock.writeLock().unlock()
                    }
                }
                if (System.currentTimeMillis() > until) {
                    fresh.deleteRecursively()
                    error("فيه تحميل شغال دلوقتي، جرّب بعد ما يخلص")
                }
                delay(1500)
            }
        } finally {
            updateMutex.unlock()
        }
    }

    suspend fun autoUpdateIfDue(ctx: Context) {
        val prefs = Prefs(ctx)
        if (!prefs.autoUpdateEngine || !ready) return
        if (System.currentTimeMillis() - prefs.lastEngineUpdate < 24L * 3600 * 1000) return
        withContext(Dispatchers.IO) {
            runCatching { updateEngine(ctx, prefs.nightlyEngine, waitMs = 20 * 60_000) }
        }
    }

    /** After a failure: get the newest engine, if we haven't looked for one lately. */
    private suspend fun updateAfterFailure(ctx: Context): Boolean {
        val prefs = Prefs(ctx)
        if (System.currentTimeMillis() - prefs.lastEngineUpdate < 3L * 3600 * 1000) return false
        return runCatching { updateEngine(ctx, prefs.nightlyEngine, waitMs = 6_000) }.getOrDefault(false)
    }

    // ---------------------------------------------------------------- running yt-dlp

    /** One way of asking a site. They're tried in order until one works. */
    private data class Strategy(val extractorArgs: String? = null, val cookies: Boolean = false)

    private fun strategies(ctx: Context, url: String): List<Strategy> {
        val site = siteOf(url)
        val logged = site in Cookies.loggedInSites(ctx)
        return when (site) {
            "YouTube" -> buildList {
                // This client needs no JavaScript challenge, which is the slowest part on a phone
                add(Strategy("youtube:player_client=visionos;skip=translated_subs"))
                add(Strategy("youtube:skip=translated_subs"))
                if (logged) add(Strategy("youtube:skip=translated_subs", cookies = true))
            }
            "Instagram" -> if (logged) listOf(Strategy(cookies = true), Strategy()) else listOf(Strategy())
            else -> if (logged) listOf(Strategy(), Strategy(cookies = true)) else listOf(Strategy())
        }
    }

    private fun YoutubeDLRequest.common(ctx: Context, s: Strategy, site: String, id: String): File? {
        // The cache keeps YouTube's solved player code; without it every request starts from zero
        addOption("--cache-dir", File(ctx.filesDir, "engine-cache").absolutePath)
        // Facebook can take more than ten seconds to put a page together
        addOption("--socket-timeout", if (site == "Facebook") "30" else "15")
        addOn?.let { addOption("--plugin-dirs", it.absolutePath) }
        s.extractorArgs?.let { addOption("--extractor-args", it) }
        val ck = if (s.cookies) Cookies.copyFor(ctx, site, id) else null
        ck?.let { addOption("--cookies", it.absolutePath) }
        if (ck != null && site == "Facebook") addOption("--user-agent", Cookies.facebookAgent(ctx))
        return ck
    }

    private fun runBlockingly(req: YoutubeDLRequest, id: String, onLine: ((Float, Long, String) -> Unit)?): String {
        EngineFiles.lock.readLock().withLock {
            return YoutubeDL.getInstance().execute(req, id, false, onLine).out
        }
    }

    /** Runs yt-dlp and really stops it when the user closes the sheet, instead of leaving it behind. */
    private suspend fun run(req: YoutubeDLRequest, id: String, onLine: ((Float, Long, String) -> Unit)? = null): String =
        suspendCancellableCoroutine { cont ->
            thread(name = "ytdlp-$id") {
                val r = if (cont.isActive) runCatching { runBlockingly(req, id, onLine) }
                else Result.failure(YoutubeDL.CanceledException())
                cont.resumeWith(r)
            }
            cont.invokeOnCancellation { cancel(id) }
        }

    fun cancel(id: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
    }

    fun isOnline(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    // ---------------------------------------------------------------- analyze

    /**
     * Finds out what's behind [url]. Tries each strategy starting from [from]; if all fail, updates the
     * engine and tries again.
     */
    suspend fun analyze(ctx: Context, url: String, from: Int = 0, onStage: (String) -> Unit = {}): MediaInfo =
        withContext(Dispatchers.IO) {
            awaitReady()
            val list = strategies(ctx, url)
            var last: Throwable? = null
            var weak: MediaInfo? = null

            suspend fun tryAll(start: Int): MediaInfo? {
                for (i in start until list.size) {
                    if (i > start) onStage("بيجرّب طريقة تانية…")
                    var attempt = 0
                    while (true) {
                        val r = runCatching { analyzeOnce(ctx, url, list[i], i) }
                        val e = r.exceptionOrNull()
                        if (e is CancellationException) throw e
                        val info = r.getOrNull()
                        if (info != null) {
                            if (richer(info, weak)) weak = info
                            // A quick answer that only has low quality isn't good enough: ask the full way too
                            val low = siteOf(url) == "YouTube" && i == 0 && !info.isPlaylist && (info.heights.maxOrNull() ?: 0) in 1..480
                            // The first photos of a long post; the rest may come with the user's login
                            val partial = info.total > info.itemCount
                            if (!low && !partial) return weak
                            break
                        }
                        last = e
                        // A dropped connection deserves a second try with the same strategy
                        if (kindOf(e?.message) == ErrorKind.NETWORK && attempt++ < 1 && isOnline(ctx)) { delay(1000); continue }
                        break
                    }
                }
                return weak
            }

            tryAll(from.coerceIn(0, list.size - 1))?.let { return@withContext it }
            if (isBroken(last)) {
                onStage("بيصلّح المحرك…")
                if (repair(ctx)) tryAll(0)?.let { return@withContext it }
            }
            val kind = kindOf(last?.message)
            if (kind != ErrorKind.NETWORK && !isSettled(last)) {
                // A page the engine doesn't know: take the picture it shows when it's shared. Not for the sites it
                // does know, where that picture is a small copy at best, and often just the site's logo
                if (siteOf(url) != "YouTube" && siteOf(url) !in PHOTO_SITES) scrapeOpenGraph(url)?.let { return@withContext it }
                if (kind != ErrorKind.UNSUPPORTED) {
                    onStage("بيحدّث المحرك ويجرّب تاني…")
                    if (updateAfterFailure(ctx)) tryAll(0)?.let { return@withContext it }
                }
            }
            throw failure(ctx, url, last)
        }

    /** Whether [a] offers at least as much as [b]: more items, or the same ones in a better quality. */
    private fun richer(a: MediaInfo, b: MediaInfo?) = b == null || a.itemCount > b.itemCount ||
        a.itemCount == b.itemCount && (a.heights.maxOrNull() ?: 0) >= (b.heights.maxOrNull() ?: 0)

    private suspend fun analyzeOnce(ctx: Context, url: String, s: Strategy, index: Int): MediaInfo {
        val id = "a" + UUID.randomUUID().toString().take(8)
        val site = siteOf(url)
        val playlist = isPlaylistUrl(url)
        val req = YoutubeDLRequest(url)
            .addOption("-J")
            .addOption("--no-playlist")
            .addOption("--extractor-retries", "1")
            .addOption("--retries", "2")
            // A long playlist would take minutes; its first video is enough to offer the choices
            .addOption("--playlist-items", if (playlist) "1" else "1:80")
        // Posts with photos only: return the photos instead of "there is no video"
        if (site in PHOTO_SITES) req.addOption("--ignore-no-formats-error")
        val ck = req.common(ctx, s, site, id)
        try {
            val out = withTimeoutOrNull(100_000) { run(req, id) } ?: error("timed out: no answer in 100 seconds")
            val start = out.indexOf('{')
            if (start < 0) error("ERROR: empty answer from the engine")
            val text = out.substring(start)
            val json = JSONObject(text)
            val info = parse(url, json)
            if (!info.hasVideo && !info.hasAudio && info.images.isEmpty()) error("ERROR: no media found")
            val file = if (info.hasVideo || info.hasAudio) saveInfo(ctx, id, json, text, playlist) else null
            return info.copy(infoPath = file?.absolutePath, strategy = index, isPlaylist = playlist)
        } finally {
            ck?.delete()
        }
    }

    /**
     * Keeps the analysis, so the download doesn't have to ask the site again. Of a post with several things in it
     * only what plays is kept, because yt-dlp stops when it reaches a photo.
     */
    private fun saveInfo(ctx: Context, id: String, json: JSONObject, text: String, playlist: Boolean): File {
        val entries = json.optJSONArray("entries")
        if (entries == null || playlist) return File(infoDir(ctx), "$id.json").apply { writeText(text) }
        // Choices made for the analysis. yt-dlp forgets them by itself for a single video, but not for items
        val old = setOf("requested_formats", "requested_downloads", "requested_subtitles", "requested_entries",
            "filepath", "_filename", "filename", "original_url", "playlist_autonumber")
        val plays = JSONArray()
        for (i in 0 until entries.length()) {
            val item = entries.optJSONObject(i)?.takeIf { it.playable().isNotEmpty() } ?: continue
            item.keys().asSequence().filter { it in old || it.startsWith("__") }.toList().forEach { item.remove(it) }
            plays.put(item)
        }
        json.put("entries", plays)
        json.remove("requested_entries")
        return File(infoDir(ctx), id + ITEMS).apply { writeText(json.toString()) }
    }

    private fun isPlaylistUrl(url: String): Boolean {
        if (siteOf(url) != "YouTube") return false
        val u = runCatching { URL(url) }.getOrNull() ?: return false
        val p = u.path
        return p.startsWith("/playlist") || p.startsWith("/@") || p.startsWith("/channel/") || p.startsWith("/c/") || p.startsWith("/user/")
    }

    /** org.json turns a JSON null into the text "null"; this gives a real null. */
    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).ifBlank { null }

    private fun JSONObject.headers(): Map<String, String> {
        val h = optJSONObject("http_headers") ?: return emptyMap()
        return h.keys().asSequence().associateWith { h.optString(it) }
    }

    private fun JSONObject.size(): Long {
        val a = optDouble("filesize", 0.0)
        val b = optDouble("filesize_approx", 0.0)
        return (if (a > 0) a else if (b > 0) b else 0.0).toLong()
    }

    /** "1080p" means the short side, also for vertical videos (1080x1920 is 1080p, not 1920p). */
    private fun JSONObject.quality(): Int {
        val h = optInt("height", 0); val w = optInt("width", 0)
        return if (w > 0 && h > 0) minOf(w, h) else h
    }

    private fun JSONObject.formats(): List<JSONObject> {
        val list = optJSONArray("formats")
        return if (list != null && list.length() > 0) (0 until list.length()).mapNotNull { list.optJSONObject(it) }
        else if (str("url") != null) listOf(this) else emptyList()
    }

    private fun JSONObject.isImage() = str("ext")?.lowercase() in IMAGE_EXT

    /** The formats that are video or sound, without pictures and storyboards. */
    private fun JSONObject.playable() = formats().filter {
        !it.isImage() && it.str("ext")?.lowercase() != "mhtml" && (it.str("vcodec") != "none" || it.str("acodec") != "none")
    }

    private fun parse(url: String, json: JSONObject): MediaInfo {
        val site = siteOf(url)
        val entries = json.optJSONArray("entries")
        val items = if (entries != null && entries.length() > 0)
            (0 until entries.length()).mapNotNull { entries.optJSONObject(it) }
        else listOf(json)

        val heights = sortedSetOf<Int>(compareByDescending { it })
        val sizeVideo = HashMap<Int, Long>()
        val silent = HashSet<Int>() // qualities whose picture comes without sound, so the audio file is added to the size
        var bestAudioSize = 0L
        var hasVideo = false
        var hasAudio = false
        val images = ArrayList<ImageItem>()

        for (item in items) {
            var itemVideo = false
            var itemAudio = false
            for (f in item.playable()) {
                val v = f.str("vcodec")
                val a = f.str("acodec")
                val h = f.quality()
                if (v != "none") {
                    itemVideo = true
                    if (h > 0) {
                        heights += h
                        if (f.size() > (sizeVideo[h] ?: 0)) {
                            sizeVideo[h] = f.size()
                            if (a == "none") silent += h else silent -= h
                        }
                    }
                }
                if (a != "none") {
                    itemAudio = true
                    if (v == "none") bestAudioSize = maxOf(bestAudioSize, f.size())
                }
            }
            if (itemVideo) hasVideo = true
            if (itemAudio) hasAudio = true
            if (!itemVideo && !itemAudio) {
                val file = item.formats().filter { it.isImage() }.maxByOrNull { it.optInt("width") }
                val u = file?.str("url")
                if (u != null) images += ImageItem(u, file.str("ext") ?: "jpg", file.headers())
                // Otherwise it's either a photo, or a video that didn't come: never pass off its cover as the content
                else if (item.str("media_type") == "photo" || site == "Instagram" || site == "Pinterest") {
                    // Thumbnails are sorted from worst to best
                    val th = item.optJSONArray("thumbnails")
                    val copies = (0 until (th?.length() ?: 0)).mapNotNull { th?.optJSONObject(it)?.str("url") }.reversed().take(5)
                        .ifEmpty { listOfNotNull(item.str("thumbnail")) }
                    copies.firstOrNull()?.let { best ->
                        val ext = best.substringBefore('?').substringAfterLast('.').lowercase().takeIf { it in IMAGE_EXT } ?: "jpg"
                        images += ImageItem(best, ext, others = copies.drop(1))
                    }
                }
            }
        }

        val sizes = sizeVideo.mapValues { (h, v) -> if (v > 0 && h in silent) v + bestAudioSize else v }
        val listed = json.optInt("playlist_count", 0)
        return MediaInfo(
            url = url,
            title = json.str("title") ?: items.firstNotNullOfOrNull { it.str("title") }
                ?: json.str("description")?.take(60) ?: "بدون عنوان",
            uploader = json.str("uploader") ?: json.str("channel"),
            thumbnail = json.str("thumbnail") ?: items.firstNotNullOfOrNull { it.str("thumbnail") },
            duration = json.optDouble("duration", 0.0).let { if (it.isNaN()) 0 else it.toInt() },
            site = site.ifBlank { json.str("extractor_key") ?: "" },
            heights = heights.toList(),
            sizeByHeight = sizes,
            hasVideo = hasVideo,
            hasAudio = hasAudio,
            images = images,
            itemCount = if (isPlaylistUrl(url) && listed > 0) listed else items.size,
            total = if (site == "Facebook") maxOf(listed, items.size) else items.size,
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
            "reddit" in host || host == "redd.it" -> "Reddit"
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
        // Links to things that were deleted often lead to the site's home page
        if (c.url.path.trim('/').isEmpty() && URL(url).path.trim('/').isNotEmpty()) return@runCatching null
        fun meta(prop: String): String? {
            val r1 = Regex("""<meta[^>]+(?:property|name)=["']$prop["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            val r2 = Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$prop["']""", RegexOption.IGNORE_CASE)
            return (r1.find(html) ?: r2.find(html))?.groupValues?.get(1)?.replace("&amp;", "&")
        }
        // It's a video that failed: say so, instead of offering its cover as if it were the content
        if (meta("og:video") != null || meta("og:video:url") != null || meta("og:type")?.contains("video") == true) return@runCatching null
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

    // ---------------------------------------------------------------- errors

    /** The add-on is sure about the reason: a newer engine or another way won't change it. */
    private fun isSettled(e: Throwable?) = "aswany:" in e?.message.orEmpty()

    fun kindOf(raw: String?): ErrorKind {
        // Warnings are there for the "copy details" text; only the errors decide what went wrong
        val errors = raw.orEmpty().lines().filter { it.trimStart().startsWith("ERROR") }
        val m = (if (errors.isEmpty()) raw.orEmpty() else errors.joinToString("\n")).lowercase()
        fun has(vararg w: String) = w.any { it in m }
        Regex("""aswany:(\w+)""").find(m)?.let {
            return when (it.groupValues[1]) {
                "login" -> ErrorKind.LOGIN
                "empty" -> ErrorKind.EMPTY
                "unknown" -> ErrorKind.UNKNOWN
                else -> ErrorKind.GONE
            }
        }
        return when {
            has("no space left", "enospc") -> ErrorKind.SPACE
            has("confirm you're not a bot", "confirm you’re not a bot", "ip is likely being blocked") -> ErrorKind.BOT
            has("login required", "empty media response") -> ErrorKind.LOGIN
            has("ip address is blocked", "rate-limit", "rate limit", "http error 429", "too many requests") -> ErrorKind.RATE
            has("unsupported url", "is not a valid url") -> ErrorKind.UNSUPPORTED
            has("private video", "log in", "login", "logged-in", "sign in", "cookies", "this video is private",
                "account is private", "registered users") -> ErrorKind.LOGIN
            has("no address associated", "name or service not known", "failed to resolve", "unable to resolve host",
                "network is unreachable", "timed out", "connection reset", "connection refused", "connection aborted",
                "remote end closed", "temporary failure in name resolution", "incompleteread", "bytes read",
                "software caused connection abort", "no route to host", "handshake") -> ErrorKind.NETWORK
            has("video unavailable", "has been removed", "is not available in your", "no longer available",
                "this video is not available", "http error 404", "http error 410", "does not exist") -> ErrorKind.GONE
            else -> ErrorKind.OTHER
        }
    }

    private fun failure(ctx: Context, url: String, e: Throwable?): GrabException {
        if (e is GrabException) return e
        val raw = e?.message ?: ""
        val line = raw.lines().lastOrNull { "ERROR" in it } ?: raw.lines().lastOrNull { it.isNotBlank() } ?: "$e"
        val kind = kindOf(raw)
        val site = siteOf(url)
        val logged = site in Cookies.loggedInSites(ctx)
        val canLogIn = Cookies.sites.any { it.first == site }
        val msg = when (kind) {
            ErrorKind.NETWORK -> if (isOnline(ctx)) "$site مش بيرد أو النت ضعيف. جرّب تاني كمان شوية." else "مفيش إنترنت دلوقتي."
            ErrorKind.LOGIN -> when {
                logged -> "حسابك على $site مش شايف المحتوى ده (خاص أو اتمسح)، أو تسجيل دخولك خلص. سجّل دخول تاني وجرّب."
                canLogIn -> "$site مش بيعرض المحتوى ده غير بتسجيل دخول. سجّل مرة واحدة وهيكمّل لوحده."
                else -> "$site مش بيعرض المحتوى ده غير للي مسجّل دخول."
            }
            ErrorKind.BOT -> "يوتيوب طالب يتأكد إنك مش روبوت. بدّل بين الواي فاي والداتا وجرّب تاني، أو سجّل دخول."
            ErrorKind.RATE -> "$site موقّف الطلبات من النت بتاعك مؤقتًا. استنى شوية، أو بدّل بين الواي فاي والداتا."
            ErrorKind.GONE -> "المحتوى ده اتمسح أو مش متاح في بلدك."
            ErrorKind.UNSUPPORTED -> "اللينك ده مش لفيديو أو صورة أعرف أحمّلها."
            ErrorKind.SPACE -> "مفيش مساحة كفاية على الموبايل."
            ErrorKind.EMPTY -> "البوست ده كلام بس، مفيهوش صور ولا فيديو."
            ErrorKind.UNKNOWN -> "نوع البوست ده لسه مش مدعوم. دوس \"انسخ تفاصيل المشكلة\" وابعتها عشان يتضاف."
            ErrorKind.OTHER -> "معرفتش أجيب المحتوى ده من $site، مع إني جرّبت كل الطرق وآخر إصدار من المحرك."
        }
        val detail = "Aswany Downloader ${BuildConfig.VERSION_NAME} · engine ${version(ctx)}\n$url\n${line.take(700)}" +
            raw.lines().firstOrNull { "The info failed to download" in it }?.let { "\n" + it.take(400) }.orEmpty()
        return GrabException(msg, detail, kind, site.takeIf { canLogIn && (kind == ErrorKind.LOGIN || kind == ErrorKind.BOT) })
    }

    // ---------------------------------------------------------------- download

    private const val PROGRESS = "download:GRAB|%(progress.status)s|%(progress.downloaded_bytes)s|" +
        "%(progress.total_bytes)s|%(progress.total_bytes_estimate)s|%(progress.speed)s|%(progress.eta)s|%(info.vcodec)s|%(info.acodec)s"

    /**
     * Downloads [job] into [dir]: starts from the saved analysis, and if that fails tries the other ways
     * of reaching the site, then a newer engine. Waits for the network if it drops.
     */
    suspend fun download(ctx: Context, job: Job, dir: File, isCanceled: () -> Boolean = { false }, onTick: (Tick) -> Unit) =
        withContext(Dispatchers.IO) {
            awaitReady()
            val list = strategies(ctx, job.url)
            var strategy = job.strategy.coerceIn(0, list.size - 1)
            var info: File? = job.infoPath?.let { File(it) }
                ?.takeIf { it.exists() && System.currentTimeMillis() - it.lastModified() < INFO_MAX_AGE }
            var drops = 0
            var tried = 0
            var updated = false
            while (true) {
                val e = runCatching {
                    // A post can mix photos with videos, and only a fresh analysis tells them apart
                    if (info == null && siteOf(job.url) in PHOTO_SITES) {
                        info = File(analyzeOnce(ctx, job.url, list[strategy], strategy).infoPath ?: error("ERROR: no media found"))
                    }
                    downloadOnce(ctx, job, dir, list[strategy], info, onTick)
                }.exceptionOrNull() ?: break
                if (e is CancellationException) throw e
                if (e is YoutubeDL.CanceledException || isCanceled()) throw YoutubeDL.CanceledException()
                if (isBroken(e)) {
                    onTick(Tick(-1f, stage = "بيصلّح المحرك…"))
                    if (repair(ctx)) continue
                }
                when (kindOf(e.message)) {
                    ErrorKind.SPACE, ErrorKind.UNSUPPORTED, ErrorKind.EMPTY, ErrorKind.UNKNOWN -> throw failure(ctx, job.url, e)
                    ErrorKind.NETWORK -> if (drops++ < 5) {
                        // Partial files stay in place, so it continues from where it stopped
                        onTick(Tick(-1f, stage = "النت قطع، مستني يرجع…"))
                        var waited = 0
                        while (!isOnline(ctx) && waited < 300 && !isCanceled()) { delay(1000); waited++ }
                        delay(1500L * drops)
                        continue
                    }
                    else -> Unit
                }
                info = null
                tried++
                dir.listFiles()?.forEach { it.delete() }
                if (tried < list.size) {
                    onTick(Tick(-1f, stage = "بيجرّب طريقة تانية…"))
                    strategy = (strategy + 1) % list.size
                } else if (!updated && !isSettled(e)) {
                    updated = true
                    onTick(Tick(-1f, stage = "بيحدّث المحرك ويجرّب تاني…"))
                    val fresh = updateAfterFailure(ctx)
                    // Only one strategy and no newer engine: a clean second try still fixes expired links
                    if (!fresh && list.size > 1) throw failure(ctx, job.url, e)
                    strategy = 0
                } else throw failure(ctx, job.url, e)
            }
        }

    private suspend fun downloadOnce(ctx: Context, job: Job, dir: File, s: Strategy, info: File?, onTick: (Tick) -> Unit) {
        val prefs = Prefs(ctx)
        // With --load-info-json yt-dlp skips asking the site again, and re-asks by itself if the links expired
        val req = if (info != null) YoutubeDLRequest(emptyList()).addOption("--load-info-json", info.absolutePath)
        else YoutubeDLRequest(job.url)
        // Without this yt-dlp throws away the items of the post, and asks the site for them again
        if (info?.name?.endsWith(ITEMS) == true) req.addOption("--no-clean-info-json")
        req.addOption("--no-playlist")
            .addOption("--no-mtime")
            .addOption("--newline")
            .addOption("--progress-template", PROGRESS)
            .addOption("--windows-filenames")
            .addOption("--retries", "8")
            .addOption("--fragment-retries", "8")
            .addOption("--concurrent-fragments", "8")
            .addOption("-o", File(dir, "%(title).70B [%(id)s].%(ext)s").absolutePath)
        val ck = req.common(ctx, s, siteOf(job.url), job.id)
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
            }
            Kind.AUDIO -> {
                // M4A as the site stores it needs no conversion: faster and no quality loss
                req.addOption("-f", if (job.audioFormat == "m4a") "ba[ext=m4a]/ba[acodec^=mp4a]/ba/b" else "ba/b")
                req.addOption("-x")
                req.addOption("--audio-format", job.audioFormat)
                req.addOption("--audio-quality", "0")
                req.addOption("--embed-metadata")
            }
            Kind.IMAGE -> error("images are downloaded directly")
        }
        var percent = -1f
        try {
            run(req, job.id) { _, _, line ->
                val t = parseTick(line, job.kind, percent) ?: return@run
                percent = t.percent
                onTick(t)
            }
        } finally {
            ck?.delete()
        }
    }

    private fun parseTick(line: String, kind: Kind, last: Float): Tick? {
        if (line.startsWith("GRAB|")) {
            val p = line.trim().split('|')
            if (p.size < 9) return null
            val done = p[2].toDoubleOrNull() ?: return null
            val total = p[3].toDoubleOrNull() ?: p[4].toDoubleOrNull()
            val part = if (total != null && total > 0) (done * 100 / total).toFloat().coerceIn(0f, 100f) else -1f
            // Video and audio often come as two files: the picture is most of the work
            val overall = when {
                part < 0 -> last
                kind == Kind.VIDEO && p[8] == "none" -> part * 0.9f
                kind == Kind.VIDEO && p[7] == "none" -> 90f + part * 0.07f
                else -> part * 0.97f
            }
            return Tick(overall, p[6].toDoubleOrNull()?.toLong() ?: 0, p[5].toDoubleOrNull()?.toLong() ?: 0)
        }
        val stage = when {
            line.startsWith("[Merger]") -> "بيركّب الصوت على الصورة…"
            line.startsWith("[ExtractAudio]") -> "بيجهّز ملف الصوت…"
            line.startsWith("[VideoRemuxer]") || line.startsWith("[VideoConvertor]") || line.startsWith("[Fixup") -> "بيجهّز الملف…"
            else -> return null
        }
        return Tick(98f, stage = stage)
    }

    /** Direct HTTP download for images. */
    fun downloadImages(job: Job, dir: File, onTick: (Tick) -> Unit) {
        val base = job.title.replace(Regex("""[\\/:*?"<>|\n\r]"""), " ").trim().take(60).ifBlank { "image" }
        job.images.forEachIndexed { i, img ->
            val name = if (job.images.size > 1) "$base ${i + 1}" else base
            val copies = listOf(img) + img.others.map { img.copy(url = it) }
            var copy = 0
            var tries = 0
            while (true) {
                try {
                    saveImage(copies[copy], dir, name)
                    break
                } catch (e: java.io.IOException) {
                    // The site refuses this copy: the next one is smaller, or of another type
                    if ("HTTP Error 4" in e.message.orEmpty() && copy < copies.size - 1) { copy++; continue }
                    if (++tries >= 3) throw e
                    Thread.sleep(1000L * tries)
                }
            }
            onTick(Tick((i + 1) * 100f / job.images.size))
        }
    }

    private fun saveImage(img: ImageItem, dir: File, name: String) {
        val c = URL(img.url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 15000; c.readTimeout = 30000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/143 Mobile Safari/537.36")
        img.headers.forEach { (k, v) -> if (!k.equals("Accept-Encoding", true)) c.setRequestProperty(k, v) }
        if (c.responseCode != 200) throw java.io.IOException("HTTP Error ${c.responseCode}")
        val type = c.contentType ?: ""
        val ext = when {
            "png" in type -> "png"; "webp" in type -> "webp"; "gif" in type -> "gif"
            "jpeg" in type || "jpg" in type -> "jpg"
            img.ext.isNotBlank() && img.ext.length <= 4 -> img.ext
            else -> "jpg"
        }
        c.inputStream.use { input -> File(dir, "$name.$ext").outputStream().use { input.copyTo(it) } }
    }

    /** Error text for anything that goes wrong outside yt-dlp (saving, images…). */
    fun explain(ctx: Context, url: String, e: Throwable): GrabException = failure(ctx, url, e)
}
