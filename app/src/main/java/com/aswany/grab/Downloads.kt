package com.aswany.grab

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.util.UUID

/** The download queue: runs up to 2 at a time, and survives the app being closed. */
object Downloads {
    private const val MAX_RUNNING = 2
    private const val MAX_TRIES = 3

    private val _jobs = MutableStateFlow<List<Job>>(emptyList())
    val jobs: StateFlow<List<Job>> = _jobs
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loaded = false
    private var running = 0

    private fun historyFile(ctx: Context) = File(ctx.filesDir, "history.json")
    private fun Job.isActive() = status == Status.QUEUED || status == Status.RUNNING

    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val f = historyFile(ctx)
        if (!f.exists()) return
        runCatching {
            val arr = JSONArray(f.readText())
            _jobs.value = (0 until arr.length()).mapNotNull { runCatching { Job.fromJson(arr.getJSONObject(it)) }.getOrNull() }
                .filter { it.status != Status.CANCELED }
                // The app was closed in the middle of these: put them back in the queue
                .map {
                    if (!it.isActive()) it
                    else if (it.tries >= MAX_TRIES) it.copy(status = Status.FAILED, error = "التحميل اتقطع أكتر من مرة. دوس إعادة عشان تجرّب تاني.")
                    else it.copy(status = Status.QUEUED)
                }
        }
    }

    @Synchronized
    private fun persist(ctx: Context) {
        val arr = JSONArray()
        _jobs.value.filter { it.status != Status.CANCELED }.take(300).forEach { arr.put(it.toJson()) }
        runCatching {
            val tmp = File(ctx.filesDir, "history.json.tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(historyFile(ctx))
        }
    }

    fun newId() = UUID.randomUUID().toString().take(12)

    fun enqueue(ctx: Context, job: Job) {
        load(ctx)
        synchronized(this) { _jobs.value = listOf(job) + _jobs.value }
        persist(ctx)
        start(ctx)
    }

    /** A video made in the editor joins the list, ready to open and share. */
    fun addMade(ctx: Context, title: String, thumb: String?, height: Int, uri: String) {
        load(ctx)
        synchronized(this) {
            _jobs.value = listOf(
                Job(newId(), url = "", title = title, thumb = thumb, kind = Kind.VIDEO, height = height, status = Status.DONE, savedUris = listOf(uri), progress = 100f)
            ) + _jobs.value
        }
        persist(ctx)
    }

    /** Continues whatever is still queued, e.g. after the phone closed the app. */
    fun resume(ctx: Context) {
        if (synchronized(this) { running == 0 } && _jobs.value.any { it.status == Status.QUEUED }) start(ctx)
    }

    private fun start(ctx: Context) {
        val app = ctx.applicationContext
        // The service keeps the phone from stopping us; if Android refuses it right now, download anyway
        runCatching { ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java)) }
        pump(app)
    }

    /** Starts queued jobs while there's room. Same lock as [running], so no job can be left waiting forever. */
    @Synchronized
    private fun pump(ctx: Context) {
        while (running < MAX_RUNNING) {
            val next = _jobs.value.lastOrNull { it.status == Status.QUEUED } ?: break
            _jobs.value = _jobs.value.map {
                if (it.id == next.id) it.copy(status = Status.RUNNING, tries = it.tries + 1, stage = "بيبدأ…") else it
            }
            running++
            scope.launch {
                try {
                    process(ctx, next)
                } finally {
                    synchronized(this@Downloads) { running-- }
                    persist(ctx)
                    pump(ctx)
                }
            }
        }
    }

    private suspend fun process(ctx: Context, first: Job) {
        var job = first
        val dir = File(ctx.cacheDir, "dl/${job.id}").apply { deleteRecursively(); mkdirs() }
        val canceled = { get(job.id)?.status.let { it == null || it == Status.CANCELED } }
        var lastTick = 0L
        var lastStage: String? = null
        val onTick: (Tick) -> Unit = { t ->
            val now = System.currentTimeMillis()
            if (now - lastTick > 400 || t.stage != lastStage) {
                lastTick = now
                lastStage = t.stage
                update(ctx, job.id) {
                    it.copy(progress = if (t.percent >= 0) t.percent else it.progress, eta = t.eta, speed = t.speed, stage = t.stage)
                }
            }
        }
        try {
            persist(ctx)
            if (job.quick) job = fillIn(ctx, job)
            if (canceled()) throw YoutubeDL.CanceledException()
            if (job.kind == Kind.IMAGE) images(ctx, job, dir, onTick)
            else Engine.download(ctx, job, dir, canceled, onTick)

            if (canceled()) throw YoutubeDL.CanceledException()
            val files = dir.listFiles()?.filter {
                it.isFile && it.length() > 0 && it.extension !in setOf("part", "ytdl", "json", "temp")
            }.orEmpty()
            if (files.isEmpty()) error("ERROR: no file came out of the download")
            update(ctx, job.id) { it.copy(progress = 99f, stage = "بيحفظ على الموبايل…") }
            val uris = files.sortedBy { it.name }.map { Saver.save(ctx, it).toString() }
            update(ctx, job.id) { it.copy(status = Status.DONE, progress = 100f, savedUris = uris, stage = null) }
            Notices.done(ctx, job, uris)
        } catch (e: YoutubeDL.CanceledException) {
            update(ctx, job.id) { it.copy(status = Status.CANCELED, stage = null) }
        } catch (e: Throwable) {
            if (canceled()) return
            val g = Engine.explain(ctx, job.url, e)
            update(ctx, job.id) { it.copy(status = Status.FAILED, error = g.message, detail = g.detail, login = g.login, stage = null) }
            Notices.failed(ctx, job, g.message ?: "")
        } finally {
            dir.deleteRecursively()
        }
    }

    /** The address of a picture stops working after a while (a retry the next day): ask the site for new ones. */
    private suspend fun images(ctx: Context, job: Job, dir: File, onTick: (Tick) -> Unit) {
        try {
            Engine.downloadImages(job, dir, onTick)
        } catch (e: java.io.IOException) {
            if (job.url.isBlank() || "HTTP Error" !in e.message.orEmpty()) throw e
            onTick(Tick(-1f, stage = "بيجدّد روابط الصور…"))
            val info = Engine.analyze(ctx, job.url)
            val cover = job.images.size == 1 && (info.hasVideo || info.images.size != 1)
            val fresh = if (cover) listOfNotNull(info.thumbnail?.let { ImageItem(it, "jpg", info.thumbHeaders) }) else info.images
            if (fresh.isEmpty()) throw e
            dir.listFiles()?.forEach { it.delete() }
            Engine.downloadImages(job.copy(images = fresh), dir, onTick)
        }
    }

    /** A quick job starts before we know what the link is: find out, then complete the job. */
    private suspend fun fillIn(ctx: Context, job: Job): Job {
        update(ctx, job.id) { it.copy(stage = "بيجيب التفاصيل…") }
        val info = Engine.analyze(ctx, job.url) { s -> update(ctx, job.id) { it.copy(stage = s) } }
        val kind = when {
            job.kind == Kind.AUDIO && info.hasAudio -> Kind.AUDIO
            job.kind == Kind.VIDEO && info.hasVideo -> Kind.VIDEO
            info.images.isNotEmpty() -> Kind.IMAGE
            info.hasVideo -> Kind.VIDEO
            else -> Kind.AUDIO
        }
        val fill = { j: Job ->
            j.copy(title = info.title, thumb = info.thumbnail, kind = kind, images = if (kind == Kind.IMAGE) info.images else emptyList(),
                infoPath = info.infoPath.takeIf { !info.isPlaylist }, strategy = info.strategy, quick = false)
        }
        update(ctx, job.id, f = fill)
        return fill(job)
    }

    @Synchronized
    fun update(ctx: Context, id: String, persist: Boolean = false, f: (Job) -> Job) {
        _jobs.value = _jobs.value.map { if (it.id == id && it.status != Status.CANCELED) f(it) else it }
        if (persist) persist(ctx)
    }

    fun get(id: String) = _jobs.value.firstOrNull { it.id == id }

    fun cancel(ctx: Context, id: String) {
        update(ctx, id) { if (it.isActive()) it.copy(status = Status.CANCELED, stage = null) else it }
        Engine.cancel(id)
        persist(ctx)
    }

    fun retry(ctx: Context, job: Job) {
        remove(ctx, job.id)
        enqueue(ctx, job.copy(id = newId(), status = Status.QUEUED, progress = 0f, error = null, detail = null, login = null,
            savedUris = emptyList(), infoPath = null, strategy = 0, tries = 0, stage = null, speed = 0, eta = 0))
    }

    fun remove(ctx: Context, id: String) {
        synchronized(this) { _jobs.value = _jobs.value.filterNot { it.id == id } }
        persist(ctx)
    }

    fun clearFinished(ctx: Context) {
        synchronized(this) { _jobs.value = _jobs.value.filter { it.isActive() } }
        persist(ctx)
    }

    fun activeCount() = _jobs.value.count { it.isActive() }

    fun open(ctx: Context, uri: String) {
        val u = Uri.parse(uri)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(u, Saver.mimeOf(ctx, u))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(i) }
    }

    fun share(ctx: Context, uris: List<String>) {
        val list = ArrayList(uris.map { Uri.parse(it) })
        val i = if (list.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, list[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, list)
        i.type = Saver.mimeOf(ctx, list[0])
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(i, "شارك").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Keeps the app, the processor and the Wi-Fi awake while [Downloads] works, and shows the progress notification. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notices.createChannels(this)
        // Without these, downloads crawl or drop once the screen turns off
        runCatching {
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AswanyDownloader:download")
                .apply { setReferenceCounted(false); acquire(3 * 60 * 60 * 1000L) }
            @Suppress("DEPRECATION")
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "AswanyDownloader:download")
                .apply { setReferenceCounted(false); acquire() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val first = lastStartId == 0
        lastStartId = startId
        val n = Notices.progress(this, "بيجهّز التحميل…", 0, true)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(Notices.ONGOING_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else startForeground(Notices.ONGOING_ID, n)
        } catch (e: Exception) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (first) scope.launch { follow() }
        return START_NOT_STICKY
    }

    private suspend fun follow() {
        while (true) {
            val jobs = Downloads.jobs.value
            val running = jobs.filter { it.status == Status.RUNNING }
            val queued = jobs.count { it.status == Status.QUEUED }
            if (running.isEmpty() && queued == 0) {
                withContext(Dispatchers.Main) {
                    // Only stops if no newer download was started meanwhile
                    if (Downloads.activeCount() == 0 && stopSelfResult(lastStartId)) stopForeground(STOP_FOREGROUND_REMOVE)
                }
            } else running.firstOrNull()?.let { j ->
                val extra = (running.size - 1 + queued).let { if (it > 0) " (+$it)" else "" }
                Notices.notifyProgress(this, (j.stage?.let { "$it " } ?: "") + j.title + extra, j.progress.toInt(), j.progress <= 0f)
            }
            delay(800)
        }
    }

    /** Android 15+ allows this kind of service 6 hours a day, then demands that it stops. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { wake?.release() }
        runCatching { wifi?.release() }
        super.onDestroy()
    }
}

object Notices {
    private const val CH_PROGRESS = "progress"
    private const val CH_DONE = "done"
    const val ONGOING_ID = 1001
    const val EXPORT_ID = 1002

    fun createChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, "التحميل الجاري", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "التحميلات الخالصة", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun mainIntent(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java).putExtra("tab", 1)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun canNotify(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun post(ctx: Context, id: Int, n: Notification) {
        if (canNotify(ctx)) runCatching { ctx.getSystemService(NotificationManager::class.java).notify(id, n) }
    }

    fun progress(ctx: Context, text: String, progress: Int, indeterminate: Boolean): Notification =
        NotificationCompat.Builder(ctx, CH_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("جاري التحميل")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress, indeterminate)
            .setContentIntent(mainIntent(ctx))
            .build()

    fun notifyProgress(ctx: Context, text: String, progress: Int, indeterminate: Boolean) =
        post(ctx, ONGOING_ID, progress(ctx, text, progress, indeterminate))

    fun export(ctx: Context, name: String, percent: Int): Notification =
        NotificationCompat.Builder(ctx, CH_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("بيجهّز الفيديو… $percent%")
            .setContentText(name)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, percent, percent == 0)
            .setContentIntent(mainIntent(ctx))
            .build()

    fun notifyExport(ctx: Context, name: String, percent: Int) = post(ctx, EXPORT_ID, export(ctx, name, percent))

    fun exported(ctx: Context, uri: String) {
        val u = Uri.parse(uri)
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(u, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        post(ctx, uri.hashCode(), NotificationCompat.Builder(ctx, CH_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("الفيديو جاهز ✓")
            .setContentText("اتحفظ في الاستوديو")
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(ctx, uri.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build())
    }

    fun done(ctx: Context, job: Job, uris: List<String>) {
        val first = Uri.parse(uris.first())
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(first, Saver.mimeOf(ctx, first))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(ctx, job.id.hashCode(), open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        post(ctx, job.id.hashCode(), NotificationCompat.Builder(ctx, CH_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("اتحمّل ✓ ${job.label()}")
            .setContentText(job.title)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build())
    }

    fun failed(ctx: Context, job: Job, msg: String) = post(ctx, job.id.hashCode(),
        NotificationCompat.Builder(ctx, CH_DONE)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("فشل التحميل")
            .setContentText(job.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(job.title + "\n" + msg))
            .setAutoCancel(true)
            .setContentIntent(mainIntent(ctx))
            .build())
}
