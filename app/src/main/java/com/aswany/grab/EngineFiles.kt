package com.aswany.grab

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.locks.ReentrantReadWriteLock
import java.util.zip.ZipInputStream

/**
 * Owns the yt-dlp copy on disk.
 *
 * yt-dlp ships as one zip of .py files, which Python has to re-compile on every single run. We keep it
 * unpacked instead, so the compiled files are cached and each run starts several times faster.
 * [lock]: every run holds the read lock; replacing the engine needs the write lock. Without it, an update
 * that lands in the middle of a download breaks that download.
 */
object EngineFiles {
    val lock = ReentrantReadWriteLock()

    private fun root(ctx: Context) = File(ctx.noBackupFilesDir, "youtubedl-android/yt-dlp")
    private fun current(ctx: Context) = File(root(ctx), "yt-dlp")

    /** Null when there's no engine, or when a part it can't start without is gone. */
    fun version(ctx: Context): String? = current(ctx)
        .takeIf { dir -> listOf("__main__.py", "yt_dlp/__init__.py", "yt_dlp/YoutubeDL.py").all { File(dir, it).exists() } }
        ?.let { versionOf(it) }

    fun isWarm(ctx: Context) = File(current(ctx), "yt_dlp/__pycache__").exists()

    private fun versionOf(dir: File): String? = runCatching {
        Regex("""__version__\s*=\s*['"]([^'"]+)['"]""")
            .find(File(dir, "yt_dlp/version.py").readText())?.groupValues?.get(1)
    }.getOrNull()

    fun newer(a: String, b: String?): Boolean {
        if (b == null) return true
        val x = a.split('.').map { it.toLongOrNull() ?: 0 }
        val y = b.split('.').map { it.toLongOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }; val q = y.getOrElse(i) { 0 }
            if (p != q) return p > q
        }
        return false
    }

    /** Called before the library starts: installs the engine that came with the APK if it's newer. */
    fun ensureInstalled(ctx: Context) {
        root(ctx).mkdirs()
        root(ctx).listFiles()?.filter { it.name.startsWith("new-") || it.name.startsWith("old-") }
            ?.forEach { it.deleteRecursively() }
        val bundled = runCatching { ctx.assets.open("engine/version.txt").bufferedReader().readText().trim() }
            .getOrNull() ?: return // no bundled engine: the library falls back to its own copy
        if (newer(bundled, version(ctx))) installBundled(ctx)
    }

    /** Puts the engine that came with the app in place of the current one. */
    fun installBundled(ctx: Context) {
        val dir = unpack(ctx, ctx.assets.open("engine/yt-dlp").use { it.readBytes() })
        swap(ctx, dir)?.deleteRecursively()
    }

    /**
     * Our add-on for yt-dlp, which finds the photos of posts: the folder to give as --plugin-dirs. It's rewritten
     * when an app update brings a newer copy; engine updates don't touch it.
     */
    fun addOn(ctx: Context): File? = runCatching {
        val dir = File(ctx.noBackupFilesDir, "youtubedl-android/addon")
        val file = File(dir, "aswany/yt_dlp_plugins/extractor/aswany.py")
        val ours = ctx.assets.open("addon/aswany.py").use { it.readBytes() }
        if (!file.exists() || !file.readBytes().contentEquals(ours)) {
            file.parentFile?.mkdirs()
            val tmp = File(dir, "new").apply { writeBytes(ours) }
            if (!tmp.renameTo(file)) error("couldn't write the add-on")
        }
        dir
    }.getOrNull()

    fun unpack(ctx: Context, bytes: ByteArray): File {
        // The file is "#!/usr/bin/env python3\n" followed by a normal zip
        var start = 0
        while (start < minOf(bytes.size - 4, 4096) && !(bytes[start] == 'P'.code.toByte() &&
                bytes[start + 1] == 'K'.code.toByte() && bytes[start + 2].toInt() == 3 && bytes[start + 3].toInt() == 4)
        ) start++
        val dir = File(root(ctx), "new-${System.currentTimeMillis()}").apply { mkdirs() }
        val base = dir.canonicalPath + File.separator
        val written = ArrayList<File>()
        ZipInputStream(ByteArrayInputStream(bytes, start, bytes.size - start)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val f = File(dir, e.name)
                if (!f.canonicalPath.startsWith(base)) error("bad engine file")
                if (e.isDirectory) f.mkdirs()
                else { f.parentFile?.mkdirs(); f.outputStream().use { zip.copyTo(it) }; written += f }
            }
        }
        if (!File(dir, "__main__.py").exists() || versionOf(dir) == null || !written.all { it.exists() }) {
            dir.deleteRecursively()
            error("engine file is incomplete")
        }
        return dir
    }

    /** Puts [dir] in place and returns the previous engine (to roll back or delete). */
    fun swap(ctx: Context, dir: File): File? {
        val cur = current(ctx)
        val old = File(root(ctx), "old-${System.currentTimeMillis()}")
        val had = cur.exists() && cur.renameTo(old)
        if (!dir.renameTo(cur)) {
            if (had) old.renameTo(cur)
            error("couldn't replace the engine")
        }
        return if (had) old else null
    }

    private fun repo(nightly: Boolean) = if (nightly) "yt-dlp/yt-dlp-nightly-builds" else "yt-dlp/yt-dlp"

    /** Latest version, read from the release redirect: GitHub's API allows few calls per shared mobile IP. */
    fun latestVersion(nightly: Boolean): String? =
        latestTag(repo(nightly))

    fun latestTag(repo: String): String? {
        val c = URL("https://github.com/$repo/releases/latest").openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 10000; c.readTimeout = 10000
        return try {
            c.responseCode
            c.getHeaderField("Location")?.substringAfter("/tag/", "")?.ifBlank { null }
        } finally { c.disconnect() }
    }

    fun downloadLatest(nightly: Boolean): ByteArray {
        val c = URL("https://github.com/${repo(nightly)}/releases/latest/download/yt-dlp").openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000
        if (c.responseCode != 200) error("HTTP ${c.responseCode}")
        return c.inputStream.use { it.readBytes() }
    }
}
