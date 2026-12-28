package com.aswany.grab

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Every kind of link in assets/links.txt, one after the other: what the app finds behind it, and whether the files arrive. */
@RunWith(AndroidJUnit4::class)
class LinksTest {
    private fun log(s: String) = s.chunked(900).forEach { Log.i("GRABTEST", it) }
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext.applicationContext

    private suspend fun files(info: MediaInfo, kind: Kind, name: String): String {
        val dir = File(ctx.cacheDir, name).apply { mkdirs() }
        val job = Job(id = name, url = info.url, title = info.title, thumb = null, height = 480, images = info.images, kind = kind,
            infoPath = info.infoPath, strategy = info.strategy)
        val a = System.currentTimeMillis()
        val r = runCatching { withTimeout(150_000) { if (kind == Kind.IMAGE) Engine.downloadImages(job, dir) { } else Engine.download(ctx, job, dir) { } } }
        val got = dir.listFiles().orEmpty().sortedBy { it.name }.map { f ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (kind == Kind.IMAGE) BitmapFactory.decodeFile(f.path, o)
            f.extension + ":" + f.length() / 1024 + "KB" + if (o.outWidth > 0) ":${o.outWidth}x${o.outHeight}" else ""
        }
        dir.deleteRecursively()
        return "$kind ${got.size} files in ${System.currentTimeMillis() - a}ms ${got.take(4)} " +
            (r.exceptionOrNull()?.let { "ERROR $it ${(it as? GrabException)?.detail?.lines()?.drop(2)?.joinToString(" ")}" } ?: "")
    }

    @Test
    fun everyKind() = runBlocking {
        Engine.init(ctx)
        log("engine ${Engine.version(ctx)} app ${BuildConfig.VERSION_NAME}")
        val links = inst.context.assets.open("links.txt").bufferedReader().readLines().filter { '\t' in it }
        for ((name, url) in links.map { it.split('\t') }) {
            val a = System.currentTimeMillis()
            val r = runCatching { withTimeout(150_000) { Engine.analyze(ctx, url) } }
            val t = System.currentTimeMillis() - a
            val i = r.getOrNull()
            if (i == null) {
                val e = r.exceptionOrNull() as? GrabException
                log("LINK FAIL [$name] ${t}ms ${e?.kind} login=${e?.login} \"${e?.message ?: r.exceptionOrNull()}\" ${e?.detail?.lines()?.drop(2)?.joinToString(" ")?.take(300)}")
                continue
            }
            log("LINK OK [$name] ${t}ms video=${i.hasVideo}${i.heights.take(1)} audio=${i.hasAudio} photos=${i.images.size} items=${i.itemCount}/${i.total} title=${i.title.length} user=${i.uploader?.length}")
            if (i.hasVideo) log("     " + files(i, Kind.VIDEO, "v$a"))
            else if (i.hasAudio) log("     " + files(i, Kind.AUDIO, "s$a"))
            if (i.images.isNotEmpty()) log("     " + files(i, Kind.IMAGE, "p$a"))
        }
        log("DONE links")
    }

    /** A download that lost its saved analysis (the app was closed for hours): a post that mixes photos with a video. */
    @Test
    fun mixedPostFromScratch() = runBlocking {
        Engine.init(ctx)
        val info = MediaInfo("https://x.com/carrotsprout_/status/1577924293023133696", "x", null, null, 0, "X", emptyList(), emptyMap(),
            hasVideo = true, hasAudio = true, images = emptyList(), itemCount = 2, thumbHeaders = emptyMap())
        log("SCRATCH " + files(info, Kind.VIDEO, "scratch"))
        // Pictures whose addresses stopped working are asked for again
        val job = Job(Downloads.newId(), "https://twitter.com/perrypumas/status/894001459754180609", "x", null, Kind.IMAGE,
            images = List(4) { ImageItem("https://pbs.twimg.com/media/gone$it.jpg", "jpg") })
        Downloads.enqueue(ctx, job)
        val end = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < end && Downloads.get(job.id)?.status in setOf(Status.QUEUED, Status.RUNNING)) Thread.sleep(300)
        log("RENEWED ${Downloads.get(job.id)?.status} ${Downloads.get(job.id)?.savedUris?.size} ${Downloads.get(job.id)?.detail}")
    }

    /** The worst case: a file of the engine is lost, and everything fails until it's back. */
    @Test
    fun repairsItself() = runBlocking {
        List(3) { async(Dispatchers.IO) { Engine.init(ctx) } }.awaitAll()
        val main = File(ctx.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp/yt_dlp/__init__.py")
        log("REPAIR start=${main.exists()} ${EngineFiles.version(ctx)}")
        assertTrue(main.delete())
        assertEquals(null, EngineFiles.version(ctx))
        val stages = ArrayList<String>()
        val r = runCatching { Engine.analyze(ctx, "https://www.pinterest.com/pin/664281013778109217/") { stages += it } }
        log("REPAIR ok=${r.isSuccess} ${r.exceptionOrNull()?.let { (it as? GrabException)?.detail }} stages=$stages back=${main.exists()} ${EngineFiles.version(ctx)}")
        assertTrue(main.exists() && r.isSuccess)
    }

    @Test
    fun reasons() {
        assertEquals(ErrorKind.LOGIN, Engine.kindOf("ERROR: [facebook+aswany] 1: aswany:login the post is private, or it was removed"))
        assertEquals(ErrorKind.EMPTY, Engine.kindOf("WARNING: login\nERROR: [facebook+aswany] 1: aswany:empty this post has no photos or videos"))
        assertEquals(ErrorKind.UNKNOWN, Engine.kindOf("ERROR: [facebook+aswany] 1: aswany:unknown kind of post: X"))
        assertEquals(ErrorKind.GONE, Engine.kindOf("ERROR: [pinterest:short] a: aswany:gone this pin no longer exists"))
        assertEquals(ErrorKind.NETWORK, Engine.kindOf("ERROR: Unable to download webpage: The read operation timed out"))
        assertEquals("Reddit", Engine.siteOf("https://www.reddit.com/r/aww/s/abc"))
        assertEquals("Facebook", Engine.siteOf("https://fb.watch/abc/"))
    }
}
