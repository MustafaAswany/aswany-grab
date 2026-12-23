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
        log("engine ready+updated in ${System.currentTimeMillis() - t0}ms version=${Engine.version(ctx)}")
        for (url in urls) {
            val a = System.currentTimeMillis()
            val info = runCatching { withTimeout(300_000) { Engine.analyze(ctx, url) } }
            val b = System.currentTimeMillis()
            val i = info.getOrNull()
            log("ANALYZE $url ${b - a}ms ok=${i != null} heights=${i?.heights} images=${i?.images?.size} title=${i?.title?.take(30)} strategy=${i?.strategy} err=${info.exceptionOrNull()?.let { "$it | ${(it as? GrabException)?.detail}" }?.replace("\n", " ")?.take(700)}")
            if (i == null) continue
            val dir = File(ctx.cacheDir, "t${a}").apply { mkdirs() }
            val job = Job(id = "t$a", url = url, title = i.title, thumb = null, kind = if (i.hasVideo) Kind.VIDEO else Kind.IMAGE, height = 360, images = i.images, infoPath = i.infoPath, strategy = i.strategy)
            val c = System.currentTimeMillis()
            val d = runCatching { if (job.kind == Kind.IMAGE) Engine.downloadImages(job, dir) { } else Engine.download(ctx, job, dir) { t -> if (t.stage != null) log("  stage ${t.stage}") } }
            log("DOWNLOAD $url ${System.currentTimeMillis() - c}ms files=${dir.listFiles()?.map { it.extension + ":" + it.length() / 1024 + "KB" }} err=${d.exceptionOrNull()?.let { "$it | ${(it as? GrabException)?.detail}" }?.replace("\n", " ")?.take(700)}")
        }
        log("DONE sites")
    }

    /** Where the time goes on YouTube: every engine line with its time. */
    @Test
    fun youtubeTimeline() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        Engine.init(ctx)
        for (args in listOf("youtube:player_client=visionos;skip=translated_subs", "youtube:skip=translated_subs", "youtube:skip=translated_subs")) {
            val t = System.currentTimeMillis()
            val req = com.yausername.youtubedl_android.YoutubeDLRequest("https://www.youtube.com/watch?v=aqz-KE-bpKQ")
                .addOption("-v").addOption("--simulate").addOption("--extractor-args", args)
                .addOption("--cache-dir", File(ctx.filesDir, "engine-cache").absolutePath).addOption("--extractor-retries", "1")
            runCatching {
                com.yausername.youtubedl_android.YoutubeDL.getInstance().execute(req, "tl$t", true) { _, _, l -> if (l.isNotBlank()) log("TL ${System.currentTimeMillis() - t} ${l.take(260)}") }
            }
            log("TL ${System.currentTimeMillis() - t} END $args")
        }
    }

    private fun waitFor(id: String, ms: Long, ok: (Job?) -> Boolean): Job? {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end && !ok(Downloads.get(id))) Thread.sleep(200)
        return Downloads.get(id)
    }

    /** The whole path the user takes: queue, service, saving to the gallery. Five at once, two run together. */
    @Test
    fun queue() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        Engine.init(ctx)
        val jobs = listOf(
            quickJob(ctx, "https://www.dailymotion.com/video/x5kesuj", Kind.AUDIO).copy(audioFormat = "mp3"),
            quickJob(ctx, "https://www.dailymotion.com/video/x5kesuj", Kind.AUDIO).copy(audioFormat = "m4a"),
            quickJob(ctx, "https://www.dailymotion.com/video/x5kesuj", Kind.VIDEO).copy(height = 240),
            quickJob(ctx, "https://www.pinterest.com/pin/664281013778109217/", Kind.VIDEO),
            quickJob(ctx, "https://example.com/", Kind.VIDEO),
        )
        val a = System.currentTimeMillis()
        jobs.forEach { Downloads.enqueue(ctx, it) }
        for (j in jobs) {
            val r = waitFor(j.id, 240_000) { it?.status in setOf(Status.DONE, Status.FAILED, Status.CANCELED) }
            log("QUEUE ${j.kind} ${j.url} -> ${r?.status} ${r?.kind} '${r?.title?.take(30)}' ${r?.savedUris} t=${System.currentTimeMillis() - a}ms ${r?.error} | ${r?.detail?.replace("\n", " ")}")
        }
        val c = quickJob(ctx, "https://www.dailymotion.com/video/x5kesuj", Kind.VIDEO)
        Downloads.enqueue(ctx, c)
        waitFor(c.id, 60_000) { (it?.progress ?: 0f) > 1f }
        Downloads.cancel(ctx, c.id)
        Thread.sleep(2500)
        val left = Runtime.getRuntime().exec(arrayOf("sh", "-c", "ps -A -o ARGS | grep -c '[l]ibpython'")).inputStream.bufferedReader().readText().trim()
        log("CANCEL -> ${Downloads.get(c.id)?.status} enginesLeft=$left active=${Downloads.activeCount()}")
        val u = runCatching { Engine.update(ctx, nightly = true) }
        log("UPDATE nightly -> ${u.getOrNull()} ${u.exceptionOrNull()} version=${Engine.version(ctx)}")
        val again = runCatching { Engine.analyze(ctx, "https://www.dailymotion.com/video/x5kesuj") }
        log("AFTER UPDATE ok=${again.isSuccess} ${again.exceptionOrNull()?.message}")
        log("DONE queue")
    }
}
