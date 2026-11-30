package com.example.core.automation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.os.SystemClock
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class SystemIntentController(
    private val context: Context,
    private val auditLogDao: AuditLogDao
) {
    suspend fun dialPhone(phoneNumber: String): String =
        launchAudited("dial_phone", "phone=[REDACTED]") { SystemIntentFactory.dialPhone(phoneNumber) }

    suspend fun sendSms(phoneNumber: String, message: String): String =
        launchAudited("send_sms", "phone=[REDACTED],message=[REDACTED]") {
            SystemIntentFactory.sendSms(phoneNumber, message)
        }

    suspend fun openNavigation(destination: String): String =
        launchAudited("open_navigation", "destination=" + destination.take(100)) {
            SystemIntentFactory.openNavigation(destination)
        }

    suspend fun setAlarm(hour: Int, minute: Int, label: String): String =
        launchAudited("set_alarm", "hour=$hour,minute=$minute,label=" + label.take(80)) {
            SystemIntentFactory.setAlarm(hour, minute, label)
        }

    suspend fun createCalendarEvent(title: String, beginMillis: Long, endMillis: Long): String =
        launchAudited("create_calendar_event", "title=" + title.take(80) + ",begin=$beginMillis,end=$endMillis") {
            SystemIntentFactory.createCalendarEvent(title, beginMillis, endMillis)
        }

    private suspend fun launchAudited(action: String, safeInput: String, buildIntent: () -> Intent): String {
        val start = SystemClock.elapsedRealtime()
        val result = runCatching {
            val intent = buildIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            buildJsonObject {
                put("success", true)
                put("action", action)
                put("intentAction", intent.action.orEmpty())
            }.toString()
        }.getOrElse { error ->
            buildJsonObject {
                put("success", false)
                put("action", action)
                put("error", error.localizedMessage ?: "Unable to launch Android intent")
            }.toString()
        }
        auditLogDao.insertLog(
            AuditLogEntity(
                category = "OS_INTENT",
                actionName = action,
                inputPayload = safeInput.take(300),
                outputPayload = result.take(900),
                success = result.contains("\"success\":true"),
                durationMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            )
        )
        return result
    }
}

internal object SystemIntentFactory {
    fun dialPhone(phoneNumber: String): Intent {
        require(phoneNumber.isNotBlank()) { "Phone number is required" }
        return Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phoneNumber.trim(), null))
    }

    fun sendSms(phoneNumber: String, message: String): Intent {
        require(phoneNumber.isNotBlank()) { "Phone number is required" }
        return Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", phoneNumber.trim(), null))
            .putExtra("sms_body", message)
    }

    fun openNavigation(destination: String): Intent {
        require(destination.isNotBlank()) { "Navigation destination is required" }
        return Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(destination.trim())))
    }

    fun setAlarm(hour: Int, minute: Int, label: String): Intent {
        require(hour in 0..23) { "Alarm hour must be between 0 and 23" }
        require(minute in 0..59) { "Alarm minute must be between 0 and 59" }
        return Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
    }

    fun createCalendarEvent(title: String, beginMillis: Long, endMillis: Long): Intent {
        require(title.isNotBlank()) { "Calendar event title is required" }
        require(beginMillis > 0L && endMillis > beginMillis) { "Calendar event time range is invalid" }
        return Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginMillis)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMillis)
    }
}
