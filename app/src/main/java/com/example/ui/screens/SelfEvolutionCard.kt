package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.core.evolution.EvolutionSuiteState
import com.example.core.evolution.OtaInstallMethod
import com.example.data.local.SovereignSettings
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SelfEvolutionCard(
    settings: SovereignSettings,
    evolutionState: EvolutionSuiteState,
    onSaveGitHubConfig: (String, String) -> Unit,
    onTestGitHubConnection: (String, String) -> Unit,
    onCheckCiBuildStatus: (String) -> Unit,
    onTriggerSelfOtaUpdate: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    var patInput by rememberSaveable(settings.githubPat) { mutableStateOf(settings.githubPat) }
    var repoInput by rememberSaveable(settings.githubRepo) { mutableStateOf(settings.githubRepo) }
    var branchInput by rememberSaveable { mutableStateOf("main") }
    var showPat by rememberSaveable { mutableStateOf(false) }

    val hasPat = settings.githubPat.isNotBlank() || patInput.isNotBlank()
    val ciConclusion = evolutionState.lastCiStatus?.conclusion.orEmpty()
    val statusPillColor = when {
        evolutionState.isBusy -> HolographicCyan
        ciConclusion.equals("success", true) -> EmeraldNominal
        ciConclusion.equals("failure", true) -> CrimsonAlert
        hasPat -> SovereignAmber
        else -> TextSecondary
    }
    val statusPillLabel = when {
        evolutionState.isBusy -> "EVOLVING"
        ciConclusion.equals("success", true) -> "CI GREEN"
        ciConclusion.equals("failure", true) -> "CI FAILED"
        hasPat -> "PAT READY"
        else -> "READ-ONLY"
    }

    HolographicCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("evolution_status_card"),
        isHighlighted = evolutionState.isBusy || hasPat || evolutionState.lastCiStatus != null,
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
                    contentDescription = "Self-Evolution Engine",
                    tint = HolographicCyan
                )
                Text(
                    text = "SELF-EVOLUTION • GITHUB CI & OTA",
                    style = MaterialTheme.typography.titleSmall,
                    color = HolographicCyan
                )
            }
            StatusPill(
                label = statusPillLabel,
                color = statusPillColor
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "เชื่อมต่อ GitHub API เพื่อตรวจสอบโค้ดตัวเอง สร้าง Auto-Branch/PR (ไม่ทับ main), เฝ้าผล GitHub Actions CI และอัปเกรด APK แบบ OTA อัตโนมัติ (Silent Root/Shizuku หรือ FileProvider)",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )

        if (evolutionState.isBusy) {
            Spacer(modifier = Modifier.height(10.dp))
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = HolographicCyan
            )
            if (evolutionState.activeOperation.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = evolutionState.activeOperation,
                    style = MaterialTheme.typography.labelSmall,
                    color = SovereignAmber
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = repoInput,
            onValueChange = { repoInput = it },
            label = { Text("GitHub Repository (owner/repo)") },
            placeholder = { Text(SovereignSettings.DEFAULT_GITHUB_REPO) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("evolution_github_repo_input")
        )

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedTextField(
            value = patInput,
            onValueChange = { patInput = it },
            label = { Text("GitHub Personal Access Token (PAT)") },
            placeholder = { Text("ghp_... หรือ github_pat_...") },
            leadingIcon = { Icon(Icons.Default.Key, contentDescription = null, tint = SovereignAmber) },
            trailingIcon = {
                IconButton(onClick = { showPat = !showPat }) {
                    Icon(
                        imageVector = if (showPat) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = if (showPat) "Hide PAT" else "Show PAT"
                    )
                }
            },
            visualTransformation = if (showPat) VisualTransformation.None else PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("evolution_github_pat_input")
        )

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedTextField(
            value = branchInput,
            onValueChange = { branchInput = it },
            label = { Text("Target CI / OTA Branch") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("evolution_branch_input")
        )

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { onSaveGitHubConfig(patInput, repoInput) },
                enabled = !evolutionState.isBusy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = SovereignAmber,
                    contentColor = ObsidianVoid
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("evolution_save_config_button")
            ) {
                Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Save Config")
            }

            OutlinedButton(
                onClick = { onTestGitHubConnection(repoInput, patInput) },
                enabled = !evolutionState.isBusy,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("evolution_test_connection_button")
            ) {
                Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Test GitHub")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { onCheckCiBuildStatus(branchInput) },
                enabled = !evolutionState.isBusy,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("evolution_check_ci_button")
            ) {
                Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Check CI")
            }

            Button(
                onClick = {
                    val artifactUrl = evolutionState.lastCiStatus?.recommendedDownloadUrl.orEmpty()
                    onTriggerSelfOtaUpdate(artifactUrl, branchInput)
                },
                enabled = !evolutionState.isBusy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElectricAzure,
                    contentColor = ObsidianVoid
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("evolution_trigger_ota_button")
            ) {
                Icon(Icons.Default.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Trigger OTA")
            }
        }

        evolutionState.lastConnection?.let { conn ->
            Spacer(modifier = Modifier.height(10.dp))
            EvolutionTelemetryRow(
                title = "GitHub Repo: ${conn.repo}",
                detail = if (conn.success) {
                    "Branch ${conn.defaultBranch} • ${conn.permissionsSummary} (${conn.durationMs}ms)"
                } else {
                    conn.errorMessage
                },
                isNominal = conn.success
            )
        }

        evolutionState.lastCiStatus?.let { ci ->
            Spacer(modifier = Modifier.height(8.dp))
            val artifactCount = ci.apkArtifacts.size
            val detail = buildString {
                append(if (ci.success) ci.message else ci.errorMessage)
                if (artifactCount > 0) {
                    append("\nAPK Artifacts: $artifactCount")
                }
                if (ci.errorLogExcerpt.isNotBlank()) {
                    append("\nLog Excerpt: ${ci.errorLogExcerpt.take(220)}")
                }
            }
            EvolutionTelemetryRow(
                title = "CI Run #${ci.runNumber} (${ci.conclusion.ifBlank { ci.status }})",
                detail = detail,
                isNominal = ci.success && ci.conclusion.equals("success", true)
            )
        }

        evolutionState.lastOtaResult?.let { ota ->
            Spacer(modifier = Modifier.height(8.dp))
            EvolutionTelemetryRow(
                title = "Self-OTA: ${ota.methodUsed.displayLabel}",
                detail = if (ota.success) ota.message else ota.errorMessage.ifBlank { ota.message },
                isNominal = ota.success && ota.methodUsed != OtaInstallMethod.PERMISSION_REQUIRED
            )
        }
    }
}

@Composable
private fun EvolutionTelemetryRow(
    title: String,
    detail: String,
    isNominal: Boolean
) {
    val borderColor = if (isNominal) EmeraldNominal.copy(alpha = 0.55f) else BorderHologram
    val titleColor = if (isNominal) EmeraldNominal else SovereignAmber
    Surface(
        shape = MaterialTheme.shapes.small,
        color = ObsidianVoid.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(text = title, style = MaterialTheme.typography.labelMedium, color = titleColor)
            if (detail.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(text = detail, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
        }
    }
}
