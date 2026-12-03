package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.evolution.EvolutionSuiteState
import com.example.core.voice.VoiceCortexState
import com.example.data.local.RoutingPolicy
import com.example.data.local.SovereignSettings
import com.example.ui.ModelsSection
import com.example.ui.theme.JetBrainsMonoFontFamily

private val SettingsCanvas = Color(0xFF000000)
private val SettingsSurface = Color(0xFF0F0E0D)
private val SettingsPrimary = Color(0xFFEDE0CE)
private val SettingsSecondary = Color(0xFF8C7E6D)
private val SettingsHairline = Color(0xFFD8B992).copy(alpha = 0.16f)
private val SettingsAmber = Color(0xFFD8B992)

@Composable
fun PureSettingsScreen(
    settings: SovereignSettings,
    voiceState: VoiceCortexState,
    isShizukuConnected: Boolean,
    memoryCount: Int,
    evolutionState: EvolutionSuiteState,
    onBack: () -> Unit,
    onToggleSovereignOverride: (Boolean) -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onToggleHandsFreeBargeIn: (Boolean) -> Unit,
    onToggleAmbientLoop: () -> Unit,
    onToggleProactiveWorker: (Boolean) -> Unit,
    onOpenAdvancedModels: (ModelsSection) -> Unit = {},
    onToggleFloatingHud: (Boolean) -> Unit = {},
    onSelectRoutingPolicy: (RoutingPolicy) -> Unit = {},
    onOpenAuditLogs: () -> Unit = {},
    onOpenTerminalConsole: () -> Unit = {},
    activeLocalModelName: String = "Not loaded",
    permissionsSummary: String = if (isShizukuConnected) "All Granted" else "Review Needed",
    onOpenPermissions: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)
    var showBridgesDialog by remember { mutableStateOf(false) }
    var showRoutingDialog by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(SettingsCanvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("pure_settings_screen")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("settings_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = SettingsAmber
                )
            }
            Text(
                text = "Settings",
                modifier = Modifier.padding(start = 8.dp),
                color = SettingsPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium
            )
        }

        HorizontalDivider(color = SettingsHairline, thickness = 0.8.dp)

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag("pure_settings_list")
        ) {
            item(key = "intelligence_header") {
                SettingsSectionHeader("INTELLIGENCE")
            }
            item(key = "ai_routing") {
                SettingsValueRow(
                    title = "AI Routing",
                    value = settings.routingPolicy.displayLabel,
                    chevron = true,
                    testTag = "setting_ai_routing",
                    onClick = { showRoutingDialog = true }
                )
            }
            item(key = "cloud_models") {
                val modelLabel = if (settings.geminiModelId.contains("3.5", true)) {
                    "Gemini 3.5"
                } else {
                    settings.geminiModelId.removePrefix("models/")
                }
                SettingsValueRow(
                    title = "Cloud & Live Models",
                    value = modelLabel,
                    chevron = true,
                    testTag = "setting_cloud_models",
                    onClick = { onOpenAdvancedModels(ModelsSection.OVERVIEW) }
                )
            }
            item(key = "local_models") {
                SettingsValueRow(
                    title = "Local Models (AMMS)",
                    value = activeLocalModelName,
                    chevron = true,
                    testTag = "setting_local_models",
                    onClick = { onOpenAdvancedModels(ModelsSection.AMMS_MODELS) }
                )
            }
            item(key = "sovereign_override") {
                SettingsToggleRow(
                    title = "Sovereign Override",
                    subtitle = "Founder-controlled execution policy",
                    checked = settings.sovereignOverrideEnabled,
                    testTag = "switch_unrestricted_mode",
                    onCheckedChange = onToggleSovereignOverride
                )
            }

            item(key = "voice_header") {
                SettingsSectionHeader("VOICE & INTERFACE")
            }
            item(key = "voice_persona") {
                SettingsValueRow(
                    title = "Voice & Persona",
                    value = "Gentleman • ${settings.witLevel.displayLabel}",
                    chevron = true,
                    testTag = "setting_voice_persona",
                    onClick = { onOpenAdvancedModels(ModelsSection.VOICE_AUDIO) }
                )
            }
            item(key = "floating_hud") {
                SettingsToggleRow(
                    title = "Floating HUD",
                    subtitle = "Ambient holographic interface",
                    checked = settings.floatingHudEnabled,
                    testTag = "switch_floating_hud",
                    onCheckedChange = onToggleFloatingHud
                )
            }
            item(key = "ambient_listening") {
                SettingsToggleRow(
                    title = "Ambient Listening",
                    subtitle = "Background voice service",
                    checked = voiceState.isServiceRunning,
                    testTag = "switch_ambient_loop",
                    onCheckedChange = { onToggleAmbientLoop() }
                )
            }
            item(key = "barge_in") {
                SettingsToggleRow(
                    title = "Hands-free Barge-in",
                    subtitle = "Allow voice interruption while ATHENS speaks",
                    checked = settings.handsFreeBargeIn,
                    testTag = "switch_barge_in",
                    onCheckedChange = onToggleHandsFreeBargeIn
                )
            }

            item(key = "memory_header") {
                SettingsSectionHeader("MEMORY & AUTOMATION")
            }
            item(key = "total_recall") {
                SettingsValueRow(
                    title = "Total Recall Memory",
                    value = if (memoryCount > 0) "Active • $memoryCount" else "Active",
                    chevron = true,
                    testTag = "info_total_recall_memory",
                    onClick = { onOpenAdvancedModels(ModelsSection.MEMORY_VAULT) }
                )
            }
            item(key = "bridges") {
                SettingsValueRow(
                    title = "Bridges (HTTP • SSH • MQTT)",
                    value = "",
                    chevron = true,
                    testTag = "setting_bridges",
                    onClick = { showBridgesDialog = true }
                )
            }
            item(key = "permissions") {
                SettingsValueRow(
                    title = "System Permissions",
                    value = permissionsSummary,
                    valueColor = if (permissionsSummary == "All Granted") {
                        Color(0xFF4ADE80)
                    } else {
                        SettingsSecondary
                    },
                    chevron = true,
                    testTag = "setting_permissions",
                    onClick = {
                        if (!isShizukuConnected) onRequestShizukuPermission()
                        else onOpenPermissions()
                    }
                )
            }
            item(key = "proactive_worker") {
                SettingsToggleRow(
                    title = "Proactive Automation",
                    subtitle = "Background alerts and context monitoring",
                    checked = settings.proactiveAlertsEnabled,
                    testTag = "switch_proactive_worker",
                    onCheckedChange = onToggleProactiveWorker
                )
            }

            item(key = "security_header") {
                SettingsSectionHeader("PRIVACY & DIAGNOSTICS")
            }
            item(key = "audit_logs") {
                SettingsValueRow(
                    title = "Diagnostics & Audit Logs",
                    value = "Inspect",
                    chevron = true,
                    testTag = "setting_audit_logs",
                    onClick = onOpenAuditLogs
                )
            }
            item(key = "terminal_console") {
                SettingsValueRow(
                    title = "UID 2000 Privileged Console",
                    value = if (isShizukuConnected) "Ready" else "Auto Escalation",
                    valueColor = if (isShizukuConnected) Color(0xFF4ADE80) else SettingsSecondary,
                    chevron = true,
                    testTag = "setting_terminal_console",
                    onClick = onOpenTerminalConsole
                )
            }
        }
    }

    if (showRoutingDialog) {
        AlertDialog(
            onDismissRequest = { showRoutingDialog = false },
            containerColor = SettingsSurface,
            titleContentColor = SettingsPrimary,
            textContentColor = SettingsSecondary,
            title = {
                Text(
                    "AI ROUTING POLICY",
                    fontFamily = JetBrainsMonoFontFamily,
                    color = SettingsAmber,
                    fontSize = 13.sp
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RoutingPolicy.entries.forEach { policy ->
                        val selected = settings.routingPolicy == policy
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectRoutingPolicy(policy)
                                    showRoutingDialog = false
                                }
                                .padding(vertical = 10.dp, horizontal = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = policy.displayLabel,
                                color = if (selected) SettingsAmber else SettingsPrimary,
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                            )
                            if (selected) {
                                Text("ACTIVE", color = Color(0xFF4ADE80), fontSize = 11.sp, fontFamily = JetBrainsMonoFontFamily)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showRoutingDialog = false }) {
                    Text("Close", color = SettingsAmber)
                }
            }
        )
    }

    if (showBridgesDialog) {
        AlertDialog(
            onDismissRequest = { showBridgesDialog = false },
            containerColor = SettingsSurface,
            titleContentColor = SettingsPrimary,
            textContentColor = SettingsSecondary,
            title = {
                Text(
                    "SYSTEM BRIDGES",
                    fontFamily = JetBrainsMonoFontFamily,
                    color = SettingsAmber,
                    fontSize = 13.sp
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    BridgeStatusLine(
                        "HTTP / Webhook",
                        if (settings.defaultWebhookBaseUrl.isNotBlank()) "Configured" else "Not configured"
                    )
                    BridgeStatusLine(
                        "Termux / SSH",
                        if (settings.hasBridgeSshDefaults) {
                            "${settings.defaultSshHost}:${settings.defaultSshPort}"
                        } else "Not configured"
                    )
                    BridgeStatusLine("MQTT / IoT", "Bridge module available")
                    BridgeStatusLine("GitHub OTA", if (evolutionState.lastConnection?.success == true) "Connected" else "Standby")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showBridgesDialog = false
                    onOpenAdvancedModels(ModelsSection.AGENTS_PLUGINS)
                }) {
                    Text("Configure", color = SettingsAmber)
                }
            },
            confirmButton = {
                TextButton(onClick = { showBridgesDialog = false }) {
                    Text("Close", color = SettingsAmber)
                }
            }
        )
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 22.dp, end = 18.dp, top = 26.dp, bottom = 9.dp),
        color = SettingsAmber.copy(alpha = 0.78f),
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 2.sp,
        fontFamily = JetBrainsMonoFontFamily
    )
}

