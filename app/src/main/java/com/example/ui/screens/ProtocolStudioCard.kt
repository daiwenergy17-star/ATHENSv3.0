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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Http
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.protocol.ProtocolActionType
import com.example.core.protocol.ProtocolJsonCodec
import com.example.core.protocol.ProtocolStep
import com.example.data.local.ProtocolEntity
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

@Composable
fun ProtocolAndBridgeStudioCard(
    protocols: List<ProtocolEntity>,
    activeProtocolId: String?,
    settings: SovereignSettings,
    onRunProtocol: (String) -> Unit,
    onDeleteProtocol: (String) -> Unit,
    onCreateProtocol: (
        name: String,
        aliases: String,
        description: String,
        steps: List<ProtocolStep>,
        runConcurrently: Boolean,
        speakSummary: Boolean
    ) -> Unit,
    onSaveWebhookConfig: (baseUrl: String, token: String) -> Unit,
    onTestWebhook: (url: String) -> Unit,
    onSaveSshConfig: (host: String, port: Int, username: String, password: String) -> Unit,
    onTestSsh: (command: String) -> Unit
) {
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }

    var webhookUrl by rememberSaveable(settings.defaultWebhookBaseUrl) {
        mutableStateOf(settings.defaultWebhookBaseUrl)
    }
    var webhookToken by rememberSaveable(settings.defaultWebhookToken) {
        mutableStateOf(settings.defaultWebhookToken)
    }
    var sshHost by rememberSaveable(settings.defaultSshHost) {
        mutableStateOf(settings.defaultSshHost)
    }
    var sshPort by rememberSaveable(settings.defaultSshPort) {
        mutableStateOf(settings.defaultSshPort.toString())
    }
    var sshUser by rememberSaveable(settings.defaultSshUsername) {
        mutableStateOf(settings.defaultSshUsername)
    }
    var sshPass by rememberSaveable(settings.defaultSshPassword) {
        mutableStateOf(settings.defaultSshPassword)
    }
    var sshTestCmd by rememberSaveable { mutableStateOf("uname -a") }

    HolographicCard(
        modifier = Modifier.fillMaxWidth(),
        isHighlighted = activeProtocolId != null,
        accentColor = SovereignAmber
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Bolt,
                    contentDescription = null,
                    tint = SovereignAmber
                )
                Text(
                    text = "PROTOCOL & BRIDGE STUDIO",
                    style = MaterialTheme.typography.titleSmall,
                    color = SovereignAmber
                )
            }
            OutlinedButton(
                onClick = { showCreateDialog = true },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("create_protocol_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = stringResource(R.string.cd_add_protocol),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("New Macro")
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "สั่งรันหลาย Action พร้อมกันด้วยคำสั่งเดียว เช่น \"ATHENS, เริ่มโปรโตคอล Morning Briefing\" หรือกดปุ่มด่วนด้านล่าง",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )

        Spacer(modifier = Modifier.height(10.dp))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            protocols.forEach { protocol ->
                val steps = ProtocolJsonCodec.decodeSteps(protocol.stepsJson)
                val isRunning = activeProtocolId == protocol.id
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = ObsidianVoid.copy(alpha = 0.7f),
                    border = BorderStroke(
                        1.dp,
                        if (isRunning) SovereignAmber else BorderHologram.copy(alpha = 0.7f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = protocol.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                StatusPill(
                                    label = if (protocol.runConcurrently) "PARALLEL" else "SEQ",
                                    color = if (protocol.runConcurrently) HolographicCyan else ElectricAzure
                                )
                            }
                            if (protocol.description.isNotBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = protocol.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${steps.size} steps • ${steps.joinToString(" → ") { it.type.displayLabel }}",
                                style = MaterialTheme.typography.labelSmall,
                                color = SovereignAmber
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { onRunProtocol(protocol.id) },
                                enabled = activeProtocolId == null,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("run_protocol_${protocol.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = stringResource(R.string.cd_run_protocol),
                                    tint = EmeraldNominal
                                )
                            }
                            if (!protocol.isBuiltIn) {
                                IconButton(
                                    onClick = { onDeleteProtocol(protocol.id) },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("delete_protocol_${protocol.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = stringResource(R.string.cd_delete_protocol),
                                        tint = CrimsonAlert
                                    )
                                }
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
            Icon(Icons.Default.Http, contentDescription = null, tint = HolographicCyan, modifier = Modifier.size(18.dp))
            Text(
                text = "HTTP / SMART HOME WEBHOOK BRIDGE",
                style = MaterialTheme.typography.labelLarge,
                color = HolographicCyan
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = webhookUrl,
            onValueChange = { webhookUrl = it },
            label = { Text("Base Webhook URL (e.g. http://192.168.1.50:8123)") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("webhook_base_url_input")
        )
        Spacer(modifier = Modifier.height(6.dp))
        OutlinedTextField(
            value = webhookToken,
            onValueChange = { webhookToken = it },
            label = { Text("Optional Bearer Token") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("webhook_token_input")
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { onSaveWebhookConfig(webhookUrl, webhookToken) },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("save_webhook_bridge_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HolographicCyan,
                    contentColor = ObsidianVoid
                )
            ) {
                Text("Save Webhook")
            }
            OutlinedButton(
                onClick = { onTestWebhook(webhookUrl) },
                enabled = webhookUrl.isNotBlank(),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("test_webhook_bridge_button")
            ) {
                Text("Ping HTTP")
            }
        }

        Spacer(modifier = Modifier.height(14.dp))
        HorizontalDivider(color = BorderHologram.copy(alpha = 0.5f))
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(Icons.Default.Terminal, contentDescription = null, tint = EmeraldNominal, modifier = Modifier.size(18.dp))
            Text(
                text = "TERMUX / REMOTE SSH BRIDGE",
                style = MaterialTheme.typography.labelLarge,
                color = EmeraldNominal
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = sshHost,
                onValueChange = { sshHost = it },
                label = { Text("Host (127.0.0.1 / IP)") },
                singleLine = true,
                modifier = Modifier
                    .weight(2f)
                    .testTag("ssh_host_input")
            )
            OutlinedTextField(
                value = sshPort,
                onValueChange = { sshPort = it.filter { ch -> ch.isDigit() } },
                label = { Text("Port") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier
                    .weight(1f)
                    .testTag("ssh_port_input")
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = sshUser,
                onValueChange = { sshUser = it },
                label = { Text("SSH Username") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("ssh_user_input")
            )
            OutlinedTextField(
                value = sshPass,
                onValueChange = { sshPass = it },
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier
                    .weight(1f)
                    .testTag("ssh_password_input")
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        OutlinedTextField(
            value = sshTestCmd,
            onValueChange = { sshTestCmd = it },
            label = { Text("Test Shell Command") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ssh_test_cmd_input")
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val portNum = sshPort.toIntOrNull() ?: 8022
                    onSaveSshConfig(sshHost, portNum, sshUser, sshPass)
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("save_ssh_bridge_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldNominal,
                    contentColor = ObsidianVoid
                )
            ) {
                Text("Save SSH")
            }
            OutlinedButton(
                onClick = { onTestSsh(sshTestCmd) },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("test_ssh_bridge_button")
            ) {
                Text("Run SSH Test")
            }
        }
    }

    if (showCreateDialog) {
        CreateProtocolDialog(
            onDismiss = { showCreateDialog = false },
            onConfirm = { name, aliases, desc, steps, concurrent, speak ->
                showCreateDialog = false
                onCreateProtocol(name, aliases, desc, steps, concurrent, speak)
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreateProtocolDialog(
    onDismiss: () -> Unit,
    onConfirm: (
        name: String,
        aliases: String,
        description: String,
        steps: List<ProtocolStep>,
        runConcurrently: Boolean,
        speakSummary: Boolean
    ) -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var aliases by rememberSaveable { mutableStateOf("") }
    var includeTelemetry by rememberSaveable { mutableStateOf(true) }
    var includeRecall by rememberSaveable { mutableStateOf(false) }
    var musicQuery by rememberSaveable { mutableStateOf("") }
    var webhookUrl by rememberSaveable { mutableStateOf("") }
    var webhookBody by rememberSaveable { mutableStateOf("") }
    var sshCommand by rememberSaveable { mutableStateOf("") }
    var runConcurrently by rememberSaveable { mutableStateOf(true) }
    var speakSummary by rememberSaveable { mutableStateOf(true) }

    val hasAnyAction = includeTelemetry ||
        includeRecall ||
        musicQuery.isNotBlank() ||
        webhookUrl.isNotBlank() ||
        sshCommand.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Macro Protocol") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Protocol Name (e.g. Night Desk)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = aliases,
                    onValueChange = { aliases = it },
                    label = { Text("Voice Aliases (comma separated)") },
                    singleLine = true
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = includeTelemetry,
                        onClick = { includeTelemetry = !includeTelemetry },
                        label = { Text("Telemetry") }
                    )
                    FilterChip(
                        selected = includeRecall,
                        onClick = { includeRecall = !includeRecall },
                        label = { Text("Recall Digest") }
                    )
                    FilterChip(
                        selected = runConcurrently,
                        onClick = { runConcurrently = !runConcurrently },
                        label = { Text("Parallel") }
                    )
                    FilterChip(
                        selected = speakSummary,
                        onClick = { speakSummary = !speakSummary },
                        label = { Text("TTS Summary") }
                    )
                }
                OutlinedTextField(
                    value = musicQuery,
                    onValueChange = { musicQuery = it },
                    label = { Text("YouTube Music Query (Optional)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = webhookUrl,
                    onValueChange = { webhookUrl = it },
                    label = { Text("HTTP/Webhook URL or Path (Optional)") },
                    singleLine = true
                )
                if (webhookUrl.isNotBlank()) {
                    OutlinedTextField(
                        value = webhookBody,
                        onValueChange = { webhookBody = it },
                        label = { Text("Webhook JSON Body (Optional)") },
                        singleLine = true
                    )
                }
                OutlinedTextField(
                    value = sshCommand,
                    onValueChange = { sshCommand = it },
                    label = { Text("Termux / SSH Command (Optional)") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && hasAnyAction,
                onClick = {
                    val steps = buildList {
                        if (includeTelemetry) add(ProtocolStep(type = ProtocolActionType.TELEMETRY))
                        if (includeRecall) add(ProtocolStep(type = ProtocolActionType.RECALL_DIGEST))
                        if (musicQuery.isNotBlank()) {
                            add(
                                ProtocolStep(
                                    type = ProtocolActionType.YOUTUBE_MUSIC,
                                    queryOrTopic = musicQuery.trim(),
                                    isPlaylist = false
                                )
                            )
                        }
                        if (webhookUrl.isNotBlank()) {
                            add(
                                ProtocolStep(
                                    type = ProtocolActionType.HTTP_WEBHOOK,
                                    url = webhookUrl.trim(),
                                    httpMethod = "POST",
                                    bodyJson = webhookBody.trim()
                                )
                            )
                        }
                        if (sshCommand.isNotBlank()) {
                            add(
                                ProtocolStep(
                                    type = ProtocolActionType.SSH_COMMAND,
                                    sshCommand = sshCommand.trim()
                                )
                            )
                        }
                        if (speakSummary) {
                            add(ProtocolStep(type = ProtocolActionType.SPEAK_SUMMARY))
                        }
                    }
                    onConfirm(
                        name.trim(),
                        aliases.trim(),
                        "Custom macro: ${steps.joinToString(" + ") { it.type.displayLabel }}",
                        steps,
                        runConcurrently,
                        speakSummary
                    )
                }
            ) {
                Text("Save Macro")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
