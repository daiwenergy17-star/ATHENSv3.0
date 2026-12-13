package com.example.core.evolution

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.omni.AccessTier
import com.example.core.omni.AdaptiveExecutionRequest
import com.example.core.omni.RootEscalationEngine
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.SovereignPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetAddress
import java.util.Locale
import java.util.zip.ZipInputStream

enum class OtaInstallMethod(val displayLabel: String) {
    SILENT_ROOT_PM("Silent Root (su pm install -r)"),
    SILENT_SHIZUKU_PM("Silent Shizuku (rish pm install -r)"),
    STANDARD_FILEPROVIDER("Standard Android Installer (FileProvider)"),
    PERMISSION_REQUIRED("Install Unknown Apps Permission Required"),
    FAILED("OTA Failed")
}

enum class OtaInstallStatus {
    INSTALLER_LAUNCHED,
    INSTALLED,
    FAILED
}

data class OtaUpdateReport(
    val success: Boolean,
    val methodUsed: OtaInstallMethod,
    val status: OtaInstallStatus = if (success) OtaInstallStatus.INSTALLED else OtaInstallStatus.FAILED,
    val artifactUrl: String = "",
    val downloadedArchivePath: String = "",
    val extractedApkPath: String = "",
    val apkSizeBytes: Long = 0L,
    val requiresInstallPermission: Boolean = false,
    val installCommandOutput: String = "",
    val durationMs: Long = 1L,
    val message: String = "",
    val errorMessage: String = ""
)

