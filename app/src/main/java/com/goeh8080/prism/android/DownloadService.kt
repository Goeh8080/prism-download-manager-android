package com.goeh8080.prism.android

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.goeh8080.prism.engine.DownloadListener
import com.goeh8080.prism.engine.DownloadResult
import com.goeh8080.prism.engine.DownloadSpec
import com.goeh8080.prism.engine.PrismDownload
import com.goeh8080.prism.engine.Progress
import com.goeh8080.prism.engine.RemoteInfo
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Foreground (dataSync) service running the Prism engine for every active download. */
class DownloadService : Service() {
    private val running = ConcurrentHashMap<String, PrismDownload>()
    private val pool = Executors.newCachedThreadPool()
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotify = 0L
    private val nm by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        val id = intent?.getStringExtra(EXTRA_ID)
        when (intent?.action) {
            ACTION_START -> if (id != null) enqueue(id)
            ACTION_PAUSE -> if (id != null) pause(id)
            ACTION_CANCEL -> if (id != null) cancel(id)
            ACTION_PAUSE_ALL -> DownloadStore.items.value.filter { it.isActive }.forEach { pause(it.id) }
        }
        pump()
        return START_NOT_STICKY
    }

    private fun goForeground() {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), type)
        if (wakeLock == null) {
            wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "prism:download").apply { setReferenceCounted(false); acquire(6 * 3600_000L) }
        }
    }

    private fun enqueue(id: String) {
        val item = DownloadStore.get(id) ?: return
        if (running.containsKey(id) || item.status == Status.COMPLETED) return
        DownloadStore.update(id, true) { it.copy(status = Status.QUEUED, error = null, speed = 0.0) }
    }

    private fun pause(id: String) {
        val d = running[id]
        if (d != null) d.pause() else DownloadStore.update(id, true) { if (it.isActive) it.copy(status = Status.PAUSED, speed = 0.0) else it }
    }

    private fun cancel(id: String) {
        val d = running[id]
        if (d != null) d.cancel() else {
            DownloadStore.stagingFile(id).delete(); DownloadStore.checkpointFile(id).delete()
            DownloadStore.update(id, true) { it.copy(status = Status.CANCELLED, speed = 0.0, downloaded = 0, segments = emptyList()) }
        }
    }

    @Synchronized
    private fun pump() {
        val queued = DownloadStore.items.value.filter { it.status == Status.QUEUED && !running.containsKey(it.id) }.sortedBy { it.createdAt }
        for (item in queued) {
            if (running.size >= MAX_PARALLEL_DOWNLOADS) break
            start(item)
        }
        if (running.isEmpty() && DownloadStore.items.value.none { it.status == Status.QUEUED }) stopEverything()
        else refreshNotification(force = true)
    }

    private fun start(item: DownloadItem) {
        val id = item.id
        val spec = DownloadSpec(item.url, DownloadStore.stagingFile(id), DownloadStore.checkpointFile(id), item.connections)
        val started = System.currentTimeMillis()
        val dl = PrismDownload(PrismApp.http, spec, object : DownloadListener {
            override fun onInfo(info: RemoteInfo) {
                DownloadStore.update(id, true) {
                    it.copy(status = Status.DOWNLOADING, total = info.total, resumable = info.acceptsRanges,
                        fileName = if (it.userNamed || it.speedTest) it.fileName else info.fileName,
                        mimeType = Exporter.mimeFor(if (it.userNamed) it.fileName else info.fileName, info.contentType))
                }
            }
            override fun onProgress(progress: Progress) {
                DownloadStore.update(id) {
                    it.copy(downloaded = progress.downloaded, total = progress.total ?: it.total, speed = progress.bytesPerSecond,
                        etaSeconds = progress.etaSeconds, activeConnections = progress.activeConnections,
                        connectionTarget = progress.connectionTarget, segments = progress.segments, status = Status.DOWNLOADING)
                }
                refreshNotification()
            }
        })
        running[id] = dl
        DownloadStore.update(id, true) { it.copy(status = Status.CONNECTING) }
        pool.execute {
            val result = try { dl.run() } catch (t: Throwable) { DownloadResult.Failed(t.message ?: "error", true) }
            onFinished(id, result, started)
        }
    }

    private fun onFinished(id: String, result: DownloadResult, started: Long) {
        when (result) {
            is DownloadResult.Completed -> {
                val item = DownloadStore.get(id)
                val secs = (System.currentTimeMillis() - started) / 1000.0
                val avg = if (secs > 0) result.bytes / secs else null
                if (item == null) {
                    DownloadStore.stagingFile(id).delete()
                } else if (item.speedTest) {
                    DownloadStore.stagingFile(id).delete()
                    DownloadStore.update(id, true) { it.copy(status = Status.COMPLETED, speed = 0.0, downloaded = result.bytes, total = result.bytes, avgSpeed = avg, finishedAt = System.currentTimeMillis(), activeConnections = 0) }
                } else {
                    DownloadStore.update(id) { it.copy(status = Status.SAVING, speed = 0.0, activeConnections = 0) }
                    try {
                        val mime = item.mimeType ?: Exporter.mimeFor(item.fileName, null)
                        val uri = Exporter.export(this, DownloadStore.stagingFile(id), item.fileName, mime)
                        DownloadStore.update(id, true) { it.copy(status = Status.COMPLETED, downloaded = result.bytes, total = result.bytes, avgSpeed = avg, finishedAt = System.currentTimeMillis(), savedUri = uri.toString(), mimeType = mime) }
                        notifyDone(item.fileName, uri, mime, id)
                    } catch (e: Exception) {
                        DownloadStore.update(id, true) { it.copy(status = Status.FAILED, error = "Could not save to Downloads: " + e.message) }
                    }
                }
            }
            DownloadResult.Paused -> DownloadStore.update(id, true) { it.copy(status = Status.PAUSED, speed = 0.0, activeConnections = 0, etaSeconds = null) }
            DownloadResult.Cancelled -> DownloadStore.update(id, true) { it.copy(status = Status.CANCELLED, speed = 0.0, activeConnections = 0, downloaded = 0, segments = emptyList()) }
            is DownloadResult.Failed -> DownloadStore.update(id, true) { it.copy(status = Status.FAILED, error = result.message, resumable = result.resumable, speed = 0.0, activeConnections = 0) }
        }
        running.remove(id)
        pump()
    }

    private fun notifyDone(name: String, uri: Uri, mime: String, id: String) {
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(this, id.hashCode(), Intent.createChooser(open, name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(this, PrismApp.CH_DONE)
            .setSmallIcon(R.drawable.ic_stat_prism).setContentTitle(name).setContentText("Saved to Downloads/Prism")
            .setContentIntent(pi).setAutoCancel(true).build()
        runCatching { nm.notify(id.hashCode(), n) }
    }

    private fun refreshNotification(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotify < 1000) return
        lastNotify = now
        runCatching { nm.notify(NOTIF_ID, buildNotification()) }
    }

    private fun buildNotification(): Notification {
        val active = DownloadStore.items.value.filter { it.isActive }
        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(this, PrismApp.CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_prism).setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setContentIntent(openApp).setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (active.size == 1) {
            val it = active[0]
            val pct = it.fraction?.let { f -> (f * 100).toInt() }
            b.setContentTitle(it.fileName)
                .setContentText(listOfNotNull(pct?.let { p -> "$p%" }, Format.speed(it.speed), it.etaSeconds?.let { e -> Format.eta(e) + " left" }).joinToString(" \u00b7 "))
            if (pct != null) b.setProgress(100, pct, false) else b.setProgress(0, 0, true)
            b.addAction(0, "Pause", actionIntent(ACTION_PAUSE, it.id))
            b.addAction(0, "Cancel", actionIntent(ACTION_CANCEL, it.id))
        } else {
            val total = active.sumOf { it.speed }
            b.setContentTitle(if (active.isEmpty()) "Prism" else active.size.toString() + " downloads")
                .setContentText(if (active.isEmpty()) "Starting\u2026" else Format.speed(total))
                .setProgress(0, 0, active.isNotEmpty())
            if (active.isNotEmpty()) b.addAction(0, "Pause all", actionIntent(ACTION_PAUSE_ALL, null))
        }
        return b.build()
    }

    private fun actionIntent(action: String, id: String?): PendingIntent {
        val i = Intent(this, DownloadService::class.java).setAction(action).putExtra(EXTRA_ID, id)
        return PendingIntent.getService(this, (action + id).hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun stopEverything() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 dataSync time limit: pause cleanly (checkpoints keep every byte).
        running.values.forEach { it.pause() }
    }

    override fun onDestroy() {
        running.values.forEach { it.pause() }
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "start"
        const val ACTION_PAUSE = "pause"
        const val ACTION_CANCEL = "cancel"
        const val ACTION_PAUSE_ALL = "pause_all"
        const val EXTRA_ID = "id"
        const val NOTIF_ID = 1001
        const val MAX_PARALLEL_DOWNLOADS = 3

        fun send(context: Context, action: String, id: String?) {
            val i = Intent(context, DownloadService::class.java).setAction(action).putExtra(EXTRA_ID, id)
            ContextCompat.startForegroundService(context, i)
        }
    }
}

object Format {
    fun bytes(b: Long): String {
        if (b < 1024) return "$b B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = b / 1024.0
        var i = 0
        while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
        return String.format(java.util.Locale.US, if (v >= 100) "%.0f %s" else "%.1f %s", v, units[i])
    }
    fun speed(bps: Double): String = bytes(bps.toLong()) + "/s"
    fun eta(s: Long): String = when {
        s >= 3600 -> String.format(java.util.Locale.US, "%dh %02dm", s / 3600, (s % 3600) / 60)
        s >= 60 -> String.format(java.util.Locale.US, "%dm %02ds", s / 60, s % 60)
        else -> s.toString() + "s"
    }
}
