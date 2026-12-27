package com.aswany.grab.editor

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.aswany.grab.Notices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps the phone from stopping an export when the user leaves the app, and shows its progress. */
class ExportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wake: PowerManager.WakeLock? = null
    private var following = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notices.createChannels(this)
        val n = Notices.export(this, "", 0)
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(Notices.EXPORT_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(Notices.EXPORT_ID, n)
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (wake == null) runCatching {
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AswanyDownloader:export")
                .apply { setReferenceCounted(false); acquire(60 * 60 * 1000L) }
        }
        if (!following) {
            following = true
            scope.launch {
                while (true) {
                    val s = Exporter.state.value
                    if (s !is Exporter.State.Running) break
                    Notices.notifyExport(this@ExportService, s.name, s.percent)
                    delay(700)
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                (Exporter.state.value as? Exporter.State.Done)?.let { Notices.exported(this@ExportService, it.uri) }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        runCatching { wake?.release() }
        super.onDestroy()
    }

    companion object {
        fun start(ctx: Context) {
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, ExportService::class.java)) }
        }
    }
}
