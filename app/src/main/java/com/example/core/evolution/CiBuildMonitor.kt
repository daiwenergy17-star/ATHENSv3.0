package com.example.core.evolution

import android.os.SystemClock
import com.example.core.memory.TotalRecallMemoryManager
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.SovereignPreferences
import com.example.data.local.SovereignSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale

@Serializable
data class CiJobFailureSummary(
    val jobId: Long,
    val jobName: String,
    val conclusion: String,
    val failedSteps: List<String> = emptyList()
)

@Serializable
data class CiArtifactInfo(
    val artifactId: Long,
    val name: String,
    val sizeInBytes: Long = 0L,
    val archiveDownloadUrl: String = "",
    val expired: Boolean = false
)

@Serializable
data class CiStatusReport(
    val success: Boolean,
    val repo: String,
    val branch: String = "",
    val runId: Long = 0L,
    val runNumber: Int = 0,
    val workflowName: String = "",
    val status: String = "",
    val conclusion: String = "",
    val commitSha: String = "",
    val htmlUrl: String = "",
    val failedJobs: List<CiJobFailureSummary> = emptyList(),
    val errorLogExcerpt: String = "",
    val apkArtifacts: List<CiArtifactInfo> = emptyList(),
    val recommendedDownloadUrl: String = "",
    val retryQuotaRemaining: Int = 0,
    val shouldHealRetry: Boolean = false,
    val durationMs: Long = 1L,
    val message: String = "",
    val errorMessage: String = ""
)

data class SelfHealAttemptRecord(
    val attemptNumber: Int,
    val branchName: String,
    val commitSha: String,
    val ciConclusion: String,
    val patchApplied: Boolean,
    val summary: String
)

data class SelfHealReport(
    val success: Boolean,
    val finalStatus: CiStatusReport? = null,
    val attemptsUsed: Int = 0,
    val maxRetries: Int = CiBuildMonitor.DEFAULT_MAX_RETRIES,
    val stoppedReason: String = "",
    val attempts: List<SelfHealAttemptRecord> = emptyList(),
    val summary: String = ""
)

