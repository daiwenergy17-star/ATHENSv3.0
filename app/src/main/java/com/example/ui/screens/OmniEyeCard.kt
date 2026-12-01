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
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import com.example.core.omni.OmniSuiteState
import com.example.core.omni.ShellExecutionMode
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
fun OmniEyeStudioCard(
    omniState: OmniSuiteState,
    onFetchGlobalWeather: (String) -> Unit,
    onFetchSatelliteLayer: (String, Boolean) -> Unit,
    onAddRemoteCamera: (String, String, String) -> Unit,
    onRemoveRemoteCamera: (String) -> Unit,
    onCaptureRemoteCamera: (String, Boolean) -> Unit,
    onScanLocalNetwork: (String) -> Unit,
    onExecuteSystemShell: (String, String) -> Unit,
    onProbeAccessTiers: () -> Unit = {},
    onExecuteWithEscalation: (String, String, String) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier
) {
    var locationInput by rememberSaveable { mutableStateOf("Bangkok") }
    var camNameInput by rememberSaveable { mutableStateOf("") }
    var camUrlInput by rememberSaveable { mutableStateOf("") }
    var camLocationInput by rememberSaveable { mutableStateOf("") }
    var lanTargetInput by rememberSaveable { mutableStateOf("") }
    var shellCmdInput by rememberSaveable { mutableStateOf("uname -a && uptime") }
    var selectedShellMode by rememberSaveable { mutableStateOf(ShellExecutionMode.AUTO.name) }
    var escalationCmdInput by rememberSaveable { mutableStateOf("id && uname -r") }

    HolographicCard(
        modifier = modifier.fillMaxWidth(),
        isHighlighted = omniState.isBusy || omniState.lastWeather != null || omniState.cameras.isNotEmpty() || omniState.lastTierProbe != null,
        accentColor = SovereignAmber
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
                    imageVector = Icons.Default.Public,
                    contentDescription = "Omniscient Eye",
                    tint = SovereignAmber
                )
                Text(
                    text = "OMNISCIENT EYE • GLOBAL & LAN PENETRATION",
                    style = MaterialTheme.typography.titleSmall,
                    color = SovereignAmber
                )
            }
            StatusPill(
                label = if (omniState.isBusy) "SCANNING" else "${omniState.cameras.size} CAMS",
                color = if (omniState.isBusy) HolographicCyan else EmeraldNominal
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "ตาเทพ & Omni-Bridge: พยากรณ์อากาศโลก/ดาวเทียมเรดาร์, สตรีมกล้อง CCTV/MJPEG เข้า Vision, สแกนเครือข่าย LAN/IoT และรัน Deep OS Shell Bridge",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )

        if (omniState.isBusy) {
            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("omni_busy_progress"),
                color = HolographicCyan
            )
            if (omniState.activeOperation.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = omniState.activeOperation,
                    style = MaterialTheme.typography.labelSmall,
                    color = HolographicCyan
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Cloud,
                contentDescription = "Global Weather and Satellite",
                tint = HolographicCyan,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "GLOBAL WEATHER & SATELLITE RADAR",
                style = MaterialTheme.typography.labelLarge,
                color = HolographicCyan
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = locationInput,
            onValueChange = { locationInput = it },
            label = { Text("City or 'lat,lon' (e.g. Bangkok, Tokyo, 13.75,100.50)") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("omni_weather_location_input")
        )

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { onFetchGlobalWeather(locationInput) },
                enabled = !omniState.isBusy && locationInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HolographicCyan,
                    contentColor = ObsidianVoid
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("omni_fetch_weather_button")
            ) {
                Icon(Icons.Default.Cloud, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Weather")
            }

            OutlinedButton(
                onClick = { onFetchSatelliteLayer(locationInput, true) },
                enabled = !omniState.isBusy && locationInput.isNotBlank(),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("omni_fetch_satellite_button")
            ) {
                Icon(Icons.Default.SatelliteAlt, contentDescription = null, modifier = Modifier.size(16.dp), tint = SovereignAmber)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Radar Tile")
            }
        }

        val weather = omniState.lastWeather
        val satellite = omniState.lastSatellite
        if (weather != null || satellite != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = ObsidianVoid.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, BorderHologram.copy(alpha = 0.75f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("omni_weather_summary_card")
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (weather != null) {
                        Text(
                            text = if (weather.success) {
                                "${weather.locationName}: ${weather.temperatureC}°C (Feels ${weather.apparentTemperatureC}°C) • ${weather.conditionLabel}"
                            } else {
                                "Weather Error: ${weather.errorMessage}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (weather.success) EmeraldNominal else CrimsonAlert
                        )
                        if (weather.success) {
                            Text(
                                text = "Wind ${weather.windSpeedKmh} km/h • Humidity ${weather.humidityPercent}% • Cloud ${weather.cloudCoverPercent}% • ${weather.pressureHpa} hPa",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
                            )
                        }
                    }
                    if (satellite != null) {
                        Text(
                            text = if (satellite.success) {
                                "Sat (${satellite.layerType}): Cloud ${satellite.cloudTotalPercent}% (L${satellite.cloudLowPercent}/M${satellite.cloudMidPercent}/H${satellite.cloudHighPercent}) • Tile z${satellite.tileZoom}/${satellite.tileX}/${satellite.tileY}${if (satellite.attachedToVision) " • Vision Attached" else ""}"
                            } else {
                                "Satellite Error: ${satellite.errorMessage}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (satellite.success) HolographicCyan else CrimsonAlert
                        )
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
                imageVector = Icons.Default.Videocam,
                contentDescription = "Remote Camera Stream Hub",
                tint = SovereignAmber,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "OMNISCIENT EYE • REMOTE CAMERA HUB",
                style = MaterialTheme.typography.labelLarge,
                color = SovereignAmber
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = camNameInput,
                onValueChange = { camNameInput = it },
                label = { Text("Camera Name") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("omni_cam_name_input")
            )
            OutlinedTextField(
                value = camLocationInput,
                onValueChange = { camLocationInput = it },
                label = { Text("Zone / Tag") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("omni_cam_location_input")
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        OutlinedTextField(
            value = camUrlInput,
            onValueChange = { camUrlInput = it },
            label = { Text("HTTP Snapshot / MJPEG / RTSP URL") },
            placeholder = { Text("http://192.168.1.50:8080/shot.jpg") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("omni_cam_url_input")
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    onAddRemoteCamera(camNameInput, camUrlInput, camLocationInput)
                    camNameInput = ""
                    camUrlInput = ""
                    camLocationInput = ""
                },
                enabled = camNameInput.isNotBlank() && camUrlInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = SovereignAmber,
                    contentColor = ObsidianVoid
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("omni_add_cam_button")
            ) {
                Text("Save Camera")
            }
            OutlinedButton(
                onClick = { onCaptureRemoteCamera(camUrlInput, true) },
                enabled = !omniState.isBusy && camUrlInput.isNotBlank(),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("omni_capture_url_button")
            ) {
                Text("Capture URL")
            }
        }

        if (omniState.cameras.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                omniState.cameras.forEach { cam ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = ObsidianVoid.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, BorderHologram.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("omni_camera_row_${cam.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${cam.name} (${cam.kind.displayLabel})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = HolographicCyan
                                )
                                Text(
                                    text = "${cam.streamUrl} • ${cam.lastStatus}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                            }
                            OutlinedButton(
                                onClick = { onCaptureRemoteCamera(cam.id, true) },
                                enabled = !omniState.isBusy,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("omni_capture_cam_${cam.id}")
                            ) {
                                Text("Eye")
                            }
                            IconButton(
                                onClick = { onRemoveRemoteCamera(cam.id) },
                                modifier = Modifier.testTag("omni_delete_cam_${cam.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Delete remote camera",
                                    tint = CrimsonAlert
                                )
                            }
                        }
                    }
                }
            }
        }

        val lastCapture = omniState.lastStreamCapture
        if (lastCapture != null) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (lastCapture.success) {
                    "Last Capture: ${lastCapture.cameraName} ${lastCapture.widthPx}x${lastCapture.heightPx} (${lastCapture.compressedBase64Bytes / 1024} KB)"
                } else {
                    "Capture Err: ${lastCapture.errorMessage}"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (lastCapture.success) EmeraldNominal else CrimsonAlert
            )
        }

        Spacer(modifier = Modifier.height(14.dp))
        HorizontalDivider(color = BorderHologram.copy(alpha = 0.5f))
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Lan,
                contentDescription = "LAN and IoT Discovery",
                tint = HolographicCyan,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "UNIVERSAL LAN / IOT DISCOVERY",
                style = MaterialTheme.typography.labelLarge,
                color = HolographicCyan
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = lanTargetInput,
                onValueChange = { lanTargetInput = it },
                label = { Text("Target Host / CIDR (Blank = Auto)") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("omni_lan_target_input")
            )
            Button(
                onClick = { onScanLocalNetwork(lanTargetInput) },
                enabled = !omniState.isBusy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElectricAzure,
                    contentColor = ObsidianVoid
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("omni_lan_scan_button")
            ) {
                Text("Scan")
            }
        }

        val lanScan = omniState.lastLanScan
        if (lanScan != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = ObsidianVoid.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, BorderHologram.copy(alpha = 0.75f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("omni_lan_result_card")
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (lanScan.success) {
                            "Target ${lanScan.scannedTarget}: ${lanScan.hosts.size} active / ${lanScan.hostsScannedCount} probed (${lanScan.durationMs}ms)"
                        } else {
                            "LAN Scan Error: ${lanScan.errorMessage}"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (lanScan.success) EmeraldNominal else CrimsonAlert
                    )
                    if (lanScan.hosts.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            lanScan.hosts.take(8).forEach { host ->
                                val portsText = if (host.openPorts.isEmpty()) "ARP/mDNS" else host.openPorts.joinToString(",")
                                StatusPill(
                                    label = "${host.ipAddress} [$portsText]",
                                    color = if (host.openPorts.isNotEmpty()) HolographicCyan else SovereignAmber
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
                imageVector = Icons.Default.Terminal,
                contentDescription = "System Shell Bridge",
                tint = SovereignAmber,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "DEEP OS SHELL BRIDGE",
                style = MaterialTheme.typography.labelLarge,
                color = SovereignAmber
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ShellExecutionMode.entries.forEach { mode ->
                FilterChip(
                    selected = selectedShellMode == mode.name,
                    onClick = { selectedShellMode = mode.name },
                    label = { Text(mode.displayLabel) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("omni_shell_mode_${mode.name.lowercase(Locale.US)}"),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = SovereignAmber.copy(alpha = 0.22f),
                        selectedLabelColor = SovereignAmber
                    )
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        OutlinedTextField(
            value = shellCmdInput,
            onValueChange = { shellCmdInput = it },
            label = { Text("OS / Termux Shell Command") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("omni_shell_cmd_input")
        )
        Spacer(modifier = Modifier.height(8.dp))
        Button(
            onClick = { onExecuteSystemShell(shellCmdInput, selectedShellMode) },
            enabled = !omniState.isBusy && shellCmdInput.isNotBlank(),
            colors = ButtonDefaults.buttonColors(
                containerColor = SovereignAmber,
                contentColor = ObsidianVoid
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("omni_shell_exec_button")
        ) {
            Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Execute Shell ($selectedShellMode)")
        }

        val shellRes = omniState.lastShellResult
        if (shellRes != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (shellRes.success) {
                    "[${shellRes.modeUsed.name} exit=${shellRes.exitCode}] ${shellRes.stdout.take(220)}"
                } else {
                    "[${shellRes.modeUsed.name} ERR] ${shellRes.errorMessage.ifBlank { shellRes.stderr }.take(220)}"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (shellRes.success) EmeraldNominal else CrimsonAlert
            )
        }

        Spacer(modifier = Modifier.height(14.dp))
        HorizontalDivider(color = BorderHologram.copy(alpha = 0.5f))
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Security,
                contentDescription = "Adaptive Root and Privilege Escalation",
                tint = HolographicCyan,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "ADAPTIVE ROOT & ESCALATION ENGINE",
                style = MaterialTheme.typography.labelLarge,
                color = HolographicCyan
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = escalationCmdInput,
            onValueChange = { escalationCmdInput = it },
            label = { Text("Escalation Command / Target Action") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("omni_escalation_action_input")
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onProbeAccessTiers,
                enabled = !omniState.isBusy,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("omni_probe_tiers_button")
            ) {
                Text("Probe 4 Tiers")
            }
            Button(
                onClick = { onExecuteWithEscalation("adaptive_exec", escalationCmdInput, "AUTO") },
                enabled = !omniState.isBusy && escalationCmdInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HolographicCyan,
                    contentColor = ObsidianVoid
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("omni_escalation_exec_button")
            ) {
                Text("Adaptive Exec")
            }
        }

        val tierProbe = omniState.lastTierProbe
        if (tierProbe != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = ObsidianVoid.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, BorderHologram.copy(alpha = 0.75f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("omni_tier_probe_card")
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Highest Tier: ${tierProbe.highestAvailableTier.displayLabel} • Root=${if (tierProbe.isRootVerified) tierProbe.rootFlavor else "NO"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (tierProbe.isRootVerified) SovereignAmber else HolographicCyan
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        tierProbe.tiers.forEach { st ->
                            StatusPill(
                                label = "T${st.tier.level}:${st.activeMechanism}",
                                color = if (st.available) EmeraldNominal else TextSecondary
                            )
                        }
                    }
                }
            }
        }

        val escReport = omniState.lastEscalationReport
        if (escReport != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = ObsidianVoid.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, (if (escReport.success) EmeraldNominal else CrimsonAlert).copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("omni_escalation_result_card")
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = escReport.summary,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (escReport.success) EmeraldNominal else CrimsonAlert
                    )
                    if (escReport.finalOutput.isNotBlank()) {
                        Text(
                            text = escReport.finalOutput.take(200),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
            }
        }
    }
}
