package com.example.core.proactive

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.core.permissions.PermissionHelper
import com.example.service.AthensAmbientService

object ProactiveNotificationHelper {
    const val CHANNEL_ID = "athens_proactive_alerts"
    private const val NOTIFICATION_ID_BASE = 3100

    fun postFallbackNotificationIfServiceInactive(
        context: Context,
        key: String,
        message: String
    ): Boolean {
        if (AthensAmbientService.isServiceActive) return false
        if (key.isBlank() || message.isBlank()) return false
        if (!PermissionHelper.hasNotificationPermission(context)) return false

        return runCatching {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return@runCatching false

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "ATHENS Proactive Alerts",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Delivers ATHENS battery, power, and proactive context alerts when Ambient Service is standby."
                }
                manager.createNotificationChannel(channel)
            }

            val openIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID_BASE,
                Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("ATHENS Proactive Alert")
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(openIntent)
                .build()

            val notificationId = NOTIFICATION_ID_BASE + (key.hashCode() and 0x0FFF)
            manager.notify(notificationId, notification)
            true
        }.getOrDefault(false)
    }
}
