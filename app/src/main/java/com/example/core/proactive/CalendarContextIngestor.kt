package com.example.core.proactive

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.example.core.memory.TotalRecallMemoryManager
import java.util.Calendar

data class CalendarAgendaItem(val title: String, val beginAt: Long, val endAt: Long)

class CalendarContextIngestor(
    private val context: Context,
    private val memoryManager: TotalRecallMemoryManager
) {
    fun hasCalendarPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    suspend fun upcomingEvents(now: Long = System.currentTimeMillis()): Result<List<CalendarAgendaItem>> {
        if (!hasCalendarPermission()) return Result.failure(SecurityException(CALENDAR_PERMISSION_GUIDANCE))
        return runCatching {
            val start = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
            val end = start + 2L * 24L * 60L * 60L * 1000L
            val projection = arrayOf(CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND)
            val selection = "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} < ? AND ${CalendarContract.Events.DELETED}=0"
            val result = mutableListOf<CalendarAgendaItem>()
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI, projection, selection,
                arrayOf(start.toString(), end.toString()),
                "${CalendarContract.Events.DTSTART} ASC"
            )?.use { cursor ->
                val titleIndex = cursor.getColumnIndexOrThrow(CalendarContract.Events.TITLE)
                val beginIndex = cursor.getColumnIndexOrThrow(CalendarContract.Events.DTSTART)
                val endIndex = cursor.getColumnIndexOrThrow(CalendarContract.Events.DTEND)
                while (cursor.moveToNext() && result.size < 40) {
                    val title = cursor.getString(titleIndex).orEmpty().take(120)
                    val begin = cursor.getLong(beginIndex)
                    val finish = if (cursor.isNull(endIndex)) begin else cursor.getLong(endIndex)
                    if (title.isNotBlank()) result += CalendarAgendaItem(title, begin, finish)
                }
            }
            result
        }
    }

    suspend fun ingestCalendarContext(): String {
        val events = upcomingEvents().getOrElse { return if (it is SecurityException) CALENDAR_PERMISSION_GUIDANCE else "อ่านปฏิทินไม่สำเร็จ: ${it.localizedMessage ?: "เกิดข้อผิดพลาด"}" }
        events.forEach { event ->
            memoryManager.saveManualOrSystemMemory(
                title = "Calendar: ${event.title}",
                content = "นัดหมาย ${event.title}; เริ่ม ${event.beginAt}; สิ้นสุด ${event.endAt}",
                sourceType = "CALENDAR",
                sourceAppLabel = "Calendar",
                tags = "calendar,appointment",
                importance = 3
            )
            val remaining = event.beginAt - System.currentTimeMillis()
            if (remaining in 0..30L * 60L * 1000L) {
                ProactiveAlertBus.publish(
                    key = "calendar:${event.beginAt}:${event.title.hashCode()}",
                    message = "อีกไม่เกิน 30 นาทีจะถึงนัดหมาย ${event.title}",
                    cooldownMs = 6L * 60L * 60L * 1000L
                )
            }
        }
        return "พบรายการนัดหมาย ${events.size} รายการในวันนี้และพรุ่งนี้"
    }

    suspend fun latestLocationSummary(): String {
        if (!hasLocationPermission()) return LOCATION_PERMISSION_GUIDANCE
        return runCatching {
            val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            val location = providers.mapNotNull { provider ->
                try { manager.getLastKnownLocation(provider) } catch (_: SecurityException) { null }
            }.maxByOrNull(Location::getTime) ?: return "ยังไม่มีพิกัดล่าสุดในอุปกรณ์"
            val summary = "พิกัดล่าสุดโดยประมาณ: lat=${"%.5f".format(location.latitude)}, lon=${"%.5f".format(location.longitude)}, ageMs=${(System.currentTimeMillis() - location.time).coerceAtLeast(0L)}"
            memoryManager.saveManualOrSystemMemory(
                title = "Last known location",
                content = summary,
                sourceType = "LOCATION",
                sourceAppLabel = "Android Location",
                tags = "location,coarse",
                importance = 1
            )
            summary
        }.getOrElse { "อ่านพิกัดล่าสุดไม่สำเร็จ: ${it.localizedMessage ?: "เกิดข้อผิดพลาด"}" }
    }

    companion object {
        const val CALENDAR_PERMISSION_GUIDANCE = "ยังไม่ได้รับสิทธิ์อ่านปฏิทิน โปรดอนุญาต READ_CALENDAR ในการตั้งค่า ATHENS"
        const val LOCATION_PERMISSION_GUIDANCE = "ยังไม่ได้รับสิทธิ์ตำแหน่งโดยประมาณ โปรดอนุญาต ACCESS_COARSE_LOCATION ในการตั้งค่า ATHENS"
    }
}
