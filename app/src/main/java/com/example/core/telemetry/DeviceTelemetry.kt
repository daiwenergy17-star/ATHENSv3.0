package com.example.core.telemetry

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import kotlinx.serialization.Serializable

@Serializable
data class DeviceTelemetrySnapshot(
    val deviceModel: String,
    val androidVersion: String,
    val cpuCores: Int,
    val availableRamMb: Long,
    val totalRamMb: Long,
    val ramUsagePercent: Int,
    val isLowMemory: Boolean,
    val freeStorageGb: Double,
    val totalStorageGb: Double,
    val batteryPercent: Int,
    val isCharging: Boolean,
    val batteryTempCelsius: Double,
    val networkStatus: String,
    val isOnline: Boolean,
    val capturedAtMillis: Long = System.currentTimeMillis()
)

class DeviceTelemetryCollector(private val context: Context) {

    fun capture(): DeviceTelemetrySnapshot {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)

        val totalRamMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(1L)
        val availableRamMb = (memInfo.availMem / (1024L * 1024L)).coerceAtLeast(0L)
        val usedPercent = (((totalRamMb - availableRamMb).toDouble() / totalRamMb.toDouble()) * 100.0)
            .toInt()
            .coerceIn(0, 100)

        val statFs = StatFs(context.filesDir.absolutePath)
        val freeStorageGb = statFs.availableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val totalStorageGb = statFs.totalBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)

        val batteryIntent = context.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPercent = if (level >= 0 && scale > 0) (level * 100) / scale else 100

        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val rawTemp = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
        val tempCelsius = rawTemp / 10.0

        val (networkLabel, online) = readNetworkState()

        return DeviceTelemetrySnapshot(
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            cpuCores = Runtime.getRuntime().availableProcessors(),
            availableRamMb = availableRamMb,
            totalRamMb = totalRamMb,
            ramUsagePercent = usedPercent,
            isLowMemory = memInfo.lowMemory,
            freeStorageGb = Math.round(freeStorageGb * 100.0) / 100.0,
            totalStorageGb = Math.round(totalStorageGb * 100.0) / 100.0,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            batteryTempCelsius = tempCelsius,
            networkStatus = networkLabel,
            isOnline = online
        )
    }

    private fun readNetworkState(): Pair<String, Boolean> {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return "UNKNOWN" to false
        val network = cm.activeNetwork ?: return "OFFLINE" to false
        val caps = cm.getNetworkCapabilities(network) ?: return "OFFLINE" to false
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val label = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR_5G_LTE"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
            else -> "OTHER"
        }
        return label to hasInternet
    }
}
