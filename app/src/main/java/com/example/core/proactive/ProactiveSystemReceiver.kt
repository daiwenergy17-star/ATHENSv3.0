package com.example.core.proactive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class ProactiveSystemReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in SUPPORTED_ACTIONS) return
        val action = intent.action
        val powerAlert = when (action) {
            Intent.ACTION_POWER_CONNECTED -> "เชื่อมต่อสายชาร์จแล้ว"
            Intent.ACTION_POWER_DISCONNECTED -> "ถอดสายชาร์จแล้ว"
            else -> null
        }
        if (powerAlert != null) {
            val alertKey = if (action == Intent.ACTION_POWER_CONNECTED) "power-connected" else "power-disconnected"
            val pendingResult = goAsync()
            val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
            CoroutineScope(Dispatchers.Default + exceptionHandler).launch {
                try {
                    val alertsEnabled = runCatching {
                        (context.applicationContext as? com.example.AthensApplication)
                            ?.container?.preferences?.currentSettings()?.proactiveAlertsEnabled
                    }.getOrNull() ?: true
                    if (!alertsEnabled) return@launch
                    val published = ProactiveAlertBus.publish(
                        key = alertKey,
                        message = powerAlert,
                        cooldownMs = 5_000L
                    )
                    if (published) {
                        ProactiveNotificationHelper.postFallbackNotificationIfServiceInactive(
                            context = context,
                            key = alertKey,
                            message = powerAlert
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Prevent background broadcast failures from propagating uncaught exceptions
                } finally {
                    runCatching { pendingResult.finish() }
                }
            }
        }
        runCatching {
            val request = OneTimeWorkRequestBuilder<ProactiveEngineWorker>()
                .setInputData(workDataOf(ProactiveEngineWorker.KEY_TRIGGER_ACTION to action))
                .build()
            WorkManager.getInstance(context).enqueue(request)
        }
    }

    companion object {
        val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BATTERY_LOW,
            Intent.ACTION_POWER_CONNECTED,
            Intent.ACTION_POWER_DISCONNECTED,
            "android.net.conn.CONNECTIVITY_CHANGE"
        )
    }
}
