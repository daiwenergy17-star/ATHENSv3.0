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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.plugins.PluginJsonCodec
import com.example.core.plugins.PluginSourceType
import com.example.core.plugins.UniversalPluginState
import com.example.ui.components.HolographicCard
import com.example.ui.components.StatusPill
import com.example.ui.theme.BorderHologram
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.HolographicCyan
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SovereignAmber
import com.example.ui.theme.TextSecondary

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UniversalPluginHubCard(
    pluginState: UniversalPluginState,
    onInstallPlugin: (sourceType: String, endpointOrSpec: String, customName: String, authHeaderJson: String) -> Unit,
    onTogglePlugin: (pluginId: String, enabled: Boolean) -> Unit,
    onRemovePlugin: (pluginId: String) -> Unit
) {
    var selectedChannel by rememberSaveable { mutableStateOf(PluginSourceType.MCP.name) }
    var endpointInput by rememberSaveable { mutableStateOf("") }
    var nameInput by rememberSaveable { mutableStateOf("") }
    var authInput by rememberSaveable { mutableStateOf("") }

    HolographicCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("plugin_hub_card"),
        isHighlighted = pluginState.installedPlugins.any { it.isEnabled },
        accentColor = HolographicCyan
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
                    imageVector = Icons.Default.Extension,
                    contentDescription = null,
                    tint = HolographicCyan,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "UNIVERSAL PLUGIN HUB",
                    style = MaterialTheme.typography.titleSmall,
                    color = HolographicCyan
                )
            }
            StatusPill(
                label = "${pluginState.installedPlugins.count { it.isEnabled }} ACTIVE",
                color = EmeraldNominal
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "ติดตั้งและ Hot-Load เครื่องมือภายนอกทันทีโดยไม่ต้อง Rebuild APK (รองรับ MCP Server, OpenAPI/Swagger JSON และ Termux/GitHub CLI)",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )

        Spacer(modifier = Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                PluginSourceType.MCP.name to "MCP Server",
                PluginSourceType.OPENAPI.name to "OpenAPI JSON",
                PluginSourceType.TERMUX_CLI.name to "Termux / GitHub CLI"
            ).forEach { (typeKey, label) ->
                FilterChip(
                    selected = selectedChannel == typeKey,
                    onClick = { selectedChannel = typeKey },
                    label = { Text(label, fontSize = 12.sp) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("plugin_channel_${typeKey.lowercase()}")
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = endpointInput,
            onValueChange = { endpointInput = it },
            label = {
                Text(
                    when (selectedChannel) {
                        PluginSourceType.MCP.name -> "MCP Endpoint URL (http/https)"
                        PluginSourceType.OPENAPI.name -> "OpenAPI Spec URL หรือ Raw JSON"
                        else -> "GitHub Repo URL / pip:<pkg> / npm:<pkg> / CLI"
                    }
                )
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("plugin_endpoint_input")
        )

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it },
                label = { Text("ชื่อ Plugin (ตัวเลือก)") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("plugin_name_input")
            )
            OutlinedTextField(
                value = authInput,
                onValueChange = { authInput = it },
                label = { Text("Auth / Bearer (ตัวเลือก)") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("plugin_auth_input")
            )
        }

        if (pluginState.isBusy) {
            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = HolographicCyan)
            if (pluginState.activeOperation.isNotBlank()) {
                Text(
                    text = pluginState.activeOperation,
                    style = MaterialTheme.typography.labelSmall,
                    color = SovereignAmber,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Button(
            onClick = {
                val target = endpointInput.trim()
                if (target.isNotEmpty()) {
                    onInstallPlugin(selectedChannel, target, nameInput.trim(), authInput.trim())
                    endpointInput = ""
                    nameInput = ""
                    authInput = ""
                }
            },
            enabled = endpointInput.isNotBlank() && !pluginState.isBusy,
            colors = ButtonDefaults.buttonColors(
                containerColor = HolographicCyan,
                contentColor = ObsidianVoid
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("install_plugin_button")
        ) {
            Text("Install & Hot-Load Plugin", fontWeight = FontWeight.SemiBold)
        }

        if (pluginState.installedPlugins.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                pluginState.installedPlugins.forEach { plugin ->
                    val toolCount = PluginJsonCodec.decodeSpecs(plugin.toolManifestJson).size
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = DeepNavySurface,
                        border = BorderStroke(0.75.dp, BorderHologram),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("plugin_item_${plugin.id}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = plugin.name,
                                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    StatusPill(
                                        label = "${plugin.sourceType} • $toolCount tools",
                                        color = if (plugin.isEnabled) SovereignAmber else TextSecondary
                                    )
                                }
                                Text(
                                    text = plugin.endpointOrPath,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary,
                                    maxLines = 1
                                )
                            }
                            Switch(
                                checked = plugin.isEnabled,
                                onCheckedChange = { checked -> onTogglePlugin(plugin.id, checked) },
                                modifier = Modifier.testTag("toggle_plugin_${plugin.id}")
                            )
                            IconButton(
                                onClick = { onRemovePlugin(plugin.id) },
                                modifier = Modifier.testTag("remove_plugin_${plugin.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Remove plugin ${plugin.name}",
                                    tint = CrimsonAlert,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
