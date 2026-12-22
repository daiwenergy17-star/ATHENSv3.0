package com.example.core.autonomous.subagent

import android.util.Log
import com.example.core.ai.CloudChatMessage
import com.example.core.ai.CloudChatRequest
import com.example.core.ai.CloudProviderPreset
import com.example.core.ai.GeminiRestClient
import com.example.core.ai.UniversalCloudRestClient
import com.example.core.ai.LocalInferenceEngine
import com.example.core.ai.LocalStreamEvent
import com.example.core.network.AthensBoundedDns
import com.example.core.tools.SovereignToolRegistry
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.BritishWitLevel
import com.example.data.local.RoutingPolicy
import com.example.data.local.SovereignPreferences
import com.example.data.local.SovereignSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

data class SubAgentExecutionRequest(
    val task: SubAgentTask,
    val goal: String,
    val agentName: String,
    val systemPrompt: String,
    val allowedTools: List<String>,
    val isolatedContext: String,
    val providerId: String? = null,
    val modelOverride: String? = null
)

class SubAgentOrchestrator(
    val profileStore: SubAgentProfileStore,
    private val toolRegistry: SovereignToolRegistry? = null,
    private val preferences: SovereignPreferences? = null,
    private val localInferenceEngine: LocalInferenceEngine? = null,
    private val auditLogDao: AuditLogDao? = null,
    private val subAgentTimeoutMs: Long = DEFAULT_SUB_AGENT_TIMEOUT_MS,
    private val registeredToolsProvider: () -> Set<String> = {
        toolRegistry?.registeredToolNames().orEmpty()
    },
    private val plannerExecutor: (suspend (goal: String, profiles: List<SubAgentProfile>, preferredAgents: List<String>, maxSubTasks: Int) -> List<SubAgentTask>)? = null,
    private val subAgentExecutor: (suspend (SubAgentExecutionRequest) -> String)? = null,
    private val synthesizerExecutor: (suspend (goal: String, results: List<SubAgentResult>) -> String)? = null,
    private val universalCloudRestClient: UniversalCloudRestClient? = UniversalCloudRestClient()
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val executionSemaphore = Semaphore(permits = MAX_CONCURRENT_SUB_AGENTS)
    private val stateMutex = Mutex()
    private val missionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeMissionJob: Job? = null

    private val _runState = MutableStateFlow(SubAgentRunState())
    val runState: StateFlow<SubAgentRunState> = _runState.asStateFlow()

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .dns(AthensBoundedDns)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    suspend fun executeMission(
        goal: String,
        preferredAgents: List<String> = emptyList(),
        maxSubTasks: Int = DEFAULT_MAX_SUB_TASKS
    ): SubAgentMissionReport = withContext(Dispatchers.IO) {
        val cleanGoal = goal.trim()
        val boundedMax = maxSubTasks.coerceIn(1, MAX_SUB_TASKS)
        val runId = "sub-${UUID.randomUUID().toString().take(8)}"
        val missionStart = System.currentTimeMillis()

        if (cleanGoal.isBlank()) {
            return@withContext SubAgentMissionReport(
                runId = runId,
                goal = "",
                success = false,
                synthesizedAnswer = "กรุณาระบุเป้าหมายงานที่ชัดเจนสำหรับซับเอเจนต์ครับนายท่าน",
                results = emptyList(),
                durationMs = 0L,
                errorMessage = "Mission goal is blank"
            )
        }

        // Cancel any lingering previous mission cleanly before starting a fresh run
        activeMissionJob?.cancel()

        val deferredMission = missionScope.async(Dispatchers.IO) {
            runMissionInternal(
                runId = runId,
                goal = cleanGoal,
                preferredAgents = preferredAgents.map { it.trim() }.filter { it.isNotBlank() },
                maxSubTasks = boundedMax,
                missionStart = missionStart
            )
        }
        activeMissionJob = deferredMission

        try {
            deferredMission.await()
        } catch (ce: CancellationException) {
            deferredMission.cancel(ce)
            val duration = (System.currentTimeMillis() - missionStart).coerceAtLeast(1L)
            recordAudit(
                actionName = "cancel_mission",
                inputPayload = cleanGoal,
                outputPayload = "Cancelled mission $runId",
                success = false,
                durationMs = duration
            )
            resetRunStateIfMatching(runId)
            SubAgentMissionReport(
                runId = runId,
                goal = cleanGoal,
                success = false,
                synthesizedAnswer = "ยกเลิกภารกิจซับเอเจนต์เรียบร้อยแล้วครับนายท่าน",
                results = emptyList(),
                durationMs = duration,
                cancelled = true,
                errorMessage = "Mission cancelled"
            )
        } finally {
            if (activeMissionJob === deferredMission) {
                activeMissionJob = null
            }
            resetRunStateIfMatching(runId)
        }
    }

    fun cancelCurrentMission(): Boolean {
        val job = activeMissionJob
        activeMissionJob = null
        val hadActive = job?.isActive == true || _runState.value.isRunning
        job?.cancel(CancellationException("Cancelled by user"))
        _runState.value = SubAgentRunState()
        return hadActive
    }

    private suspend fun runMissionInternal(
        runId: String,
        goal: String,
        preferredAgents: List<String>,
        maxSubTasks: Int,
        missionStart: Long
    ): SubAgentMissionReport {
        val availableProfiles = profileStore.listProfiles()
        val registeredTools = registeredToolsProvider()

        updateState(
            SubAgentRunState(
                runId = runId,
                isRunning = true,
                goal = goal,
                activeAgentNames = listOf("Lead Planner"),
                completedCount = 0,
                totalCount = 0,
                statusLine = "Sub-Agents • กำลังวางแผนแบ่งงาน..."
            )
        )

        val plannedTasks = runCatching {
            val rawTasks = if (plannerExecutor != null) {
                plannerExecutor.invoke(goal, availableProfiles, preferredAgents, maxSubTasks)
            } else {
                planTasksWithLeadBrain(goal, availableProfiles, preferredAgents, maxSubTasks, registeredTools)
            }
            sanitizeTaskGraph(rawTasks.take(maxSubTasks), availableProfiles, goal)
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            Log.w(TAG, "Lead planner fallback triggered: ${err.message}")
            fallbackTasks(goal, preferredAgents, availableProfiles, maxSubTasks)
        }

        val totalCount = plannedTasks.size
        val activeNames = mutableListOf<String>()
        var completedCount = 0

        updateState(
            SubAgentRunState(
                runId = runId,
                isRunning = true,
                goal = goal,
                activeAgentNames = emptyList(),
                completedCount = 0,
                totalCount = totalCount,
                statusLine = formatStatusLine(0, totalCount, emptyList())
            )
        )

        val taskResults: List<SubAgentResult> = coroutineScope {
            val deferredById = LinkedHashMap<String, CompletableDeferred<SubAgentResult>>()
            plannedTasks.forEach { task ->
                deferredById[task.id] = CompletableDeferred()
            }

            val jobs: List<Deferred<SubAgentResult>> = plannedTasks.map { task ->
                async(Dispatchers.IO) {
                    val dependencyResult = task.dependsOnTaskId
                        ?.takeIf { it.isNotBlank() && it != task.id }
                        ?.let { depId -> deferredById[depId]?.await() }

                    val resolved = resolveAgentSpec(task, availableProfiles, registeredTools)
                    val result = executionSemaphore.withPermit {
                        stateMutex.withLock {
                            activeNames.add(resolved.agentName)
                            updateState(
                                SubAgentRunState(
                                    runId = runId,
                                    isRunning = true,
                                    goal = goal,
                                    activeAgentNames = activeNames.toList(),
                                    completedCount = completedCount,
                                    totalCount = totalCount,
                                    statusLine = formatStatusLine(completedCount, totalCount, activeNames)
                                )
                            )
                        }

                        val taskStart = System.currentTimeMillis()
                        try {
                            val isolatedContext = buildIsolatedContext(
                                goal = goal,
                                task = task,
                                dependencyResult = dependencyResult
                            )
                            val request = SubAgentExecutionRequest(
                                task = task,
                                goal = goal,
                                agentName = resolved.agentName,
                                systemPrompt = resolved.systemPrompt,
                                allowedTools = resolved.allowedTools,
                                isolatedContext = isolatedContext,
                                providerId = task.providerId ?: resolved.providerId,
                                modelOverride = task.modelOverride ?: resolved.modelOverride
                            )
                            val outcome = runCatching {
                                withTimeout(subAgentTimeoutMs) {
                                    if (subAgentExecutor != null) {
                                        subAgentExecutor.invoke(request)
                                    } else {
                                        executeIsolatedSubAgent(request)
                                    }
                                }
                            }
                            val duration = (System.currentTimeMillis() - taskStart).coerceAtLeast(1L)
                            outcome.fold(
                                onSuccess = { outputText ->
                                    SubAgentResult(
                                        taskId = task.id,
                                        agentName = resolved.agentName,
                                        success = true,
                                        output = outputText.trim().ifBlank { "เสร็จสิ้นงานย่อยโดยไม่มีข้อความเพิ่มเติม" },
                                        durationMs = duration,
                                        errorMessage = null
                                    )
                                },
                                onFailure = { throwable ->
                                    if (throwable is CancellationException && throwable !is TimeoutCancellationException) {
                                        if (!currentCoroutineContext().isActive) {
                                            throw throwable
                                        }
                                    }
                                    val errorMsg = when (throwable) {
                                        is TimeoutCancellationException ->
                                            "Timeout หลัง ${subAgentTimeoutMs / 1000L}s"
                                        else ->
                                            throwable.localizedMessage ?: throwable.javaClass.simpleName
                                    }
                                    SubAgentResult(
                                        taskId = task.id,
                                        agentName = resolved.agentName,
                                        success = false,
                                        output = "",
                                        durationMs = duration,
                                        errorMessage = errorMsg
                                    )
                                }
                            )
                        } finally {
                            stateMutex.withLock {
                                activeNames.remove(resolved.agentName)
                                completedCount++
                                updateState(
                                    SubAgentRunState(
                                        runId = runId,
                                        isRunning = true,
                                        goal = goal,
                                        activeAgentNames = activeNames.toList(),
                                        completedCount = completedCount,
                                        totalCount = totalCount,
                                        statusLine = formatStatusLine(completedCount, totalCount, activeNames)
                                    )
                                )
                            }
                        }
                    }

                    deferredById[task.id]?.complete(result)
                    result
                }
            }
            jobs.awaitAll()
        }

        val synthesized = runCatching {
            if (synthesizerExecutor != null) {
                synthesizerExecutor.invoke(goal, taskResults)
            } else {
                synthesizeMissionReport(goal, taskResults)
            }
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            buildFallbackSynthesis(goal, taskResults)
        }

        val missionDuration = (System.currentTimeMillis() - missionStart).coerceAtLeast(1L)
        val anySuccess = taskResults.any { it.success }
        val auditSummary = taskResults.joinToString(" | ") { r ->
            val mark = if (r.success) "OK" else "ERR(${r.errorMessage.orEmpty()})"
            "${r.agentName}[$mark ${r.durationMs}ms]"
        }
        recordAudit(
            actionName = "execute_mission",
            inputPayload = goal.take(400),
            outputPayload = "$auditSummary => ${synthesized.take(700)}",
            success = anySuccess,
            durationMs = missionDuration
        )

        return SubAgentMissionReport(
            runId = runId,
            goal = goal,
            success = anySuccess,
            synthesizedAnswer = synthesized,
            results = taskResults,
            durationMs = missionDuration,
            cancelled = false,
            errorMessage = if (anySuccess) null else "ซับเอเจนต์ทุกตัวไม่สามารถปิดงานได้ครับนายท่าน"
        )
    }

    private data class ResolvedAgentSpec(
        val agentName: String,
        val systemPrompt: String,
        val allowedTools: List<String>,
        val providerId: String? = null,
        val modelOverride: String? = null
    )

    private fun resolveAgentSpec(
        task: SubAgentTask,
        availableProfiles: List<SubAgentProfile>,
        registeredTools: Set<String>
    ): ResolvedAgentSpec {
        val matchedProfile = if (task.profileIdOrName.isNotBlank()) {
            availableProfiles.firstOrNull { profile ->
                profile.id.equals(task.profileIdOrName, ignoreCase = true) ||
                    profile.name.equals(task.profileIdOrName, ignoreCase = true)
            }
        } else {
            null
        }

        val isEphemeral = !task.customName.isNullOrBlank() || !task.customSystemPrompt.isNullOrBlank()
        val agentName = task.customName?.trim()?.takeIf { it.isNotBlank() }
            ?: matchedProfile?.name
            ?: task.profileIdOrName.trim().ifBlank { "Specialist" }

        val systemPrompt = task.customSystemPrompt?.trim()?.takeIf { it.isNotBlank() }
            ?: matchedProfile?.systemPrompt
            ?: "You are $agentName, a focused ATHENS sub-agent. Complete the assigned subtask accurately and concisely."

        val rawTools = when {
            task.customAllowedTools != null -> task.customAllowedTools
            matchedProfile != null -> matchedProfile.allowedTools
            isEphemeral -> emptyList()
            else -> SubAgentProfileStore.BUILT_IN_PROFILES.first().allowedTools
        }

        val validatedTools = SubAgentToolValidator.filterAllowedTools(
            requestedTools = rawTools,
            registeredTools = registeredTools
        )

        return ResolvedAgentSpec(
            agentName = agentName,
            systemPrompt = systemPrompt,
            allowedTools = validatedTools,
            providerId = task.providerId ?: matchedProfile?.providerId,
            modelOverride = task.modelOverride ?: matchedProfile?.modelOverride
        )
    }

    private fun buildIsolatedContext(
        goal: String,
        task: SubAgentTask,
        dependencyResult: SubAgentResult?
    ): String = buildString {
        appendLine("MISSION GOAL:")
        appendLine(goal)
        appendLine()
        appendLine("YOUR ASSIGNED SUBTASK (${task.id}):")
        appendLine(task.instruction)
        if (dependencyResult != null) {
            appendLine()
            appendLine("UPSTREAM DEPENDENCY RESULT FROM ${dependencyResult.agentName} (${dependencyResult.taskId}):")
            if (dependencyResult.success) {
                appendLine(dependencyResult.output.take(3_000))
            } else {
                appendLine("Upstream task failed: ${dependencyResult.errorMessage ?: "Unknown error"}")
            }
        }
    }.trim()

    private fun sanitizeTaskGraph(
        tasks: List<SubAgentTask>,
        availableProfiles: List<SubAgentProfile>,
        goal: String
    ): List<SubAgentTask> {
        if (tasks.isEmpty()) {
            return fallbackTasks(goal, emptyList(), availableProfiles, 1)
        }
        val normalized = tasks.mapIndexed { idx, task ->
            task.copy(
                id = task.id.trim().ifBlank { "t${idx + 1}" },
                instruction = task.instruction.trim().ifBlank { goal }
            )
        }
        val validIds = normalized.map { it.id }.toSet()
        // Break missing links, self-dependencies, and cycles safely
        val depMap = normalized.associate { it.id to it.dependsOnTaskId?.trim() }.toMutableMap()
        fun hasCycle(startId: String): Boolean {
            val visited = HashSet<String>()
            var curr = depMap[startId]
            while (!curr.isNullOrBlank()) {
                if (curr == startId || !visited.add(curr)) return true
                curr = depMap[curr]
            }
            return false
        }
        return normalized.map { task ->
            val dep = task.dependsOnTaskId?.trim()
            val safeDep = when {
                dep.isNullOrBlank() -> null
                dep == task.id -> null
                dep !in validIds -> null
                hasCycle(task.id) -> {
                    depMap[task.id] = null
                    null
                }
                else -> dep
            }
            task.copy(dependsOnTaskId = safeDep)
        }
    }

    private fun fallbackTasks(
        goal: String,
        preferredAgents: List<String>,
        availableProfiles: List<SubAgentProfile>,
        maxSubTasks: Int
    ): List<SubAgentTask> {
        val chosen = preferredAgents
            .mapNotNull { pref ->
                availableProfiles.firstOrNull {
                    it.id.equals(pref, ignoreCase = true) || it.name.equals(pref, ignoreCase = true)
                }
            }
            .distinctBy { it.id }
            .take(maxSubTasks)

        if (chosen.isNotEmpty()) {
            return chosen.mapIndexed { idx, profile ->
                SubAgentTask(
                    id = "t${idx + 1}",
                    profileIdOrName = profile.id,
                    instruction = "ดำเนินการในบทบาท ${profile.name} สำหรับเป้าหมาย: $goal",
                    dependsOnTaskId = if (idx > 0 && profile.id == "verifier") "t$idx" else null
                )
            }
        }

        val tasks = mutableListOf(
            SubAgentTask(
                id = "t1",
                profileIdOrName = "researcher",
                instruction = "รวบรวมข้อมูล บริบท และข้อเท็จจริงที่จำเป็นสำหรับ: $goal"
            )
        )
        if (maxSubTasks >= 2) {
            tasks.add(
                SubAgentTask(
                    id = "t2",
                    profileIdOrName = "builder",
                    instruction = "ออกแบบและลงมือสร้างผลลัพธ์หรือแนวทางแก้ปัญหาที่นำไปใช้ได้จริงสำหรับ: $goal",
                    dependsOnTaskId = "t1"
                )
            )
        }
        return tasks.take(maxSubTasks)
    }

    private suspend fun planTasksWithLeadBrain(
        goal: String,
        profiles: List<SubAgentProfile>,
        preferredAgents: List<String>,
        maxSubTasks: Int,
        registeredTools: Set<String>
    ): List<SubAgentTask> {
        val settings = preferences?.currentSettings() ?: return fallbackTasks(goal, preferredAgents, profiles, maxSubTasks)
        if (settings.routingPolicy == RoutingPolicy.LOCAL_ONLY) return fallbackTasks(goal, preferredAgents, profiles, maxSubTasks)
        val apiKey = preferences?.getCloudProviderApiKey(settings.activeProvider).orEmpty()
        if (settings.activeProvider.requiresApiKey && apiKey.isBlank()) return fallbackTasks(goal, preferredAgents, profiles, maxSubTasks)
        val client = universalCloudRestClient ?: return fallbackTasks(goal, preferredAgents, profiles, maxSubTasks)
        val baseUrl = if (settings.activeProvider == CloudProviderPreset.CUSTOM_OPENAI) settings.customCloudBaseUrl else settings.activeProvider.defaultBaseUrl
        val effectiveModel = settings.primaryModel.takeIf { it.isNotBlank() }
            ?: settings.providerModelCache[settings.activeProvider.name]?.firstOrNull()
            ?: settings.activeProvider.defaultModel

        val profilesSummary = profiles.joinToString("\n") { p ->
            "- id=${p.id}, name=${p.name}, desc=${p.description}, tools=${p.allowedTools.joinToString(",")}"
        }
        val safeToolsSample = registeredTools
            .filterNot { it in SubAgentToolValidator.FORBIDDEN_RECURSIVE_TOOLS }
            .sorted()
            .joinToString(", ")

        val plannerPrompt = buildString {
            appendLine("Decompose the following mission into 1..$maxSubTasks focused sub-agent tasks.")
            appendLine("Output ONLY a strict JSON array of objects with keys:")
            appendLine("""[{"id":"t1","profileIdOrName":"researcher","customName":null,"customSystemPrompt":null,"customAllowedTools":null,"instruction":"...","dependsOnTaskId":null}]""")
            appendLine("You may either pick an existing profile via profileIdOrName OR conjure an Ephemeral specialist via customName + customSystemPrompt + customAllowedTools.")
            appendLine("Never assign recursive tools (${SubAgentToolValidator.FORBIDDEN_RECURSIVE_TOOLS.joinToString(",")}).")
            if (preferredAgents.isNotEmpty()) {
                appendLine("Preferred agents requested by user: ${preferredAgents.joinToString(", ")}")
            }
            appendLine("\nAvailable Profiles:\n$profilesSummary")
            appendLine("\nValid Tool Names:\n$safeToolsSample")
            appendLine("\nMission Goal:\n$goal")
        }

        val rawResponse = client.chat(CloudChatRequest(
            provider = settings.activeProvider,
            model = effectiveModel,
            baseUrl = baseUrl,
            apiKey = apiKey,
            systemPrompt = "You are the ATHENS Lead Brain Planner. Return ONLY a valid JSON array with no markdown prose.",
            messages = listOf(CloudChatMessage("user", plannerPrompt)),
            fallbackModel = settings.fastFallbackModel,
            maxTokens = 2048
        )).text

        return parsePlannedTasksJson(rawResponse, maxSubTasks)
            .ifEmpty { fallbackTasks(goal, preferredAgents, profiles, maxSubTasks) }
    }

    internal fun parsePlannedTasksJson(rawText: String, maxSubTasks: Int): List<SubAgentTask> {
        val cleaned = rawText
            .replace(Regex("```json\\s*", RegexOption.IGNORE_CASE), "")
            .replace("```", "")
            .trim()
        val start = cleaned.indexOf('[')
        val end = cleaned.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        val slice = cleaned.substring(start, end + 1)
        val arr = runCatching { json.parseToJsonElement(slice).jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapIndexedNotNull { idx, elem ->
            val obj = runCatching { elem.jsonObject }.getOrNull() ?: return@mapIndexedNotNull null
            val instruction = obj["instruction"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (instruction.isBlank()) return@mapIndexedNotNull null
            val customTools = obj["customAllowedTools"]?.let { el ->
                runCatching { el.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull?.trim() } }.getOrNull()
            }
            SubAgentTask(
                id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim()?.ifBlank { "t${idx + 1}" } ?: "t${idx + 1}",
                profileIdOrName = obj["profileIdOrName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                customName = obj["customName"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() && it != "null" },
                customSystemPrompt = obj["customSystemPrompt"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() && it != "null" },
                customAllowedTools = customTools,
                instruction = instruction,
                dependsOnTaskId = obj["dependsOnTaskId"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() && it != "null" },
                providerId = obj["providerId"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() && it != "null" },
                modelOverride = obj["modelOverride"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() && it != "null" }
            )
        }.take(maxSubTasks)
    }

    private suspend fun executeIsolatedSubAgent(request: SubAgentExecutionRequest): String {
        val providerName = request.providerId?.trim()?.takeIf { it.isNotBlank() }
        if (providerName != null) {
            val provider = CloudProviderPreset.entries.firstOrNull { it.name.equals(providerName, true) }
                ?: throw IllegalArgumentException("Unknown cloud provider: " + providerName)
            val client = universalCloudRestClient ?: throw IllegalStateException("Universal Cloud client is not configured")
            val settings = preferences?.currentSettings() ?: throw IllegalStateException("Sovereign preferences are not configured")
            val apiKey = preferences?.getCloudProviderApiKey(provider).orEmpty()
            val baseUrl = if (provider == CloudProviderPreset.CUSTOM_OPENAI) settings.customCloudBaseUrl else provider.defaultBaseUrl
            if (provider.requiresApiKey && apiKey.isBlank()) throw IllegalStateException("API key is unavailable for " + provider.name)
            return client.chat(CloudChatRequest(
                provider = provider,
                model = request.modelOverride?.trim().orEmpty().ifBlank { settings.primaryModel },
                baseUrl = baseUrl,
                apiKey = apiKey,
                systemPrompt = request.systemPrompt,
                messages = listOf(CloudChatMessage("user", request.isolatedContext)),
                fallbackModel = settings.fastFallbackModel,
                allowedTools = request.allowedTools,
                maxTokens = 2048
            )).text
        }
        // No explicit provider: route through UniversalCloudRestClient using settings.activeProvider (never secret Gemini)
        val settings2 = preferences?.currentSettings() ?: SovereignSettings()
        if (settings2.routingPolicy == RoutingPolicy.LOCAL_ONLY) {
            val localEngine = localInferenceEngine
            if (localEngine != null && localEngine.state.value.isLoaded) {
                val sb = StringBuilder()
                val scopedPrompt = "${request.systemPrompt}\n\n${request.isolatedContext}"
                localEngine.streamPrompt(
                    prompt = scopedPrompt,
                    witLevel = BritishWitLevel.CONCISE,
                    automaticToolCalling = false
                ).collect { event ->
                    when (event) {
                        is LocalStreamEvent.TextDelta -> sb.append(event.chunk)
                        is LocalStreamEvent.Completed -> if (sb.isEmpty()) sb.append(event.fullText)
                        else -> Unit
                    }
                }
                if (sb.isNotBlank()) return sb.toString().trim()
            }
            throw IllegalStateException("ไม่มี Cloud API Key หรือโมเดล Local AI ที่พร้อมใช้งานสำหรับ ${request.agentName}")
        }
        val apiKey2 = preferences?.getCloudProviderApiKey(settings2.activeProvider).orEmpty()
        val baseUrl2 = if (settings2.activeProvider == CloudProviderPreset.CUSTOM_OPENAI) settings2.customCloudBaseUrl else settings2.activeProvider.defaultBaseUrl
        if (settings2.activeProvider.requiresApiKey && apiKey2.isBlank()) throw IllegalStateException("API key is unavailable for " + settings2.activeProvider.name)
        val effectiveModel = request.modelOverride?.trim().orEmpty().ifBlank {
            settings2.primaryModel.takeIf { it.isNotBlank() }
                ?: settings2.providerModelCache[settings2.activeProvider.name]?.firstOrNull()
                ?: settings2.activeProvider.defaultModel
        }
        val client = universalCloudRestClient ?: throw IllegalStateException("Universal Cloud client is not configured")
        return client.chat(CloudChatRequest(
            provider = settings2.activeProvider,
            model = effectiveModel,
            baseUrl = baseUrl2,
            apiKey = apiKey2,
            systemPrompt = request.systemPrompt,
            messages = listOf(CloudChatMessage("user", request.isolatedContext)),
            fallbackModel = settings2.fastFallbackModel,
            allowedTools = request.allowedTools,
            maxTokens = 2048
        )).text
    }

    private suspend fun synthesizeMissionReport(
        goal: String,
        results: List<SubAgentResult>
    ): String {
        val settings = preferences?.currentSettings() ?: return buildFallbackSynthesis(goal, results)
        if (settings.routingPolicy == RoutingPolicy.LOCAL_ONLY) return buildFallbackSynthesis(goal, results)
        val apiKey = preferences?.getCloudProviderApiKey(settings.activeProvider).orEmpty()
        if (settings.activeProvider.requiresApiKey && apiKey.isBlank()) return buildFallbackSynthesis(goal, results)
        val client = universalCloudRestClient ?: return buildFallbackSynthesis(goal, results)
        val baseUrl = if (settings.activeProvider == CloudProviderPreset.CUSTOM_OPENAI) settings.customCloudBaseUrl else settings.activeProvider.defaultBaseUrl
        val effectiveModel = settings.primaryModel.takeIf { it.isNotBlank() }
            ?: settings.providerModelCache[settings.activeProvider.name]?.firstOrNull()
            ?: settings.activeProvider.defaultModel

        val resultsDigest = results.joinToString("\n\n") { r ->
            val status = if (r.success) "SUCCESS (${r.durationMs}ms)" else "FAILED (${r.errorMessage ?: "error"})"
            "### ${r.agentName} [${r.taskId}] — $status\n${r.output.ifBlank { r.errorMessage.orEmpty() }.take(2500)}"
        }
        val synthPrompt = """
            เป้าหมายจากนายท่าน: $goal

            ผลลัพธ์จากซับเอเจนต์ทั้งหมด:
            $resultsDigest

            โปรดสังเคราะห์เป็นรายงานเดียวที่กระชับ ชัดเจน และตรงประเด็นที่สุดในบุคลิก ATHENS (เรียกผู้ใช้ว่า "นายท่าน" ลงท้าย "ครับ" ใช้คำเทคนิคภาษาอังกฤษอย่างเป็นธรรมชาติ ห้ามแต่งข้อมูลเกินผลที่ซับเอเจนต์รายงาน)
        """.trimIndent()

        return client.chat(CloudChatRequest(
            provider = settings.activeProvider,
            model = effectiveModel,
            baseUrl = baseUrl,
            apiKey = apiKey,
            systemPrompt = "You are ATHENS, British Gentleman Personal AI OS. Synthesize sub-agent outputs into one concise Thai executive answer addressing 'นายท่าน'.",
            messages = listOf(CloudChatMessage("user", synthPrompt)),
            fallbackModel = settings.fastFallbackModel,
            maxTokens = 2048
        )).text
    }

    private fun buildFallbackSynthesis(goal: String, results: List<SubAgentResult>): String = buildString {
        appendLine("สรุปภารกิจซับเอเจนต์สำหรับ \"$goal\" ครับนายท่าน:")
        results.forEach { r ->
            if (r.success) {
                appendLine("• ${r.agentName}: ${r.output.take(400)}")
            } else {
                appendLine("• ${r.agentName} (ไม่สำเร็จ): ${r.errorMessage ?: "เกิดข้อผิดพลาด"}")
            }
        }
    }.trim()

    private suspend fun callGeminiSingleShot(
        apiKey: String,
        modelId: String,
        systemInstruction: String,
        userPrompt: String,
        allowedTools: List<String>,
        temperature: Double
    ): String = withContext(Dispatchers.IO) {
        val cleanModelId = modelId.trim().removePrefix("models/").ifBlank { GeminiRestClient.DEFAULT_MODEL_ID }
        val allowedSet = allowedTools
            .filterNot { it in SubAgentToolValidator.FORBIDDEN_RECURSIVE_TOOLS }
            .toSet()

        val contents = mutableListOf<JsonObject>(
            buildJsonObject {
                put("role", "user")
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", userPrompt) })
                }
            }
        )

        val toolsPayload: JsonArray? = if (allowedSet.isNotEmpty() && toolRegistry != null) {
            toolRegistry.geminiToolDeclarations(allowedToolNames = allowedSet)
                .takeIf { it.isNotEmpty() }
        } else {
            null
        }

        val maxHops = if (toolsPayload != null) 3 else 1
        var hop = 0
        while (hop < maxHops) {
            hop++
            val bodyJson = buildJsonObject {
                if (systemInstruction.isNotBlank()) {
                    putJsonObject("systemInstruction") {
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", systemInstruction) })
                        }
                    }
                }
                put("contents", JsonArray(contents))
                if (toolsPayload != null) {
                    put("tools", toolsPayload)
                }
                putJsonObject("generationConfig") {
                    put("temperature", temperature)
                    put("maxOutputTokens", 2048)
                }
            }.toString()

            val request = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$cleanModelId:generateContent?key=$apiKey")
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val rawBody = httpClient.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException("Gemini HTTP ${response.code}: ${text.take(240)}")
                }
                text
            }

            val parsed = json.parseToJsonElement(rawBody).jsonObject
            val parts = parsed["candidates"]?.jsonArray
                ?.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("parts")?.jsonArray
                .orEmpty()

            val functionCalls = mutableListOf<Pair<String, JsonObject>>()
            val textChunks = StringBuilder()
            val modelParts = mutableListOf<JsonObject>()

            parts.forEach { elem ->
                val partObj = elem.jsonObject
                modelParts.add(partObj)
                partObj["text"]?.jsonPrimitive?.contentOrNull?.let { textChunks.append(it) }
                partObj["functionCall"]?.jsonObject?.let { callObj ->
                    val name = callObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val args = callObj["args"]?.jsonObject ?: buildJsonObject {}
                    if (name.isNotBlank()) {
                        functionCalls.add(name to args)
                    }
                }
            }

            if (functionCalls.isEmpty() || toolRegistry == null || hop >= maxHops) {
                return@withContext textChunks.toString().trim()
            }

            contents.add(buildJsonObject {
                put("role", "model")
                put("parts", JsonArray(modelParts))
            })

            val responseParts = mutableListOf<JsonObject>()
            for ((toolName, toolArgs) in functionCalls) {
                val resultJson = if (toolName in allowedSet && toolName !in SubAgentToolValidator.FORBIDDEN_RECURSIVE_TOOLS) {
                    toolRegistry.executeCloudTool(toolName, toolArgs).resultJson
                } else {
                    """{"success":false,"error":"Tool '$toolName' is not permitted for this sub-agent."}"""
                }
                // Send the tool result as a JSON Object rather than a raw string so the model
                // receives structured content it can parse and reason over.
                val responseElement: JsonElement = runCatching {
                    json.parseToJsonElement(resultJson)
                }.getOrElse {
                    buildJsonObject { put("result", resultJson) }
                }
                responseParts.add(buildJsonObject {
                    putJsonObject("functionResponse") {
                        put("name", toolName)
                        putJsonObject("response") {
                            put("result", responseElement)
                        }
                    }
                })
            }
            contents.add(buildJsonObject {
                put("role", "user")
                put("parts", JsonArray(responseParts))
            })
        }

        ""
    }

    private suspend fun resolveCloudCredentials(): Pair<String, String>? =
        resolveCloudCredentials(preferences?.settingsFlow?.first())

    internal fun resolveCloudCredentials(settings: SovereignSettings?): Pair<String, String>? {
        val effectiveSettings = settings ?: SovereignSettings()
        if (
            effectiveSettings.activeProvider != CloudProviderPreset.GEMINI &&
            effectiveSettings.secondaryFailoverProvider != CloudProviderPreset.GEMINI
        ) {
            return null
        }
        val apiKey = effectiveSettings.resolveEffectiveApiKey().trim()
        if (apiKey.isBlank() || apiKey == "MY_GEMINI_API_KEY") return null
        val modelId = effectiveSettings.geminiModelId.trim()
            .ifBlank { GeminiRestClient.DEFAULT_MODEL_ID }
        return apiKey to modelId
    }

    private suspend fun recordAudit(
        actionName: String,
        inputPayload: String,
        outputPayload: String,
        success: Boolean,
        durationMs: Long
    ) {
        val dao = auditLogDao ?: return
        runCatching {
            dao.insertLog(
                AuditLogEntity(
                    category = AUDIT_CATEGORY,
                    actionName = actionName,
                    inputPayload = inputPayload.take(500),
                    outputPayload = outputPayload.take(1200),
                    success = success,
                    durationMs = durationMs
                )
            )
        }
    }

    private fun updateState(newState: SubAgentRunState) {
        _runState.value = newState
    }

    private fun resetRunStateIfMatching(runId: String) {
        if (_runState.value.runId == runId) {
            _runState.value = SubAgentRunState()
        }
    }

    companion object {
        private const val TAG = "SubAgentOrchestrator"
        const val AUDIT_CATEGORY = "SUB_AGENT"
        const val MAX_CONCURRENT_SUB_AGENTS = 2
        const val DEFAULT_MAX_SUB_TASKS = 4
        const val MAX_SUB_TASKS = 4
        const val DEFAULT_SUB_AGENT_TIMEOUT_MS = 45_000L

        internal fun formatStatusLine(
            completedCount: Int,
            totalCount: Int,
            activeAgentNames: List<String>
        ): String {
            val progress = if (totalCount > 0) "$completedCount/$totalCount" else "..."
            val activeLabel = activeAgentNames.distinct().take(2).joinToString(" & ")
            return if (activeLabel.isNotBlank()) {
                "Sub-Agents $progress • $activeLabel"
            } else {
                "Sub-Agents $progress • กำลังสังเคราะห์ผล..."
            }
        }
    }
}
