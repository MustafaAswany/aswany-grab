package com.aswany.grab

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.WebSettings
import androidx.core.content.FileProvider
import java.io.File

/** Exports WebView login cookies to a Netscape cookies.txt that yt-dlp reads. */
object Cookies {
    val sites = listOf(
        "Instagram" to "https://www.instagram.com/accounts/login/",
        "Facebook" to "https://www.facebook.com/login/",
        "YouTube" to "https://accounts.google.com/ServiceLogin?service=youtube&continue=https://m.youtube.com/",
        "Pinterest" to "https://www.pinterest.com/login/",
        "TikTok" to "https://www.tiktok.com/login",
        "X" to "https://x.com/login",
        "Reddit" to "https://www.reddit.com/login/",
    )
    private val domains = listOf(
        "instagram.com", "facebook.com", "youtube.com", "google.com",
        "pinterest.com", "tiktok.com", "x.com", "twitter.com", "reddit.com",
    )

    /** The cookie that only exists after logging in, for each site. */
    private val sessions = mapOf(
        "Instagram" to """(sessionid)=(.+)""", "Facebook" to """(c_user)=(.+)""",
        "YouTube" to """(SID|__Secure-3PSID)=(.+)""", "Pinterest" to """(_auth)=(1.*)""",
        "TikTok" to """(sessionid)=(.+)""", "X" to """(auth_token)=(.+)""", "Reddit" to """(reddit_session)=(.+)""",
    )

    /**
     * The browser name used with Facebook. A login that suddenly shows up in another browser looks stolen to it, and
     * the engine reads the computer version of the site: so the login page is opened as a computer too, and the engine
     * keeps the same name from then on.
     */
    fun facebookAgent(ctx: Context): String {
        val prefs = ctx.getSharedPreferences("grab", Context.MODE_PRIVATE)
        prefs.getString("facebookAgent", null)?.let { return it }
        val version = runCatching { Regex("""Chrome/(\d+)""").find(WebSettings.getDefaultUserAgent(ctx))?.groupValues?.get(1) }.getOrNull() ?: "155"
        val agent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$version.0.0.0 Safari/537.36"
        prefs.edit().putString("facebookAgent", agent).apply()
        return agent
    }

    /** The current login to [site] inside the app's browser, or null. A different value means a new login. */
    fun session(site: String): String? {
        val name = Regex(sessions[site] ?: return null)
        val raw = CookieManager.getInstance().getCookie("https://www.${siteDomains[site]!!.first()}") ?: return null
        return raw.split(";").firstNotNullOfOrNull { name.matchEntire(it.trim())?.groupValues?.get(2) }
    }

    fun file(ctx: Context) = File(ctx.filesDir, "cookies.txt")

    private val siteDomains = mapOf(
        "Instagram" to listOf("instagram.com"), "Facebook" to listOf("facebook.com"),
        "YouTube" to listOf("youtube.com", "google.com"), "Pinterest" to listOf("pinterest.com"),
        "TikTok" to listOf("tiktok.com"), "X" to listOf("x.com", "twitter.com"), "Reddit" to listOf("reddit.com"),
    )

    /**
     * A private copy with only this site's cookies. yt-dlp rewrites the file when it exits, so two downloads
     * sharing one file could corrupt the login. Null when the user isn't logged in to [site].
     */
    fun copyFor(ctx: Context, site: String, id: String): File? {
        val domains = siteDomains[site] ?: return null
        if (site !in loggedInSites(ctx)) return null
        val lines = file(ctx).readLines().filter { l -> domains.any { l.startsWith(".$it\t") } }
        return File(ctx.cacheDir, "ck-$id.txt").apply {
            writeText("# Netscape HTTP Cookie File\n" + lines.joinToString("\n") + "\n")
        }
    }

    fun export(ctx: Context): Int {
        val cm = CookieManager.getInstance()
        cm.flush()
        val expiry = System.currentTimeMillis() / 1000 + 365L * 24 * 3600
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        var count = 0
        for (d in domains) {
            val raw = cm.getCookie("https://www.$d") ?: cm.getCookie("https://$d") ?: continue
            raw.split(";").forEach { part ->
                val kv = part.trim()
                val eq = kv.indexOf('=')
                if (eq <= 0) return@forEach
                val name = kv.substring(0, eq)
                val value = kv.substring(eq + 1)
                sb.append(".$d\tTRUE\t/\tTRUE\t$expiry\t$name\t$value\n")
                count++
            }
        }
        file(ctx).writeText(sb.toString())
        return count
    }

    fun loggedInSites(ctx: Context): Set<String> {
        val f = file(ctx)
        if (!f.exists()) return emptySet()
        val lines = f.readLines()
        return sessions.keys.filterTo(HashSet()) { site ->
            val name = Regex(sessions.getValue(site))
            lines.any { l -> l.startsWith(".${siteDomains.getValue(site).first()}\t") && name.matches(l.split('\t').takeLast(2).joinToString("=")) }
        }
    }

    fun clear(ctx: Context) {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        file(ctx).delete()
    }
}

/** Moves finished files into the phone's gallery / music folders. */
object Saver {
    const val FOLDER = "Aswany Downloader"

    fun mimeOf(f: File): String {
        val ext = f.extension.lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: when (ext) {
            "m4a" -> "audio/mp4"; "opus" -> "audio/ogg"; "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"; "webp" -> "image/webp"; else -> "application/octet-stream"
        }
    }

    fun save(ctx: Context, file: File): Uri {
        val mime = mimeOf(file)
        val (dirType, collection) = when {
            mime.startsWith("video") -> Environment.DIRECTORY_MOVIES to
                if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else null
            mime.startsWith("audio") -> Environment.DIRECTORY_MUSIC to
                if (Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else null
            mime.startsWith("image") -> Environment.DIRECTORY_PICTURES to
                if (Build.VERSION.SDK_INT >= 29) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else null
            else -> Environment.DIRECTORY_DOWNLOADS to
                if (Build.VERSION.SDK_INT >= 29) MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else null
        }

        if (Build.VERSION.SDK_INT >= 29 && collection != null) {
            val resolver = ctx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$dirType/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: error("تعذّر حفظ الملف")
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            file.delete()
            return uri
        }

        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(dirType), FOLDER).apply { mkdirs() }
        var target = File(dir, file.name)
        var n = 1
        while (target.exists()) target = File(dir, "${file.nameWithoutExtension} ($n).${file.extension}").also { n++ }
        file.copyTo(target)
        file.delete()
        MediaScannerConnection.scanFile(ctx, arrayOf(target.absolutePath), arrayOf(mime), null)
        return FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", target)
    }

    fun mimeOf(ctx: Context, uri: Uri): String = ctx.contentResolver.getType(uri) ?: "*/*"
}
