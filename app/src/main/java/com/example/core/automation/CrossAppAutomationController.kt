package com.example.core.automation

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.service.AthensAccessibilityService
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun isSafeUiNode(isPassword: Boolean): Boolean = !isPassword

internal class UiTreeBudget(maxDepth: Int, maxNodes: Int) {
    val maxDepth: Int = maxDepth.coerceIn(1, 8)
    val maxNodes: Int = maxNodes.coerceIn(1, 100)
    var visitedNodes: Int = 0
        private set
    var truncated: Boolean = false
        private set

    fun consume(depth: Int): Boolean {
        if (visitedNodes >= maxNodes || depth > maxDepth) {
            truncated = true
            return false
        }
        visitedNodes++
        return true
    }

    fun markTruncated() { truncated = true }
}

@Serializable
data class UiTreeNode(
    val text: String = "",
    val contentDescription: String = "",
    val className: String = "",
    val bounds: String = "",
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val children: List<UiTreeNode> = emptyList()
)
@Serializable
data class ActiveScreenSnapshot(
    val packageName: String?,
    val appLabel: String?,
    val nodes: List<UiTreeNode>,
    val truncated: Boolean
)

class CrossAppAutomationController(
    private val context: Context,
    private val auditLogDao: AuditLogDao
) {
    private val json = Json { encodeDefaults = true }

    suspend fun readActiveScreenTree(maxDepth: Int = 5, maxNodes: Int = 60): Result<String> =
        audited("read_screen_ui", "maxDepth=$maxDepth,maxNodes=$maxNodes") {
            val service = AthensAccessibilityService.current() ?: return@audited unavailableMessage()
            val root = service.rootInActiveWindow
                ?: return@audited """{"available":false,"message":"No readable active window"}"""
            try {
                val budget = UiTreeBudget(maxDepth, maxNodes)
                fun visit(node: AccessibilityNodeInfo, depth: Int): UiTreeNode? {
                    if (!budget.consume(depth)) return null
                    if (!isSafeUiNode(node.isPassword)) return null
                    val children = ArrayList<UiTreeNode>()
                    if (depth < budget.maxDepth) {
                        for (i in 0 until node.childCount) {
                            if (budget.visitedNodes >= budget.maxNodes) { budget.markTruncated(); break }
                            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                            try { visit(child, depth + 1)?.let(children::add) }
                            finally { releaseNode(child) }
                        }
                    } else if (node.childCount > 0) budget.markTruncated()
                    val rect = android.graphics.Rect()
                    runCatching { node.getBoundsInScreen(rect) }
                    val boundsStr = "${rect.left},${rect.top},${rect.right},${rect.bottom}"
                    return UiTreeNode(
                        text = node.text?.toString()?.take(160).orEmpty(),
                        contentDescription = node.contentDescription?.toString()?.take(160).orEmpty(),
                        className = node.className?.toString()?.take(100).orEmpty(),
                        bounds = boundsStr,
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        children = children
                    )
                }
                json.encodeToString(ActiveScreenSnapshot(
                    packageName = root.packageName?.toString(),
                    appLabel = root.packageName?.toString()?.let(::packageLabel),
                    nodes = listOfNotNull(visit(root, 0)),
                    truncated = budget.truncated
                ))
            } finally { releaseNode(root) }
        }

    suspend fun performAction(action: String, query: String = "", text: String = "", packageName: String = ""): Result<String> {
        val safeInput = if (action == "inputText") "action=inputText,text=[REDACTED]" else
            "action=" + action + ",query=" + query.take(80) + ",package=" + packageName.take(120)
        return audited("cross_app_$action", safeInput) {
            if (action == "openApp") return@audited openApp(packageName.ifBlank { query })
            val service = AthensAccessibilityService.current() ?: return@audited unavailableMessage()
            when (action) {
                "clickByText" -> {
                    require(query.isNotBlank()) { "Target text is required" }
                    val root = service.rootInActiveWindow ?: return@audited """{"success":false,"message":"No active window"}"""
                    val success = try {
                        val node = findNode(root) { isSafeUiNode(it.isPassword) &&
                            (it.text?.toString()?.contains(query, true) == true ||
                             it.contentDescription?.toString()?.contains(query, true) == true) }
                        node?.let {
                            try {
                                val parent = if (it.isClickable) null else it.parent
                                try { (if (it.isClickable) it else parent)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true }
                                finally { releaseNode(parent) }
                            } finally { releaseNode(it) }
                        } ?: false
                    } finally { releaseNode(root) }
                    """{"success":$success,"action":"clickByText"}"""
                }
                "inputText" -> {
                    require(text.isNotEmpty()) { "Input text is empty" }
                    val root = service.rootInActiveWindow ?: return@audited """{"success":false,"message":"No active window"}"""
                    val success = try {
                        val node = findNode(root) { !it.isPassword && it.isEditable && it.isFocused }
                            ?: findNode(root) { !it.isPassword && it.isEditable &&
                                (query.isBlank() || it.text?.toString()?.contains(query, true) == true ||
                                 it.contentDescription?.toString()?.contains(query, true) == true) }
                        node?.let {
                            try {
                                val args = android.os.Bundle().apply {
                                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                                }
                                it.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                            } finally { releaseNode(it) }
                        } ?: false
                    } finally { releaseNode(root) }
                    """{"success":$success,"action":"inputText","textRedacted":true}"""
                }
                "scrollForward", "scrollBackward" -> {
                    val root = service.rootInActiveWindow ?: return@audited """{"success":false,"message":"No active window"}"""
                    val success = try {
                        val node = findNode(root) { it.isScrollable }
                        node?.let {
                            try { it.performAction(if (action == "scrollForward") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) }
                            finally { releaseNode(it) }
                        } ?: false
                    } finally { releaseNode(root) }
                    """{"success":$success,"action":"$action"}"""
                }
                "BACK", "HOME", "RECENTS", "NOTIFICATIONS" -> {
                    val global = when (action) {
                        "BACK" -> AccessibilityService.GLOBAL_ACTION_BACK
                        "HOME" -> AccessibilityService.GLOBAL_ACTION_HOME
                        "RECENTS" -> AccessibilityService.GLOBAL_ACTION_RECENTS
                        else -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                    }
                    """{"success":${service.performGlobalAction(global)},"action":"$action"}"""
                }
                else -> error("Unsupported automation action: $action")
            }
        }
    }

    suspend fun tapCoordinates(x: Float, y: Float, durationMs: Long = 80L): Result<String> =
        audited("tap_screen_coordinates", "x=$x,y=$y,durationMs=$durationMs") {
            val service = AthensAccessibilityService.current() ?: return@audited unavailableMessage()
            val ok = service.dispatchTap(x, y, durationMs)
            """{"success":$ok,"action":"tap_screen_coordinates","x":$x,"y":$y}"""
        }

    suspend fun swipeGesture(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 320L
    ): Result<String> =
        audited("swipe_screen_gesture", "start=($startX,$startY),end=($endX,$endY),durationMs=$durationMs") {
            val service = AthensAccessibilityService.current() ?: return@audited unavailableMessage()
            val ok = service.dispatchSwipe(startX, startY, endX, endY, durationMs)
            """{"success":$ok,"action":"swipe_screen_gesture","startX":$startX,"startY":$startY,"endX":$endX,"endY":$endY}"""
        }

    private suspend fun openApp(packageOrLabel: String): String {
        require(packageOrLabel.isNotBlank()) { "App package/name is required" }
        val requested = packageOrLabel.trim()
        val normalized = requested.lowercase(java.util.Locale.ROOT)

        // Android Settings is a system activity and should not depend on launcher visibility.
        if (normalized in setOf("ตั้งค่า", "การตั้งค่า", "settings", "setting")) {
            context.startActivity(
                Intent(android.provider.Settings.ACTION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return """{"success":true,"packageName":"com.android.settings","shortcut":"ACTION_SETTINGS"}"""
        }

        val aliases = mapOf(
            "youtube" to setOf("com.google.android.youtube"),
            "ยูทูบ" to setOf("com.google.android.youtube"),
            "ยูทูป" to setOf("com.google.android.youtube"),
            "line" to setOf("jp.naver.line.android"),
            "ไลน์" to setOf("jp.naver.line.android"),
            "chrome" to setOf("com.android.chrome"),
            "google chrome" to setOf("com.android.chrome"),
            "โครม" to setOf("com.android.chrome"),
            "tiktok" to setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
            "ติ๊กต็อก" to setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
            "camera" to setOf("com.oplus.camera", "com.coloros.camera", "com.android.camera", "com.google.android.GoogleCamera"),
            "กล้อง" to setOf("com.oplus.camera", "com.coloros.camera", "com.android.camera", "com.google.android.GoogleCamera"),
            "clock" to setOf("com.oplus.alarmclock", "com.coloros.alarmclock", "com.android.deskclock", "com.google.android.deskclock"),
            "นาฬิกา" to setOf("com.oplus.alarmclock", "com.coloros.alarmclock", "com.android.deskclock", "com.google.android.deskclock")
        )
        val aliasPackages = aliases[normalized].orEmpty()
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = withContext(Dispatchers.IO) {
            val launchables = runCatching {
                context.packageManager.queryIntentActivities(launcherIntent, 0)
            }.getOrDefault(emptyList())
            launchables.firstOrNull { resolveInfo ->
                val activity = resolveInfo.activityInfo ?: return@firstOrNull false
                val pkg = activity.packageName
                val label = runCatching {
                    resolveInfo.loadLabel(context.packageManager).toString()
                }.getOrDefault("")
                pkg.equals(requested, ignoreCase = true) ||
                    label.equals(requested, ignoreCase = true) ||
                    pkg in aliasPackages
            }
        } ?: return """{"success":false,"message":"App not found"}"""

        val activity = match.activityInfo
            ?: return """{"success":false,"message":"No launcher activity found"}"""
        val launch = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(activity.packageName, activity.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launch)
        return """{"success":true,"packageName":"${activity.packageName}"}"""
    }

    private fun findNode(root: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(copyNode(root))
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 100) {
            val node = queue.removeFirst()
            if (!isSafeUiNode(node.isPassword)) {
                releaseNode(node)
                continue
            }
            if (runCatching { predicate(node) }.getOrDefault(false)) {
                queue.forEach { releaseNode(it) }
                return node
            }
            for (i in 0 until node.childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                if (!isSafeUiNode(child.isPassword)) releaseNode(child) else queue.add(child)
            }
            releaseNode(node)
        }
        queue.forEach { releaseNode(it) }
        return null
    }

    private fun copyNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            AccessibilityNodeInfo(node)
        } else {
            legacyObtainNode(node)
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyObtainNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo =
        AccessibilityNodeInfo.obtain(node)

    private fun releaseNode(node: AccessibilityNodeInfo?) {
        if (node == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching { legacyRecycleNode(node) }
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyRecycleNode(node: AccessibilityNodeInfo) {
        node.recycle()
    }

    private fun packageLabel(pkg: String): String? = runCatching {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()

    private fun unavailableMessage(): String =
        """{"available":false,"message":"Enable ATHENS Accessibility Service in Android Accessibility settings first."}"""

    private suspend fun audited(action: String, safeInput: String, block: suspend () -> String): Result<String> {
        val start = android.os.SystemClock.elapsedRealtime()
        return runCatching { block() }.onSuccess { output ->
            runCatching { auditLogDao.insertLog(AuditLogEntity(
                category = "AUTOMATION", actionName = action, inputPayload = safeInput.take(300),
                outputPayload = if (action == "read_screen_ui") "Screen tree captured; screen contents intentionally omitted from audit log." else output.take(1200),
                success = !output.contains("\"success\":false") && !output.contains("\"available\":false"),
                durationMs = (android.os.SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            )) }
        }.onFailure { error ->
            runCatching { auditLogDao.insertLog(AuditLogEntity(
                category = "AUTOMATION", actionName = action, inputPayload = safeInput.take(300),
                outputPayload = (error.message ?: "Automation failed").take(1200), success = false,
                durationMs = (android.os.SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            )) }
        }
    }
}