@Composable
private fun SettingsValueRow(
    title: String,
    value: String,
    valueColor: Color = SettingsSecondary,
    chevron: Boolean = false,
    testTag: String,
    onClick: (() -> Unit)? = null
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 22.dp, vertical = 10.dp)
                .testTag(testTag),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                color = SettingsPrimary,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (value.isNotBlank()) {
                    Text(
                        text = value,
                        color = valueColor,
                        fontSize = 12.sp
                    )
                }
                if (chevron) {
                    Icon(
                        imageVector = Icons.Outlined.ChevronRight,
                        contentDescription = "Open",
                        tint = SettingsSecondary,
                        modifier = Modifier
                            .padding(start = 5.dp)
                            .size(19.dp)
                    )
                }
            }
        }
        HorizontalDivider(
            modifier = Modifier.padding(start = 22.dp, end = 18.dp),
            color = SettingsHairline,
            thickness = 0.8.dp
        )
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 22.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onCheckedChange(!checked) }
            ) {
                Text(title, color = SettingsPrimary, fontSize = 14.sp)
                Text(
                    subtitle,
                    color = SettingsSecondary,
                    fontSize = 10.sp,
                    lineHeight = 14.sp
                )
            }
            AthensGoldSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.testTag(testTag)
            )
        }
        HorizontalDivider(
            modifier = Modifier.padding(start = 22.dp, end = 18.dp),
            color = SettingsHairline,
            thickness = 0.8.dp
        )
    }
}

@Composable
private fun AthensGoldSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val thumb = if (checked) SettingsAmber else Color(0xFF8B9099)
    val track = if (checked) Color(0xFF70572D) else Color(0xFF282B31)

    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier
            .scale(0.88f)
            .then(
                if (checked) {
                    Modifier.shadow(
                        elevation = 4.dp,
                        shape = CircleShape,
                        ambientColor = SettingsAmber.copy(alpha = 0.24f),
                        spotColor = SettingsAmber.copy(alpha = 0.24f)
                    )
                } else Modifier
            ),
        colors = SwitchDefaults.colors(
            checkedThumbColor = thumb,
            checkedTrackColor = track,
            checkedBorderColor = SettingsAmber.copy(alpha = 0.75f),
            uncheckedThumbColor = thumb,
            uncheckedTrackColor = track,
            uncheckedBorderColor = SettingsHairline
        )
    )
}

@Composable
private fun BridgeStatusLine(label: String, status: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = SettingsPrimary, fontSize = 12.sp)
        Text(status, color = SettingsSecondary, fontSize = 11.sp)
    }
}
