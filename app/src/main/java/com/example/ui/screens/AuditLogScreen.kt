package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.AuditLogEntity
import com.example.ui.components.HolographicCard
import com.example.ui.components.StatusPill
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.ElectricAzure
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.HolographicCyan
import com.example.ui.theme.SovereignAmber
import com.example.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AuditLogScreen(
    logs: List<AuditLogEntity>,
    activeFilter: String,
    onSelectFilter: (String) -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    val categories = listOf("ALL", "OMNI", "AUTONOMOUS", "SANDBOX", "TOOL", "PROTOCOL", "BRIDGE", "ROUTER", "VOICE", "MEMORY", "VISION", "AMMS", "CLOUD")

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    categories.forEach { cat ->
                        FilterChip(
                            selected = activeFilter == cat,
                            onClick = { onSelectFilter(cat) },
                            label = { Text(cat) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("audit_filter_${cat.lowercase()}")
                        )
                    }
                }
                IconButton(
                    onClick = onClearLogs,
                    modifier = Modifier.testTag("clear_audit_logs_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = stringResource(R.string.cd_clear_logs),
                        tint = CrimsonAlert
                    )
                }
            }

            if (logs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ReceiptLong,
                            contentDescription = null,
                            tint = TextSecondary
                        )
                        Text(
                            text = "ยังไม่มี Audit Telemetry สำหรับหมวดนี้ครับนายท่าน",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(logs, key = { it.id }) { log ->
                        AuditLogRowCard(log = log)
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditLogRowCard(log: AuditLogEntity) {
    var expanded by remember { mutableStateOf(false) }
    val catColor = when (log.category) {
        "OMNI" -> HolographicCyan
        "AUTONOMOUS" -> HolographicCyan
        "SANDBOX" -> ElectricAzure
        "TOOL" -> SovereignAmber
        "PROTOCOL" -> SovereignAmber
        "BRIDGE" -> EmeraldNominal
        "ROUTER" -> HolographicCyan
        "VOICE" -> EmeraldNominal
        "MEMORY" -> SovereignAmber
        "VISION" -> HolographicCyan
        "AMMS" -> ElectricAzure
        else -> TextSecondary
    }
    val timeText = remember(log.timestamp) {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(log.timestamp))
    }

    HolographicCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
            .testTag("audit_item_${log.id}"),
        isHighlighted = !log.success,
        accentColor = if (log.success) HolographicCyan else CrimsonAlert
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                StatusPill(label = log.category, color = catColor)
                Text(
                    text = log.actionName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            StatusPill(
                label = if (log.success) "${log.durationMs}ms" else "ERR",
                color = if (log.success) EmeraldNominal else CrimsonAlert
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "$timeText • ${log.outputPayload.take(110)}",
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary
        )

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "INPUT: ${log.inputPayload}",
                    style = MaterialTheme.typography.labelSmall,
                    color = HolographicCyan
                )
                Text(
                    text = "OUTPUT: ${log.outputPayload}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}
