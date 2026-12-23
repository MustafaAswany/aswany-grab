package com.aswany.grab

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Runs the real engine against real sites and logs timings (tag GRABTEST). */
@RunWith(AndroidJUnit4::class)
class EngineTest {
    private val urls = listOf(
        "https://www.youtube.com/watch?v=jNQXAC9IVRw",
        "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
        "https://www.instagram.com/reel/Chunk8-jurw/",
        "https://www.facebook.com/reel/1195289147628387",
        "https://www.pinterest.com/pin/664281013778109217/",
        "https://www.tiktok.com/@leenabhushan/video/6748451240264420610",
        "https://x.com/captainamerica/status/719944021058060289",
        "https://www.dailymotion.com/video/x5kesuj",
    )

    private fun log(s: String) = s.chunked(900).forEach { Log.i("GRABTEST", it) }

    @Test
    fun sites() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val t0 = System.currentTimeMillis()
        Engine.init(ctx)
        while (Prefs(ctx).lastEngineUpdate == 0L && System.currentTimeMillis() - t0 < 90_000) Thread.sleep(300)
        log("engine ready+updated in ${System.currentTimeMillis() - t0}ms version=${Engine.version(ctx)}")
        for (url in urls) {
            val a = System.currentTimeMillis()
            val info = runCatching { withTimeout(300_000) { Engine.analyze(ctx, url) } }
            val b = System.currentTimeMillis()
            val i = info.getOrNull()
            log("ANALYZE $url ${b - a}ms ok=${i != null} heights=${i?.heights} images=${i?.images?.size} title=${i?.title?.take(30)} err=${info.exceptionOrNull()?.message?.replace("\n", " ")?.take(300)}")
            if (i == null) continue
            val dir = File(ctx.cacheDir, "t${a}").apply { mkdirs() }
            val job = Job(id = "t$a", url = url, title = i.title, thumb = null, kind = if (i.hasVideo) Kind.VIDEO else Kind.IMAGE, height = 360, images = i.images)
            val c = System.currentTimeMillis()
            val d = runCatching { if (job.kind == Kind.IMAGE) Engine.downloadImages(job, dir) { _, _ -> } else Engine.download(ctx, job, dir) { _, _ -> } }
            log("DOWNLOAD $url ${System.currentTimeMillis() - c}ms files=${dir.listFiles()?.map { it.extension + ":" + it.length() / 1024 + "KB" }} err=${d.exceptionOrNull()?.message?.replace("\n", " ")?.take(400)}")
        }
        log("DONE")
    }
}
