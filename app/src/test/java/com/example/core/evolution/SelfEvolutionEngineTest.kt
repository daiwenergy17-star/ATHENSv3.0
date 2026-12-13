package com.example.core.evolution

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AthensApplication
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.omni.AdbDetectionInfo
import com.example.core.omni.RootDetectionInfo
import com.example.core.omni.RootEscalationEngine
import com.example.core.omni.ShellProcessResult
import com.example.core.omni.ShizukuDetectionInfo
import com.example.core.omni.SystemShellBridge
import com.example.core.proactive.ProactiveAlertBus
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.tools.SovereignToolRegistry
import com.example.data.local.AthensDatabase
import com.example.data.local.SovereignPreferences
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SelfEvolutionEngineTest {

    private lateinit var context: Context
    private lateinit var db: AthensDatabase
    private lateinit var preferences: SovereignPreferences
    private lateinit var memoryManager: TotalRecallMemoryManager
    private lateinit var shellBridge: SystemShellBridge

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AthensDatabase::class.java)
            .allowMainThreadQueries()
            .addMigrations(
                AthensDatabase.MIGRATION_1_2,
                AthensDatabase.MIGRATION_2_3,
                AthensDatabase.MIGRATION_3_4,
                AthensDatabase.MIGRATION_4_5
            )
            .addCallback(AthensDatabase.TOTAL_RECALL_CALLBACK)
            .build()
        preferences = SovereignPreferences(context)
        memoryManager = TotalRecallMemoryManager(
            memoryDao = db.memoryDao(),
            auditLogDao = db.auditLogDao(),
            selfPackageName = context.packageName,
            knowledgeGraphDao = db.knowledgeGraphDao()
        )
        shellBridge = SystemShellBridge(preferences = preferences, auditLogDao = db.auditLogDao())
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        runBlocking {
            ProactiveAlertBus.resetForTests()
            val app = context as? AthensApplication
            if (app != null) {
                withTimeout(5_000) { app.shutdownForTests() }
            }
        }
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun gitHubClient_inspectsRepoReadsFileBlocksMainCommitAndOpensPr() = runBlocking {
        preferences.setGitHubEvolutionConfig("ghp_test_sovereign_pat_1234", "daiwenergy17-star/ATHENSv3.0")
        val readmeB64 = Base64.encodeToString("ATHENS v3.0 Sovereign Blueprint".toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)

        var lastPutBody = ""
        var lastPostBranchRef = ""
        val server = startHttpStub { method, path, body ->
            when {
                method == "GET" && path == "/repos/daiwenergy17-star/ATHENSv3.0" ->
                    HttpStubReply(200, "application/json", """{"full_name":"daiwenergy17-star/ATHENSv3.0","default_branch":"main","private":false,"permissions":{"push":true,"admin":true}}""".toByteArray())
                method == "GET" && path.startsWith("/repos/daiwenergy17-star/ATHENSv3.0/contents?") ->
                    HttpStubReply(200, "application/json", """[{"name":"app","path":"app","type":"dir","size":0,"sha":"sha_dir"},{"name":"README.md","path":"README.md","type":"file","size":31,"sha":"sha_readme"}]""".toByteArray())
                method == "GET" && path.startsWith("/repos/daiwenergy17-star/ATHENSv3.0/contents/README.md") ->
                    HttpStubReply(200, "application/json", """{"name":"README.md","path":"README.md","type":"file","size":31,"sha":"sha_readme","content":"$readmeB64"}""".toByteArray())
                method == "GET" && path.startsWith("/repos/daiwenergy17-star/ATHENSv3.0/git/ref/heads/main") ->
                    HttpStubReply(200, "application/json", """{"ref":"refs/heads/main","object":{"sha":"base_sha_deadbeef"}}""".toByteArray())
                method == "POST" && path == "/repos/daiwenergy17-star/ATHENSv3.0/git/refs" -> {
                    lastPostBranchRef = body
                    HttpStubReply(201, "application/json", """{"ref":"refs/heads/created"}""".toByteArray())
                }
                method == "GET" && path.contains("/contents/app/AutoFeature.kt") ->
                    HttpStubReply(404, "application/json", """{"message":"Not Found"}""".toByteArray())
                method == "PUT" && path.endsWith("/contents/app/AutoFeature.kt") -> {
                    lastPutBody = body
                    HttpStubReply(201, "application/json", """{"content":{"sha":"new_file_sha"},"commit":{"sha":"commit_sha_cafe1234"}}""".toByteArray())
                }
                method == "POST" && path == "/repos/daiwenergy17-star/ATHENSv3.0/pulls" ->
                    HttpStubReply(201, "application/json", """{"number":42,"html_url":"https://github.com/daiwenergy17-star/ATHENSv3.0/pull/42"}""".toByteArray())
                else -> HttpStubReply(404, "application/json", """{"message":"Unhandled $method $path"}""".toByteArray())
            }
        }

        try {
            val client = GitHubEvolutionClient(
                preferences = preferences,
                auditLogDao = db.auditLogDao(),
                baseApiUrl = server.baseUrl
            )

            val conn = client.testConnection()
            assertTrue(conn.success)
            assertEquals("main", conn.defaultBranch)
            assertTrue(conn.permissionsSummary.contains("push=true"))

            val nodes = client.listRepoFiles(path = "", ref = "main").getOrThrow()
            assertEquals(2, nodes.size)
            assertEquals("dir", nodes.first().type)

            val file = client.readRepoFile(path = "README.md", ref = "main")
            assertTrue(file.success)
            assertEquals("ATHENS v3.0 Sovereign Blueprint", file.contentText)

            val directMainBlock = client.commitFileBase64(
                branchName = "main",
                filePath = "app/AutoFeature.kt",
                newContentText = "package com.example\n",
                commitMessage = "Should be blocked"
            )
            assertTrue(directMainBlock.isFailure)
            assertTrue(directMainBlock.exceptionOrNull()?.message.orEmpty().contains("protected branch"))

            val patchResult = client.proposeSelfPatch(
                slug = "Auto Fix Build",
                filePath = "app/AutoFeature.kt",
                newContent = "package com.example\nval autoEvolutionReady = true\n",
                commitMessage = "feat: add AutoFeature"
            )
            assertTrue(patchResult.errorMessage, patchResult.success)
            assertTrue(patchResult.branchName.startsWith("athens-auto/"))
            assertTrue(patchResult.branchName.endsWith("-auto-fix-build"))
            assertEquals("commit_sha_cafe1234", patchResult.commitSha)
            assertEquals(42, patchResult.prNumber)
            assertTrue(lastPostBranchRef.contains("refs/heads/athens-auto/"))

            val putObj = Json.parseToJsonElement(lastPutBody).jsonObject
            val encodedSent = putObj["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val decodedSent = String(Base64.decode(encodedSent, Base64.DEFAULT), StandardCharsets.UTF_8)
            assertTrue(decodedSent.contains("autoEvolutionReady = true"))
        } finally {
            server.close()
        }
    }

    @Test
    fun ciMonitor_extractsFailures_discoversGreenApkArtifact_andEnforcesMaxRetries() = runBlocking {
        preferences.setGitHubEvolutionConfig("ghp_test_pat", "daiwenergy17-star/ATHENSv3.0")
        var serverBaseUrl = ""
        val server = startHttpStub { _, path, _ ->
            when {
                path.contains("/actions/runs?") && path.contains("branch=athens-auto%2Ffix") ->
                    HttpStubReply(200, "application/json", """{"workflow_runs":[{"id":101,"run_number":88,"name":"Android CI","status":"completed","conclusion":"failure","head_branch":"athens-auto/fix","head_sha":"bad1234","html_url":"https://github.com/run/101"}]}""".toByteArray())
                path == "/repos/daiwenergy17-star/ATHENSv3.0/actions/runs/101/jobs?per_page=20" ->
                    HttpStubReply(200, "application/json", """{"jobs":[{"id":501,"name":"build-and-test","conclusion":"failure","steps":[{"name":"Compile Kotlin","conclusion":"failure"}]}]}""".toByteArray())
                path == "/repos/daiwenergy17-star/ATHENSv3.0/actions/jobs/501/logs" ->
                    HttpStubReply(200, "text/plain", "Starting Gradle 9.3.1...\ne: file:///app/Main.kt:12:5 Unresolved reference: missingSymbol\nFAILURE: Build failed with an exception.".toByteArray())
                path.contains("/actions/runs?") && path.contains("branch=main") ->
                    HttpStubReply(200, "application/json", """{"workflow_runs":[{"id":202,"run_number":89,"name":"Android CI","status":"completed","conclusion":"success","head_branch":"main","head_sha":"good999","html_url":"https://github.com/run/202"}]}""".toByteArray())
                path == "/repos/daiwenergy17-star/ATHENSv3.0/actions/runs/202/artifacts?per_page=20" ->
                    HttpStubReply(200, "application/json", """{"artifacts":[{"id":701,"name":"test-report","size_in_bytes":2048,"archive_download_url":"$serverBaseUrl/artifacts/701.zip","expired":false},{"id":702,"name":"athens-debug-apk","size_in_bytes":1048576,"archive_download_url":"$serverBaseUrl/artifacts/702.zip","expired":false}]}""".toByteArray())
                else -> HttpStubReply(404, "application/json", """{"message":"Not Found"}""".toByteArray())
            }
        }
        serverBaseUrl = server.baseUrl

        try {
            val monitor = CiBuildMonitor(
                preferences = preferences,
                auditLogDao = db.auditLogDao(),
                memoryManager = memoryManager,
                baseApiUrl = server.baseUrl
            )

            val failReport = monitor.checkCiStatus(branch = "athens-auto/fix", maxRetries = 3, currentRetryAttempt = 0)
            assertTrue(failReport.success)
            assertEquals("failure", failReport.conclusion)
            assertEquals(1, failReport.failedJobs.size)
            assertTrue(failReport.errorLogExcerpt.contains("Unresolved reference: missingSymbol"))
            assertTrue(failReport.shouldHealRetry)
            assertEquals(3, failReport.retryQuotaRemaining)

            val greenReport = monitor.checkCiStatus(branch = "main")
            assertTrue(greenReport.success)
            assertEquals("success", greenReport.conclusion)
            assertEquals(2, greenReport.apkArtifacts.size)
            assertEquals("${server.baseUrl}/artifacts/702.zip", greenReport.recommendedDownloadUrl)

            // Self-healing loop caps cleanly at maxRetries = 3 on persistent failures
            var patchCount = 0
            val cappedHeal = monitor.runSelfHealingLoop(
                branch = "athens-auto/broken",
                maxRetries = 3,
                statusChecker = { failReport },
                patchApplier = { _, _ ->
                    patchCount += 1
                    true
                }
            )
            assertFalse(cappedHeal.success)
            assertEquals(3, patchCount)
            assertEquals(3, cappedHeal.attemptsUsed)
            assertEquals("MAX_RETRIES_EXCEEDED", cappedHeal.stoppedReason)

            // Self-healing loop succeeds when attempt 1 heals to green
            val healedReport = monitor.runSelfHealingLoop(
                branch = "athens-auto/fix",
                maxRetries = 3,
                statusChecker = { attempt -> if (attempt == 0) failReport else greenReport },
                patchApplier = { _, _ -> true }
            )
            assertTrue(healedReport.success)
            assertEquals(1, healedReport.attemptsUsed)
            assertEquals("CI_GREEN", healedReport.stoppedReason)
        } finally {
            server.close()
        }
    }

    @Test
    fun selfOtaInstaller_extractsZipApkSafely_andRoutesTwoTierInstall() = runBlocking {
        preferences.setGitHubEvolutionConfig("ghp_ota_pat", "daiwenergy17-star/ATHENSv3.0")

        val fakeInnerApkBytes = createMinimalZipBytes(
            mapOf("AndroidManifest.xml" to "<manifest/>".toByteArray())
        )
        val validArtifactZip = createMinimalZipBytes(
            mapOf("app-debug.apk" to fakeInnerApkBytes)
        )

        val tempDir = File(context.cacheDir, "ota_unit_test_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val zipFile = File(tempDir, "artifact.zip").apply { writeBytes(validArtifactZip) }
            val extractedDir = File(tempDir, "extracted")
            val apkRes = SelfOtaInstaller.extractAndValidateApk(zipFile, extractedDir)
            assertTrue(apkRes.isSuccess)
            assertEquals("app-debug.apk", apkRes.getOrThrow().name)

            val corruptFile = File(tempDir, "bad.bin").apply { writeText("not-a-zip") }
            assertTrue(SelfOtaInstaller.extractAndValidateApk(corruptFile, extractedDir).isFailure)

            // Traversal zip entry name is sanitized cleanly to safe file name inside outputDir
            val traversalZipBytes = createMinimalZipBytes(
                mapOf("../../app-escaped.apk" to fakeInnerApkBytes)
            )
            val traversalZip = File(tempDir, "traversal.zip").apply { writeBytes(traversalZipBytes) }
            val safeExtracted = SelfOtaInstaller.extractAndValidateApk(traversalZip, extractedDir).getOrThrow()
            assertTrue(safeExtracted.canonicalPath.startsWith(extractedDir.canonicalPath))

            // 1) Tier 1A: Root SU silent pm install -r
            val executedCommands = mutableListOf<List<String>>()
            val rootedEngine = RootEscalationEngine(
                context = context,
                preferences = preferences,
                auditLogDao = db.auditLogDao(),
                systemShellBridge = shellBridge,
                rootDetector = { RootDetectionInfo("/sbin/su", "MAGISK", listOf("/sbin/su")) },
                processRunner = { cmd, _ ->
                    executedCommands.add(cmd)
                    val joined = cmd.joinToString(" ")
                    when {
                        joined.endsWith("id") -> ShellProcessResult(true, 0, "uid=0(root)")
                        joined.contains("pm install -r") -> ShellProcessResult(true, 0, "Success")
                        else -> ShellProcessResult(false, 1, stderr = "unknown")
                    }
                }
            )
            val rootOta = SelfOtaInstaller(
                context = context,
                preferences = preferences,
                auditLogDao = db.auditLogDao(),
                rootEscalationEngine = rootedEngine,
                memoryManager = memoryManager
            )
            val rootReport = rootOta.installExtractedApk(apkRes.getOrThrow(), fakeInnerApkBytes.size.toLong())
            assertTrue(rootReport.success)
            assertEquals(OtaInstallMethod.SILENT_ROOT_PM, rootReport.methodUsed)
            assertEquals(OtaInstallStatus.INSTALLED, rootReport.status)
            assertTrue(executedCommands.any { it.joinToString(" ").contains("pm install -r") })

            // 2) Tier 1B: Unrooted + Shizuku silent pm install -r
            val shizukuEngine = RootEscalationEngine(
                context = context,
                preferences = preferences,
                auditLogDao = db.auditLogDao(),
                systemShellBridge = shellBridge,
                rootDetector = { RootDetectionInfo("", "NONE", emptyList()) },
                shizukuDetector = { ShizukuDetectionInfo(true, "/data/local/tmp/rish") },
                processRunner = { cmd, _ ->
                    val joined = cmd.joinToString(" ")
                    if (joined.contains("pm install -r")) ShellProcessResult(true, 0, "Success")
                    else ShellProcessResult(false, 1)
                }
            )
            val shizukuOta = SelfOtaInstaller(
                context = context,
                preferences = preferences,
                auditLogDao = db.auditLogDao(),
                rootEscalationEngine = shizukuEngine,
                memoryManager = memoryManager
            )
            val shizukuReport = shizukuOta.installExtractedApk(apkRes.getOrThrow(), fakeInnerApkBytes.size.toLong())
            assertTrue(shizukuReport.success)
            assertEquals(OtaInstallMethod.SILENT_SHIZUKU_PM, shizukuReport.methodUsed)
            assertEquals(OtaInstallStatus.INSTALLED, shizukuReport.status)

            // 3) Tier 2A: Unrooted + no Shizuku + permission denied -> PERMISSION_REQUIRED
            val unrootedEngine = RootEscalationEngine(
                context = context,
                preferences = preferences,
                auditLogDao = db.auditLogDao(),
                systemShellBridge = shellBridge,
                rootDetector = { RootDetectionInfo("", "NONE", emptyList()) },
                shizukuDetector = { ShizukuDetectionInfo(false, "") },
                adbDetector = { AdbDetectionInfo(false) }
            )
            var unknownSourcesOpened = false
            val permDeniedOta = SelfOtaInstaller(
                context = context,
                preferences = preferences,
                auditLogDao = db.auditLogDao(),
                rootEscalationEngine = unrootedEngine,
                memoryManager = memoryManager,
                canInstallPackagesChecker = { false },
                unknownSourcesSettingsLauncher = {
                    unknownSourcesOpened = true
                    Result.success("OPENED")
                }
            )
            val permDeniedReport = permDeniedOta.installExtractedApk(apkRes.getOrThrow(), fakeInnerApkBytes.size.toLong())
            assertFalse(permDeniedReport.success)
            assertTrue(permDeniedReport.requiresInstallPermission)
            assertTrue(unknownSourcesOpened)
            assertEquals(OtaInstallMethod.PERMISSION_REQUIRED, permDeniedReport.methodUsed)

            // 4) Tier 2B: Full HTTP download + unzip + FileProvider + ACTION_INSTALL_PACKAGE + telemetry
            val artifactServer = startHttpStub { _, path, _ ->
                if (path == "/ota/athens-debug.zip") {
                    HttpStubReply(200, "application/zip", validArtifactZip)
                } else {
                    HttpStubReply(404, "text/plain", "missing".toByteArray())
                }
            }
            try {
                var launchedUri: Uri? = null
                val standardOta = SelfOtaInstaller(
                    context = context,
                    preferences = preferences,
                    auditLogDao = db.auditLogDao(),
                    rootEscalationEngine = unrootedEngine,
                    memoryManager = memoryManager,
                    canInstallPackagesChecker = { true },
                    fileUriProvider = { _, f -> Uri.parse("content://${context.packageName}.fileprovider/athens_ota_cache/${f.name}") },
                    installIntentLauncher = { _, uri ->
                        launchedUri = uri
                        Result.success("ACTION_INSTALL_PACKAGE")
                    }
                )
                val fullReport = standardOta.downloadAndInstallOta(
                    artifactUrl = "${artifactServer.baseUrl}/ota/athens-debug.zip"
                )
                assertTrue(fullReport.errorMessage, fullReport.success)
                assertEquals(OtaInstallMethod.STANDARD_FILEPROVIDER, fullReport.methodUsed)
                assertEquals(OtaInstallStatus.INSTALLER_LAUNCHED, fullReport.status)
                assertEquals(fakeInnerApkBytes.size.toLong(), fullReport.apkSizeBytes)
                assertTrue(launchedUri.toString().contains(".fileprovider/"))
                assertTrue(
                    "The downloaded archive must be deleted after extraction and install handoff",
                    File(context.cacheDir, "athens_ota").listFiles().orEmpty()
                        .none { it.isFile && it.name.endsWith(".download", ignoreCase = true) }
                )
                assertTrue(
                    "The extracted APK must remain available for the installer",
                    File(fullReport.extractedApkPath).exists()
                )

                val evoLogs = db.auditLogDao().getLatestLogs(10).filter { it.category == "EVOLUTION" }
                assertTrue(evoLogs.any { it.actionName == "self_ota_installer_launched" && it.success })
                val evoMem = memoryManager.searchMemories("Self-OTA", 5)
                assertTrue(evoMem.any { it.sourceType == "EVOLUTION" })
            } finally {
                artifactServer.close()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun toolRegistry_declaresExecutesEvolutionTools_andRejectsOffline() = runBlocking {
        preferences.setGitHubEvolutionConfig("ghp_registry_pat", "daiwenergy17-star/ATHENSv3.0")
        val contentB64 = Base64.encodeToString("class Sample {}".toByteArray(), Base64.NO_WRAP)
        val innerApk = createMinimalZipBytes(mapOf("AndroidManifest.xml" to "<manifest/>".toByteArray()))
        val artifactZip = createMinimalZipBytes(mapOf("athens-debug.apk" to innerApk))

        var serverUrl = ""
        val server = startHttpStub { method, path, _ ->
            when {
                method == "GET" && path.contains("/contents?") ->
                    HttpStubReply(200, "application/json", """[{"name":"MainActivity.kt","path":"app/src/MainActivity.kt","type":"file","size":1024,"sha":"s1"}]""".toByteArray())
                method == "GET" && path.contains("/contents/app/src/MainActivity.kt") ->
                    HttpStubReply(200, "application/json", """{"type":"file","path":"app/src/MainActivity.kt","sha":"s1","size":14,"content":"$contentB64"}""".toByteArray())
                method == "GET" && path.contains("/git/ref/heads/main") ->
                    HttpStubReply(200, "application/json", """{"object":{"sha":"base123"}}""".toByteArray())
                method == "POST" && path.endsWith("/git/refs") ->
                    HttpStubReply(201, "application/json", """{"ref":"refs/heads/athens-auto/test"}""".toByteArray())
                method == "PUT" && path.contains("/contents/") ->
                    HttpStubReply(201, "application/json", """{"commit":{"sha":"c789"},"content":{"sha":"f789"}}""".toByteArray())
                method == "POST" && path.endsWith("/pulls") ->
                    HttpStubReply(201, "application/json", """{"number":99,"html_url":"https://github.com/pr/99"}""".toByteArray())
                method == "GET" && path.contains("/actions/runs?") ->
                    HttpStubReply(200, "application/json", """{"workflow_runs":[{"id":301,"run_number":99,"name":"CI","status":"completed","conclusion":"success","head_branch":"main","head_sha":"green1","html_url":"https://github.com/run/301"}]}""".toByteArray())
                method == "GET" && path.contains("/actions/runs/301/artifacts") ->
                    HttpStubReply(200, "application/json", """{"artifacts":[{"id":801,"name":"athens-debug-apk","size_in_bytes":256,"archive_download_url":"$serverUrl/dl/801.zip","expired":false}]}""".toByteArray())
                method == "GET" && path == "/dl/801.zip" ->
                    HttpStubReply(200, "application/zip", artifactZip)
                else -> HttpStubReply(404, "application/json", """{"message":"Not found $path"}""".toByteArray())
            }
        }
        serverUrl = server.baseUrl

        try {
            val ghClient = GitHubEvolutionClient(preferences, db.auditLogDao(), baseApiUrl = server.baseUrl)
            val ciMon = CiBuildMonitor(preferences, db.auditLogDao(), memoryManager, baseApiUrl = server.baseUrl)
            val unrooted = RootEscalationEngine(
                context = context,
                preferences = preferences,
                auditLogDao = db.auditLogDao(),
                systemShellBridge = shellBridge,
                rootDetector = { RootDetectionInfo("", "NONE", emptyList()) },
                shizukuDetector = { ShizukuDetectionInfo(false, "") }
            )
            val otaInstaller = SelfOtaInstaller(
                context = context,
                preferences = preferences,
                auditLogDao = db.auditLogDao(),
                rootEscalationEngine = unrooted,
                memoryManager = memoryManager,
                ciBuildMonitor = ciMon,
                canInstallPackagesChecker = { true },
                fileUriProvider = { _, f -> Uri.parse("content://test/${f.name}") },
                installIntentLauncher = { _, _ -> Result.success("LAUNCHED") }
            )

            val registry = SovereignToolRegistry(
                telemetryCollector = DeviceTelemetryCollector(context),
                auditLogDao = db.auditLogDao(),
                localModelDao = db.localModelDao(),
                preferences = preferences,
                memoryManager = memoryManager,
                context = context,
                gitHubEvolutionClient = ghClient,
                ciBuildMonitor = ciMon,
                selfOtaInstaller = otaInstaller
            )

            val declaredNames = registry.geminiToolDeclarations()[0]
                .jsonObject["functionDeclarations"]!!
                .jsonArray
                .map { it.jsonObject["name"]!!.jsonPrimitive.content }
                .toSet()

            val evolutionTools = setOf(
                "inspect_self_code",
                "propose_self_patch",
                "check_ci_build_status",
                "trigger_self_ota_update"
            )
            assertTrue(declaredNames.containsAll(evolutionTools))
            evolutionTools.forEach { toolName ->
                assertFalse("$toolName must remain online-only", toolName in SovereignToolRegistry.OFFLINE_TOOL_NAMES)
                val offlineBlocked = registry.executeOfflineTool(toolName, buildJsonObject {})
                assertFalse(offlineBlocked.success)
            }

            val inspectEvent = registry.executeCloudTool("inspect_self_code", buildJsonObject {
                put("mode", "read")
                put("path", "app/src/MainActivity.kt")
                put("branch", "main")
            })
            assertTrue(inspectEvent.success)
            assertTrue(inspectEvent.resultJson.contains("class Sample {}"))

            val patchEvent = registry.executeCloudTool("propose_self_patch", buildJsonObject {
                put("slug", "ci-heal")
                put("file_path", "app/src/NewTool.kt")
                put("new_content", "object NewTool")
                put("commit_message", "feat: add NewTool")
            })
            assertTrue(patchEvent.success)
            assertEquals(99, Json.parseToJsonElement(patchEvent.resultJson).jsonObject["prNumber"]?.jsonPrimitive?.intOrNull)

            val ciEvent = registry.executeCloudTool("check_ci_build_status", buildJsonObject {
                put("branch", "main")
            })
            assertTrue(ciEvent.success)
            assertTrue(ciEvent.resultJson.contains("801.zip"))

            val otaEvent = registry.executeCloudTool("trigger_self_ota_update", buildJsonObject {
                put("branch", "main")
            })
            assertTrue(otaEvent.success)
            assertEquals(
                true,
                Json.parseToJsonElement(otaEvent.resultJson).jsonObject["success"]?.jsonPrimitive?.booleanOrNull
            )
        } finally {
            server.close()
        }
    }

    private fun createMinimalZipBytes(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (name, data) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private data class HttpStubReply(
        val code: Int,
        val contentType: String,
        val body: ByteArray
    )

    private class LocalStubServer(
        private val socket: ServerSocket,
        val baseUrl: String
    ) : AutoCloseable {
        @Volatile
        private var running = true
        private val pool = Executors.newCachedThreadPool()

        fun start(handler: (method: String, path: String, body: String) -> HttpStubReply) {
            pool.execute {
                runCatching {
                    while (running && !socket.isClosed) {
                        val client = runCatching { socket.accept() }.getOrNull() ?: break
                        pool.execute {
                            runCatching {
                                client.use { s ->
                                    s.soTimeout = 3000
                                    val input = BufferedInputStream(s.getInputStream())
                                    val requestLine = readLine(input) ?: return@use
                                    val parts = requestLine.split(" ")
                                    val method = parts.getOrElse(0) { "GET" }
                                    val path = parts.getOrElse(1) { "/" }

                                    var contentLength = 0
                                    while (true) {
                                        val headerLine = readLine(input) ?: break
                                        if (headerLine.isEmpty()) break
                                        val idx = headerLine.indexOf(':')
                                        if (idx > 0) {
                                            val k = headerLine.substring(0, idx).trim()
                                            val v = headerLine.substring(idx + 1).trim()
                                            if (k.equals("Content-Length", ignoreCase = true)) {
                                                contentLength = v.toIntOrNull() ?: 0
                                            }
                                        }
                                    }
                                    val bodyBytes = if (contentLength > 0) {
                                        ByteArray(contentLength).also { buf ->
                                            var read = 0
                                            while (read < contentLength) {
                                                val r = input.read(buf, read, contentLength - read)
                                                if (r <= 0) break
                                                read += r
                                            }
                                        }
                                    } else ByteArray(0)
                                    val bodyStr = String(bodyBytes, StandardCharsets.UTF_8)

                                    val reply = handler(method, path, bodyStr)
                                    val statusText = when (reply.code) {
                                        200 -> "OK"
                                        201 -> "Created"
                                        404 -> "Not Found"
                                        else -> "Error"
                                    }
                                    val headerBytes = (
                                        "HTTP/1.1 ${reply.code} $statusText\r\n" +
                                            "Content-Type: ${reply.contentType}\r\n" +
                                            "Content-Length: ${reply.body.size}\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(StandardCharsets.US_ASCII)
                                    val out = s.getOutputStream()
                                    out.write(headerBytes)
                                    out.write(reply.body)
                                    out.flush()
                                }
                            }
                        }
                    }
                }
            }
        }

        private fun readLine(input: BufferedInputStream): String? {
            val bytes = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b == -1) {
                    return if (bytes.size() == 0) null else bytes.toString(StandardCharsets.US_ASCII.name())
                }
                if (b == '\n'.code) break
                if (b != '\r'.code) bytes.write(b)
            }
            return bytes.toString(StandardCharsets.US_ASCII.name())
        }

        override fun close() {
            running = false
            runCatching { socket.close() }
            pool.shutdownNow()
            runCatching { pool.awaitTermination(1, TimeUnit.SECONDS) }
        }
    }

    private fun startHttpStub(
        handler: (method: String, path: String, body: String) -> HttpStubReply
    ): LocalStubServer {
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val server = LocalStubServer(ss, "http://127.0.0.1:${ss.localPort}")
        server.start(handler)
        return server
    }
}
