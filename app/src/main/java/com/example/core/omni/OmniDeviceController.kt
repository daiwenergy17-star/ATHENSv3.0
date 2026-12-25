package com.example.core.omni

import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.example.core.automation.CrossAppAutomationController
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.service.AthensAccessibilityService
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun shellSingleQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

internal fun buildTermuxApiCommand(action: String, arg: String): String? = when (action.trim().lowercase()) {
    "battery" -> "termux-battery-status"
    "torch" -> if (arg.trim().equals("on", ignoreCase = true)) "termux-torch on" else "termux-torch off"
    "vibrate" -> "termux-vibrate -d 300"
    "clipboard_get" -> "termux-clipboard-get"
    "clipboard_set" -> "termux-clipboard-set " + shellSingleQuote(arg)
    "tts_speak" -> "termux-tts-speak " + shellSingleQuote(arg)
    "notification" -> "termux-notification --title 'ATHENS' --content " + shellSingleQuote(arg)
    else -> null
}

class OmniDeviceController(
    @Suppress("unused") private val context: android.content.Context,
    private val auditLogDao: AuditLogDao,
    private val automationController: CrossAppAutomationController? = null,
    private val systemShellBridge: SystemShellBridge? = null,
    private val telemetryCollector: DeviceTelemetryCollector? = null
) {
    suspend fun typeTextOnScreen(text: String, submit: Boolean = false): String {
        val start = SystemClock.elapsedRealtime()
        var typed = false
        val service = AthensAccessibilityService.current()
        if (service != null && text.isNotEmpty()) {
            val root = runCatching { service.rootInActiveWindow }.getOrNull()
            val node = root?.let { findEditableNode(it) }
            if (node != null) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                typed = runCatching {
                    node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                }.getOrDefault(false)
                if (typed && submit) sendEnter(node)
            }
        }
        if (!typed) {
            val fallback = automationController?.performAction("inputText", text = text)?.getOrNull()
            typed = fallback?.contains("\"success\":true") == true
            if (typed && submit) sendEnter(null)
        }
        val output = buildJsonObject {
            put("success", typed)
            put("action", "type_text_on_screen")
            put("textLength", text.length)
            put("submitted", submit)
            if (!typed) put("error", "Unable to type text: Accessibility Service unavailable or no editable field")
        }.toString()
        audit("type_text_on_screen", "text=[REDACTED],submit=$submit", output, typed, start)
        return output
    }

    suspend fun tapElementByText(targetText: String): String {
        val start = SystemClock.elapsedRealtime()
        val target = targetText.trim()
        if (target.isEmpty()) return """{"success":false,"action":"tap_element_by_text","error":"targetText is required"}"""
        val output = runCatching {
            if (automationController != null) {
                automationController.performAction("clickByText", query = target).getOrElse { err ->
                    """{"success":false,"action":"tap_element_by_text","error":"${err.localizedMessage ?: "tap failed"}"}"""
                }
            } else {
                val service = AthensAccessibilityService.current()
                    ?: return@runCatching """{"success":false,"action":"tap_element_by_text","available":false,"error":"Accessibility Service unavailable"}"""
                val root = service.rootInActiveWindow
                    ?: return@runCatching """{"success":false,"action":"tap_element_by_text","error":"No active window"}"""
                val node = findNodeByText(root, target)
                    ?: return@runCatching """{"success":false,"action":"tap_element_by_text","error":"Element not found"}"""
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val ok = service.dispatchTap(rect.centerX().toFloat(), rect.centerY().toFloat())
                """{"success":$ok,"action":"tap_element_by_text","target":"${target.take(80)}"}"""
            }
        }.getOrElse { err ->
            """{"success":false,"action":"tap_element_by_text","error":"${err.localizedMessage ?: "tap failed"}"}"""
        }
        audit("tap_element_by_text", "target=${target.take(80)}", output, output.contains("\"success\":true"), start)
        return output
    }

    suspend fun termuxApiAction(action: String, arg: String = "", timeoutMs: Long = 5000L): String {
        val start = SystemClock.elapsedRealtime()
        val cleanAction = action.trim().lowercase()
        val command = buildTermuxApiCommand(cleanAction, arg)
            ?: return """{"success":false,"action":"${cleanAction.take(40)}","error":"Unsupported termux action"}"""
        val result = runCatching {
            systemShellBridge?.executeCommand(command, modeRaw = "AUTO", timeoutMs = timeoutMs.coerceIn(1000L, 20_000L))
        }.getOrNull()
        val output = if (result != null && result.success && result.stdout.isNotBlank()) {
            buildJsonObject {
                put("success", true)
                put("action", cleanAction)
                put("output", result.stdout.trim().take(1500))
                put("mode", result.modeUsed.name)
            }.toString()
        } else if (cleanAction == "battery") {
            val snapshot = telemetryCollector?.capture()
            if (snapshot != null) {
                buildJsonObject {
                    put("success", true)
                    put("action", "battery")
                    put("fallback", "telemetry")
                    put("batteryPercent", snapshot.batteryPercent)
                    put("isCharging", snapshot.isCharging)
                    put("batteryTempCelsius", snapshot.batteryTempCelsius)
                }.toString()
            } else {
                """{"success":false,"action":"battery","available":false,"error":"termux-api unavailable and telemetry unavailable"}"""
            }
        } else {
            buildJsonObject {
                put("success", false)
                put("action", cleanAction)
                put("available", false)
                put("error", "termux-api unavailable (install Termux:API + termux-api package). ${result?.stderr.orEmpty().trim().take(200)}")
            }.toString()
        }
        audit("termux_api_action", "action=$cleanAction", output, output.contains("\"success\":true"), start)
        return output
    }

    suspend fun delegateToOpenCode(task: String, timeoutMs: Long = 15000L): String {
        val start = SystemClock.elapsedRealtime()
        val cleanTask = task.trim()
        if (cleanTask.isEmpty()) return """{"success":false,"error":"task is required"}"""
        val command = "cd /sdcard/OpenCode/workspace/repos && opencode run " + shellSingleQuote(cleanTask)
        val result = runCatching {
            systemShellBridge?.executeCommand(command, modeRaw = "AUTO", timeoutMs = timeoutMs.coerceIn(15_000L, 30_000L))
        }.getOrNull()
        val output = if (result != null && result.success && result.stdout.isNotBlank()) {
            buildJsonObject {
                put("success", true)
                put("task", cleanTask.take(200))
                put("output", result.stdout.trim().take(2500))
                put("mode", result.modeUsed.name)
            }.toString()
        } else {
            buildJsonObject {
                put("success", false)
                put("available", false)
                put("error", "OpenCode CLI not reachable in shell bridge")
                put("hint", "Ensure Termux sshd/shell bridge is configured and opencode is on PATH")
                put("stdout", result?.stdout.orEmpty().trim().take(300))
                put("stderr", result?.stderr.orEmpty().trim().take(300))
            }.toString()
        }
        audit("delegate_to_opencode", "task=${cleanTask.take(120)}", output, output.contains("\"success\":true"), start)
        return output
    }

    private suspend fun sendEnter(node: AccessibilityNodeInfo?) {
        val imeEnter = if (node != null && Build.VERSION.SDK_INT >= 30) {
            runCatching {
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }.getOrDefault(false)
        } else false
        if (!imeEnter) {
            runCatching { systemShellBridge?.executeCommand("input keyevent 66", modeRaw = "AUTO", timeoutMs = 2500L) }
        }
    }

    private fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        var fallback: AccessibilityNodeInfo? = null
        while (queue.isNotEmpty() && visited++ < 60) {
            val node = queue.removeFirst()
            if (!node.isPassword && node.isEditable) {
                if (node.isFocused) return node
                if (fallback == null) fallback = node
            }
            for (i in 0 until node.childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                queue.add(child)
            }
        }
        return fallback
    }

    private fun findNodeByText(root: AccessibilityNodeInfo, target: String): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 80) {
            val node = queue.removeFirst()
            if (!node.isPassword) {
                val text = node.text?.toString().orEmpty()
                val desc = node.contentDescription?.toString().orEmpty()
                if (text.contains(target, ignoreCase = true) || desc.contains(target, ignoreCase = true)) return node
            }
            for (i in 0 until node.childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                queue.add(child)
            }
        }
        return null
    }

    private suspend fun audit(actionName: String, input: String, output: String, success: Boolean, start: Long) {
        runCatching {
            auditLogDao.insertLog(AuditLogEntity(
                category = "OMNI",
                actionName = actionName,
                inputPayload = input.take(300),
                outputPayload = output.take(1200),
                success = success,
                durationMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            ))
        }
    }
}
