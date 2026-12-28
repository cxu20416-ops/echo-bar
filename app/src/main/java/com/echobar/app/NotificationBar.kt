package com.echobar.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat

class NotificationBar(private val service: CaptureService) :
    android.content.ContextWrapper(service) {
    private val CHANNEL_ID = "echobar_capture"
    private val NOTIF_ID = 2001
    private val ACTION_UNLOCK = CaptureService.ACTION_UNLOCK
    private val ACTION_STOP = CaptureService.ACTION_STOP

    fun show(internal: Boolean, label: String) {
        createNotificationChannel()
        startForegroundCompat(internal, !internal, label)
    }

    private fun startForegroundCompat(
        withMediaProjection: Boolean,
        hasMicPerm: Boolean,
        label: String,
    ) {
        val pendingFlags =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
        val openApp =
            PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), pendingFlags)
        val unlockPending =
            PendingIntent.getService(
                this,
                3,
                Intent(this, CaptureService::class.java).apply { action = ACTION_UNLOCK },
                pendingFlags,
            )
        val stopPending =
            PendingIntent.getService(
                this,
                2,
                Intent(this, CaptureService::class.java).apply { action = ACTION_STOP },
                pendingFlags,
            )

        val notif: Notification =
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(label)
                .setOngoing(true)
                .setContentIntent(openApp)
                .addAction(0, "解锁", unlockPending)
                .addAction(0, getString(R.string.notif_action_stop), stopPending)
                .build()

        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                var type = 0
                if (hasMicPerm) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                if (withMediaProjection)
                    type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                if (type != 0) service.startForeground(NOTIF_ID, notif, type)
                else service.startForeground(NOTIF_ID, notif)
            }

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && withMediaProjection -> {
                service.startForeground(
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
                )
            }

            else -> service.startForeground(NOTIF_ID, notif)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch =
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                )
            nm.createNotificationChannel(ch)
        }
    }
}
