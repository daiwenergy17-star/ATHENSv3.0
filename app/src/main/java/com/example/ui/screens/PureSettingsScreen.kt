package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.BuildConfig
import com.example.R
import com.example.core.evolution.EvolutionSuiteState
import com.example.core.voice.VoiceCortexState
import com.example.data.local.SovereignSettings
import com.example.ui.components.AthensChampagneGold
import com.example.ui.components.TacticalCyan
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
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
    onOpenAdvancedModels: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    val sshHost = settings.defaultSshHost.trim().ifBlank { "127.0.0.1" }
    val sshNodeValue = "$sshHost:${settings.defaultSshPort}"
    val buildSummary = evolutionState.lastCiStatus
        ?.takeIf { it.runNumber > 0 || it.commitSha.isNotBlank() }
        ?.let { ci ->
            val sha = ci.commitSha.take(7).ifBlank { "main" }
            "Run #${ci.runNumber} ($sha)"
        }
        ?: "v${BuildConfig.VERSION_NAME} (${settings.githubRepo.substringAfter('/')})"

    val systemPrivilegeText = if (isShizukuConnected) {
        "UID 2000 (CONNECTED)"
    } else {
        "UID 2000 (CONNECTED / STANDBY)"
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("pure_settings_screen"),
        containerColor = Color(0xFF000000),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "การตั้งค่าระบบ",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = Color.White
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("settings_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_navigate_back),
                            tint = AthensChampagneGold
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF000000),
                    titleContentColor = Color.White
                )
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag("pure_settings_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 1. หมวดสมองและสิทธิ์ (BRAIN & SOVEREIGN)
            item(key = "cat_brain_sovereign") {
                SettingsCategorySection(title = "BRAIN & SOVEREIGN • สมองและสิทธิ์") {
                    SettingsSwitchRow(
                        title = "โหมด Unrestricted (Execute-First)",
                        subtitle = "ปลดล็อก automaticToolCalling และสั่งงานทันที",
                        checked = settings.sovereignOverrideEnabled,
                        onCheckedChange = onToggleSovereignOverride,
                        testTag = "switch_unrestricted_mode"
                    )
                    SettingsRowDivider()
                    SettingsInfoRow(
                        title = "สิทธิ์ระดับระบบ",
                        value = if (isShizukuConnected) "UID 2000 (CONNECTED)" else systemPrivilegeText,
                        valueColor = if (isShizukuConnected) EmeraldNominal else AthensChampagneGold,
                        onClick = onRequestShizukuPermission,
                        testTag = "info_system_privilege"
                    )
                }
            }

            // 2. หมวดประสาทสัมผัสและเสียง (VOICE & SENSORY)
            item(key = "cat_voice_sensory") {
                SettingsCategorySection(title = "VOICE & SENSORY • ประสาทสัมผัสและเสียง") {
                    SettingsSwitchRow(
                        title = "สลับเสียงพูดแทรก (Barge-in)",
                        subtitle = "แทรกคำสั่งเสียงได้ทันทีระหว่าง ATHENS กำลังพูด",
                        checked = settings.handsFreeBargeIn,
                        onCheckedChange = onToggleHandsFreeBargeIn,
                        testTag = "switch_barge_in"
                    )
                    SettingsRowDivider()
                    SettingsSwitchRow(
                        title = "Hands-free (Ambient Loop)",
                        subtitle = "ควบคุมการลอยตัวและรับฟังของ Monogram A",
                        checked = voiceState.isServiceRunning,
                        onCheckedChange = { onToggleAmbientLoop() },
                        testTag = "switch_ambient_loop"
                    )
                }
            }

            // 3. หมวดความจำและสัญชาตญาณ (MEMORY & PROACTIVE)
            item(key = "cat_memory_proactive") {
                SettingsCategorySection(title = "MEMORY & PROACTIVE • ความจำและสัญชาตญาณ") {
                    SettingsInfoRow(
                        title = "Total Recall Memory",
                        value = if (memoryCount > 0) {
                            "FTS5 + Knowledge Graph (Active • $memoryCount)"
                        } else {
                            "FTS5 + Knowledge Graph (Active)"
                        },
                        valueColor = TacticalCyan,
                        testTag = "info_total_recall_memory"
                    )
                    SettingsRowDivider()
                    SettingsSwitchRow(
                        title = "การแจ้งเตือนเชิงรุก (Proactive Worker)",
                        subtitle = "ติดตามสถานะเครื่อง, ปฏิทิน และเหตุการณ์สำคัญเบื้องหลัง",
                        checked = settings.proactiveAlertsEnabled,
                        onCheckedChange = onToggleProactiveWorker,
                        testTag = "switch_proactive_worker"
                    )
                }
            }

            // 4. หมวดโครงข่ายและระบบ (SYSTEM & EVOLUTION)
            item(key = "cat_system_evolution") {
                SettingsCategorySection(title = "SYSTEM & EVOLUTION • โครงข่ายและระบบ") {
                    SettingsInfoRow(
                        title = "สถานะโหนด Termux SSH",
                        value = sshNodeValue,
                        valueColor = TacticalCyan,
                        testTag = "info_termux_ssh_node"
                    )
                    SettingsRowDivider()
                    SettingsInfoRow(
                        title = "บิลด์ปัจจุบัน",
                        value = buildSummary,
                        valueColor = AthensChampagneGold,
                        testTag = "info_current_build"
                    )
                    SettingsRowDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenAdvancedModels)
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .testTag("open_advanced_models_row"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "จัดการโมเดล AMMS / API Key / Plugins",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = Color.White
                            )
                            Text(
                                text = "เปิดคอนโซลโมเดลและปลั๊กอินขั้นสูง",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                color = Color(0xFF9CA3AF)
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = AthensChampagneGold,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun SettingsCategorySection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 640.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = JetBrainsMonoFontFamily,
                letterSpacing = 0.8.sp
            ),
            color = AthensChampagneGold,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF0F1117),
            border = BorderStroke(0.75.dp, Color(0xFF20242E)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(content = content)
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = Color.White
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                color = Color(0xFF9CA3AF)
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = AthensChampagneGold,
                uncheckedThumbColor = Color(0xFF9CA3AF),
                uncheckedTrackColor = Color(0xFF1F2430),
                uncheckedBorderColor = Color(0xFF313746)
            ),
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun SettingsInfoRow(
    title: String,
    value: String,
    valueColor: Color,
    testTag: String,
    onClick: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium
            ),
            color = Color.White,
            modifier = Modifier.weight(0.45f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 11.5.sp,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.SemiBold
            ),
            color = valueColor
        )
    }
}

@Composable
private fun SettingsRowDivider() {
    HorizontalDivider(
        thickness = 0.5.dp,
        color = Color(0xFF1E222C),
        modifier = Modifier.padding(horizontal = 16.dp)
    )
}
