package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.core.autonomous.AutonomousEngineState
import com.example.core.autonomous.AutonomousTaskStatus
import com.example.core.autonomous.SandboxExecutionRequest
import com.example.core.autonomous.SandboxLanguage
import com.example.ui.components.HolographicCard
import com.example.ui.components.StatusPill
import com.example.ui.theme.BorderHologram
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.ElectricAzure
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.HolographicCyan
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SovereignAmber
import com.example.ui.theme.TextSecondary
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutonomousSandboxStudioCard(
    autonomousState: AutonomousEngineState,
    onRunAutonomousGoal: (String) -> Unit,
    onEnqueueAutonomousGoal: (String) -> Unit,
    onCancelAutonomousWork: () -> Unit,
    onRunSandboxScript: (String, SandboxLanguage, Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var goalInput by rememberSaveable {
        mutableStateOf("ตรวจสุขภาพระบบและสรุปบริบทล่าสุด")
    }
    var selectedLanguage by rememberSaveable {
        mutableStateOf(SandboxLanguage.ATHENS_SCRIPT)
    }
    var selectedTimeoutMs by rememberSaveable {
        mutableLongStateOf(SandboxExecutionRequest.DEFAULT_SANDBOX_TIMEOUT_MS)
    }
    var scriptInput by rememberSaveable {
        mutableStateOf(
            "let msg = \"Battery \" + str(battery) + \"% | Free RAM \" + str(ram_free_mb) + \" MB\"\nemit(msg)\nreturn convert(\"38 C to F\")"
        )
    }

    val isRunning = autonomousState.status == AutonomousTaskStatus.RUNNING
    val statusColor = when (autonomousState.status) {
        AutonomousTaskStatus.RUNNING, AutonomousTaskStatus.QUEUED -> SovereignAmber
        AutonomousTaskStatus.COMPLETED -> EmeraldNominal
        AutonomousTaskStatus.PARTIAL_SUCCESS -> HolographicCyan
        AutonomousTaskStatus.FAILED, AutonomousTaskStatus.TIMED_OUT -> CrimsonAlert
        else -> TextSecondary
    }

    HolographicCard(
        modifier = modifier.fillMaxWidth(),
        isHighlighted = isRunning || autonomousState.lastReport != null,
        accentColor = HolographicCyan
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = "Autonomous Planner",
                    tint = HolographicCyan
                )
                Text(
                    text = "AUTONOMOUS R&D & SCRIPT SANDBOX",
                    style = MaterialTheme.typography.titleSmall,
                    color = HolographicCyan
                )
            }
            StatusPill(
                label = autonomousState.status.name,
                color = statusColor
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "วางแผนแยกภารกิจเป็นขั้นตอนย่อยอัตโนมัติ (Retry + Context Chaining + Total Recall + WorkManager) พร้อม Dynamic Script Sandbox แบบปลอดภัยมี Timeout Guard",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )

        if (isRunning) {
            Spacer(modifier = Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { autonomousState.progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("autonomous_progress_bar"),
                color = SovereignAmber
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Step ${autonomousState.completedSteps}/${autonomousState.totalSteps}: ${autonomousState.activeStepTitle}",
                style = MaterialTheme.typography.labelSmall,
                color = SovereignAmber
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        OutlinedTextField(
            value = goalInput,
            onValueChange = { goalInput = it },
            label = { Text("Autonomous R&D Goal") },
            minLines = 1,
            maxLines = 3,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("autonomous_goal_input")
        )

        Spacer(modifier = Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(
                onClick = { onRunAutonomousGoal(goalInput) },
                enabled = !isRunning && goalInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HolographicCyan,
                    contentColor = ObsidianVoid
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("run_autonomous_goal_button")
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Run Autonomous R&D Goal",
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Run R&D")
            }

            OutlinedButton(
                onClick = { onEnqueueAutonomousGoal(goalInput) },
                enabled = goalInput.isNotBlank(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("enqueue_autonomous_goal_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Schedule,
                    contentDescription = "Queue Background R&D Worker",
                    modifier = Modifier.size(18.dp),
                    tint = SovereignAmber
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Queue BG")
            }

            OutlinedButton(
                onClick = onCancelAutonomousWork,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("cancel_autonomous_work_button")
            ) {
                Icon(
                    imageVector = Icons.Default.StopCircle,
                    contentDescription = "Cancel Background R&D Worker",
                    modifier = Modifier.size(18.dp),
                    tint = CrimsonAlert
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Cancel BG")
            }
        }

        val lastReport = autonomousState.lastReport
        if (lastReport != null) {
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = ObsidianVoid.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, BorderHologram.copy(alpha = 0.75f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("autonomous_last_report_card")
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Latest R&D: ${lastReport.goal.take(42)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = SovereignAmber,
                            modifier = Modifier.weight(1f)
                        )
                        StatusPill(
                            label = "${lastReport.status.name} • ${lastReport.totalDurationMs}ms",
                            color = when (lastReport.status) {
                                AutonomousTaskStatus.COMPLETED -> EmeraldNominal
                                AutonomousTaskStatus.PARTIAL_SUCCESS -> HolographicCyan
                                else -> CrimsonAlert
                            }
                        )
                    }
                    Text(
                        text = lastReport.butlerSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (lastReport.stepOutcomes.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            lastReport.stepOutcomes.forEach { step ->
                                val tagColor = when {
                                    step.success -> EmeraldNominal
                                    step.timedOut -> SovereignAmber
                                    step.skipped -> TextSecondary
                                    else -> CrimsonAlert
                                }
                                StatusPill(
                                    label = "${step.stepId}: ${if (step.success) "OK" else if (step.skipped) "SKIP" else if (step.timedOut) "TIMEOUT" else "ERR"}",
                                    color = tagColor
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))
        HorizontalDivider(color = BorderHologram.copy(alpha = 0.5f))
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Code,
                contentDescription = "Dynamic Script Sandbox",
                tint = SovereignAmber,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "DYNAMIC SCRIPT & COMMAND SANDBOX",
                style = MaterialTheme.typography.labelLarge,
                color = SovereignAmber
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SandboxLanguage.entries.forEach { lang ->
                FilterChip(
                    selected = selectedLanguage == lang,
                    onClick = {
                        selectedLanguage = lang
                        scriptInput = when (lang) {
                            SandboxLanguage.ATHENS_SCRIPT ->
                                "let msg = \"Battery \" + str(battery) + \"% | Free RAM \" + str(ram_free_mb) + \" MB\"\nemit(msg)\nreturn convert(\"38 C to F\")"
                            SandboxLanguage.COMMAND_PIPELINE ->
                                "datetime\ntelemetry\nmath 1024 * 8"
                            SandboxLanguage.TERMUX_SSH ->
                                "uname -a && free -m"
                        }
                    },
                    label = { Text(lang.displayLabel) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("sandbox_lang_${lang.name.lowercase(Locale.US)}"),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = SovereignAmber.copy(alpha = 0.22f),
                        selectedLabelColor = SovereignAmber
                    )
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(3_000L to "3s Guard", 5_000L to "5s Guard", 10_000L to "10s Guard").forEach { (ms, label) ->
                FilterChip(
                    selected = selectedTimeoutMs == ms,
                    onClick = { selectedTimeoutMs = ms },
                    label = { Text(label) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("sandbox_timeout_${ms / 1000}s")
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = scriptInput,
            onValueChange = { scriptInput = it },
            label = { Text("Sandbox Script / Command Pipeline") },
            minLines = 3,
            maxLines = 6,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("sandbox_script_input")
        )

        Spacer(modifier = Modifier.height(8.dp))
        Button(
            onClick = { onRunSandboxScript(scriptInput, selectedLanguage, selectedTimeoutMs) },
            enabled = scriptInput.isNotBlank(),
            colors = ButtonDefaults.buttonColors(
                containerColor = ElectricAzure,
                contentColor = ObsidianVoid
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("run_sandbox_button")
        ) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = "Execute Sandbox Script",
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Execute Sandbox (${selectedLanguage.displayLabel})")
        }

        val lastSandbox = autonomousState.lastSandboxResult
        if (lastSandbox != null) {
            Spacer(modifier = Modifier.height(10.dp))
            val resColor = when {
                lastSandbox.success -> EmeraldNominal
                lastSandbox.timedOut -> SovereignAmber
                else -> CrimsonAlert
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = ObsidianVoid.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, resColor.copy(alpha = 0.65f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("sandbox_last_result_card")
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Sandbox (${lastSandbox.language.displayLabel})",
                            style = MaterialTheme.typography.labelMedium,
                            color = resColor
                        )
                        StatusPill(
                            label = "${if (lastSandbox.success) "OK" else if (lastSandbox.timedOut) "TIMEOUT" else "ERR"} • ${lastSandbox.durationMs}ms",
                            color = resColor
                        )
                    }
                    Text(
                        text = if (lastSandbox.success) lastSandbox.output else lastSandbox.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (lastSandbox.success) MaterialTheme.colorScheme.onSurface else CrimsonAlert
                    )
                }
            }
        }
    }
}
