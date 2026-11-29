package com.aswany.grab

import android.app.Application
import android.content.Context
import android.os.Build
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
        DownloadService.createChannels(this)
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
        val c = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 15000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        if (c.responseCode != 200) return@withContext null
        val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        Prefs(ctx).lastAppUpdateCheck = System.currentTimeMillis()
        val tag = json.optString("tag_name")
        if (!newer(tag, BuildConfig.VERSION_NAME)) return@withContext null
        val assets = json.optJSONArray("assets") ?: return@withContext null
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
        var url: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.optString("name")
            if (name.endsWith(".apk") && name.contains(abi)) url = a.optString("browser_download_url")
        }
        Update(tag.trimStart('v'), url ?: RELEASES_PAGE, json.optString("body"))
    }
}
