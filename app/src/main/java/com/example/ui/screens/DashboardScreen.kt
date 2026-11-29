package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.ai.LocalEngineState
import com.example.core.permissions.PermissionSnapshot
import com.example.core.telemetry.DeviceTelemetrySnapshot
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.VoicePhase
import com.example.data.local.BritishWitLevel
import com.example.data.local.RoutingPolicy
import com.example.data.local.SovereignSettings
import com.example.ui.ConnectionTestState
import com.example.ui.components.HolographicCard
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryGaugeRow
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.ElectricAzure
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.HolographicCyan
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SovereignAmber
import com.example.ui.theme.TextSecondary

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    telemetry: DeviceTelemetrySnapshot,
    settings: SovereignSettings,
    localEngineState: LocalEngineState,
    voiceState: VoiceCortexState,
    permissionSnapshot: PermissionSnapshot,
    connectionTestState: ConnectionTestState,
    onRefreshTelemetry: () -> Unit,
    onSelectRoutingPolicy: (RoutingPolicy) -> Unit,
    onSelectWitLevel: (BritishWitLevel) -> Unit,
    onTestGemini: () -> Unit,
    onRunDiagnosticInConsole: (String) -> Unit,
    onNavigateToModels: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onToggleAmbientService: () -> Unit,
    onToggleFloatingHud: () -> Unit,
    onToggleVoiceAutoSpeak: (Boolean) -> Unit,
    onToggleHandsFreeBargeIn: (Boolean) -> Unit,
    onSelectVoiceLanguage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(176.dp)
                        .clip(MaterialTheme.shapes.large)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.img_athens_core_banner_1795896992723),
                        contentDescription = stringResource(R.string.cd_core_banner),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        ObsidianVoid.copy(alpha = 0.25f),
                                        ObsidianVoid.copy(alpha = 0.90f)
                                    )
                                )
                            )
                            .padding(16.dp)
                    ) {
                        Column(
                            modifier = Modifier.align(Alignment.BottomStart),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                StatusPill(
                                    label = "SOVEREIGN OVERRIDE: ON",
                                    color = SovereignAmber
                                )
                                StatusPill(
                                    label = "AUTO TOOL CALLING: TRUE",
                                    color = HolographicCyan
                                )
                            }
                            Text(
                                text = "ATHENS COMMAND CORE",
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = "${telemetry.deviceModel} • ${telemetry.androidVersion}",
                                style = MaterialTheme.typography.labelMedium,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }

            item {
                HolographicCard(
                    modifier = Modifier.fillMaxWidth(),
                    isHighlighted = true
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
                                tint = HolographicCyan
                            )
                            Text(
                                text = "HYBRID INTELLIGENCE ROUTER",
                                style = MaterialTheme.typography.titleSmall,
                                color = HolographicCyan
                            )
                        }
                        StatusPill(
                            label = settings.routingPolicy.displayLabel,
                            color = ElectricAzure
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RoutingPolicy.entries.forEach { policy ->
                            FilterChip(
                                selected = settings.routingPolicy == policy,
                                onClick = { onSelectRoutingPolicy(policy) },
                                label = { Text(policy.displayLabel) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("router_policy_${policy.name.lowercase()}"),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = HolographicCyan.copy(alpha = 0.2f),
                                    selectedLabelColor = HolographicCyan
                                )
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val isCloudReady = telemetry.isOnline && settings.hasValidGeminiKey
                        EngineReadinessChip(
                            title = "CLOUD GEMINI REST",
                            subtitle = when {
                                !telemetry.isOnline -> "Offline"
                                !settings.hasValidGeminiKey -> "${settings.geminiModelId} • Missing Key"
                                else -> "${settings.geminiModelId} • Key Ready"
                            },
                            isReady = isCloudReady,
                            icon = if (isCloudReady) Icons.Default.CloudDone else Icons.Default.CloudOff,
                            modifier = Modifier.weight(1f)
                        )
                        EngineReadinessChip(
                            title = "LOCAL LITERT-LM",
                            subtitle = localEngineState.activeModelName ?: "No Model Loaded",
                            isReady = localEngineState.isLoaded,
                            icon = Icons.Default.Memory,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "BRITISH GENTLEMAN PERSONA",
                        style = MaterialTheme.typography.labelMedium,
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BritishWitLevel.entries.forEach { level ->
                            FilterChip(
                                selected = settings.witLevel == level,
                                onClick = { onSelectWitLevel(level) },
                                label = { Text(level.displayLabel) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("wit_level_${level.name.lowercase()}"),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = ElectricAzure.copy(alpha = 0.25f),
                                    selectedLabelColor = MaterialTheme.colorScheme.onBackground
                                )
                            )
                        }
                    }
                }
            }

            item {
                AmbientVoiceControlCard(
                    settings = settings,
                    voiceState = voiceState,
                    permissions = permissionSnapshot,
                    onRequestMicPermission = onRequestMicPermission,
                    onRequestOverlayPermission = onRequestOverlayPermission,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onToggleAmbientService = onToggleAmbientService,
                    onToggleFloatingHud = onToggleFloatingHud,
                    onToggleVoiceAutoSpeak = onToggleVoiceAutoSpeak,
                    onToggleHandsFreeBargeIn = onToggleHandsFreeBargeIn,
                    onSelectVoiceLanguage = onSelectVoiceLanguage
                )
            }

            item {
                HolographicCard(modifier = Modifier.fillMaxWidth()) {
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
                                imageVector = Icons.Default.Security,
                                contentDescription = null,
                                tint = EmeraldNominal
                            )
                            Text(
                                text = "LIVE DEVICE TELEMETRY",
                                style = MaterialTheme.typography.titleSmall,
                                color = EmeraldNominal
                            )
                        }
                        IconButton(
                            onClick = onRefreshTelemetry,
                            modifier = Modifier.testTag("refresh_telemetry_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh device telemetry",
                                tint = HolographicCyan
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    val usedRamMb = (telemetry.totalRamMb - telemetry.availableRamMb).coerceAtLeast(0L)
                    TelemetryGaugeRow(
                        label = "MEMORY (RAM)",
                        valueText = "$usedRamMb / ${telemetry.totalRamMb} MB (${telemetry.ramUsagePercent}%)",
                        progress = telemetry.ramUsagePercent / 100f,
                        accentColor = if (telemetry.ramUsagePercent > 85) CrimsonAlert else HolographicCyan
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    val usedStorage = (telemetry.totalStorageGb - telemetry.freeStorageGb).coerceAtLeast(0.0)
                    val storageFrac = if (telemetry.totalStorageGb > 0) {
                        (usedStorage / telemetry.totalStorageGb).toFloat()
                    } else 0f
                    TelemetryGaugeRow(
                        label = "INTERNAL STORAGE",
                        valueText = "${telemetry.freeStorageGb} GB free / ${telemetry.totalStorageGb} GB",
                        progress = storageFrac,
                        accentColor = ElectricAzure
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        TelemetryStatTile(
                            icon = if (telemetry.isCharging) Icons.Default.BatteryChargingFull else Icons.Default.BatteryStd,
                            label = "BATTERY",
                            value = "${telemetry.batteryPercent}% • ${telemetry.batteryTempCelsius}°C",
                            tint = if (telemetry.batteryTempCelsius >= 43.0) CrimsonAlert else EmeraldNominal,
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatTile(
                            icon = if (telemetry.isOnline) Icons.Default.Wifi else Icons.Default.WifiOff,
                            label = "NETWORK & CORES",
                            value = "${telemetry.networkStatus} • ${telemetry.cpuCores} Cores",
                            tint = if (telemetry.isOnline) HolographicCyan else SovereignAmber,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            item {
                HolographicCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "SOVEREIGN QUICK ACTIONS",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                onRunDiagnosticInConsole(
                                    "นายท่านสั่งตรวจสอบสุขภาพระบบทั้งหมด (get_device_telemetry + get_model_status + get_current_datetime) แล้วรายงานผลแบบกระชับครับ"
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("run_diagnostics_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HolographicCyan,
                                contentColor = ObsidianVoid
                            )
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Chat,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Run Tool Diagnostics")
                        }

                        OutlinedButton(
                            onClick = onTestGemini,
                            enabled = connectionTestState !is ConnectionTestState.Testing,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("dashboard_test_gemini_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Storage,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (connectionTestState is ConnectionTestState.Testing) "Testing..."
                                else "Ping Gemini API"
                            )
                        }
                    }

                    when (connectionTestState) {
                        is ConnectionTestState.Success -> {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "CLOUD ONLINE: ${connectionTestState.reply}",
                                style = MaterialTheme.typography.bodySmall,
                                color = EmeraldNominal
                            )
                        }
                        is ConnectionTestState.Failure -> {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "CLOUD ERROR: ${connectionTestState.error}",
                                style = MaterialTheme.typography.bodySmall,
                                color = CrimsonAlert
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            OutlinedButton(
                                onClick = onNavigateToModels,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("goto_amms_setup_button")
                            ) {
                                Text("Open AMMS Model Manager")
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineReadinessChip(
    title: String,
    subtitle: String,
    isReady: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier
) {
    val accent = if (isReady) EmeraldNominal else SovereignAmber
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(accent.copy(alpha = 0.08f))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = accent,
            modifier = Modifier.size(20.dp)
        )
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = accent
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun TelemetryStatTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0A1426))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AmbientVoiceControlCard(
    settings: SovereignSettings,
    voiceState: VoiceCortexState,
    permissions: PermissionSnapshot,
    onRequestMicPermission: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onToggleAmbientService: () -> Unit,
    onToggleFloatingHud: () -> Unit,
    onToggleVoiceAutoSpeak: (Boolean) -> Unit,
    onToggleHandsFreeBargeIn: (Boolean) -> Unit,
    onSelectVoiceLanguage: (String) -> Unit
) {
    HolographicCard(
        modifier = Modifier.fillMaxWidth(),
        isHighlighted = voiceState.isServiceRunning || voiceState.isHudVisible,
        accentColor = if (voiceState.isHudVisible) EmeraldNominal else HolographicCyan
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "VOICE CORTEX & FLOATING HUD",
                style = MaterialTheme.typography.titleSmall,
                color = HolographicCyan
            )
            StatusPill(
                label = when {
                    voiceState.isHudVisible -> "HUD ACTIVE"
                    voiceState.isServiceRunning -> "AMBIENT ON"
                    else -> "STANDBY"
                },
                color = when {
                    voiceState.isHudVisible -> EmeraldNominal
                    voiceState.isServiceRunning -> ElectricAzure
                    else -> TextSecondary
                }
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = permissions.hasRecordAudio,
                onClick = { if (!permissions.hasRecordAudio) onRequestMicPermission() },
                label = { Text(if (permissions.hasRecordAudio) "MIC: GRANTED" else "GRANT MIC") },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("perm_mic_chip")
            )
            FilterChip(
                selected = permissions.hasOverlay,
                onClick = { if (!permissions.hasOverlay) onRequestOverlayPermission() },
                label = { Text(if (permissions.hasOverlay) "OVERLAY: GRANTED" else "GRANT OVERLAY") },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("perm_overlay_chip")
            )
            FilterChip(
                selected = permissions.hasNotifications,
                onClick = { if (!permissions.hasNotifications) onRequestNotificationPermission() },
                label = { Text(if (permissions.hasNotifications) "NOTIF: GRANTED" else "GRANT NOTIF") },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("perm_notif_chip")
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onToggleAmbientService,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (voiceState.isServiceRunning) CrimsonAlert else HolographicCyan,
                    contentColor = ObsidianVoid
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("ambient_service_toggle_button")
            ) {
                Text(if (voiceState.isServiceRunning) "Stop Ambient" else "Start Ambient")
            }

            OutlinedButton(
                onClick = onToggleFloatingHud,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("floating_hud_toggle_button")
            ) {
                Text(if (voiceState.isHudVisible) "Hide HUD" else "Show Floating HUD")
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = settings.voiceAutoSpeak,
                onClick = { onToggleVoiceAutoSpeak(!settings.voiceAutoSpeak) },
                label = { Text("Auto-Speak TTS") },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("toggle_auto_speak_chip")
            )
            FilterChip(
                selected = settings.handsFreeBargeIn,
                onClick = { onToggleHandsFreeBargeIn(!settings.handsFreeBargeIn) },
                label = { Text("Hands-Free Barge-in") },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("toggle_barge_in_chip")
            )
            FilterChip(
                selected = settings.voiceLanguageTag == "th-TH",
                onClick = { onSelectVoiceLanguage("th-TH") },
                label = { Text("ไทย / Mixed") },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("voice_lang_th")
            )
            FilterChip(
                selected = settings.voiceLanguageTag == "en-GB",
                onClick = { onSelectVoiceLanguage("en-GB") },
                label = { Text("British EN") },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("voice_lang_en")
            )
        }

        if (voiceState.phase != VoicePhase.IDLE) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Voice State: ${voiceState.phase.name} • ${voiceState.statusDetail}",
                style = MaterialTheme.typography.labelMedium,
                color = if (voiceState.phase == VoicePhase.ERROR) CrimsonAlert else EmeraldNominal
            )
        }
    }
}
