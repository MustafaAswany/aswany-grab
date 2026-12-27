package com.aswany.grab.editor

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

/** Small frames for the timeline. Each file is read once, however many clips use it. */
@OptIn(ExperimentalCoroutinesApi::class)
class Thumbs(private val ctx: Context, private val scope: CoroutineScope) {
    private class Strip(val stepMs: Long) {
        val frames = mutableStateMapOf<Int, ImageBitmap>()
        var job: Job? = null
    }

    private val strips = HashMap<String, Strip>()
    private val one = Dispatchers.IO.limitedParallelism(1)

    fun request(c: Clip) {
        if (c.uri in strips) return
        val count = if (c.image) 1 else (c.srcMs / 1000).toInt().coerceIn(4, 50)
        val strip = Strip(max(1, if (c.image) c.srcMs else c.srcMs / count))
        strips[c.uri] = strip
        strip.job = scope.launch(one) {
            if (c.image) {
                Media.frame(ctx, c, 160)?.let { b -> withContext(Dispatchers.Main) { strip.frames[0] = b.asImageBitmap() } }
                return@launch
            }
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, Uri.parse(c.uri))
                // Coarse first, so the whole strip gets something quickly
                val order = (0 until count).sortedBy { if (it % 8 == 0) 0 else if (it % 4 == 0) 1 else if (it % 2 == 0) 2 else 3 }
                for (i in order) {
                    ensureActive()
                    val b = Media.frameAt(r, i * strip.stepMs, if (c.w >= c.h) 160 else 96, c.w.toFloat() / c.h) ?: continue
                    withContext(Dispatchers.Main) { strip.frames[i] = b.asImageBitmap() }
                }
            } catch (_: RuntimeException) {
                // Without frames the clip is still usable, it's just a plain bar
            } finally {
                r.release()
            }
        }
    }

    /** The nearest frame we have to [ms] of the file. */
    fun at(uri: String, ms: Long): ImageBitmap? {
        val s = strips[uri] ?: return null
        val i = (ms / s.stepMs).toInt()
        s.frames[i]?.let { return it }
        for (d in 1..8) {
            s.frames[i - d]?.let { return it }
            s.frames[i + d]?.let { return it }
        }
        return null
    }

    /** Export needs the decoders to itself. */
    fun stop() = strips.values.forEach { it.job?.cancel() }
}
