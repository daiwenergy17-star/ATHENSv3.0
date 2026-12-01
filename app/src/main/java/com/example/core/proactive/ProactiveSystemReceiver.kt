package com.example.core.proactive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf

class ProactiveSystemReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in SUPPORTED_ACTIONS) return
        runCatching {
            val request = OneTimeWorkRequestBuilder<ProactiveEngineWorker>()
                .setInputData(workDataOf(ProactiveEngineWorker.KEY_TRIGGER_ACTION to intent.action))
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
