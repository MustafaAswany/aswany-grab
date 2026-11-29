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
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** In-memory download queue + persisted history. */
object Downloads {
    private val _jobs = MutableStateFlow<List<Job>>(emptyList())
    val jobs: StateFlow<List<Job>> = _jobs
    private var loaded = false

    private fun historyFile(ctx: Context) = File(ctx.filesDir, "history.json")

    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val f = historyFile(ctx)
        if (!f.exists()) return
        runCatching {
            val arr = JSONArray(f.readText())
            _jobs.value = (0 until arr.length()).map { Job.fromJson(arr.getJSONObject(it)) }
                .filter { it.status == Status.DONE || it.status == Status.FAILED }
        }
    }

    private fun persist(ctx: Context) {
        val arr = JSONArray()
        _jobs.value.filter { it.status == Status.DONE || it.status == Status.FAILED }
            .take(300).forEach { arr.put(it.toJson()) }
        runCatching { historyFile(ctx).writeText(arr.toString()) }
    }

    fun newId() = UUID.randomUUID().toString().take(12)

    fun enqueue(ctx: Context, job: Job) {
        load(ctx)
        synchronized(this) { _jobs.value = listOf(job) + _jobs.value }
        ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java))
    }

    @Synchronized
    fun update(ctx: Context, id: String, persist: Boolean = false, f: (Job) -> Job) {
        _jobs.value = _jobs.value.map { if (it.id == id) f(it) else it }
        if (persist) persist(ctx)
    }

    @Synchronized
    fun takeNext(): Job? {
        val next = _jobs.value.lastOrNull { it.status == Status.QUEUED } ?: return null
        _jobs.value = _jobs.value.map { if (it.id == next.id) it.copy(status = Status.RUNNING) else it }
        return next
    }

    fun get(id: String) = _jobs.value.firstOrNull { it.id == id }

    fun cancel(ctx: Context, id: String) {
        update(ctx, id) { if (it.status == Status.QUEUED || it.status == Status.RUNNING) it.copy(status = Status.CANCELED) else it }
        Engine.cancel(id)
    }

    fun retry(ctx: Context, job: Job) {
        remove(ctx, job.id)
        enqueue(ctx, job.copy(id = newId(), status = Status.QUEUED, progress = 0f, error = null, savedUris = emptyList()))
    }

    fun remove(ctx: Context, id: String) {
        synchronized(this) { _jobs.value = _jobs.value.filterNot { it.id == id } }
        persist(ctx)
    }

    fun clearFinished(ctx: Context) {
        synchronized(this) {
            _jobs.value = _jobs.value.filter { it.status == Status.QUEUED || it.status == Status.RUNNING }
        }
        persist(ctx)
    }

    fun activeCount() = _jobs.value.count { it.status == Status.QUEUED || it.status == Status.RUNNING }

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

/** Foreground service that runs the queue (2 downloads at a time). */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workers = AtomicInteger(0)
    private val nm by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = progressNotification("بيجهّز التحميل…", 0, true)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ONGOING_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else startForeground(ONGOING_ID, n)

        while (workers.get() < 2 && Downloads.jobs.value.any { it.status == Status.QUEUED }) {
            workers.incrementAndGet()
            scope.launch { workerLoop() }
        }
        if (workers.get() == 0) stopSelfSafely()
        return START_NOT_STICKY
    }

    private suspend fun workerLoop() {
        try {
            Engine.awaitReady()
        } catch (e: Throwable) {
            while (true) {
                val j = Downloads.takeNext() ?: break
                Downloads.update(this, j.id, true) { it.copy(status = Status.FAILED, error = e.message) }
            }
        }
        while (true) {
            val job = Downloads.takeNext() ?: break
            process(job)
        }
        if (workers.decrementAndGet() == 0) stopSelfSafely()
    }

    private fun process(job: Job) {
        val dir = File(cacheDir, "dl/${job.id}").apply { deleteRecursively(); mkdirs() }
        var lastTick = 0L
        val onProgress: (Float, Long) -> Unit = { p, eta ->
            val now = System.currentTimeMillis()
            if (now - lastTick > 400) {
                lastTick = now
                Downloads.update(this, job.id) { it.copy(progress = p, eta = eta) }
                refreshOngoing()
            }
        }
        try {
            refreshOngoing()
            if (job.kind == Kind.IMAGE) Engine.downloadImages(job, dir, onProgress)
            else Engine.download(this, job, dir, onProgress)

            if (Downloads.get(job.id)?.status == Status.CANCELED) throw YoutubeDL.CanceledException()
            val files = dir.listFiles()?.filter {
                it.isFile && it.length() > 0 && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl")
            }.orEmpty()
            if (files.isEmpty()) error("مفيش ملف اتحمّل")
            val uris = files.sortedBy { it.name }.map { Saver.save(this, it).toString() }
            Downloads.update(this, job.id, true) {
                it.copy(status = Status.DONE, progress = 100f, savedUris = uris)
            }
            notifyDone(job, uris)
        } catch (e: YoutubeDL.CanceledException) {
            Downloads.update(this, job.id) { it.copy(status = Status.CANCELED) }
        } catch (e: Throwable) {
            if (Downloads.get(job.id)?.status == Status.CANCELED) return
            val msg = Engine.friendlyError(e.message)
            Downloads.update(this, job.id, true) { it.copy(status = Status.FAILED, error = msg) }
            notifyFailed(job, msg)
        } finally {
            dir.deleteRecursively()
            refreshOngoing()
        }
    }

    private fun refreshOngoing() {
        val running = Downloads.jobs.value.filter { it.status == Status.RUNNING }
        val queued = Downloads.jobs.value.count { it.status == Status.QUEUED }
        if (running.isEmpty()) return
        val first = running.first()
        val extra = (running.size - 1 + queued).let { if (it > 0) " (+$it)" else "" }
        val n = progressNotification(first.title + extra, first.progress.toInt(), first.progress <= 0f)
        if (canNotify()) nm.notify(ONGOING_ID, n)
    }

    private fun progressNotification(text: String, progress: Int, indeterminate: Boolean): Notification =
        NotificationCompat.Builder(this, CH_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("جاري التحميل")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress, indeterminate)
            .setContentIntent(mainIntent(this))
            .build()

    private fun notifyDone(job: Job, uris: List<String>) {
        if (!canNotify()) return
        val first = Uri.parse(uris.first())
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(first, Saver.mimeOf(this, first))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(this, job.id.hashCode(), open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(this, CH_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("اتحمّل ✓ ${job.label()}")
            .setContentText(job.title)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        NotificationManagerCompat.from(this).notify(job.id.hashCode(), n)
    }

    private fun notifyFailed(job: Job, msg: String) {
        if (!canNotify()) return
        val n = NotificationCompat.Builder(this, CH_DONE)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("فشل التحميل")
            .setContentText(job.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(job.title + "\n" + msg))
            .setAutoCancel(true)
            .setContentIntent(mainIntent(this))
            .build()
        NotificationManagerCompat.from(this).notify(job.id.hashCode(), n)
    }

    private fun canNotify() = Build.VERSION.SDK_INT < 33 ||
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun stopSelfSafely() {
        if (Downloads.jobs.value.any { it.status == Status.QUEUED }) return
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CH_PROGRESS = "progress"
        const val CH_DONE = "done"
        const val ONGOING_ID = 1001

        fun createChannels(ctx: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, "التحميل الجاري", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_DONE, "التحميلات الخالصة", NotificationManager.IMPORTANCE_DEFAULT))
        }

        fun mainIntent(ctx: Context): PendingIntent = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).putExtra("tab", 1)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
