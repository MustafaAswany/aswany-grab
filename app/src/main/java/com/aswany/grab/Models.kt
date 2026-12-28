package com.aswany.grab

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class Kind { VIDEO, AUDIO, IMAGE }

enum class Status { QUEUED, RUNNING, DONE, FAILED, CANCELED }

data class ImageItem(
    val url: String,
    val ext: String,
    val headers: Map<String, String> = emptyMap(),
    /** Other copies of the same picture for when [url] doesn't work, from best to worst. */
    val others: List<String> = emptyList(),
)

data class MediaInfo(
    val url: String,
    val title: String,
    val uploader: String?,
    val thumbnail: String?,
    val duration: Int,
    val site: String,
    val heights: List<Int>,
    val sizeByHeight: Map<Int, Long>,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val images: List<ImageItem>,
    val itemCount: Int,
    val thumbHeaders: Map<String, String>,
    /** How many items the post really has. More than [itemCount] when the site shows the rest only after a login. */
    val total: Int = itemCount,
    /** Saved analysis: the download starts from it instead of asking the site again. */
    val infoPath: String? = null,
    /** Which way of reaching the site worked (index in Engine.strategies). */
    val strategy: Int = 0,
    val isPlaylist: Boolean = false,
)

/** What a running download is doing right now. */
data class Tick(val percent: Float, val eta: Long = 0, val speed: Long = 0, val stage: String? = null)

data class Job(
    val id: String,
    val url: String,
    val title: String,
    val thumb: String?,
    val kind: Kind,
    val height: Int = 0,          // 0 = best
    val audioFormat: String = "mp3",
    val images: List<ImageItem> = emptyList(),
    val status: Status = Status.QUEUED,
    val progress: Float = 0f,
    val eta: Long = 0,
    val error: String? = null,
    val savedUris: List<String> = emptyList(),
    val created: Long = System.currentTimeMillis(),
    val infoPath: String? = null,
    val strategy: Int = 0,
    /** Started before the link was analyzed: title, cover and (if needed) type are filled in later. */
    val quick: Boolean = false,
    val stage: String? = null,
    val speed: Long = 0,
    val detail: String? = null,
    /** The site to log in to, when that's what the download needs. */
    val login: String? = null,
    /** How many times this job was started; stops endless resuming. */
    val tries: Int = 0,
) {
    fun label(): String = when (kind) {
        Kind.VIDEO -> if (height > 0) "فيديو ${height}p" else "فيديو أعلى جودة"
        Kind.AUDIO -> "صوت ${audioFormat.uppercase()}"
        Kind.IMAGE -> if (images.size > 1) "${images.size} صور" else "صورة"
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("url", url); put("title", title); put("thumb", thumb ?: "")
        put("kind", kind.name); put("height", height); put("audioFormat", audioFormat)
        put("status", status.name); put("error", error ?: "")
        put("saved", JSONArray(savedUris)); put("created", created)
        put("infoPath", infoPath ?: ""); put("strategy", strategy); put("quick", quick)
        put("detail", detail ?: ""); put("login", login ?: ""); put("tries", tries)
        put("images", JSONArray().apply {
            images.forEach {
                put(JSONObject().put("url", it.url).put("ext", it.ext).put("headers", JSONObject(it.headers)).put("others", JSONArray(it.others)))
            }
        })
    }

    companion object {
        fun fromJson(o: JSONObject): Job {
            val saved = o.optJSONArray("saved")
            val imgs = o.optJSONArray("images")
            return Job(
                id = o.getString("id"),
                url = o.optString("url"),
                title = o.optString("title"),
                thumb = o.optString("thumb").ifBlank { null },
                kind = Kind.valueOf(o.optString("kind", "VIDEO")),
                height = o.optInt("height"),
                audioFormat = o.optString("audioFormat", "mp3"),
                images = if (imgs == null) emptyList() else (0 until imgs.length()).map {
                    val i = imgs.getJSONObject(it)
                    val h = i.optJSONObject("headers")
                    val more = i.optJSONArray("others")
                    ImageItem(i.optString("url"), i.optString("ext"),
                        h?.keys()?.asSequence()?.associateWith { k -> h.optString(k) } ?: emptyMap(),
                        if (more == null) emptyList() else (0 until more.length()).map { n -> more.getString(n) })
                },
                status = Status.valueOf(o.optString("status", "DONE")),
                error = o.optString("error").ifBlank { null },
                savedUris = if (saved == null) emptyList() else (0 until saved.length()).map { saved.getString(it) },
                created = o.optLong("created"),
                infoPath = o.optString("infoPath").ifBlank { null },
                strategy = o.optInt("strategy"),
                quick = o.optBoolean("quick"),
                detail = o.optString("detail").ifBlank { null },
                login = o.optString("login").ifBlank { null },
                tries = o.optInt("tries"),
            )
        }
    }
}

/** Simple settings store. */
class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("grab", Context.MODE_PRIVATE)

    /** 0 = best available */
    var defaultHeight: Int
        get() = p.getInt("defaultHeight", 0)
        set(v) = p.edit().putInt("defaultHeight", v).apply()

    var audioFormat: String
        get() = p.getString("audioFormat", "mp3") ?: "mp3"
        set(v) = p.edit().putString("audioFormat", v).apply()

    /** ask | video | audio */
    var shareAction: String
        get() = p.getString("shareAction", "ask") ?: "ask"
        set(v) = p.edit().putString("shareAction", v).apply()

    var compatibleVideo: Boolean
        get() = p.getBoolean("compatibleVideo", true)
        set(v) = p.edit().putBoolean("compatibleVideo", v).apply()

    var autoUpdateEngine: Boolean
        get() = p.getBoolean("autoUpdateEngine", true)
        set(v) = p.edit().putBoolean("autoUpdateEngine", v).apply()

    var nightlyEngine: Boolean
        get() = p.getBoolean("nightlyEngine", false)
        set(v) = p.edit().putBoolean("nightlyEngine", v).apply()

    var lastEngineUpdate: Long
        get() = p.getLong("lastEngineUpdate", 0)
        set(v) = p.edit().putLong("lastEngineUpdate", v).apply()

    var lastAppUpdateCheck: Long
        get() = p.getLong("lastAppUpdateCheck", 0)
        set(v) = p.edit().putLong("lastAppUpdateCheck", v).apply()
}
