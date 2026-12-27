package com.aswany.grab

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aswany.grab.editor.Exporter
import com.aswany.grab.editor.Look
import com.aswany.grab.editor.Media
import com.aswany.grab.editor.Overlay
import com.aswany.grab.editor.Project
import com.aswany.grab.editor.Projects
import com.aswany.grab.editor.TextLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Builds a project that uses every tool, exports it for real and looks at the frames that came out. */
@RunWith(AndroidJUnit4::class)
class EditorTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext.applicationContext
    private fun log(s: String) { Log.i("GRABTEST", s) }

    private fun asset(name: String): Uri {
        val f = File(ctx.filesDir, "test-$name")
        inst.context.assets.open(name).use { i -> f.outputStream().use { i.copyTo(it) } }
        return Uri.fromFile(f)
    }

    private fun sample(id: String): Project {
        val a = Media.clip(ctx, id, asset("a.mp4"))
        val photo = Media.clip(ctx, id, asset("photo.jpg"))
        val b = Media.clip(ctx, id, asset("b.mp4"))
        val pic = Media.picture(ctx, id, asset("pic.png"), 1600)
        val song = Media.music(ctx, id, asset("song.m4a"), "أغنية التجربة", 1000, 6000)
        return Project(
            id = id, name = "مشروع التجربة", ratio = "9:16",
            clips = listOf(a.copy(inMs = 1000, outMs = 4000, transition = "black"), photo.copy(outMs = 2000), b.copy(speed = 2f, rot = 90, look = Look("bw"))),
            overlays = listOf(
                Overlay(path = pic.path, cx = .25f, cy = .15f, scale = .6f, rot = 15f, startMs = 0, endMs = 2000),
                Overlay(text = "أهلا بيك\nHello 123", look = TextLook("lalezar", 0xFFFFFFFF.toInt(), 0xFF9E3E39.toInt()), cx = .5f, cy = .8f, startMs = 500, endMs = 6500, anim = "pop"),
            ),
            music = listOf(song.copy(volume = .5f, fadeOutMs = 1500)),
        )
    }

    private fun export(p: Project, short: Int): String {
        val t = System.currentTimeMillis()
        inst.runOnMainSync { Exporter.start(ctx, p, short) }
        while (Exporter.state.value is Exporter.State.Running && System.currentTimeMillis() - t < 240_000) Thread.sleep(200)
        val s = Exporter.state.value
        log("EXPORT $short -> $s in ${System.currentTimeMillis() - t}ms")
        assertTrue("$s", s is Exporter.State.Done)
        inst.runOnMainSync { Exporter.reset() }
        return (s as Exporter.State.Done).uri
    }

    @Test
    fun everyTool() {
        val p = sample("demo")
        Projects.save(ctx, p)
        assertEquals(p, Projects.load(ctx, "demo")!!.copy(updated = p.updated))
        log("PROJECT len=${p.lenMs} clips=${p.clips.map { "${it.w}x${it.h} audio=${it.hasAudio}" }}")
        val uri = Uri.parse(export(p, 480))
        val out = File(ctx.getExternalFilesDir(null), "out").apply { mkdirs() }
        ctx.contentResolver.openInputStream(uri)!!.use { i -> File(out, "edited.mp4").outputStream().use { i.copyTo(it) } }
        val r = MediaMetadataRetriever().apply { setDataSource(ctx, uri) }
        val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
        val frame = r.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST)!!
        log("RESULT ${ms}ms ${frame.width}x${frame.height} audio=${r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)}")
        assertTrue("length $ms", kotlin.math.abs(ms - p.lenMs) < 250)
        assertEquals(480, frame.width)
        for (t in listOf(1000L, 2950L, 4000L, 6000L)) r.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
            ?.compress(Bitmap.CompressFormat.PNG, 100, File(out, "frame-$t.png").outputStream())
        val yellow = r.getFrameAtTime(4_000_000, MediaMetadataRetriever.OPTION_CLOSEST)!!.getPixel(240, 427)
        log("PHOTO pixel ${Integer.toHexString(yellow)}")
        val gray = r.getFrameAtTime(6_000_000, MediaMetadataRetriever.OPTION_CLOSEST)!!.getPixel(100, 500)
        val c = listOf(gray shr 16 and 255, gray shr 8 and 255, gray and 255)
        log("BW pixel $c")
        assertTrue("not gray $c", c.max() - c.min() < 14)
    }

    @Test
    fun plainFullHd() {
        val a = Media.clip(ctx, "plain", asset("a.mp4"))
        val p = Project(id = "plain", clips = listOf(a.copy(outMs = 3000), a.copy(id = "x", volume = 0f, scale = 1.4f, dx = .1f, flip = true, speed = 1.5f), a.copy(id = "y", speed = 2f, volume = .5f)))
        val r = MediaMetadataRetriever().apply { setDataSource(ctx, Uri.parse(export(p, 1080))) }
        val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
        val frames = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
        log("PLAIN ${ms}ms of ${p.lenMs}, frames=$frames")
        assertTrue("length $ms", kotlin.math.abs(ms - p.lenMs) < 250)
        assertTrue("frames $frames", frames!!.toInt() > 420)
    }

    @Test
    fun cutsAndMoves() {
        val p = sample("logic")
        val s = p.splitClip(1200)!!
        assertEquals(4, s.clips.size); assertEquals(p.lenMs, s.lenMs)
        assertEquals("none", s.clips[0].transition); assertEquals("black", s.clips[1].transition)
        val fast = p.splitClip(6000)!!
        assertEquals(p.lenMs, fast.lenMs)
        assertEquals(fast.clips[2].outMs, fast.clips[3].inMs)
        val m = p.splitMusic(p.music[0].id, 3000)!!
        assertEquals(m.music[0].inMs + 2000, m.music[1].inMs)
        assertEquals(null, p.splitClip(20))
        assertEquals(480 to 854, p.size(480))
        log("LOGIC ok")
    }
}
