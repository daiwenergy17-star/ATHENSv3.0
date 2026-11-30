package com.example.core.proactive

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.AthensApplication

class ProactiveEngineWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? AthensApplication ?: return Result.failure()
        val settings = runCatching { app.container.preferences.currentSettings() }.getOrNull()
            ?: return Result.retry()
        if (!settings.proactiveAlertsEnabled) return Result.success()

        val battery = applicationContext.registerReceiver(null, IntentFilterCompat.batteryChanged())
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        if (level >= 0 && scale > 0) {
            val percent = (level * 100 / scale).coerceIn(0, 100)
            val status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            if (percent < 20 && !charging) {
                ProactiveAlertBus.publish("battery-low", "แบตเตอรี่เหลือ $percent% ควรเชื่อมต่อที่ชาร์จ", 45L * 60L * 1000L)
            }
            if (status == BatteryManager.BATTERY_STATUS_FULL) {
                ProactiveAlertBus.publish("battery-full", "แบตเตอรี่ชาร์จเต็มแล้ว", 2L * 60L * 60L * 1000L, speak = false)
            }
        }

        val ingestor = app.container.calendarContextIngestor
        if (ingestor.hasCalendarPermission()) {
            ingestor.ingestCalendarContext()
        }
        if (ingestor.hasLocationPermission()) {
            ingestor.latestLocationSummary()
        }
        return Result.success()
    }
}

private object IntentFilterCompat {
    fun batteryChanged() = android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)
}
