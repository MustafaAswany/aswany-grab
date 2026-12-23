package com.aswany.grab

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        Notices.createChannels(this)
        Downloads.load(this)
        scope.launch {
            Engine.init(this@App)
            Engine.autoUpdateIfDue(this@App)
        }
    }
}

/** Checks this app's GitHub Releases for a newer APK. */
object AppUpdater {
    const val REPO = "MustafaAswany/aswany-grab"
    const val RELEASES_PAGE = "https://github.com/$REPO/releases/latest"

    data class Update(val version: String, val apkUrl: String, val notes: String)

    private fun newer(remote: String, local: String): Boolean {
        val r = remote.trimStart('v').split('.').map { it.toIntOrNull() ?: 0 }
        val l = local.trimStart('v').split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }; val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    suspend fun check(ctx: Context): Update? = withContext(Dispatchers.IO) {
        // The redirect tells the version without GitHub's API, whose limit is shared by everyone on the same mobile network
        val tag = EngineFiles.latestTag(REPO) ?: return@withContext null
        Prefs(ctx).lastAppUpdateCheck = System.currentTimeMillis()
        if (!newer(tag, BuildConfig.VERSION_NAME)) return@withContext null
        val version = tag.trimStart('v')
        val abi = Build.SUPPORTED_ABIS.firstOrNull { it in setOf("arm64-v8a", "armeabi-v7a", "x86_64") } ?: "arm64-v8a"
        var url = "https://github.com/$REPO/releases/download/$tag/AswanyDownloader-$version-$abi.apk"
        var notes = ""
        runCatching {
            val c = URL("https://api.github.com/repos/$REPO/releases/tags/$tag").openConnection() as HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 10000
            val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            notes = json.optString("body")
            val assets = json.getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val name = a.optString("name")
                if (name.endsWith(".apk") && name.contains(abi)) url = a.getString("browser_download_url")
            }
        }
        Update(version, url, notes)
    }

    /** Downloads the update APK inside the app, reporting 0..1 progress. */
    suspend fun download(ctx: Context, u: Update, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val file = File(dir, "AswanyDownloader-${u.version}.apk")
        val c = URL(u.apkUrl).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 20000; c.readTimeout = 30000
        if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
        val total = c.contentLengthLong
        var done = 0L
        var last = 0L
        c.inputStream.use { input ->
            file.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    val now = System.currentTimeMillis()
                    if (total > 0 && now - last > 150) { last = now; onProgress(done.toFloat() / total) }
                }
            }
        }
        onProgress(1f)
        file
    }

    fun canInstall(ctx: Context) = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /** Android 8+: the user must allow this app to install updates (one time). */
    fun openInstallPermission(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    fun install(ctx: Context, file: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
