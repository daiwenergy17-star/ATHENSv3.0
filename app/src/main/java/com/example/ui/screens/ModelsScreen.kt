package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.ai.LocalEngineState
import com.example.core.ai.ModelDownloadProgress
import com.example.data.local.LocalModelEntity
import com.example.data.local.SovereignSettings
import com.example.ui.AmmsFeedback
import com.example.ui.ConnectionTestState
import com.example.ui.components.HolographicCard
import com.example.ui.components.StatusPill
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.ElectricAzure
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.HolographicCyan
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SovereignAmber
import com.example.ui.theme.TextSecondary

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelsScreen(
    settings: SovereignSettings,
    models: List<LocalModelEntity>,
    localEngineState: LocalEngineState,
    downloadProgress: ModelDownloadProgress?,
    ammsFeedback: AmmsFeedback?,
    connectionTestState: ConnectionTestState,
    onSelectGeminiModel: (String) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onTestGeminiConnection: () -> Unit,
    onSelectBackend: (String) -> Unit,
    onImportModel: (Uri, String, String) -> Unit,
    onDownloadModel: (String, String?, String, String, String) -> Unit,
    onCancelDownload: () -> Unit,
    onLoadModel: (String, String?) -> Unit,
    onUnloadModel: () -> Unit,
    onDeleteModel: (String) -> Unit,
    onDismissFeedback: () -> Unit,
    modifier: Modifier = Modifier
) {
    var apiKeyInput by rememberSaveable(settings.customGeminiApiKey) {
        mutableStateOf(settings.customGeminiApiKey)
    }
    var customModelInput by rememberSaveable(settings.geminiModelId) {
        mutableStateOf(settings.geminiModelId)
    }
    var showApiKey by rememberSaveable { mutableStateOf(false) }
    var expectedShaInput by rememberSaveable { mutableStateOf("") }
    var showCustomDownloadDialog by rememberSaveable { mutableStateOf(false) }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onImportModel(uri, expectedShaInput, settings.preferredBackend)
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (ammsFeedback != null) {
                item {
                    val color = if (ammsFeedback.isError) CrimsonAlert else EmeraldNominal
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = color.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, color),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = ammsFeedback.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = color,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onDismissFeedback) {
                                Text("OK", color = color)
                            }
                        }
                    }
                }
            }

            item {
                HolographicCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Cloud,
                            contentDescription = null,
                            tint = HolographicCyan
                        )
                        Text(
                            text = "CLOUD GEMINI REST CONFIGURATION",
                            style = MaterialTheme.typography.titleSmall,
                            color = HolographicCyan
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    val geminiModels = listOf(
                        "gemini-3.8-flash",
                        "gemini-3.5-flash-lite",
                        "gemini-4-argon"
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        geminiModels.forEach { modelId ->
                            FilterChip(
                                selected = settings.geminiModelId == modelId,
                                onClick = {
                                    customModelInput = modelId
                                    onSelectGeminiModel(modelId)
                                },
                                label = { Text(modelId) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("gemini_model_$modelId")
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = customModelInput,
                            onValueChange = { customModelInput = it },
                            label = { Text("Custom Gemini Model ID") },
                            placeholder = { Text("gemini-3.8-flash") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("custom_gemini_model_input")
                        )
                        OutlinedButton(
                            onClick = {
                                if (customModelInput.isNotBlank()) {
                                    onSelectGeminiModel(customModelInput.trim())
                                }
                            },
                            enabled = customModelInput.isNotBlank() &&
                                customModelInput.trim().removePrefix("models/") != settings.geminiModelId,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("apply_custom_model_button")
                        ) {
                            Text("Apply")
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = { Text("User Gemini API Key (overrides Secrets Panel)") },
                        placeholder = {
                            Text(
                                if (settings.hasValidGeminiKey) "Key active from Secrets/DataStore"
                                else "Paste AIza... key here"
                            )
                        },
                        singleLine = true,
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        leadingIcon = {
                            Icon(imageVector = Icons.Default.Key, contentDescription = null)
                        },
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(
                                    imageVector = if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = stringResource(R.string.cd_toggle_key_visibility)
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("gemini_api_key_input")
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { onSaveApiKey(apiKeyInput) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("save_api_key_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HolographicCyan,
                                contentColor = ObsidianVoid
                            )
                        ) {
                            Text("Save API Key")
                        }
                        OutlinedButton(
                            onClick = onTestGeminiConnection,
                            enabled = connectionTestState !is ConnectionTestState.Testing,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("test_gemini_connection_button")
                        ) {
                            Text(
                                if (connectionTestState is ConnectionTestState.Testing) "Testing..."
                                else "Test Connection"
                            )
                        }
                    }

                    when (connectionTestState) {
                        is ConnectionTestState.Success -> {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Verified: ${connectionTestState.reply}",
                                style = MaterialTheme.typography.bodySmall,
                                color = EmeraldNominal
                            )
                        }
                        is ConnectionTestState.Failure -> {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Error: ${connectionTestState.error}",
                                style = MaterialTheme.typography.bodySmall,
                                color = CrimsonAlert
                            )
                        }
                        else -> Unit
                    }
                }
            }

            item {
                HolographicCard(
                    modifier = Modifier.fillMaxWidth(),
                    isHighlighted = localEngineState.isLoaded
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
                                imageVector = Icons.Default.Memory,
                                contentDescription = null,
                                tint = EmeraldNominal
                            )
                            Text(
                                text = "AMMS • LITERT-LM RUNTIME",
                                style = MaterialTheme.typography.titleSmall,
                                color = EmeraldNominal
                            )
                        }
                        StatusPill(
                            label = if (localEngineState.isLoaded) "LOADED (${localEngineState.backend})" else "IDLE",
                            color = if (localEngineState.isLoaded) EmeraldNominal else SovereignAmber
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = if (localEngineState.isLoaded) {
                            "Active Session: ${localEngineState.activeModelName}"
                        } else {
                            "ยังไม่มีโมเดล Local โหลดอยู่ใน RAM สามารถ Import ไฟล์ .litertlm หรือดาวน์โหลดจาก Catalog ด้านล่างได้ครับนายท่าน"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Backend:",
                            style = MaterialTheme.typography.labelMedium,
                            color = TextSecondary
                        )
                        listOf("CPU", "GPU").forEach { backend ->
                            FilterChip(
                                selected = settings.preferredBackend == backend,
                                onClick = { onSelectBackend(backend) },
                                label = { Text(backend) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("backend_${backend.lowercase()}")
                            )
                        }
                        if (localEngineState.isLoaded) {
                            Spacer(modifier = Modifier.weight(1f))
                            OutlinedButton(
                                onClick = onUnloadModel,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("unload_model_button")
                            ) {
                                Icon(Icons.Default.StopCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Unload")
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = expectedShaInput,
                        onValueChange = { expectedShaInput = it },
                        label = { Text("Optional Expected SHA-256 for Import") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("import_sha256_input")
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { openDocumentLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("import_litert_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ElectricAzure,
                                contentColor = MaterialTheme.colorScheme.onSecondary
                            )
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = stringResource(R.string.cd_import_model))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Import .litertlm")
                        }

                        OutlinedButton(
                            onClick = { showCustomDownloadDialog = true },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("custom_url_download_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Custom URL")
                        }
                    }
                }
            }

            items(models, key = { it.id }) { model ->
                AmmsModelCard(
                    model = model,
                    downloadProgress = downloadProgress?.takeIf { it.modelId == model.id },
                    preferredBackend = settings.preferredBackend,
                    onDownload = {
                        onDownloadModel(
                            model.id,
                            model.name,
                            model.downloadUrl,
                            model.expectedSha256,
                            settings.preferredBackend
                        )
                    },
                    onCancelDownload = onCancelDownload,
                    onLoad = { onLoadModel(model.id, settings.preferredBackend) },
                    onUnload = onUnloadModel,
                    onDelete = { onDeleteModel(model.id) }
                )
            }
        }
    }

    if (showCustomDownloadDialog) {
        CustomDownloadDialog(
            defaultBackend = settings.preferredBackend,
            onDismiss = { showCustomDownloadDialog = false },
            onConfirm = { name, url, sha ->
                showCustomDownloadDialog = false
                onDownloadModel(
                    "custom_${System.currentTimeMillis()}",
                    name,
                    url,
                    sha,
                    settings.preferredBackend
                )
            }
        )
    }
}

@Composable
private fun AmmsModelCard(
    model: LocalModelEntity,
    downloadProgress: ModelDownloadProgress?,
    preferredBackend: String,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onLoad: () -> Unit,
    onUnload: () -> Unit,
    onDelete: () -> Unit
) {
    val statusColor = when (model.status) {
        "LOADED" -> EmeraldNominal
        "VERIFIED" -> HolographicCyan
        "DOWNLOADING" -> SovereignAmber
        "ERROR" -> CrimsonAlert
        else -> TextSecondary
    }

    HolographicCard(
        modifier = Modifier.fillMaxWidth(),
        isHighlighted = model.isActive
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = model.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = model.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
            StatusPill(label = model.status, color = statusColor)
        }

        if (model.actualSha256.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "SHA-256: ${model.actualSha256.take(24)}... (${model.fileSizeBytes / (1024L * 1024L)} MB)",
                style = MaterialTheme.typography.labelSmall,
                color = HolographicCyan
            )
        }

        if (model.errorMessage.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = model.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = CrimsonAlert
            )
        }

        if (downloadProgress != null) {
            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { downloadProgress.fraction },
                modifier = Modifier.fillMaxWidth(),
                color = HolographicCyan
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Downloading ${downloadProgress.bytesRead / (1024L * 1024L)} MB...",
                style = MaterialTheme.typography.labelSmall,
                color = SovereignAmber
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when {
                downloadProgress != null -> {
                    OutlinedButton(
                        onClick = onCancelDownload,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Cancel")
                    }
                }
                model.filePath.isBlank() && model.downloadUrl.isNotBlank() -> {
                    Button(
                        onClick = onDownload,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("download_model_${model.id}"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricAzure,
                            contentColor = MaterialTheme.colorScheme.onSecondary
                        )
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Download")
                    }
                }
                model.isActive -> {
                    OutlinedButton(
                        onClick = onUnload,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("unload_${model.id}")
                    ) {
                        Icon(Icons.Default.StopCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Unload")
                    }
                }
                model.filePath.isNotBlank() -> {
                    Button(
                        onClick = onLoad,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("load_model_${model.id}"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EmeraldNominal,
                            contentColor = ObsidianVoid
                        )
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Load ($preferredBackend)")
                    }
                }
            }

            if (model.filePath.isNotBlank()) {
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_model_${model.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete local model file",
                        tint = CrimsonAlert
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomDownloadDialog(
    defaultBackend: String,
    onDismiss: () -> Unit,
    onConfirm: (name: String, url: String, sha256: String) -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var sha256 by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download .litertlm Model ($defaultBackend)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Model Name") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Direct .litertlm URL") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = sha256,
                    onValueChange = { sha256 = it },
                    label = { Text("Expected SHA-256 (Optional)") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name.ifBlank { "Custom LiteRT-LM" }, url, sha256) },
                enabled = url.startsWith("http")
            ) {
                Text("Download")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
