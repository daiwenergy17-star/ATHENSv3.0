package com.example.core.autonomous

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.AthensApplication
import com.example.core.proactive.ProactiveAlertBus
import com.example.core.proactive.ProactiveNotificationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

class AutonomousRnDWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? AthensApplication
            ?: return Result.failure(
                Data.Builder().putString(KEY_RESULT_SUMMARY, "AthensApplication unavailable").build()
            )
        return executeWorkerTask(
            appContext = applicationContext,
            planner = app.container.autonomousTaskPlanner,
            sandbox = app.container.dynamicScriptSandbox,
            inputData = inputData,
            isStoppedCheck = { isStopped }
        )
    }

    companion object {
        const val UNIQUE_WORK_NAME = "athens-autonomous-rnd"
        const val TAG_AUTONOMOUS_RND = "athens_autonomous_rnd"

        const val KEY_TASK_ID = "rnd_task_id"
        const val KEY_GOAL = "rnd_goal"
        const val KEY_STEPS_JSON = "rnd_steps_json"
        const val KEY_SCRIPT_SOURCE = "rnd_script_source"
        const val KEY_SCRIPT_LANGUAGE = "rnd_script_language"
        const val KEY_OFFLINE_ONLY = "rnd_offline_only"
        const val KEY_TIMEOUT_MS = "rnd_timeout_ms"
        const val KEY_SPEAK_SUMMARY = "rnd_speak_summary"
        const val KEY_NOTIFY_ON_COMPLETE = "rnd_notify_on_complete"

        const val KEY_RESULT_SUMMARY = "rnd_result_summary"
        const val KEY_RESULT_STATUS = "rnd_result_status"

        internal suspend fun executeWorkerTask(
            appContext: Context,
            planner: AutonomousTaskPlanner,
            sandbox: DynamicScriptSandbox,
            inputData: Data,
            isStoppedCheck: () -> Boolean = { false }
        ): Result {
            if (isStoppedCheck()) {
                return Result.success(
                    Data.Builder().putString(KEY_RESULT_STATUS, AutonomousTaskStatus.CANCELLED.name).build()
                )
            }

            val goal = inputData.getString(KEY_GOAL).orEmpty().trim()
            val stepsJson = inputData.getString(KEY_STEPS_JSON).orEmpty()
            val scriptSource = inputData.getString(KEY_SCRIPT_SOURCE).orEmpty().trim()
            val scriptLanguage = SandboxLanguage.fromString(
                inputData.getString(KEY_SCRIPT_LANGUAGE).orEmpty()
            )
            val offlineOnly = inputData.getBoolean(KEY_OFFLINE_ONLY, false)
            val timeoutMs = inputData.getLong(KEY_TIMEOUT_MS, 45_000L).coerceIn(500L, 180_000L)
            val speakSummary = inputData.getBoolean(KEY_SPEAK_SUMMARY, false)
            val notifyOnComplete = inputData.getBoolean(KEY_NOTIFY_ON_COMPLETE, true)

            return try {
                val (statusLabel, summary) = withTimeout(timeoutMs) {
                    if (scriptSource.isNotEmpty() && stepsJson.isBlank() && goal.isBlank()) {
                        val res = sandbox.execute(
                            SandboxExecutionRequest(
                                script = scriptSource,
                                language = scriptLanguage,
                                timeoutMs = timeoutMs,
                                offlineOnly = offlineOnly
                            )
                        )
                        planner.recordSandboxResult(res)
                        val st = if (res.success) AutonomousTaskStatus.COMPLETED.name
                        else if (res.timedOut) AutonomousTaskStatus.TIMED_OUT.name
                        else AutonomousTaskStatus.FAILED.name
                        val text = if (res.success) {
                            "ผมรันสคริปต์เบื้องหลังเสร็จสิ้นครับนายท่าน: ${res.output.take(240)}"
                        } else {
                            "สคริปต์เบื้องหลังล้มเหลวครับนายท่าน: ${res.errorMessage}"
                        }
                        st to text
                    } else {
                        val report = planner.planAndExecute(
                            goal = goal.ifBlank { "Background Autonomous R&D" },
                            stepsJson = stepsJson,
                            offlineOnly = offlineOnly,
                            saveReportToMemory = true,
                            speakSummary = speakSummary,
                            overallTimeoutMs = timeoutMs
                        )
                        report.status.name to report.butlerSummary
                    }
                }

                if (notifyOnComplete) {
                    val alertKey = "rnd-${inputData.getString(KEY_TASK_ID) ?: System.currentTimeMillis()}"
                    val published = ProactiveAlertBus.publish(
                        key = alertKey,
                        message = summary.take(260),
                        cooldownMs = 0L,
                        speak = speakSummary
                    )
                    if (published) {
                        ProactiveNotificationHelper.postFallbackNotificationIfServiceInactive(
                            context = appContext,
                            key = alertKey,
                            message = summary.take(260)
                        )
                    }
                }

                val out = Data.Builder()
                    .putString(KEY_RESULT_STATUS, statusLabel)
                    .putString(KEY_RESULT_SUMMARY, summary.take(900))
                    .build()
                if (statusLabel == AutonomousTaskStatus.FAILED.name || statusLabel == AutonomousTaskStatus.TIMED_OUT.name) {
                    Result.failure(out)
                } else {
                    Result.success(out)
                }
            } catch (timeout: TimeoutCancellationException) {
                Result.failure(
                    Data.Builder()
                        .putString(KEY_RESULT_STATUS, AutonomousTaskStatus.TIMED_OUT.name)
                        .putString(KEY_RESULT_SUMMARY, "Background R&D timed out after ${timeoutMs}ms (${timeout.message ?: "timeout"})")
                        .build()
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                Result.failure(
                    Data.Builder()
                        .putString(KEY_RESULT_STATUS, AutonomousTaskStatus.FAILED.name)
                        .putString(KEY_RESULT_SUMMARY, t.localizedMessage ?: "Background R&D failure")
                        .build()
                )
            }
        }
    }
}

