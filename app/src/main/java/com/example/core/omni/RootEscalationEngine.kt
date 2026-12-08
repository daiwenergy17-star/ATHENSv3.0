package com.example.core.omni

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.example.core.automation.CrossAppAutomationController
import com.example.core.automation.SystemIntentController
import com.example.core.bridge.HttpWebhookBridge
import com.example.core.bridge.TermuxSshBridge
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.SovereignPreferences
import com.example.service.AthensAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import com.example.core.omni.ShizukuUid2000Bridge

data class ShellProcessResult(
    val success: Boolean,
    val exitCode: Int,
    val stdout: String = "",
    val stderr: String = "",
    val timedOut: Boolean = false,
    val errorMessage: String = ""
)

data class RootDetectionInfo(
    val suBinaryPath: String = "",
    val rootFlavor: String = "NONE",
    val detectedPaths: List<String> = emptyList()
)

data class ShizukuDetectionInfo(
    val installed: Boolean,
    val rishBinaryPath: String = ""
)

data class AdbDetectionInfo(
    val active: Boolean,
    val adbTcpPort: Int = 0,
    val adbBinaryPath: String = "",
    val detail: String = ""
)

data class TierExecutionOutcome(
    val tier: AccessTier,
    val mechanism: String,
    val success: Boolean,
    val exitCode: Int = -1,
    val output: String = "",
    val errorMessage: String = "",
    val timedOut: Boolean = false,
    val httpStatusCode: Int = 0,
    val durationMs: Long = 1L
)

