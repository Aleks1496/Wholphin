package com.github.damontecres.wholphin.api.homemedia

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder

class ExternalStreamService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channel = "core_extern"
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, "Внешний плеер", NotificationManager.IMPORTANCE_LOW),
            )
            Notification.Builder(this, channel)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        startForeground(8271, builder.setContentTitle("Видео во внешнем плеере")
            .setSmallIcon(android.R.drawable.ic_media_play).setOngoing(true).build())
        return START_NOT_STICKY
    }
}
