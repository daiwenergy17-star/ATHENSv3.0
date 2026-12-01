package com.example.core.evolution

import android.os.SystemClock
import android.util.Base64
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.SovereignPreferences
import com.example.data.local.SovereignSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit

data class GitHubRepoNode(
    val name: String,
    val path: String,
    val type: String,
    val size: Long = 0L,
    val sha: String = ""
)

data class GitHubFileContent(
    val success: Boolean,
    val path: String,
    val branch: String,
    val sha: String = "",
    val sizeBytes: Long = 0L,
    val contentText: String = "",
    val truncated: Boolean = false,
    val errorMessage: String = ""
)

data class GitHubConnectionResult(
    val success: Boolean,
    val repo: String,
    val defaultBranch: String = "main",
    val isPrivate: Boolean = false,
    val permissionsSummary: String = "",
    val statusCode: Int = 0,
    val durationMs: Long = 1L,
    val errorMessage: String = ""
)

data class GitHubPatchResult(
    val success: Boolean,
    val repo: String,
    val branchName: String = "",
    val baseBranch: String = "main",
    val filePath: String = "",
    val commitSha: String = "",
    val fileSha: String = "",
    val prNumber: Int = 0,
    val prUrl: String = "",
    val message: String = "",
    val durationMs: Long = 1L,
    val errorMessage: String = ""
)

data class EvolutionSuiteState(
    val isBusy: Boolean = false,
    val activeOperation: String = "",
    val lastConnection: GitHubConnectionResult? = null,
    val lastPatch: GitHubPatchResult? = null,
    val lastCiStatus: CiStatusReport? = null,
    val lastOtaResult: OtaUpdateReport? = null
)