class RootEscalationEngine(
    private val context: Context,
    private val preferences: SovereignPreferences,
    private val auditLogDao: AuditLogDao,
    private val systemShellBridge: SystemShellBridge,
    private val automationController: CrossAppAutomationController? = null,
    private val systemIntentController: SystemIntentController? = null,
    private val httpWebhookBridge: HttpWebhookBridge? = null,
    private val termuxSshBridge: TermuxSshBridge? = null,
    private val networkDiscoveryEngine: NetworkDiscoveryEngine? = null,
    private val omniStreamHarvester: OmniStreamHarvester? = null,
    private val accessibilityConnectedProvider: () -> Boolean = { AthensAccessibilityService.current() != null },
    private val shizukuDetector: (Context) -> ShizukuDetectionInfo = ::defaultDetectShizuku,
    private val adbDetector: (Context) -> AdbDetectionInfo = ::defaultDetectAdb,
    private val rootDetector: () -> RootDetectionInfo = ::defaultDetectRoot,
    private val processRunner: suspend (List<String>, Long) -> ShellProcessResult = ::defaultRunProcess,
    private val privilegedShellOverride: (suspend (String, ShellExecutionMode, Long, Boolean) -> SystemShellResult)? = null,
    private val appTierOverride: (suspend (AdaptiveExecutionRequest) -> TierExecutionOutcome)? = null
) {
    suspend fun probeAvailableTiers(
        verifyRootLive: Boolean = true,
        offlineOnly: Boolean = false
    ): AccessTierProbeReport = withContext(Dispatchers.IO) {
        val start = SystemClock.elapsedRealtime()
        val settings = preferences.currentSettings()

        // Tier 1: App / Accessibility / Intent
        val a11yReady = runCatching { accessibilityConnectedProvider() }.getOrDefault(false)
        val launcherCount = runCatching {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            context.packageManager.queryIntentActivities(intent, 0).size
        }.getOrDefault(0)
        val tier1Mechanisms = buildList {
            if (a11yReady) add("AthensAccessibilityService")
            add("AndroidIntentLauncher(apps=$launcherCount)")
        }
        val tier1Status = TierAvailabilityStatus(
            tier = AccessTier.APP_INTENT,
            available = true,
            activeMechanism = if (a11yReady) "AccessibilityService+Intent" else "OS_Intent_Only",
            detectedMechanisms = tier1Mechanisms,
            detail = if (a11yReady) {
                "UI Tree, Tap/Swipe & OS Intents Ready"
            } else {
                "OS Intents Ready (Accessibility Service disconnected)"
            }
        )

        // Tier 2: Privileged Shell (Termux / Shizuku / ADB / LocalSocket / Android sh)
        val shizuku = runCatching { shizukuDetector(context) }.getOrDefault(ShizukuDetectionInfo(false))
        val adb = runCatching { adbDetector(context) }.getOrDefault(AdbDetectionInfo(false))
        val termuxPkgInstalled = isPackageInstalled(context, "com.termux")
        val termuxSshBinExists = File("/data/data/com.termux/files/usr/bin/ssh").exists()
        val localTermuxPortOpen = isLocalPortOpen("127.0.0.1", 8022, 160)
        val hasTermuxSsh = (!offlineOnly && settings.hasBridgeSshDefaults) ||
            termuxPkgInstalled || termuxSshBinExists || localTermuxPortOpen
        val shellBin = resolveAndroidShellBinary()

        val tier2Mechanisms = buildList {
            if (hasTermuxSsh) add(if (localTermuxPortOpen) "TermuxSSH(127.0.0.1:8022)" else "TermuxSSH")
            if (shizuku.installed) add(if (shizuku.rishBinaryPath.isNotBlank()) "Shizuku(rish)" else "Shizuku(API)")
            if (adb.active) add(if (adb.adbTcpPort > 0) "ADB(tcp:${adb.adbTcpPort})" else "ADB(adbd)")
            if (shellBin.isNotBlank()) add("Shell($shellBin)")
        }
        val tier2Active = when {
            hasTermuxSsh && (settings.hasBridgeSshDefaults || localTermuxPortOpen) -> "TERMUX_SSH"
            shizuku.installed -> "SHIZUKU"
            adb.active -> "ADB_SHELL"
            shellBin.isNotBlank() -> "ANDROID_SH"
            else -> "NONE"
        }
        val tier2Status = TierAvailabilityStatus(
            tier = AccessTier.PRIVILEGED_SHELL,
            available = tier2Mechanisms.isNotEmpty(),
            activeMechanism = tier2Active,
            detectedMechanisms = tier2Mechanisms,
            detail = "Mechanisms=${tier2Mechanisms.joinToString(", ").ifBlank { "None" }}"
        )

        // Tier 3: Root SU (Magisk / KernelSU / APatch / su)
        val rootInfo = runCatching { rootDetector() }.getOrDefault(RootDetectionInfo())
        var isRootVerified = false
        var rootDetail = if (rootInfo.suBinaryPath.isBlank()) {
            "No Magisk/KernelSU/APatch/su binary detected (Unrooted device)"
        } else {
            "Detected ${rootInfo.rootFlavor} at ${rootInfo.suBinaryPath}"
        }
        if (rootInfo.suBinaryPath.isNotBlank() && verifyRootLive) {
            val idProbe = runCatching {
                processRunner(listOf(rootInfo.suBinaryPath, "-c", "id"), 1_800L)
            }.getOrNull()
            if (idProbe != null && idProbe.success && idProbe.stdout.contains("uid=0", ignoreCase = true)) {
                isRootVerified = true
                rootDetail = "UID 0 Verified (${rootInfo.rootFlavor}: ${rootInfo.suBinaryPath})"
            } else if (idProbe != null) {
                rootDetail = "Binary found (${rootInfo.suBinaryPath}) but UID 0 denied: ${idProbe.stderr.ifBlank { idProbe.errorMessage }.take(80)}"
            }
        }
        val tier3Status = TierAvailabilityStatus(
            tier = AccessTier.ROOT_SU,
            available = isRootVerified || (rootInfo.suBinaryPath.isNotBlank() && !verifyRootLive),
            activeMechanism = if (isRootVerified) rootInfo.rootFlavor else if (rootInfo.suBinaryPath.isNotBlank()) "${rootInfo.rootFlavor}_UNVERIFIED" else "NONE",
            detectedMechanisms = rootInfo.detectedPaths,
            detail = rootDetail
        )

        // Tier 4: Remote Protocol (HTTP / SSH / Raw Socket / Stream)
        val activeLanIps = collectNonLoopbackIpv4()
        val savedCamCount = runCatching { omniStreamHarvester?.listCameras()?.size ?: 0 }.getOrDefault(0)
        val tier4Mechanisms = buildList {
            if (!offlineOnly && settings.defaultWebhookBaseUrl.isNotBlank()) add("HTTP_Webhook(${settings.defaultWebhookBaseUrl})")
            if (!offlineOnly && settings.defaultSshHost.isNotBlank()) add("RemoteSSH(${settings.defaultSshHost}:${settings.defaultSshPort})")
            if (!offlineOnly && activeLanIps.isNotEmpty()) add("LAN_RawSocket(${activeLanIps.first()})")
            if (!offlineOnly && savedCamCount > 0) add("RemoteCameras($savedCamCount)")
        }
        val tier4Status = TierAvailabilityStatus(
            tier = AccessTier.REMOTE_PROTOCOL,
            available = !offlineOnly && (settings.defaultWebhookBaseUrl.isNotBlank() || settings.defaultSshHost.isNotBlank() || activeLanIps.isNotEmpty()),
            activeMechanism = tier4Mechanisms.firstOrNull() ?: if (offlineOnly) "DISABLED_OFFLINE" else "SOCKET_ON_DEMAND",
            detectedMechanisms = tier4Mechanisms,
            detail = if (offlineOnly) {
                "Offline mode active — external remote targets blocked"
            } else {
                tier4Mechanisms.joinToString(", ").ifBlank { "Ready on explicit host/URL" }
            }
        )

        val tiers = listOf(tier1Status, tier2Status, tier3Status, tier4Status)
        val highestTier = when {
            tier3Status.available && isRootVerified -> AccessTier.ROOT_SU
            tier4Status.available && !offlineOnly -> AccessTier.REMOTE_PROTOCOL
            tier2Status.available -> AccessTier.PRIVILEGED_SHELL
            else -> AccessTier.APP_INTENT
        }
        val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
        val summaryText = buildString {
            append("Tier1(A11y=${a11yReady},Apps=$launcherCount)")
            append(" | Tier2(${tier2Mechanisms.joinToString("+").ifBlank { "none" }})")
            append(" | Tier3(Root=${if (isRootVerified) rootInfo.rootFlavor else "NO"})")
            append(" | Tier4(${if (tier4Status.available) "READY" else if (offlineOnly) "OFFLINE" else "ON_DEMAND"})")
        }

        val report = AccessTierProbeReport(
            probedAtMs = System.currentTimeMillis(),
            highestAvailableTier = highestTier,
            isRootVerified = isRootVerified,
            hasAccessibilityService = a11yReady,
            hasShizuku = shizuku.installed,
            hasAdbShell = adb.active,
            hasTermuxSsh = hasTermuxSsh,
            rootFlavor = rootInfo.rootFlavor,
            suBinaryPath = rootInfo.suBinaryPath,
            tiers = tiers,
            durationMs = dur,
            summary = summaryText
        )

        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "OMNI",
                    actionName = "probe_access_tiers",
                    inputPayload = "verifyRoot=$verifyRootLive,offline=$offlineOnly",
                    outputPayload = summaryText.take(500),
                    success = true,
                    durationMs = dur
                )
            )
        }
        report
    }

    suspend fun executeOnTier(
        tier: AccessTier,
        request: AdaptiveExecutionRequest,
        perAttemptTimeoutMs: Long
    ): TierExecutionOutcome = withContext(Dispatchers.IO) {
        val start = SystemClock.elapsedRealtime()
        val safeTimeout = perAttemptTimeoutMs.coerceIn(250L, ShizukuUid2000Bridge.MAX_OPERATION_TIMEOUT_MS)
        when (tier) {
            AccessTier.APP_INTENT -> executeTier1AppIntent(request, start)
            AccessTier.PRIVILEGED_SHELL -> executeTier2PrivilegedShell(request, safeTimeout, start)
            AccessTier.ROOT_SU -> executeTier3RootSu(request, safeTimeout, start)
            AccessTier.REMOTE_PROTOCOL -> executeTier4RemoteProtocol(request, safeTimeout, start)
        }
    }

    private suspend fun executeTier1AppIntent(
        request: AdaptiveExecutionRequest,
        startMs: Long
    ): TierExecutionOutcome {
        appTierOverride?.let { override ->
            return override(request)
        }
        val action = request.targetAction.trim()
        val actionLower = action.lowercase(Locale.US)
        val controller = automationController

        if (request.appPackageOrName.isNotBlank() || actionLower.startsWith("open_app") || actionLower.startsWith("openapp")) {
            val targetApp = request.appPackageOrName.ifBlank {
                request.commandOrPayload.ifBlank { request.uiQuery }
            }
            if (controller == null || targetApp.isBlank()) {
                return TierExecutionOutcome(
                    tier = AccessTier.APP_INTENT,
                    mechanism = "AppLauncher",
                    success = false,
                    errorMessage = "App package/name or automation controller unavailable",
                    durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                )
            }
            val raw = controller.performAction("openApp", packageName = targetApp)
                .getOrElse { """{"success":false,"error":"${it.localizedMessage}"}""" }
            val ok = raw.contains("\"success\":true")
            return TierExecutionOutcome(
                tier = AccessTier.APP_INTENT,
                mechanism = "IntentLauncher(openApp)",
                success = ok,
                exitCode = if (ok) 0 else 1,
                output = raw,
                errorMessage = if (ok) "" else raw,
                durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            )
        }

        if (actionLower == "read_screen_ui" || actionLower == "read_screen") {
            val raw = controller?.readActiveScreenTree()?.getOrElse {
                """{"available":false,"error":"${it.localizedMessage}"}"""
            } ?: """{"available":false,"message":"Accessibility unavailable"}"""
            val ok = !raw.contains("\"available\":false") && !raw.contains("\"success\":false")
            return TierExecutionOutcome(
                tier = AccessTier.APP_INTENT,
                mechanism = "AthensAccessibilityService(read_screen_ui)",
                success = ok,
                exitCode = if (ok) 0 else 1,
                output = raw,
                errorMessage = if (ok) "" else raw,
                durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            )
        }

        if (request.uiText.isNotBlank()) {
            val raw = controller?.performAction("inputText", query = request.uiQuery, text = request.uiText)
                ?.getOrElse { """{"available":false,"error":"${it.localizedMessage}"}""" }
                ?: """{"available":false,"message":"Accessibility unavailable"}"""
            val ok = raw.contains("\"success\":true")
            return TierExecutionOutcome(
                tier = AccessTier.APP_INTENT,
                mechanism = "AthensAccessibilityService(inputText)",
                success = ok,
                exitCode = if (ok) 0 else 1,
                output = raw,
                errorMessage = if (ok) "" else raw,
                durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            )
        }

        if (request.uiQuery.isNotBlank()) {
            val raw = controller?.performAction("clickByText", query = request.uiQuery)
                ?.getOrElse { """{"available":false,"error":"${it.localizedMessage}"}""" }
                ?: """{"available":false,"message":"Accessibility unavailable"}"""
            val ok = raw.contains("\"success\":true")
            return TierExecutionOutcome(
                tier = AccessTier.APP_INTENT,
                mechanism = "AthensAccessibilityService(clickByText)",
                success = ok,
                exitCode = if (ok) 0 else 1,
                output = raw,
                errorMessage = if (ok) "" else raw,
                durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            )
        }

        if (actionLower in setOf("back", "home", "recents", "notifications", "scrollforward", "scrollbackward")) {
            val normalized = when (actionLower) {
                "scrollforward" -> "scrollForward"
                "scrollbackward" -> "scrollBackward"
                else -> actionLower.uppercase(Locale.US)
            }
            val raw = controller?.performAction(normalized)
                ?.getOrElse { """{"available":false,"error":"${it.localizedMessage}"}""" }
                ?: """{"available":false,"message":"Accessibility unavailable"}"""
            val ok = raw.contains("\"success\":true")
            return TierExecutionOutcome(
                tier = AccessTier.APP_INTENT,
                mechanism = "AthensAccessibilityService($normalized)",
                success = ok,
                exitCode = if (ok) 0 else 1,
                output = raw,
                errorMessage = if (ok) "" else raw,
                durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            )
        }

        if (actionLower.startsWith("nav:") || actionLower.startsWith("dial:")) {
            val intentCtrl = systemIntentController
            if (intentCtrl != null) {
                val res = if (actionLower.startsWith("dial:")) {
                    intentCtrl.dialPhone(action.substringAfter(':'))
                } else {
                    intentCtrl.openNavigation(action.substringAfter(':'))
                }
                val ok = res.contains("\"success\":true")
                return TierExecutionOutcome(
                    tier = AccessTier.APP_INTENT,
                    mechanism = "SystemIntentController",
                    success = ok,
                    exitCode = if (ok) 0 else 1,
                    output = res,
                    errorMessage = if (ok) "" else res,
                    durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                )
            }
        }

        val a11yConnected = runCatching { accessibilityConnectedProvider() }.getOrDefault(false)
        val msg = if (!a11yConnected) {
            "Tier 1 unavailable: AthensAccessibilityService is not connected for '$action'"
        } else {
            "Tier 1 unavailable: action '$action' requires Shell, Root, or Remote tier"
        }
        return TierExecutionOutcome(
            tier = AccessTier.APP_INTENT,
            mechanism = "AthensAccessibilityService",
            success = false,
            exitCode = -1,
            errorMessage = msg,
            durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
        )
    }

    private suspend fun executeTier2PrivilegedShell(
        request: AdaptiveExecutionRequest,
        timeoutMs: Long,
        startMs: Long
    ): TierExecutionOutcome {
        val cmd = request.commandOrPayload.trim().ifBlank { request.targetAction.trim() }
        if (cmd.isBlank()) {
            return TierExecutionOutcome(
                tier = AccessTier.PRIVILEGED_SHELL,
                mechanism = "PrivilegedShell",
                success = false,
                errorMessage = "Empty command for Tier 2 Privileged Shell",
                durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            )
        }

        privilegedShellOverride?.let { override ->
            val res = override(cmd, ShellExecutionMode.AUTO, timeoutMs, request.offlineOnly)
            return TierExecutionOutcome(
                tier = AccessTier.PRIVILEGED_SHELL,
                mechanism = "PrivilegedShell(${res.modeUsed.name})",
                success = res.success,
                exitCode = res.exitCode,
                output = res.stdout,
                errorMessage = res.errorMessage.ifBlank { res.stderr },
                durationMs = res.durationMs
            )
        }

        val settings = preferences.currentSettings()
        val shizuku = runCatching { shizukuDetector(context) }.getOrDefault(ShizukuDetectionInfo(false))
        if (shizuku.installed && shizuku.rishBinaryPath.isNotBlank()) {
            val rishRes = processRunner(listOf(shizuku.rishBinaryPath, "-c", cmd), timeoutMs)
            if (rishRes.success) {
                return TierExecutionOutcome(
                    tier = AccessTier.PRIVILEGED_SHELL,
                    mechanism = "Shizuku(rish)",
                    success = true,
                    exitCode = rishRes.exitCode,
                    output = rishRes.stdout,
                    durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                )
            }
        }

        // Shizuku Binder fallback (UID 2000); continue to other shell tiers if unavailable/failing.
        val shizukuBinderResult: Result<String>? = executeViaShizukuUid2000(cmd)
        if (shizukuBinderResult?.isSuccess == true) {
            val output = shizukuBinderResult.getOrThrow()
            return TierExecutionOutcome(
                tier = AccessTier.PRIVILEGED_SHELL,
                mechanism = "Shizuku(UID 2000 Binder)",
                success = true,
                exitCode = 0,
                output = output,
                durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            )
        }

        // Try local Termux SSH or configured SSH bridge first if loopback/configured
        if (settings.hasBridgeSshDefaults && !request.offlineOnly) {
            val sshRes = systemShellBridge.executeCommand(
                command = cmd,
                modeRaw = ShellExecutionMode.TERMUX_SSH.name,
                timeoutMs = timeoutMs,
                offlineOnly = request.offlineOnly
            )
            if (sshRes.success) {
                return TierExecutionOutcome(
                    tier = AccessTier.PRIVILEGED_SHELL,
                    mechanism = "TermuxSSH",
                    success = true,
                    exitCode = sshRes.exitCode,
                    output = sshRes.stdout,
                    durationMs = sshRes.durationMs
                )
            }
        }

        // Fallback to standard local Android /system/bin/sh
        val shRes = systemShellBridge.executeCommand(
            command = cmd,
            modeRaw = ShellExecutionMode.ANDROID_SH.name,
            timeoutMs = timeoutMs,
            offlineOnly = request.offlineOnly
        )
        return TierExecutionOutcome(
            tier = AccessTier.PRIVILEGED_SHELL,
            mechanism = shRes.modeUsed.displayLabel,
            success = shRes.success,
            exitCode = shRes.exitCode,
            output = shRes.stdout,
            errorMessage = shRes.errorMessage.ifBlank { shRes.stderr },
            timedOut = shRes.errorMessage.contains("timed out", ignoreCase = true),
            durationMs = shRes.durationMs
        )
    }

    private suspend fun executeTier3RootSu(
        request: AdaptiveExecutionRequest,
        timeoutMs: Long,
        startMs: Long
    ): TierExecutionOutcome {
        val rootInfo = runCatching { rootDetector() }.getOrDefault(RootDetectionInfo())
        if (rootInfo.suBinaryPath.isBlank()) {
            return TierExecutionOutcome(
                tier = AccessTier.ROOT_SU,
                mechanism = "RootSU(NONE)",
                success = false,
                exitCode = -1,
                errorMessage = "Tier 3 unavailable: no Magisk/KernelSU/APatch/su binary found on device",
                durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            )
        }
        val cmd = request.commandOrPayload.trim().ifBlank { request.targetAction.trim() }
        if (cmd.isBlank()) {
            return TierExecutionOutcome(
                tier = AccessTier.ROOT_SU,
                mechanism = "RootSU(${rootInfo.rootFlavor})",
                success = false,
                exitCode = -1,
                errorMessage = "Empty command for Tier 3 Root SU",
                durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            )
        }

        val procRes = processRunner(listOf(rootInfo.suBinaryPath, "-c", cmd), timeoutMs)
        val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
        return TierExecutionOutcome(
            tier = AccessTier.ROOT_SU,
            mechanism = "RootSU(${rootInfo.rootFlavor}:${rootInfo.suBinaryPath})",
            success = procRes.success,
            exitCode = procRes.exitCode,
            output = procRes.stdout,
            errorMessage = procRes.errorMessage.ifBlank { procRes.stderr },
            timedOut = procRes.timedOut,
            durationMs = dur
        )
    }

    private suspend fun executeTier4RemoteProtocol(
        request: AdaptiveExecutionRequest,
        timeoutMs: Long,
        startMs: Long
    ): TierExecutionOutcome {
        val settings = preferences.currentSettings()
        val effectiveUrl = request.remoteUrl.trim().ifBlank {
            if (request.remoteHost.isBlank() && request.targetAction.startsWith("http", ignoreCase = true)) {
                request.targetAction.trim()
            } else {
                settings.defaultWebhookBaseUrl.trim()
            }
        }
        val targetHost = request.remoteHost.trim().ifBlank {
            settings.defaultSshHost.trim()
        }
        val isLoopbackTarget = effectiveUrl.contains("127.0.0.1") ||
            effectiveUrl.contains("localhost", ignoreCase = true) ||
            targetHost == "127.0.0.1" ||
            targetHost.equals("localhost", ignoreCase = true)

        if (request.offlineOnly && !isLoopbackTarget) {
            return TierExecutionOutcome(
                tier = AccessTier.REMOTE_PROTOCOL,
                mechanism = "RemoteProtocol(OfflineGate)",
                success = false,
                errorMessage = "Tier 4 Remote Protocol unavailable in Offline mode",
                durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            )
        }

        // 1) Explicit Remote HTTP/Webhook URL
        if (effectiveUrl.isNotBlank() && httpWebhookBridge != null) {
            val payload = request.commandOrPayload.trim()
            val method = if (payload.startsWith("{") || payload.startsWith("[")) "POST" else "GET"
            val webRes = httpWebhookBridge.executeRequest(
                url = effectiveUrl,
                method = method,
                bodyJson = if (method == "POST") payload else "",
                timeoutMs = timeoutMs
            )
            return TierExecutionOutcome(
                tier = AccessTier.REMOTE_PROTOCOL,
                mechanism = "HttpWebhook(${webRes.method})",
                success = webRes.success,
                exitCode = if (webRes.success) 0 else webRes.statusCode,
                httpStatusCode = webRes.statusCode,
                output = webRes.responseBody,
                errorMessage = webRes.errorMessage.ifBlank {
                    if (webRes.statusCode >= 400) "HTTP ${webRes.statusCode}" else ""
                },
                timedOut = webRes.errorMessage.contains("timeout", ignoreCase = true),
                durationMs = webRes.durationMs
            )
        }

        // 2) Explicit Host + Port -> SSH on 22/8022 or Raw TCP/UDP Socket
        if (request.remoteHost.isNotBlank() && request.remotePort in 1..65535) {
            if ((request.remotePort == 22 || request.remotePort == 8022) && termuxSshBridge != null && settings.defaultSshUsername.isNotBlank()) {
                val sshRes = termuxSshBridge.executeCommand(
                    command = request.commandOrPayload.ifBlank { request.targetAction },
                    host = request.remoteHost,
                    port = request.remotePort,
                    timeoutMs = timeoutMs
                )
                return TierExecutionOutcome(
                    tier = AccessTier.REMOTE_PROTOCOL,
                    mechanism = "RemoteSSH(${sshRes.host}:${sshRes.port})",
                    success = sshRes.success,
                    exitCode = sshRes.exitStatus,
                    output = sshRes.stdout,
                    errorMessage = sshRes.errorMessage.ifBlank { sshRes.stderr },
                    durationMs = sshRes.durationMs
                )
            }
            val discovery = networkDiscoveryEngine
            if (discovery != null) {
                val payload = request.commandOrPayload.ifBlank { request.targetAction }
                val sockRes = discovery.sendRawSocketCommand(
                    host = request.remoteHost,
                    port = request.remotePort,
                    payload = payload,
                    protocol = request.protocol,
                    readResponse = true,
                    timeoutMs = timeoutMs
                )
                return TierExecutionOutcome(
                    tier = AccessTier.REMOTE_PROTOCOL,
                    mechanism = "RawSocket(${sockRes.protocol} ${sockRes.host}:${sockRes.port})",
                    success = sockRes.success,
                    exitCode = if (sockRes.success) 0 else -1,
                    output = sockRes.responseText,
                    errorMessage = sockRes.errorMessage,
                    timedOut = sockRes.errorMessage.contains("timed out", ignoreCase = true),
                    durationMs = sockRes.durationMs
                )
            }
        }

        // 3) Configured Remote SSH host fallback
        if (settings.hasBridgeSshDefaults && termuxSshBridge != null) {
            val sshRes = termuxSshBridge.executeCommand(
                command = request.commandOrPayload.ifBlank { request.targetAction },
                timeoutMs = timeoutMs
            )
            return TierExecutionOutcome(
                tier = AccessTier.REMOTE_PROTOCOL,
                mechanism = "RemoteSSH(${sshRes.host}:${sshRes.port})",
                success = sshRes.success,
                exitCode = sshRes.exitStatus,
                output = sshRes.stdout,
                errorMessage = sshRes.errorMessage.ifBlank { sshRes.stderr },
                durationMs = sshRes.durationMs
            )
        }

        return TierExecutionOutcome(
            tier = AccessTier.REMOTE_PROTOCOL,
            mechanism = "RemoteProtocol",
            success = false,
            exitCode = -1,
            errorMessage = "Tier 4 unavailable: no remote URL, host/port, or SSH node configured",
            durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
        )
    }

    private fun resolveAndroidShellBinary(): String {
        if (File("/system/bin/sh").let { it.exists() && it.canExecute() }) return "/system/bin/sh"
        if (File("/bin/sh").let { it.exists() && it.canExecute() }) return "/bin/sh"
        return ""
    }

    private fun isLocalPortOpen(host: String, port: Int, timeoutMs: Int): Boolean {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun collectNonLoopbackIpv4(): List<String> = runCatching {
        val ips = mutableListOf<String>()
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (!iface.isUp || iface.isLoopback) continue
            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    addr.hostAddress?.let(ips::add)
                }
            }
        }
        ips
    }.getOrDefault(emptyList())

    companion object {
        private const val MAX_PROC_OUTPUT = 8192

        private fun isPackageInstalled(context: Context, packageName: String): Boolean =
            runCatching {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
                true
            }.getOrDefault(false)

        fun defaultDetectShizuku(context: Context): ShizukuDetectionInfo {
            val installed = isPackageInstalled(context, "moe.shizuku.privileged.api")
            val rishCandidates = listOf(
                "/data/local/tmp/rish",
                "/data/user/0/com.termux/files/usr/bin/rish",
                "/system/bin/rish"
            )
            val rishPath = rishCandidates.firstOrNull { File(it).let { f -> f.exists() && f.canExecute() } }.orEmpty()
            return ShizukuDetectionInfo(installed = installed || rishPath.isNotBlank(), rishBinaryPath = rishPath)
        }

        fun defaultDetectAdb(context: Context): AdbDetectionInfo {
            val adbSvc = readSystemProperty("init.svc.adbd")
            val tcpPort = readSystemProperty("service.adb.tcp.port").toIntOrNull() ?: 0
            val adbGlobal = runCatching {
                android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.ADB_ENABLED, 0)
            }.getOrDefault(0)
            val adbBin = listOf("/system/bin/adb", "/data/data/com.termux/files/usr/bin/adb")
                .firstOrNull { File(it).let { f -> f.exists() && f.canExecute() } }.orEmpty()
            val active = adbSvc.equals("running", ignoreCase = true) || tcpPort > 0 || adbGlobal == 1 || adbBin.isNotBlank()
            return AdbDetectionInfo(
                active = active,
                adbTcpPort = tcpPort,
                adbBinaryPath = adbBin,
                detail = "svc=$adbSvc tcp=$tcpPort global=$adbGlobal"
            )
        }

        fun defaultDetectRoot(): RootDetectionInfo {
            val managerMarkers = listOf(
                "/data/adb/magisk" to "MAGISK",
                "/sbin/.magisk" to "MAGISK",
                "/data/adb/ksu" to "KERNELSU",
                "/data/adb/ksud" to "KERNELSU",
                "/data/adb/apatch" to "APATCH",
                "/data/adb/apd" to "APATCH"
            )
            val suCandidates = listOf(
                "/system/bin/su",
                "/system/xbin/su",
                "/sbin/su",
                "/vendor/bin/su",
                "/debug_ramdisk/su",
                "/su/bin/su"
            )
            val foundMarkers = managerMarkers.filter { File(it.first).exists() }
            val foundSu = suCandidates.filter { File(it).let { f -> f.exists() && f.canExecute() } }
            val suFromPath = if (foundSu.isEmpty()) findBinaryOnPath("su") else ""
            val primarySu = foundSu.firstOrNull() ?: suFromPath
            val flavor = foundMarkers.firstOrNull()?.second ?: if (primarySu.isNotBlank()) "GENERIC_SU" else "NONE"
            val paths = (foundMarkers.map { it.first } + foundSu + listOfNotNull(suFromPath.takeIf { it.isNotBlank() })).distinct()
            return RootDetectionInfo(
                suBinaryPath = primarySu,
                rootFlavor = flavor,
                detectedPaths = paths
            )
        }

        private fun findBinaryOnPath(binary: String): String {
            val pathEnv = System.getenv("PATH").orEmpty()
            pathEnv.split(File.pathSeparatorChar).forEach { dir ->
                if (dir.isBlank()) return@forEach
                val candidate = File(dir, binary)
                if (candidate.exists() && candidate.canExecute()) {
                    return candidate.absolutePath
                }
            }
            return ""
        }

        private fun readSystemProperty(key: String): String = runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val getMethod = clazz.getMethod("get", String::class.java, String::class.java)
            (getMethod.invoke(null, key, "") as? String).orEmpty()
        }.getOrDefault("")

        suspend fun defaultRunProcess(command: List<String>, timeoutMs: Long): ShellProcessResult {
            val boundedTimeout = timeoutMs.coerceIn(250L, 30_000L)
            return try {
                withTimeout(boundedTimeout) {
                    withContext(Dispatchers.IO) {
                        val process = ProcessBuilder(command)
                            .redirectErrorStream(false)
                            .start()
                        val stdoutBuffer = ByteArrayOutputStream()
                        val stderrBuffer = ByteArrayOutputStream()
                        val stdoutReader = BoundedProcessStreamDrainer.start(
                            process.inputStream, stdoutBuffer, MAX_PROC_OUTPUT, "athens-root-stdout"
                        )
                        val stderrReader = BoundedProcessStreamDrainer.start(
                            process.errorStream, stderrBuffer, MAX_PROC_OUTPUT, "athens-root-stderr"
                        )
                        try {
                            val finished = process.waitFor(boundedTimeout, TimeUnit.MILLISECONDS)
                            if (!finished) {
                                runCatching { process.destroyForcibly() }
                                runCatching { process.waitFor(150L, TimeUnit.MILLISECONDS) }
                                BoundedProcessStreamDrainer.join(stdoutReader, 150L)
                                BoundedProcessStreamDrainer.join(stderrReader, 150L)
                                return@withContext ShellProcessResult(
                                    success = false,
                                    exitCode = -1,
                                    timedOut = true,
                                    errorMessage = "Command timed out after ${boundedTimeout}ms"
                                )
                            }
                            BoundedProcessStreamDrainer.join(stdoutReader, 500L)
                            BoundedProcessStreamDrainer.join(stderrReader, 500L)
                            val stdout = BoundedProcessStreamDrainer.text(stdoutBuffer)
                            val stderr = BoundedProcessStreamDrainer.text(stderrBuffer)
                            val code = process.exitValue()
                            ShellProcessResult(
                                success = code == 0,
                                exitCode = code,
                                stdout = stdout,
                                stderr = stderr,
                                errorMessage = if (code == 0) "" else stderr.ifBlank { "Exit code $code" }
                            )
                        } finally {
                            runCatching { process.destroyForcibly() }
                            BoundedProcessStreamDrainer.close(process)
                            BoundedProcessStreamDrainer.join(stdoutReader, 150L)
                            BoundedProcessStreamDrainer.join(stderrReader, 150L)
                        }
                    }
                }
            } catch (t: TimeoutCancellationException) {
                ShellProcessResult(
                    success = false,
                    exitCode = -1,
                    timedOut = true,
                    errorMessage = "Command timed out after ${boundedTimeout}ms (${t.message ?: "timeout"})"
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                ShellProcessResult(
                    success = false,
                    exitCode = -1,
                    errorMessage = t.localizedMessage ?: "Process failed"
                )
            }
        }

    }

    private fun executeViaShizukuUid2000(command: String): Result<String>? {
        if (!ShizukuUid2000Bridge.isReady()) return null
        return runCatching<String> {
            ShizukuUid2000Bridge.executeCommand(context, command, 10_000L)
                ?: throw IllegalStateException("Shizuku UID 2000 Binder returned no output")
        }
    }
}
