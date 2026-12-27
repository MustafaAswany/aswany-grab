@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.aswany.grab.editor

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Plays the project without exporting it: one player for the clips, and one for each song, kept in step.
 * Pictures and text are drawn above it by the screen.
 */
class Preview(private val ctx: Context, private val onError: (String) -> Unit) {
    val video: ExoPlayer = ExoPlayer.Builder(ctx, DefaultRenderersFactory(ctx).setEnableDecoderFallback(true)).build()
    private val songs = HashMap<String, ExoPlayer>()
    private val songUris = HashMap<String, String>()

    private var project = Project()
    private var loaded: List<Any> = emptyList()

    /** Place on the timeline. */
    var position by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(false)
        private set

    /** The clip on screen; differs from [position] only while trimming. */
    var shown by mutableIntStateOf(0)
        private set
    private var trimming: String? = null
    private var pendingSeek: (() -> Unit)? = null
    private var lastSeek = 0L

    init {
        video.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) flushSeek()
                if (playbackState == Player.STATE_ENDED && playing) {
                    pause()
                    position = project.lenMs
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (trimming == null && playing) applyClip(video.currentMediaItemIndex)
            }

            override fun onPlayerError(error: PlaybackException) {
                pause()
                onError("الفيديو ده مش راضي يشتغل على الموبايل (${error.errorCodeName})")
            }
        })
    }

    fun set(p: Project) {
        val before = project
        project = p
        val key = p.clips.map { listOf(it.uri, it.inMs, it.outMs, if (it.image) it.lenMs else 0) }
        if (position > p.lenMs) position = p.lenMs
        if (key != loaded || trimming != null) {
            trimming = null
            video.isScrubbingModeEnabled = false
            loaded = key
            val (i, into) = p.at(position)
            if (p.clips.isEmpty()) video.clearMediaItems()
            else {
                video.setMediaItems(p.clips.map(Composer::source), i, (into * p.clips[i].speed).roundToLong())
                video.prepare()
            }
            pendingSeek = null
        }
        if (p.clips.isNotEmpty()) applyClip(if (playing) video.currentMediaItemIndex else p.at(position).first)
        if (before.music != p.music) syncSongs(force = true)
    }

    private fun applyClip(i: Int) {
        val c = project.clips.getOrNull(i) ?: return
        shown = i
        video.volume = if (project.muted) 0f else c.volume.coerceIn(0f, 1f)
        val speed = if (c.image) 1f else c.speed
        if (video.playbackParameters.speed != speed) video.playbackParameters = PlaybackParameters(speed)
    }

    fun play() {
        if (project.clips.isEmpty()) return
        if (position >= project.lenMs - 30) seek(0)
        flushSeek(force = true)
        video.isScrubbingModeEnabled = false
        applyClip(project.at(position).first)
        playing = true
        video.play()
        syncSongs(force = true)
    }

    fun pause() {
        playing = false
        video.pause()
        songs.values.forEach { it.pause() }
    }

    /** Called on every screen frame while playing. */
    fun tick() {
        if (!playing || trimming != null) return
        val i = video.currentMediaItemIndex
        val c = project.clips.getOrNull(i) ?: return
        if (video.playbackState == Player.STATE_READY) {
            position = (project.startOf(i) + (video.currentPosition / (if (c.image) 1f else c.speed)).roundToLong()).coerceIn(0, project.lenMs)
        }
        syncSongs(force = false)
    }

    /** [scrubbing]: the finger is still moving, so speed matters more than exactness. */
    fun seek(t: Long, scrubbing: Boolean = false) {
        if (project.clips.isEmpty()) return
        position = t.coerceIn(0, project.lenMs)
        val (i, into) = project.at(position)
        val c = project.clips[i]
        if (trimming != null) { set(project); return }
        video.isScrubbingModeEnabled = scrubbing && !playing
        applyClip(i)
        // The very last moment has no frame of its own
        val ms = (into * (if (c.image) 1f else c.speed)).roundToLong().coerceIn(0, maxOf(0, c.outMs - c.inMs - 40))
        queueSeek { video.seekTo(i, ms) }
        if (playing) syncSongs(force = true)
    }

    /** Never more than one seek at a time: phones choke on a queue of them, and only the last one matters. */
    private fun queueSeek(f: () -> Unit) {
        val busy = video.playbackState == Player.STATE_BUFFERING && System.currentTimeMillis() - lastSeek < 400
        if (busy) pendingSeek = f
        else {
            pendingSeek = null
            lastSeek = System.currentTimeMillis()
            f()
        }
    }

    private fun flushSeek(force: Boolean = false) {
        val f = pendingSeek ?: return
        if (!force && video.playbackState != Player.STATE_READY) return
        pendingSeek = null
        lastSeek = System.currentTimeMillis()
        f()
    }

    /** While an edge of [c] is dragged: shows the frame at [ms] of the original file, even outside the kept part. */
    fun showSource(c: Clip, ms: Long) {
        if (c.image) return
        if (playing) pause()
        if (trimming != c.id) {
            trimming = c.id
            shown = project.clips.indexOfFirst { it.id == c.id }.coerceAtLeast(0)
            video.setMediaItem(MediaItem.fromUri(c.uri), ms)
            video.prepare()
            video.isScrubbingModeEnabled = true
            lastSeek = System.currentTimeMillis()
            pendingSeek = null
        } else queueSeek { video.seekTo(ms.coerceIn(0, maxOf(0, c.srcMs - 40))) }
    }

    private fun syncSongs(force: Boolean) {
        val wanted = project.music.associateBy { it.id }
        songs.keys.filter { it !in wanted || songUris[it] != wanted[it]?.uri }.forEach { songs.remove(it)?.release(); songUris.remove(it) }
        for (m in project.music) {
            val s = songs.getOrPut(m.id) {
                songUris[m.id] = m.uri
                ExoPlayer.Builder(ctx).build().apply {
                    trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
                    setMediaItem(MediaItem.fromUri(m.uri))
                    prepare()
                }
            }
            val on = playing && position >= m.startMs && position < m.endMs
            if (!on) {
                if (s.playWhenReady) s.pause()
                // Waits at its first note, so it starts on time
                val first = m.inMs
                if (playing && position < m.startMs && abs(s.currentPosition - first) > 60) s.seekTo(first)
                continue
            }
            s.volume = m.gainAt(position).coerceIn(0f, 1f)
            val want = m.inMs + position - m.startMs
            if (force || abs(s.currentPosition - want) > 180) {
                if (abs(s.currentPosition - want) > 40) s.seekTo(want)
            }
            if (!s.playWhenReady) s.play()
        }
    }

    /** Frees the phone's video decoders, which the export needs. */
    fun rest() {
        pause()
        video.stop()
        songs.values.forEach { it.release() }
        songs.clear()
        songUris.clear()
        loaded = emptyList()
    }

    fun wake() = set(project)

    fun release() {
        video.release()
        songs.values.forEach { it.release() }
        songs.clear()
    }
}
