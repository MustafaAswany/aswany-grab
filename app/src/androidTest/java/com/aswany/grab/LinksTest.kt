package com.aswany.grab

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Every kind of link people share, one after the other: what the app finds behind it, and whether the files arrive. */
@RunWith(AndroidJUnit4::class)
class LinksTest {
    private fun log(s: String) = s.chunked(900).forEach { Log.i("GRABTEST", it) }

    private val links = listOf(
        "fb share (user)" to "https://www.facebook.com/share/1EaycZr1yC/",
        "fb reel" to "https://www.facebook.com/reel/1195289147628387",
        "fb watch" to "https://www.facebook.com/watch/?v=1165557851291824",
        "fb video post" to "https://www.facebook.com/attn/posts/pfbid0j1Czf2gGDVqeQ8KiMLFm3pWN8GxsQmeRrVhimWDzMuKQoR8r4b1knNsejELmUgyhl",
        "fb group video" to "https://www.facebook.com/groups/1645456212344334/posts/3737828833107051/",
        "fb photo" to "https://www.facebook.com/photo/?fbid=10165113568399554&set=t.100064860875397&type=3",
        "fb photo.php" to "https://www.facebook.com/photo.php?fbid=1156625586261770",
        "fb photos/ path" to "https://www.facebook.com/Facebook/photos/a.10152716010956729/10152716011076729",
        "fb post 3 photos" to "https://www.facebook.com/joho.press.jp/posts/pfbid02mfFRpVkErLQxQ8cpD2f1hwXEVsFzK8kfNBKdK2Jndnx6AkmMQZuXhovwDgwvoDNil",
        "fb permalink photos" to "https://www.facebook.com/permalink.php?story_fbid=pfbid02P6zhg3UN71iAM1kiprstNfZuArXc83n5n1X842kPbsyQU6BdAUacgNsHw3LkmKasl&id=61558212601742",
        "fb album" to "https://www.facebook.com/media/set/?set=a.10152716010956729&type=3",
        "ig reel" to "https://www.instagram.com/reel/Chunk8-jurw/",
        "ig photos" to "https://www.instagram.com/p/BqvsDleB3lV/",
        "ig photo" to "https://www.instagram.com/p/BtOvDOfhvRr/",
        "ig carousel video" to "https://www.instagram.com/p/BQ0eAlwhDrw/",
        "ig share p" to "https://www.instagram.com/share/p/BACiUUUYQV",
        "ig share reel" to "https://www.instagram.com/share/reel/BARSSL4rTu",
        "pin photo" to "https://www.pinterest.com/pin/858146903966145189/",
        "pin.it" to "https://pin.it/Hvt8hgT",
        "pin video" to "https://www.pinterest.com/pin/664281013778109217/",
        "x photo" to "https://x.com/supernaturepics/status/604341487988576256",
        "x video" to "https://x.com/captainamerica/status/719944021058060289",
        "behance" to "https://www.behance.net/gallery/17386197/A-Short-Story",
        "reddit gallery" to "https://www.reddit.com/gallery/hrrh23",
        "soundcloud" to "https://soundcloud.com/ethmusic/lostin-powers-she-so-heavy",
        "direct photo" to "https://upload.wikimedia.org/wikipedia/commons/a/a9/Example.jpg",
    )

    @Test
    fun everyKind() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        Engine.init(ctx)
        log("engine ${Engine.version(ctx)} app ${BuildConfig.VERSION_NAME}")
        for ((name, url) in links) {
            val a = System.currentTimeMillis()
            val r = runCatching { withTimeout(150_000) { Engine.analyze(ctx, url) } }
            val i = r.getOrNull()
            val t = System.currentTimeMillis() - a
            if (i == null) {
                val e = r.exceptionOrNull()
                log("LINK FAIL [$name] ${t}ms ${e?.message?.take(90)} || ${(e as? GrabException)?.detail?.lines()?.drop(2)?.joinToString(" ")?.take(500)}")
                continue
            }
            val dir = File(ctx.cacheDir, "l$a").apply { mkdirs() }
            val job = Job(id = "l$a", url = url, title = i.title, thumb = null, height = 480, images = i.images,
                kind = if (i.hasVideo) Kind.VIDEO else if (i.images.isNotEmpty()) Kind.IMAGE else Kind.AUDIO, infoPath = i.infoPath, strategy = i.strategy)
            val d = runCatching { withTimeout(150_000) { if (job.kind == Kind.IMAGE) Engine.downloadImages(job, dir) { } else Engine.download(ctx, job, dir) { } } }
            val files = dir.listFiles().orEmpty().sortedBy { it.name }.map { f ->
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                if (job.kind == Kind.IMAGE) BitmapFactory.decodeFile(f.path, o)
                "${f.extension}:${f.length() / 1024}KB" + if (o.outWidth > 0) ":${o.outWidth}x${o.outHeight}" else ""
            }
            log("LINK ${if (d.isSuccess && files.isNotEmpty()) "OK  " else "BAD "} [$name] ${t}+${System.currentTimeMillis() - a - t}ms ${job.kind} heights=${i.heights} images=${i.images.size} title=${i.title.length}ch files=${files.take(6)} ${d.exceptionOrNull()?.let { "$it ${(it as? GrabException)?.detail?.lines()?.drop(2)?.joinToString(" ")}".take(400) } ?: ""}")
        }
        log("DONE links")
    }
}
