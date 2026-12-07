package com.ovipaul.securityrecorder

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

object QuickControlNotification {
    const val NOTIFICATION_ID = 7100
    private const val CHANNEL_ID = "safety_quick_start"

    fun show(context: Context) {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return

        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Lock-screen recording shortcut", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "A visible Start Recording shortcut for the lock screen"
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
            )
        }

        val startIntent = PendingIntent.getBroadcast(
            context, 7100,
            Intent(context, RecorderActionReceiver::class.java).setAction(RecorderService.ACTION_START),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = PendingIntent.getActivity(
            context, 7101, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            Notification.Builder(context, CHANNEL_ID) else Notification.Builder(context)
        val notification = builder
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("SAFETY RECORDER")
            .setContentText("Tap START RECORDING to begin from your lock screen")
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_play, "START RECORDING", startIntent).build())
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }
}

class RecorderActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != RecorderService.ACTION_START) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val open = PendingIntent.getActivity(
                context, 7102, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                Notification.Builder(context, "safety_quick_start") else Notification.Builder(context)
            context.getSystemService(NotificationManager::class.java).notify(
                QuickControlNotification.NOTIFICATION_ID,
                builder.setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Safety Recorder")
                    .setContentText("Open the app and allow microphone permission first")
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
            )
            return
        }
        val serviceIntent = Intent(context, RecorderService::class.java).setAction(RecorderService.ACTION_START)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(serviceIntent)
            else context.startService(serviceIntent)
        } catch (_: Exception) {
            // Android may block background starts on some device/OS configurations.
        }
    }
}
