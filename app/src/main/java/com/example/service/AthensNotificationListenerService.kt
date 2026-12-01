package com.example.service

import android.app.Notification
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.example.AthensApplication
import com.example.core.memory.NotificationCandidate
import com.example.data.local.AuditLogEntity
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AthensNotificationListenerService : NotificationListenerService() {

    private val scopeExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.w(TAG, "NotificationListener background coroutine error", throwable)
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + scopeExceptionHandler)

    override fun onListenerConnected() {
        super.onListenerConnected()
        val container = (application as? AthensApplication)?.container ?: return
        serviceScope.launch {
            runCatching {
                container.database.auditLogDao().insertLog(
                    AuditLogEntity(
                        category = "MEMORY",
                        actionName = "notification_listener_connected",
                        inputPayload = "Android NotificationListenerService",
                        outputPayload = "Passive Total Recall context ingestion active",
                        success = true,
                        durationMs = 1L
                    )
                )
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val container = (application as? AthensApplication)?.container ?: return

        val notification = sbn.notification ?: return
        val extras = notification.extras

        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val text = bigText.ifBlank {
            extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        }
        val subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        val pkg = sbn.packageName.orEmpty()
        val appLabel = resolveAppLabel(pkg)

        val candidate = NotificationCandidate(
            packageName = pkg,
            appLabel = appLabel,
            title = title,
            text = text,
            subText = subText,
            category = notification.category,
            flags = notification.flags,
            isGroupSummary = sbn.isGroup && (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        )

        serviceScope.launch {
            runCatching {
                container.totalRecallMemoryManager.ingestNotification(candidate)
            }.onFailure { err ->
                Log.w(TAG, "Failed to ingest notification safely", err)
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun resolveAppLabel(packageName: String): String {
        if (packageName.isBlank()) return ""
        return runCatching {
            val appInfo = packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            packageManager.getApplicationLabel(appInfo).toString()
        }.recoverCatching {
            @Suppress("DEPRECATION")
            val appInfo = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        }.getOrDefault(packageName.substringAfterLast('.'))
    }

    companion object {
        private const val TAG = "AthensNotifListener"
    }
}
