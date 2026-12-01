package com.example.core.proactive

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.AthensApplication

class ProactiveEngineWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        return try {
            val app = applicationContext as? AthensApplication ?: return Result.failure()
            val settings = runCatching { app.container.preferences.currentSettings() }.getOrNull()
                ?: return Result.retry()
            if (!settings.proactiveAlertsEnabled) return Result.success()

            when (inputData.getString(KEY_TRIGGER_ACTION)) {
                Intent.ACTION_POWER_CONNECTED -> publishWithFallback(
                    key = "power-connected",
                    message = "เชื่อมต่อสายชาร์จแล้ว",
                    cooldownMs = 5_000L
                )
                Intent.ACTION_POWER_DISCONNECTED -> publishWithFallback(
                    key = "power-disconnected",
                    message = "ถอดสายชาร์จแล้ว",
                    cooldownMs = 5_000L
                )
            }

            val batteryIntent = applicationContext.registerReceiver(null, IntentFilterCompat.batteryChanged())
                ?: return Result.retry()
            val level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level >= 0 && scale > 0) {
                val percent = (level * 100 / scale).coerceIn(0, 100)
                val status = batteryIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
                if (percent < 20 && !charging) {
                    publishWithFallback("battery-low", "แบตเตอรี่เหลือ $percent% ควรเชื่อมต่อที่ชาร์จ", 45L * 60L * 1000L)
                }
                if (status == BatteryManager.BATTERY_STATUS_FULL) {
                    publishWithFallback("battery-full", "แบตเตอรี่ชาร์จเต็มแล้ว", 2L * 60L * 60L * 1000L, speak = false)
                }
            }

            val ingestor = app.container.calendarContextIngestor
            if (ingestor.hasCalendarPermission()) {
                ingestor.ingestCalendarContext()
            }
            if (ingestor.hasLocationPermission()) {
                ingestor.latestLocationSummary()
            }
            val connectivity = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val activeNetwork = connectivity.activeNetwork
            val capabilities = activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
            val online = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            app.container.totalRecallMemoryManager.saveManualOrSystemMemory(
                title = "Network connectivity",
                content = if (online) "Network appears online" else "Network appears offline",
                sourceType = "NETWORK",
                sourceAppLabel = "Android Connectivity",
                tags = "network,status",
                importance = 1
            )
            Result.success()
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Throwable) {
            Result.retry()
        }
    }

    private suspend fun publishWithFallback(
        key: String,
        message: String,
        cooldownMs: Long,
        speak: Boolean = true
    ) {
        val published = ProactiveAlertBus.publish(
            key = key,
            message = message,
            cooldownMs = cooldownMs,
            speak = speak
        )
        if (published) {
            ProactiveNotificationHelper.postFallbackNotificationIfServiceInactive(
                context = applicationContext,
                key = key,
                message = message
            )
        }
    }

    companion object {
        const val KEY_TRIGGER_ACTION = "proactive_trigger_action"
    }
}

private object IntentFilterCompat {
    fun batteryChanged() = android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)
}
