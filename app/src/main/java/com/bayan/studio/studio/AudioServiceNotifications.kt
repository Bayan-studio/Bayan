package com.bayan.studio.studio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build

internal fun Context.createAudioChannel(id: String, title: String, detail: String? = null) {
    if (Build.VERSION.SDK_INT >= 26) {
        val channel = NotificationChannel(id, title, NotificationManager.IMPORTANCE_LOW)
        channel.description = detail
        channel.setSound(null, null)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }
}

@Suppress("DEPRECATION")
internal fun Context.audioNotification(channel: String): Notification.Builder =
    if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel)
    else Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)

internal fun Service.startAudioForeground(id: Int, notification: Notification) {
    if (Build.VERSION.SDK_INT >= 29) startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    else startForeground(id, notification)
}