class CiBuildMonitor(
    private val preferences: SovereignPreferences,
    private val auditLogDao: AuditLogDao,
    private val memoryManager: TotalRecallMemoryManager? = null,
    private val okHttpClient: OkHttpClient = GitHubEvolutionClient.defaultOkHttp(),
    private val baseApiUrl: String = GitHubEvolutionClient.DEFAULT_GITHUB_API
) {
    private val jsonParser = Json { ignoreUnknownKeys = true }

    suspend fun checkCiStatus(
        branch: String = "",
        commitSha: String = "",
        maxRetries: Int = DEFAULT_MAX_RETRIES,
        currentRetryAttempt: Int = 0,
        repoOverride: String = ""
    ): CiStatusReport = withContext(Dispatchers.IO) {
        val start = SystemClock.elapsedRealtime()
        val settings = preferences.currentSettings()
        val repo = SovereignSettings.normalizeGitHubRepo(repoOverride.ifBlank { settings.githubRepo })
        val pat = settings.githubPat.trim()
        val cleanBranch = branch.trim()
        val cleanSha = commitSha.trim()
        val boundedMaxRetries = maxRetries.coerceIn(1, 5)

        val report = runCatching {
            val queryParams = buildList {
                add("per_page=10")
                if (cleanBranch.isNotBlank()) add("branch=${URLEncoder.encode(cleanBranch, "UTF-8")}")
                if (cleanSha.isNotBlank()) add("head_sha=${URLEncoder.encode(cleanSha, "UTF-8")}")
            }.joinToString("&")

            val runsUrl = "${baseApiUrl.trimEnd('/')}/repos/$repo/actions/runs?$queryParams"
            val runsJson = executeGetJson(runsUrl, pat)
            val runsArr = runsJson["workflow_runs"]?.jsonArray.orEmpty()
            val targetRun = runsArr.firstOrNull { elem ->
                val obj = elem.jsonObject
                val branchOk = cleanBranch.isBlank() ||
                    obj["head_branch"]?.jsonPrimitive?.contentOrNull.equals(cleanBranch, ignoreCase = true)
                val shaOk = cleanSha.isBlank() ||
                    obj["head_sha"]?.jsonPrimitive?.contentOrNull.orEmpty().startsWith(cleanSha, ignoreCase = true)
                branchOk && shaOk
            }?.jsonObject ?: runsArr.firstOrNull()?.jsonObject

            if (targetRun == null) {
                val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                return@runCatching CiStatusReport(
                    success = false,
                    repo = repo,
                    branch = cleanBranch.ifBlank { "main" },
                    durationMs = dur,
                    errorMessage = "ไม่พบประวัติ GitHub Actions Workflow Run สำหรับเงื่อนไขที่ระบุครับ"
                )
            }

            val runId = targetRun["id"]?.jsonPrimitive?.longOrNull ?: 0L
            val runNumber = targetRun["run_number"]?.jsonPrimitive?.intOrNull ?: 0
            val wfName = targetRun["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val status = targetRun["status"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val conclusion = targetRun["conclusion"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val headBranch = targetRun["head_branch"]?.jsonPrimitive?.contentOrNull ?: cleanBranch
            val headSha = targetRun["head_sha"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val htmlUrl = targetRun["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty()

            var failedJobs = emptyList<CiJobFailureSummary>()
            var errorLogExcerpt = ""
            var artifacts = emptyList<CiArtifactInfo>()
            var recommendedUrl = ""

            val isFailure = conclusion.equals("failure", ignoreCase = true) ||
                conclusion.equals("timed_out", ignoreCase = true) ||
                conclusion.equals("cancelled", ignoreCase = true)

            if (isFailure && runId > 0L) {
                failedJobs = fetchFailedJobs(repo, pat, runId)
                val firstFailedJobId = failedJobs.firstOrNull()?.jobId ?: 0L
                errorLogExcerpt = fetchFailureLogExcerpt(repo, pat, runId, firstFailedJobId, failedJobs)
            } else if (conclusion.equals("success", ignoreCase = true) && runId > 0L) {
                artifacts = fetchApkArtifacts(repo, pat, runId)
                recommendedUrl = artifacts
                    .filter { !it.expired && it.archiveDownloadUrl.isNotBlank() }
                    .sortedByDescending { scoreApkArtifact(it.name) }
                    .firstOrNull()
                    ?.archiveDownloadUrl
                    .orEmpty()
            }

            val quotaRemaining = (boundedMaxRetries - currentRetryAttempt).coerceAtLeast(0)
            val shouldRetry = isFailure && quotaRemaining > 0
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val summaryMsg = when {
                conclusion.equals("success", true) ->
                    "CI #$runNumber ($wfName @ $headBranch) ผ่าน 100% — พบ ${artifacts.size} Artifact"
                isFailure ->
                    "CI #$runNumber ($wfName @ $headBranch) สถานะ $conclusion — พัง ${failedJobs.size} Jobs (โควตาแก้ซ้ำเหลือ $quotaRemaining/$boundedMaxRetries)"
                else ->
                    "CI #$runNumber ($wfName @ $headBranch) กำลังทำงาน: status=$status"
            }

            CiStatusReport(
                success = true,
                repo = repo,
                branch = headBranch,
                runId = runId,
                runNumber = runNumber,
                workflowName = wfName,
                status = status,
                conclusion = conclusion,
                commitSha = headSha,
                htmlUrl = htmlUrl,
                failedJobs = failedJobs,
                errorLogExcerpt = errorLogExcerpt,
                apkArtifacts = artifacts,
                recommendedDownloadUrl = recommendedUrl,
                retryQuotaRemaining = quotaRemaining,
                shouldHealRetry = shouldRetry,
                durationMs = dur,
                message = summaryMsg
            )
        }.getOrElse { err ->
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            CiStatusReport(
                success = false,
                repo = repo,
                branch = cleanBranch,
                durationMs = dur,
                errorMessage = err.localizedMessage ?: "Failed to query GitHub Actions CI"
            )
        }

        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "EVOLUTION",
                    actionName = "check_ci_build_status",
                    inputPayload = "$repo branch=${cleanBranch.ifBlank { "latest" }} sha=${cleanSha.take(10)}",
                    outputPayload = if (report.success) report.message else report.errorMessage,
                    success = report.success,
                    durationMs = report.durationMs
                )
            )
        }
        report
    }

    suspend fun runSelfHealingLoop(
        branch: String,
        maxRetries: Int = DEFAULT_MAX_RETRIES,
        statusChecker: suspend (attempt: Int) -> CiStatusReport = { attempt ->
            checkCiStatus(branch = branch, maxRetries = maxRetries, currentRetryAttempt = attempt)
        },
        patchApplier: suspend (attempt: Int, failureReport: CiStatusReport) -> Boolean
    ): SelfHealReport {
        val boundedMax = maxRetries.coerceIn(1, 5)
        val attempts = mutableListOf<SelfHealAttemptRecord>()
        var lastStatus: CiStatusReport? = null
        var stoppedReason = "MAX_RETRIES_EXCEEDED"
        var healed = false

        for (attempt in 0..boundedMax) {
            val status = statusChecker(attempt)
            lastStatus = status
            if (!status.success) {
                stoppedReason = "CI_QUERY_FAILED"
                break
            }
            if (status.conclusion.equals("success", ignoreCase = true)) {
                healed = true
                stoppedReason = "CI_GREEN"
                attempts += SelfHealAttemptRecord(
                    attemptNumber = attempt,
                    branchName = status.branch,
                    commitSha = status.commitSha,
                    ciConclusion = status.conclusion,
                    patchApplied = false,
                    summary = status.message
                )
                break
            }
            if (!status.conclusion.equals("failure", ignoreCase = true) &&
                !status.conclusion.equals("timed_out", ignoreCase = true)
            ) {
                stoppedReason = "CI_IN_PROGRESS_OR_OTHER_${status.conclusion.ifBlank { status.status }.uppercase(Locale.US)}"
                break
            }
            if (attempt >= boundedMax) {
                stoppedReason = "MAX_RETRIES_EXCEEDED"
                attempts += SelfHealAttemptRecord(
                    attemptNumber = attempt,
                    branchName = status.branch,
                    commitSha = status.commitSha,
                    ciConclusion = status.conclusion,
                    patchApplied = false,
                    summary = "Quota exhausted ($boundedMax/$boundedMax)"
                )
                break
            }

            val patched = runCatching { patchApplier(attempt + 1, status) }.getOrDefault(false)
            attempts += SelfHealAttemptRecord(
                attemptNumber = attempt + 1,
                branchName = status.branch,
                commitSha = status.commitSha,
                ciConclusion = status.conclusion,
                patchApplied = patched,
                summary = if (patched) "Applied healing patch #${attempt + 1}" else "Patch generation declined/failed"
            )
            if (!patched) {
                stoppedReason = "PATCH_FAILED"
                break
            }
        }

        val summary = if (healed) {
            "Self-Healing CI ผ่านสีเขียวบนสาขา ${lastStatus?.branch ?: branch} (${attempts.size} step)"
        } else {
            "Self-Healing หยุดที่ $stoppedReason (ลองซ่อม ${attempts.count { it.patchApplied }}/$boundedMax รอบ)"
        }

        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "EVOLUTION",
                    actionName = "ci_self_healing_loop",
                    inputPayload = "branch=$branch maxRetries=$boundedMax",
                    outputPayload = summary,
                    success = healed,
                    durationMs = lastStatus?.durationMs ?: 1L
                )
            )
            memoryManager?.saveManualOrSystemMemory(
                title = "CI Self-Heal [$branch]",
                content = summary,
                sourceType = "EVOLUTION",
                sourceAppLabel = "ATHENS Evolution",
                tags = "evolution,ci,self_heal",
                importance = 3
            )
        }

        return SelfHealReport(
            success = healed,
            finalStatus = lastStatus,
            attemptsUsed = attempts.count { it.patchApplied },
            maxRetries = boundedMax,
            stoppedReason = stoppedReason,
            attempts = attempts.toList(),
            summary = summary
        )
    }

    private fun fetchFailedJobs(repo: String, pat: String, runId: Long): List<CiJobFailureSummary> =
        runCatching {
            val url = "${baseApiUrl.trimEnd('/')}/repos/$repo/actions/runs/$runId/jobs?per_page=20"
            val obj = executeGetJson(url, pat)
            val jobs = obj["jobs"]?.jsonArray.orEmpty()
            jobs.mapNotNull { elem ->
                val j = elem.jsonObject
                val concl = j["conclusion"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (!concl.equals("failure", true) && !concl.equals("timed_out", true)) {
                    return@mapNotNull null
                }
                val failedSteps = j["steps"]?.jsonArray.orEmpty().mapNotNull { st ->
                    val s = st.jsonObject
                    val sc = s["conclusion"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (sc.equals("failure", true) || sc.equals("timed_out", true)) {
                        s["name"]?.jsonPrimitive?.contentOrNull
                    } else null
                }
                CiJobFailureSummary(
                    jobId = j["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                    jobName = j["name"]?.jsonPrimitive?.contentOrNull ?: "job",
                    conclusion = concl,
                    failedSteps = failedSteps
                )
            }
        }.getOrDefault(emptyList())

    private fun fetchFailureLogExcerpt(
        repo: String,
        pat: String,
        runId: Long,
        failedJobId: Long,
        failedJobs: List<CiJobFailureSummary>
    ): String {
        val logText = if (failedJobId > 0L) {
            runCatching {
                val jobLogsUrl = "${baseApiUrl.trimEnd('/')}/repos/$repo/actions/jobs/$failedJobId/logs"
                executeGetText(jobLogsUrl, pat)
            }.getOrNull().orEmpty()
        } else ""

        val chosen = if (logText.isNotBlank()) logText else {
            runCatching {
                val runLogsUrl = "${baseApiUrl.trimEnd('/')}/repos/$repo/actions/runs/$runId/logs"
                executeGetText(runLogsUrl, pat)
            }.getOrNull().orEmpty()
        }

        if (chosen.isNotBlank()) {
            return extractRelevantErrorLines(chosen)
        }
        return failedJobs.joinToString("\n") { job ->
            "${job.jobName} (${job.conclusion}): ${job.failedSteps.joinToString(", ").ifBlank { "step failed" }}"
        }.take(MAX_LOG_EXCERPT_CHARS)
    }

    private fun fetchApkArtifacts(repo: String, pat: String, runId: Long): List<CiArtifactInfo> =
        runCatching {
            val url = "${baseApiUrl.trimEnd('/')}/repos/$repo/actions/runs/$runId/artifacts?per_page=20"
            val obj = executeGetJson(url, pat)
            obj["artifacts"]?.jsonArray.orEmpty().mapNotNull { elem ->
                val a = elem.jsonObject
                CiArtifactInfo(
                    artifactId = a["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                    name = a["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    sizeInBytes = a["size_in_bytes"]?.jsonPrimitive?.longOrNull ?: 0L,
                    archiveDownloadUrl = a["archive_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    expired = a["expired"]?.jsonPrimitive?.booleanOrNull ?: false
                )
            }
        }.getOrDefault(emptyList())

    private fun executeGetJson(url: String, pat: String): kotlinx.serialization.json.JsonObject {
        val req = buildGetRequest(url, pat)
        return okHttpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error(GitHubEvolutionClient.parseGitHubError(raw, resp.code))
            jsonParser.parseToJsonElement(raw).jsonObject
        }
    }

    private fun executeGetText(url: String, pat: String): String {
        val req = buildGetRequest(url, pat)
        return okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use ""
            val bytes = resp.body?.bytes() ?: return@use ""
            // Only treat printable text logs cleanly; binary zip archives start with PK
            if (bytes.size >= 2 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
                return@use ""
            }
            String(bytes, Charsets.UTF_8)
        }
    }

    private fun buildGetRequest(url: String, pat: String): Request {
        val b = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "ATHENS-Sovereign-OS/3.0")
        if (pat.isNotBlank()) b.header("Authorization", "Bearer $pat")
        return b.get().build()
    }

    companion object {
        const val DEFAULT_MAX_RETRIES = 3
        private const val MAX_LOG_EXCERPT_CHARS = 2400

        internal fun scoreApkArtifact(name: String): Int {
            val lower = name.lowercase(Locale.US)
            var score = 0
            if (lower.contains("apk")) score += 50
            if (lower.contains("athens")) score += 20
            if (lower.contains("debug")) score += 10
            if (lower.contains("release")) score += 8
            return score
        }

        internal fun extractRelevantErrorLines(rawLog: String): String {
            val lines = rawLog.lines()
            val errorIndices = lines.indices.filter { idx ->
                val l = lines[idx]
                l.contains("FAILURE:", ignoreCase = true) ||
                    l.contains("e: file://", ignoreCase = true) ||
                    l.contains("Exception", ignoreCase = true) ||
                    l.contains("FAILED", ignoreCase = false) ||
                    l.contains("Unresolved reference", ignoreCase = true) ||
                    l.contains("error:", ignoreCase = true)
            }
            if (errorIndices.isEmpty()) {
                return lines.takeLast(35).joinToString("\n").take(MAX_LOG_EXCERPT_CHARS)
            }
            val selected = linkedSetOf<Int>()
            errorIndices.takeLast(8).forEach { center ->
                val from = (center - 2).coerceAtLeast(0)
                val to = (center + 4).coerceAtMost(lines.lastIndex)
                for (i in from..to) selected.add(i)
            }
            return selected.sorted().joinToString("\n") { lines[it] }.take(MAX_LOG_EXCERPT_CHARS)
        }
    }
}