class GitHubEvolutionClient(
    private val preferences: SovereignPreferences,
    private val auditLogDao: AuditLogDao,
    private val okHttpClient: OkHttpClient = defaultOkHttp(),
    private val baseApiUrl: String = DEFAULT_GITHUB_API
) {
    private val jsonParser = Json { ignoreUnknownKeys = true }

    suspend fun testConnection(
        repoOverride: String = "",
        patOverride: String = ""
    ): GitHubConnectionResult = withContext(Dispatchers.IO) {
        val start = SystemClock.elapsedRealtime()
        val settings = preferences.currentSettings()
        val repo = SovereignSettings.normalizeGitHubRepo(repoOverride.ifBlank { settings.githubRepo })
        val pat = patOverride.trim().ifBlank { settings.githubPat.trim() }

        val res = runCatching {
            val url = "${baseApiUrl.trimEnd('/')}/repos/$repo"
            val req = buildRequest(url, pat).get().build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                if (!resp.isSuccessful) {
                    GitHubConnectionResult(
                        success = false,
                        repo = repo,
                        statusCode = resp.code,
                        durationMs = dur,
                        errorMessage = parseGitHubError(raw, resp.code)
                    )
                } else {
                    val obj = runCatching { jsonParser.parseToJsonElement(raw).jsonObject }.getOrNull()
                    val defaultBranch = obj?.get("default_branch")?.jsonPrimitive?.contentOrNull ?: "main"
                    val isPriv = obj?.get("private")?.jsonPrimitive?.booleanOrNull ?: false
                    val perms = obj?.get("permissions")?.jsonObject
                    val pushOk = perms?.get("push")?.jsonPrimitive?.booleanOrNull ?: false
                    val adminOk = perms?.get("admin")?.jsonPrimitive?.booleanOrNull ?: false
                    GitHubConnectionResult(
                        success = true,
                        repo = obj?.get("full_name")?.jsonPrimitive?.contentOrNull ?: repo,
                        defaultBranch = defaultBranch,
                        isPrivate = isPriv,
                        permissionsSummary = if (pat.isBlank()) "Read-only (no PAT)" else "PAT Active (push=$pushOk, admin=$adminOk)",
                        statusCode = resp.code,
                        durationMs = dur
                    )
                }
            }
        }.getOrElse { err ->
            GitHubConnectionResult(
                success = false,
                repo = repo,
                durationMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L),
                errorMessage = err.localizedMessage ?: "GitHub connection failed"
            )
        }

        auditEvolution("github_test_connection", repo, res.errorMessage.ifBlank { "branch=${res.defaultBranch} ${res.permissionsSummary}" }, res.success, res.durationMs)
        res
    }

    suspend fun listRepoFiles(
        path: String = "",
        ref: String = "main",
        repoOverride: String = ""
    ): Result<List<GitHubRepoNode>> = withContext(Dispatchers.IO) {
        val start = SystemClock.elapsedRealtime()
        val settings = preferences.currentSettings()
        val repo = SovereignSettings.normalizeGitHubRepo(repoOverride.ifBlank { settings.githubRepo })
        val pat = settings.githubPat.trim()
        val cleanPath = path.trim().trim('/')
        val cleanRef = ref.trim().ifBlank { "main" }

        val result = runCatching {
            val encodedPath = encodeRepoPath(cleanPath)
            val encodedRef = URLEncoder.encode(cleanRef, "UTF-8")
            val url = if (cleanPath.isEmpty()) {
                "${baseApiUrl.trimEnd('/')}/repos/$repo/contents?ref=$encodedRef"
            } else {
                "${baseApiUrl.trimEnd('/')}/repos/$repo/contents/$encodedPath?ref=$encodedRef"
            }
            val req = buildRequest(url, pat).get().build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error(parseGitHubError(raw, resp.code))
                }
                val parsed = jsonParser.parseToJsonElement(raw)
                val items = when (parsed) {
                    is JsonArray -> parsed
                    is JsonObject -> JsonArray(listOf(parsed))
                    else -> JsonArray(emptyList())
                }
                items.mapNotNull { elem ->
                    val obj = elem as? JsonObject ?: return@mapNotNull null
                    GitHubRepoNode(
                        name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        path = obj["path"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        type = obj["type"]?.jsonPrimitive?.contentOrNull ?: "file",
                        size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L,
                        sha = obj["sha"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    )
                }.sortedWith(compareBy<GitHubRepoNode> { it.type != "dir" }.thenBy { it.name })
            }
        }
        val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
        auditEvolution(
            "inspect_list_files",
            "$repo/$cleanPath@$cleanRef",
            result.fold(
                onSuccess = { "Listed ${it.size} nodes" },
                onFailure = { it.localizedMessage ?: "Failed to list files" }
            ),
            result.isSuccess,
            dur
        )
        result
    }

    suspend fun readRepoFile(
        path: String,
        ref: String = "main",
        repoOverride: String = ""
    ): GitHubFileContent = withContext(Dispatchers.IO) {
        val start = SystemClock.elapsedRealtime()
        val settings = preferences.currentSettings()
        val repo = SovereignSettings.normalizeGitHubRepo(repoOverride.ifBlank { settings.githubRepo })
        val pat = settings.githubPat.trim()
        val cleanPath = path.trim().trim('/')
        val cleanRef = ref.trim().ifBlank { "main" }

        if (cleanPath.isBlank()) {
            return@withContext GitHubFileContent(
                success = false,
                path = "",
                branch = cleanRef,
                errorMessage = "File path is required"
            )
        }

        val outcome = runCatching {
            val url = "${baseApiUrl.trimEnd('/')}/repos/$repo/contents/${encodeRepoPath(cleanPath)}?ref=${URLEncoder.encode(cleanRef, "UTF-8")}"
            val req = buildRequest(url, pat).get().build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error(parseGitHubError(raw, resp.code))
                }
                val obj = jsonParser.parseToJsonElement(raw).jsonObject
                val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: "file"
                if (type != "file") {
                    error("Path '$cleanPath' is type '$type', expected file")
                }
                val sha = obj["sha"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L
                val encodedB64 = obj["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val cleanedB64 = encodedB64.replace("\n", "").replace("\r", "")
                val decodedBytes = Base64.decode(cleanedB64, Base64.DEFAULT)
                val fullText = String(decodedBytes, StandardCharsets.UTF_8)
                val truncated = fullText.length > MAX_READ_CHARS
                GitHubFileContent(
                    success = true,
                    path = obj["path"]?.jsonPrimitive?.contentOrNull ?: cleanPath,
                    branch = cleanRef,
                    sha = sha,
                    sizeBytes = size,
                    contentText = if (truncated) fullText.take(MAX_READ_CHARS) else fullText,
                    truncated = truncated
                )
            }
        }.getOrElse { err ->
            GitHubFileContent(
                success = false,
                path = cleanPath,
                branch = cleanRef,
                errorMessage = err.localizedMessage ?: "Failed to read file"
            )
        }
        val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
        auditEvolution(
            "inspect_read_file",
            "$repo/$cleanPath@$cleanRef",
            if (outcome.success) "Read ${outcome.sizeBytes} bytes (sha=${outcome.sha.take(8)})" else outcome.errorMessage,
            outcome.success,
            dur
        )
        outcome
    }

    suspend fun createBranchFromBase(
        slug: String,
        baseBranch: String = "main",
        repoOverride: String = "",
        timestampMs: Long = System.currentTimeMillis()
    ): Result<String> = withContext(Dispatchers.IO) {
        val settings = preferences.currentSettings()
        val repo = SovereignSettings.normalizeGitHubRepo(repoOverride.ifBlank { settings.githubRepo })
        val pat = settings.githubPat.trim()
        if (pat.isBlank()) {
            return@withContext Result.failure(IllegalStateException("GitHub PAT is required to create branches"))
        }
        val cleanBase = baseBranch.trim().ifBlank { "main" }
        val newBranch = buildAutoBranchName(slug, timestampMs)

        runCatching {
            val refUrl = "${baseApiUrl.trimEnd('/')}/repos/$repo/git/ref/heads/${URLEncoder.encode(cleanBase, "UTF-8")}"
            val baseSha = okHttpClient.newCall(buildRequest(refUrl, pat).get().build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error(parseGitHubError(raw, resp.code))
                val obj = jsonParser.parseToJsonElement(raw).jsonObject
                obj["object"]?.jsonObject?.get("sha")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?: error("Base branch '$cleanBase' SHA missing")
            }

            val createPayload = buildJsonObject {
                put("ref", "refs/heads/$newBranch")
                put("sha", baseSha)
            }.toString()
            val createUrl = "${baseApiUrl.trimEnd('/')}/repos/$repo/git/refs"
            val req = buildRequest(createUrl, pat)
                .post(createPayload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error(parseGitHubError(raw, resp.code))
            }
            newBranch
        }
    }

    suspend fun commitFileBase64(
        branchName: String,
        filePath: String,
        newContentText: String,
        commitMessage: String,
        existingFileSha: String? = null,
        repoOverride: String = ""
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        val settings = preferences.currentSettings()
        val repo = SovereignSettings.normalizeGitHubRepo(repoOverride.ifBlank { settings.githubRepo })
        val pat = settings.githubPat.trim()
        if (pat.isBlank()) {
            return@withContext Result.failure(IllegalStateException("GitHub PAT is required to commit code"))
        }
        val cleanPath = filePath.trim().trim('/')
        if (cleanPath.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Target filePath cannot be blank"))
        }

        runCatching {
            // Protect main branch from direct mutation unless explicitly allowed by another flow
            require(!branchName.equals("main", ignoreCase = true) && !branchName.equals("master", ignoreCase = true)) {
                "Direct commits to protected branch '$branchName' are blocked; use an athens-auto/* branch"
            }

            val resolvedSha = existingFileSha ?: fetchExistingFileSha(repo, pat, cleanPath, branchName)
            val base64Content = Base64.encodeToString(
                newContentText.toByteArray(StandardCharsets.UTF_8),
                Base64.NO_WRAP
            )
            val payload = buildCommitPayloadJson(
                message = commitMessage.ifBlank { "chore(athens): automated self-evolution patch" },
                base64Content = base64Content,
                branchName = branchName,
                existingSha = resolvedSha
            )
            val url = "${baseApiUrl.trimEnd('/')}/repos/$repo/contents/${encodeRepoPath(cleanPath)}"
            val req = buildRequest(url, pat)
                .put(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error(parseGitHubError(raw, resp.code))
                val obj = jsonParser.parseToJsonElement(raw).jsonObject
                val commitSha = obj["commit"]?.jsonObject?.get("sha")?.jsonPrimitive?.contentOrNull.orEmpty()
                val contentSha = obj["content"]?.jsonObject?.get("sha")?.jsonPrimitive?.contentOrNull.orEmpty()
                commitSha to contentSha
            }
        }
    }

    suspend fun createPullRequest(
        branchName: String,
        title: String,
        body: String,
        baseBranch: String = "main",
        repoOverride: String = ""
    ): Result<Pair<Int, String>> = withContext(Dispatchers.IO) {
        val settings = preferences.currentSettings()
        val repo = SovereignSettings.normalizeGitHubRepo(repoOverride.ifBlank { settings.githubRepo })
        val pat = settings.githubPat.trim()
        if (pat.isBlank()) {
            return@withContext Result.failure(IllegalStateException("GitHub PAT is required to open Pull Requests"))
        }

        runCatching {
            val payload = buildJsonObject {
                put("title", title.ifBlank { "[ATHENS Self-Evolution] Automated Patch ($branchName)" })
                put("head", branchName)
                put("base", baseBranch.ifBlank { "main" })
                put("body", body.ifBlank { "Autonomous patch generated by ATHENS Self-Evolution Engine." })
            }.toString()
            val url = "${baseApiUrl.trimEnd('/')}/repos/$repo/pulls"
            val req = buildRequest(url, pat)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error(parseGitHubError(raw, resp.code))
                val obj = jsonParser.parseToJsonElement(raw).jsonObject
                val number = obj["number"]?.jsonPrimitive?.intOrNull ?: 0
                val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                number to htmlUrl
            }
        }
    }

    suspend fun proposeSelfPatch(
        slug: String,
        filePath: String,
        newContent: String,
        commitMessage: String,
        prTitle: String = "",
        prBody: String = "",
        baseBranch: String = "main",
        repoOverride: String = ""
    ): GitHubPatchResult {
        val start = SystemClock.elapsedRealtime()
        val settings = preferences.currentSettings()
        val repo = SovereignSettings.normalizeGitHubRepo(repoOverride.ifBlank { settings.githubRepo })
        val cleanPath = filePath.trim().trim('/')
        val cleanBase = baseBranch.trim().ifBlank { "main" }

        if (settings.githubPat.isBlank()) {
            return GitHubPatchResult(
                success = false,
                repo = repo,
                baseBranch = cleanBase,
                filePath = cleanPath,
                errorMessage = "ยังไม่ได้ตั้งค่า GitHub PAT ในหน้า Settings ครับนายท่าน"
            )
        }

        val branchRes = createBranchFromBase(slug = slug, baseBranch = cleanBase, repoOverride = repo)
        val branchName = branchRes.getOrElse { err ->
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val fail = GitHubPatchResult(
                success = false,
                repo = repo,
                baseBranch = cleanBase,
                filePath = cleanPath,
                durationMs = dur,
                errorMessage = err.localizedMessage ?: "Failed to create auto-branch"
            )
            auditEvolution("propose_self_patch", "$repo/$cleanPath", fail.errorMessage, false, dur)
            return fail
        }

        val commitRes = commitFileBase64(
            branchName = branchName,
            filePath = cleanPath,
            newContentText = newContent,
            commitMessage = commitMessage,
            repoOverride = repo
        )
        val (commitSha, fileSha) = commitRes.getOrElse { err ->
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val fail = GitHubPatchResult(
                success = false,
                repo = repo,
                branchName = branchName,
                baseBranch = cleanBase,
                filePath = cleanPath,
                durationMs = dur,
                errorMessage = err.localizedMessage ?: "Failed to commit Base64 patch"
            )
            auditEvolution("propose_self_patch", "$repo/$cleanPath@$branchName", fail.errorMessage, false, dur)
            return fail
        }

        val prRes = createPullRequest(
            branchName = branchName,
            title = prTitle.ifBlank { "chore(athens): ${commitMessage.take(64)}" },
            body = prBody.ifBlank { "ATHENS Self-Evolution Patch\n- Target: `$cleanPath`\n- Branch: `$branchName`\n- Commit: `$commitSha`" },
            baseBranch = cleanBase,
            repoOverride = repo
        )

        val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
        val result = prRes.fold(
            onSuccess = { (prNum, prUrl) ->
                GitHubPatchResult(
                    success = true,
                    repo = repo,
                    branchName = branchName,
                    baseBranch = cleanBase,
                    filePath = cleanPath,
                    commitSha = commitSha,
                    fileSha = fileSha,
                    prNumber = prNum,
                    prUrl = prUrl,
                    message = "สร้างสาขา $branchName, Commit ${commitSha.take(7)} และเปิด PR #$prNum สำเร็จแล้วครับนายท่าน",
                    durationMs = dur
                )
            },
            onFailure = { err ->
                GitHubPatchResult(
                    success = false,
                    repo = repo,
                    branchName = branchName,
                    baseBranch = cleanBase,
                    filePath = cleanPath,
                    commitSha = commitSha,
                    fileSha = fileSha,
                    durationMs = dur,
                    errorMessage = "Commit สำเร็จ ($commitSha) แต่เปิด PR ไม่สำเร็จ: ${err.localizedMessage}"
                )
            }
        )
        auditEvolution(
            "propose_self_patch",
            "$repo/$cleanPath@$branchName",
            if (result.success) "PR #${result.prNumber} (${result.prUrl})" else result.errorMessage,
            result.success,
            dur
        )
        return result
    }

    private fun fetchExistingFileSha(
        repo: String,
        pat: String,
        cleanPath: String,
        branchName: String
    ): String? = runCatching {
        val url = "${baseApiUrl.trimEnd('/')}/repos/$repo/contents/${encodeRepoPath(cleanPath)}?ref=${URLEncoder.encode(branchName, "UTF-8")}"
        okHttpClient.newCall(buildRequest(url, pat).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            val raw = resp.body?.string().orEmpty()
            jsonParser.parseToJsonElement(raw).jsonObject["sha"]?.jsonPrimitive?.contentOrNull
        }
    }.getOrNull()

    private fun buildRequest(url: String, pat: String): Request.Builder {
        val b = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "ATHENS-Sovereign-OS/3.0")
        if (pat.isNotBlank()) {
            b.header("Authorization", "Bearer $pat")
        }
        return b
    }

    private suspend fun auditEvolution(
        action: String,
        input: String,
        output: String,
        success: Boolean,
        durationMs: Long
    ) {
        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "EVOLUTION",
                    actionName = action,
                    inputPayload = input.take(240),
                    outputPayload = output.take(900),
                    success = success,
                    durationMs = durationMs
                )
            )
        }
    }

    companion object {
        const val DEFAULT_GITHUB_API = "https://api.github.com"
        private const val MAX_READ_CHARS = 18_000
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun buildAutoBranchName(slug: String, timestampMs: Long = System.currentTimeMillis()): String {
            val cleanSlug = slug.trim()
                .lowercase(Locale.US)
                .replace(Regex("[^a-z0-9-]+"), "-")
                .trim('-')
                .ifBlank { "patch" }
                .take(40)
            return "athens-auto/$timestampMs-$cleanSlug"
        }

        fun buildCommitPayloadJson(
            message: String,
            base64Content: String,
            branchName: String,
            existingSha: String? = null
        ): String = buildJsonObject {
            put("message", message)
            put("content", base64Content)
            put("branch", branchName)
            if (!existingSha.isNullOrBlank()) {
                put("sha", existingSha)
            }
        }.toString()

        internal fun encodeRepoPath(path: String): String =
            path.split('/').filter { it.isNotBlank() }.joinToString("/") { segment ->
                URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
            }

        internal fun parseGitHubError(rawBody: String, statusCode: Int): String {
            val msg = runCatching {
                Json.parseToJsonElement(rawBody).jsonObject["message"]?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            return if (!msg.isNullOrBlank()) "GitHub HTTP $statusCode: $msg" else "GitHub HTTP $statusCode"
        }

        fun defaultOkHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}
