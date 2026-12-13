package com.goeh8080.prism.android

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.goeh8080.prism.engine.PrismEngine

class PrismApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DownloadStore.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, "Active downloads", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Progress of running downloads"; setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT))
    }

    companion object {
        const val CH_PROGRESS = "progress"
        const val CH_DONE = "done"
        val http by lazy { PrismEngine.newClient() }
    }
}
