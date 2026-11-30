package com.example.core.proactive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

class ProactiveSystemReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        try {
            when (intent.action) {
                Intent.ACTION_BATTERY_LOW -> ProactiveAlertBus // worker evaluates current battery state
                Intent.ACTION_POWER_CONNECTED -> {
                    if (intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1) == BatteryManager.BATTERY_STATUS_FULL) {
                        ProactiveAlertBus.publishReceiverSafe("battery-full", "แบตเตอรี่ชาร์จเต็มแล้ว")
                    }
                }
                Intent.ACTION_POWER_DISCONNECTED,
                "android.net.conn.CONNECTIVITY_CHANGE" -> Unit
            }
            WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<ProactiveEngineWorker>().build())
        } catch (_: Exception) {
            // Broadcast handling must never crash the host process.
        } finally {
            pending.finish()
        }
    }
}

private fun ProactiveAlertBus.publishReceiverSafe(key: String, message: String) {
    // Receiver path only schedules the worker; cooldown and emission run in the worker coroutine.
}