class AutonomousWorkScheduler(private val context: Context) {
    private fun workManager(): WorkManager {
        val appContext = context.applicationContext
        if (!WorkManager.isInitialized()) {
            runCatching {
                WorkManager.initialize(
                    appContext,
                    androidx.work.Configuration.Builder().build()
                )
            }
        }
        return WorkManager.getInstance(appContext)
    }

    fun enqueueGoal(
        goal: String,
        stepsJson: String = "",
        offlineOnly: Boolean = false,
        timeoutMs: Long = 45_000L,
        speakSummary: Boolean = false
    ): Result<String> {
        val taskId = "bg_${System.currentTimeMillis()}"
        return runCatching {
            val data = Data.Builder()
                .putString(AutonomousRnDWorker.KEY_TASK_ID, taskId)
                .putString(AutonomousRnDWorker.KEY_GOAL, goal.trim())
                .putString(AutonomousRnDWorker.KEY_STEPS_JSON, stepsJson)
                .putBoolean(AutonomousRnDWorker.KEY_OFFLINE_ONLY, offlineOnly)
                .putLong(AutonomousRnDWorker.KEY_TIMEOUT_MS, timeoutMs.coerceIn(1_000L, 180_000L))
                .putBoolean(AutonomousRnDWorker.KEY_SPEAK_SUMMARY, speakSummary)
                .putBoolean(AutonomousRnDWorker.KEY_NOTIFY_ON_COMPLETE, true)
                .build()

            val request = OneTimeWorkRequestBuilder<AutonomousRnDWorker>()
                .setInputData(data)
                .addTag(AutonomousRnDWorker.TAG_AUTONOMOUS_RND)
                .build()

            workManager().enqueueUniqueWork(
                AutonomousRnDWorker.UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
            taskId
        }
    }

    fun cancelAll(): Result<Unit> = runCatching {
        workManager()
            .cancelUniqueWork(AutonomousRnDWorker.UNIQUE_WORK_NAME)
            .result
            .get()
    }.map { }

    fun latestWorkState(): WorkInfo.State? {
        return runCatching {
            workManager()
                .getWorkInfosForUniqueWork(AutonomousRnDWorker.UNIQUE_WORK_NAME)
                .get()
                .firstOrNull()
                ?.state
        }.getOrNull()
    }
}