class SelfOtaInstaller(
    private val context: Context,
    private val preferences: SovereignPreferences,
    private val auditLogDao: AuditLogDao,
    private val rootEscalationEngine: RootEscalationEngine,
    private val memoryManager: TotalRecallMemoryManager? = null,
    private val ciBuildMonitor: CiBuildMonitor? = null,
    private val okHttpClient: OkHttpClient = GitHubEvolutionClient.defaultOkHttp(),
    private val canInstallPackagesChecker: (Context) -> Boolean = ::defaultCanRequestPackageInstalls,
    private val fileUriProvider: (Context, File) -> Uri = ::defaultFileProviderUri,
    private val installIntentLauncher: (Context, Uri) -> Result<String> = ::defaultLaunchInstallIntent,
    private val unknownSourcesSettingsLauncher: (Context) -> Result<String> = ::defaultOpenUnknownAppSourcesSettings
) {
    suspend fun downloadAndInstallOta(
        artifactUrl: String = "",
        branch: String = "main",
        repoOverride: String = ""
    ): OtaUpdateReport = withContext(Dispatchers.IO) {
        val start = SystemClock.elapsedRealtime()
        val settings = preferences.currentSettings()
        val pat = settings.githubPat.trim()

        // 1) Resolve APK artifact URL from explicit URL or latest green GitHub Actions run
        val targetUrl = artifactUrl.trim().ifBlank {
            val monitor = ciBuildMonitor
            if (monitor == null) {
                ""
            } else {
                val ci = monitor.checkCiStatus(
                    branch = branch.ifBlank { "main" },
                    repoOverride = repoOverride
                )
                ci.recommendedDownloadUrl
            }
        }

        if (targetUrl.isBlank()) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val fail = OtaUpdateReport(
                success = false,
                methodUsed = OtaInstallMethod.FAILED,
                durationMs = dur,
                errorMessage = "ไม่พบ URL ของ Artifact APK จาก CI ล่าสุดครับนายท่าน"
            )
            recordTelemetry(fail)
            return@withContext fail
        }

        // 2) Download artifact archive or APK into app cache/athens_ota
        val otaDir = File(context.cacheDir, "athens_ota").apply { mkdirs() }
        runCatching {
            otaDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".download", ignoreCase = true) }
                ?.forEach { it.delete() }
        }
        val archiveFile = File(otaDir, "athens_ota_${System.currentTimeMillis()}.download")
        try {
            val downloadRes = downloadArtifact(targetUrl, pat, archiveFile)
            if (downloadRes.isFailure) {
                val err = downloadRes.exceptionOrNull()?.localizedMessage ?: "Artifact download failed"
                val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                val fail = OtaUpdateReport(
                    success = false,
                    methodUsed = OtaInstallMethod.FAILED,
                    artifactUrl = targetUrl,
                    durationMs = dur,
                    errorMessage = err
                )
                recordTelemetry(fail)
                return@withContext fail
            }

            // 3) Extract .apk cleanly from Zip artifact (or validate direct .apk download)
            val apkRes = extractAndValidateApk(archiveFile, otaDir)
            if (apkRes.isFailure) {
                val err = apkRes.exceptionOrNull()?.localizedMessage ?: "Failed to extract valid APK"
                val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                val fail = OtaUpdateReport(
                    success = false,
                    methodUsed = OtaInstallMethod.FAILED,
                    artifactUrl = targetUrl,
                    downloadedArchivePath = archiveFile.absolutePath,
                    durationMs = dur,
                    errorMessage = err
                )
                recordTelemetry(fail)
                return@withContext fail
            }

            val apkFile = apkRes.getOrThrow()
            val apkSize = apkFile.length()

            // 4) Install using 2-tier strategy via RootEscalationEngine
            val report = installExtractedApk(
                apkFile = apkFile,
                apkSize = apkSize,
                artifactUrl = targetUrl,
                archivePath = archiveFile.absolutePath,
                startMs = start
            )
            recordTelemetry(report)
            report
        } finally {
            runCatching { archiveFile.delete() }
        }
    }

    internal suspend fun installExtractedApk(
        apkFile: File,
        apkSize: Long,
        artifactUrl: String = "",
        archivePath: String = apkFile.absolutePath,
        startMs: Long = SystemClock.elapsedRealtime()
    ): OtaUpdateReport {
        val probe = rootEscalationEngine.probeAvailableTiers(verifyRootLive = true, offlineOnly = false)
        val escapedPath = apkFile.absolutePath.replace("\"", "\\\"")
        val silentCmd = "pm install -r \"$escapedPath\""

        // Level 1A: Root SU Silent Upgrade
        if (probe.isRootVerified) {
            val rootOutcome = rootEscalationEngine.executeOnTier(
                tier = AccessTier.ROOT_SU,
                request = AdaptiveExecutionRequest(
                    targetAction = "ota_silent_root_install",
                    commandOrPayload = silentCmd
                ),
                perAttemptTimeoutMs = 30_000L
            )
            if (rootOutcome.success && rootOutcome.exitCode == 0) {
                val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                return OtaUpdateReport(
                    success = true,
                    methodUsed = OtaInstallMethod.SILENT_ROOT_PM,
                    artifactUrl = artifactUrl,
                    downloadedArchivePath = archivePath,
                    extractedApkPath = apkFile.absolutePath,
                    apkSizeBytes = apkSize,
                    installCommandOutput = rootOutcome.output.ifBlank { "Success (pm install -r)" },
                    durationMs = dur,
                    message = "Silent Root Upgrade สำเร็จผ่าน ${probe.rootFlavor} (${apkSize / 1024} KB) ครับนายท่าน"
                )
            }
        }

        // Level 1B: Shizuku Silent Upgrade
        if (probe.hasShizuku) {
            val shizukuOutcome = rootEscalationEngine.executeOnTier(
                tier = AccessTier.PRIVILEGED_SHELL,
                request = AdaptiveExecutionRequest(
                    targetAction = "ota_silent_shizuku_install",
                    commandOrPayload = silentCmd
                ),
                perAttemptTimeoutMs = 30_000L
            )
            if (shizukuOutcome.success && shizukuOutcome.exitCode == 0 &&
                !shizukuOutcome.output.contains("Failure", ignoreCase = true)
            ) {
                val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                return OtaUpdateReport(
                    success = true,
                    methodUsed = OtaInstallMethod.SILENT_SHIZUKU_PM,
                    artifactUrl = artifactUrl,
                    downloadedArchivePath = archivePath,
                    extractedApkPath = apkFile.absolutePath,
                    apkSizeBytes = apkSize,
                    installCommandOutput = shizukuOutcome.output.ifBlank { "Success (shizuku pm install -r)" },
                    durationMs = dur,
                    message = "Silent Shizuku Upgrade สำเร็จ (${apkSize / 1024} KB) ครับนายท่าน"
                )
            }
        }

        // Level 2: Standard Android Installer Fallback via FileProvider + REQUEST_INSTALL_PACKAGES check
        val hasPermission = runCatching { canInstallPackagesChecker(context) }.getOrDefault(false)
        if (!hasPermission) {
            unknownSourcesSettingsLauncher(context)
            val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            return OtaUpdateReport(
                success = false,
                methodUsed = OtaInstallMethod.PERMISSION_REQUIRED,
                artifactUrl = targetUrlOrEmpty(artifactUrl),
                downloadedArchivePath = archivePath,
                extractedApkPath = apkFile.absolutePath,
                apkSizeBytes = apkSize,
                requiresInstallPermission = true,
                durationMs = dur,
                message = "ดาวน์โหลด APK (${apkSize / 1024} KB) สำเร็จแล้ว กรุณาอนุญาตสิทธิ์ 'Install unknown apps' เพื่อติดตั้งครับนายท่าน",
                errorMessage = "REQUEST_INSTALL_PACKAGES permission required"
            )
        }

        val apkUri = runCatching { fileUriProvider(context, apkFile) }.getOrElse { err ->
            val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            return OtaUpdateReport(
                success = false,
                methodUsed = OtaInstallMethod.FAILED,
                artifactUrl = artifactUrl,
                downloadedArchivePath = archivePath,
                extractedApkPath = apkFile.absolutePath,
                apkSizeBytes = apkSize,
                durationMs = dur,
                errorMessage = "FileProvider URI error: ${err.localizedMessage}"
            )
        }

        val launchRes = installIntentLauncher(context, apkUri)
        val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
        return launchRes.fold(
            onSuccess = { msg ->
                OtaUpdateReport(
                    success = true,
                    methodUsed = OtaInstallMethod.STANDARD_FILEPROVIDER,
                    status = OtaInstallStatus.INSTALLER_LAUNCHED,
                    artifactUrl = artifactUrl,
                    downloadedArchivePath = archivePath,
                    extractedApkPath = apkFile.absolutePath,
                    apkSizeBytes = apkSize,
                    installCommandOutput = msg,
                    durationMs = dur,
                    message = "เปิดหน้าต่างติดตั้ง Android OTA ($msg) สำหรับไฟล์ ${apkFile.name} (${apkSize / 1024} KB) แล้วครับนายท่าน"
                )
            },
            onFailure = { err ->
                OtaUpdateReport(
                    success = false,
                    methodUsed = OtaInstallMethod.FAILED,
                    status = OtaInstallStatus.FAILED,
                    artifactUrl = artifactUrl,
                    downloadedArchivePath = archivePath,
                    extractedApkPath = apkFile.absolutePath,
                    apkSizeBytes = apkSize,
                    durationMs = dur,
                    errorMessage = err.localizedMessage ?: "Failed to start standard Android package installer"
                )
            }
        )
    }

    private fun downloadArtifact(url: String, pat: String, destination: File): Result<File> =
        downloadArtifactWithClient(url, pat, destination, okHttpClient)

    private suspend fun recordTelemetry(report: OtaUpdateReport) {
        val statusMsg = if (report.success) report.message else report.errorMessage
        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "EVOLUTION",
                    actionName = "self_ota_${report.status.name.lowercase(Locale.US)}",
                    inputPayload = report.artifactUrl.take(200),
                    outputPayload = "method=${report.methodUsed.name}; status=${report.status.name}; ${statusMsg}".take(800),
                    success = report.success,
                    durationMs = report.durationMs
                )
            )
            memoryManager?.saveManualOrSystemMemory(
                title = "Self-OTA [${report.methodUsed.name}]",
                content = "$statusMsg | apk=${report.extractedApkPath.substringAfterLast('/')} (${report.apkSizeBytes} bytes)",
                sourceType = "EVOLUTION",
                sourceAppLabel = "ATHENS OTA",
                tags = "evolution,ota,${report.methodUsed.name.lowercase(Locale.US)}",
                importance = 3
            )
        }
    }

    private fun targetUrlOrEmpty(url: String): String = url

    companion object {
        private val GITHUB_PAT_ALLOWED_HOSTS = setOf(
            "api.github.com",
            "github.com",
            "uploads.github.com"
        )

        internal fun shouldAttachGitHubPat(url: String, pat: String): Boolean = runCatching {
            val parsed = java.net.URI(url)
            pat.isNotBlank() &&
                parsed.scheme.equals("https", ignoreCase = true) &&
                parsed.host?.lowercase(Locale.US) in GITHUB_PAT_ALLOWED_HOSTS
        }.getOrDefault(false)

        internal fun redirectSafeClient(client: OkHttpClient): OkHttpClient =
            client.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()

        internal fun downloadArtifactWithClient(
            url: String,
            pat: String,
            destination: File,
            client: OkHttpClient
        ): Result<File> = runCatching {
            val parsed = java.net.URI(url)
            require(parsed.scheme.equals("https", ignoreCase = true) ||
                parsed.scheme.equals("http", ignoreCase = true)
            ) { "OTA artifact URL must use HTTP or HTTPS" }
            require(parsed.host?.isNotBlank() == true) { "OTA artifact URL must contain a valid host" }
            val mayAttachPat = shouldAttachGitHubPat(url, pat)
            val requestBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", "ATHENS-Sovereign-OS/3.0")
            if (mayAttachPat) {
                requestBuilder.header("Authorization", "Bearer $pat")
                requestBuilder.header("Accept", "application/vnd.github+json")
            }

            val safeClient = redirectSafeClient(client)
            val firstResponse = safeClient.newCall(requestBuilder.get().build()).execute()
            val downloadResponse = if (firstResponse.isRedirect) {
                val redirectTarget = firstResponse.use { response ->
                    val location = response.header("Location")
                        ?: error("OTA artifact redirect is missing Location")
                    val resolved = response.request.url.resolve(location)
                        ?: error("OTA artifact redirect Location is invalid")
                    val validatedAddresses = resolveSafeArtifactRedirect(resolved)
                        ?: error("OTA artifact redirect must use a public HTTPS URL")
                    resolved to validatedAddresses
                }
                val (redirectUrl, validatedAddresses) = redirectTarget
                // Pin validated DNS answers to prevent DNS rebinding between validation
                // and the socket connection for this one-hop pre-signed download.
                val redirectClient = safeClient.newBuilder()
                    .dns(object : Dns {
                        override fun lookup(hostname: String): List<InetAddress> {
                            return if (hostname.equals(redirectUrl.host, ignoreCase = true)) {
                                validatedAddresses
                            } else {
                                Dns.SYSTEM.lookup(hostname)
                            }
                        }
                    })
                    .build()
                // Never copy Authorization or GitHub-specific headers to the storage host.
                val redirectRequest = Request.Builder()
                    .url(redirectUrl)
                    .header("User-Agent", "ATHENS-Sovereign-OS/3.0")
                    .get()
                    .build()
                redirectClient.newCall(redirectRequest).execute()
            } else {
                firstResponse
            }

            downloadResponse.use { response ->
                require(!response.isRedirect) {
                    "OTA artifact redirect exceeded the one-hop limit"
                }
                if (!response.isSuccessful) {
                    error("HTTP ${response.code} while downloading OTA artifact")
                }
                val bodyStream = response.body?.byteStream()
                    ?: error("Empty download response body")
                FileOutputStream(destination).use { output ->
                    bodyStream.copyTo(output)
                }
            }
            require(destination.exists() && destination.length() > 4L) {
                "Downloaded artifact is empty"
            }
            destination
        }

        internal fun resolveSafeArtifactRedirect(url: okhttp3.HttpUrl): List<java.net.InetAddress>? = runCatching {
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) {
                return@runCatching null
            }
            val host = url.host.lowercase(Locale.US)
            if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) {
                return@runCatching null
            }
            val addresses = java.net.InetAddress.getAllByName(host).toList()
            val isPublicAddress: (java.net.InetAddress) -> Boolean = { address ->
                if (address.isAnyLocalAddress || address.isLoopbackAddress ||
                    address.isLinkLocalAddress || address.isSiteLocalAddress ||
                    address.isMulticastAddress
                ) {
                    false
                } else {
                    val bytes = address.address
                    if (address is java.net.Inet4Address) {
                        val first = bytes[0].toInt() and 0xff
                        val second = bytes[1].toInt() and 0xff
                        val third = bytes[2].toInt() and 0xff
                        !(first == 0 || first == 10 || first == 100 && second in 64..127 ||
                            first == 169 && second == 254 || first == 172 && second in 16..31 ||
                            first == 192 && (second == 0 || second == 168) ||
                            first == 198 && (second == 18 || second == 19 || second == 51 && third == 100) ||
                            first == 203 && second == 0 && third == 113 || first >= 224)
                    } else {
                        val first = bytes[0].toInt() and 0xff
                        first and 0xfe != 0xfc
                    }
                }
            }
            addresses.takeIf { it.isNotEmpty() && it.all(isPublicAddress) }
        }.getOrNull()

        fun extractAndValidateApk(downloadedFile: File, outputDir: File): Result<File> =
            runCatching {
                require(downloadedFile.exists() && downloadedFile.length() >= 4L) {
                    "Archive/APK file missing or empty"
                }
                outputDir.mkdirs()

                val header = ByteArray(4)
                FileInputStream(downloadedFile).use { it.read(header) }
                val isZipMagic = header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
                require(isZipMagic) { "Downloaded artifact is not a valid ZIP/APK archive (missing PK signature)" }

                // Inspect zip entries: if any entry ends with .apk, extract that inner APK!
                var extractedApk: File? = null
                var hasAndroidManifestAtRoot = false
                val canonicalRoot = outputDir.canonicalPath + File.separator

                ZipInputStream(FileInputStream(downloadedFile)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val name = entry.name.orEmpty()
                        if (!entry.isDirectory) {
                            if (name.equals("AndroidManifest.xml", ignoreCase = true)) {
                                hasAndroidManifestAtRoot = true
                            }
                            if (name.endsWith(".apk", ignoreCase = true) && extractedApk == null) {
                                val safeName = File(name).name.ifBlank { "athens_update.apk" }
                                val target = File(outputDir, safeName)
                                require(target.canonicalPath.startsWith(canonicalRoot)) {
                                    "Blocked unsafe zip path: $name"
                                }
                                FileOutputStream(target).use { out ->
                                    zis.copyTo(out)
                                }
                                extractedApk = target
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }

                val finalApk = when {
                    extractedApk != null -> extractedApk
                    hasAndroidManifestAtRoot || downloadedFile.name.endsWith(".apk", ignoreCase = true) -> {
                        if (downloadedFile.name.endsWith(".apk", ignoreCase = true)) downloadedFile
                        else downloadedFile.copyTo(File(outputDir, "athens_direct_update.apk"), overwrite = true)
                    }
                    else -> error("No .apk entry found inside artifact archive")
                }

                require(finalApk.exists() && finalApk.length() >= 4L) { "Extracted APK file is empty" }
                val apkHeader = ByteArray(2)
                FileInputStream(finalApk).use { it.read(apkHeader) }
                require(apkHeader[0] == 0x50.toByte() && apkHeader[1] == 0x4B.toByte()) {
                    "Extracted APK failed ZIP/APK signature verification"
                }
                finalApk
            }

        private fun defaultCanRequestPackageInstalls(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
            } else {
                true
            }

        private fun defaultFileProviderUri(context: Context, apkFile: File): Uri =
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)

        @Suppress("DEPRECATION")
        private fun defaultLaunchInstallIntent(context: Context, apkUri: Uri): Result<String> =
            runCatching {
                val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                    putExtra(Intent.EXTRA_RETURN_RESULT, true)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                "ACTION_INSTALL_PACKAGE"
            }

        private fun defaultOpenUnknownAppSourcesSettings(context: Context): Result<String> =
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    "ACTION_MANAGE_UNKNOWN_APP_SOURCES"
                } else {
                    "LEGACY_OS"
                }
            }
    }
}
