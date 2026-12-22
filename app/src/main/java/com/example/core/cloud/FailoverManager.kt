package com.example.core.cloud

import com.example.core.proactive.ProactiveAlertBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class FailoverState(
    val isMonitoring: Boolean = false,
    val isCloudHealthy: Boolean = false,
    val isFallbackLocalMode: Boolean = false,
    val isAlerting: Boolean = false,
    val lastAlertType: String? = null,
    val lastAlertMessage: String = "",
    val lastUpdatedMs: Long = 0L
)

class FailoverManager(
    private val cloudSyncService: CloudSyncService,
    private val responseTimeoutMs: Long = DEFAULT_RESPONSE_TIMEOUT_MS,
    private val onAlertCallback: ((CloudRealtimeAlert) -> Unit)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var alertCollectorJob: Job? = null

    @Volatile
    private var activeStateJob: Job? = null

    @Volatile
    private var watchdogJob: Job? = null

    private val _state = MutableStateFlow(FailoverState())
    val state: StateFlow<FailoverState> = _state.asStateFlow()

    fun startMonitoring() {
        if (_state.value.isMonitoring) return
        _state.value = _state.value.copy(
            isMonitoring = true,
            isCloudHealthy = cloudSyncService.isCloudActive.value,
            lastUpdatedMs = System.currentTimeMillis()
        )

        alertCollectorJob?.cancel()
        alertCollectorJob = scope.launch {
            cloudSyncService.realtimeAlerts.collect { alert ->
                triggerFailover(alert)
            }
        }

        activeStateJob?.cancel()
        activeStateJob = scope.launch {
            cloudSyncService.isCloudActive.collect { active ->
                if (active) {
                    _state.value = _state.value.copy(
                        isCloudHealthy = true,
                        isFallbackLocalMode = false,
                        isAlerting = false,
                        lastAlertType = null,
                        lastAlertMessage = "",
                        lastUpdatedMs = System.currentTimeMillis()
                    )
                } else if (_state.value.isCloudHealthy) {
                    triggerFailover(
                        CloudRealtimeAlert(
                            type = CloudSyncService.TYPE_CONNECTION_LOST,
                            message = "Cloud Engine หยุดตอบสนอง กำลังสลับใช้โหมดสำรองในเครื่องอัตโนมัติ",
                            isCritical = true
                        )
                    )
                }
            }
        }

        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (isActive) {
                delay(WATCHDOG_POLL_INTERVAL_MS)
                val connState = cloudSyncService.connectionState.value
                val lastPong = cloudSyncService.lastPongTimestampMs
                val now = System.currentTimeMillis()
                if (connState == CloudConnectionState.CONNECTED &&
                    lastPong > 0L &&
                    (now - lastPong) > (CloudSyncService.HEARTBEAT_INTERVAL_MS + responseTimeoutMs) &&
                    !_state.value.isFallbackLocalMode
                ) {
                    triggerFailover(
                        CloudRealtimeAlert(
                            type = TYPE_WATCHDOG_TIMEOUT,
                            message = "Cloud Engine ไม่ตอบสนองเกิน ${responseTimeoutMs / 1000} วินาที สลับเป็นโหมดสำรองในเครื่อง",
                            timestampMs = now,
                            isCritical = true
                        )
                    )
                }
            }
        }
    }

    fun stopMonitoring() {
        alertCollectorJob?.cancel()
        alertCollectorJob = null
        activeStateJob?.cancel()
        activeStateJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        _state.value = _state.value.copy(
            isMonitoring = false,
            lastUpdatedMs = System.currentTimeMillis()
        )
    }

    fun clearAlertBanner() {
        _state.value = _state.value.copy(
            isAlerting = false,
            lastUpdatedMs = System.currentTimeMillis()
        )
    }

    private suspend fun triggerFailover(alert: CloudRealtimeAlert) {
        _state.value = _state.value.copy(
            isCloudHealthy = false,
            isFallbackLocalMode = true,
            isAlerting = true,
            lastAlertType = alert.type,
            lastAlertMessage = alert.message,
            lastUpdatedMs = alert.timestampMs
        )
        runCatching { onAlertCallback?.invoke(alert) }
        runCatching {
            ProactiveAlertBus.publish(
                key = "athens-cloud-failover:${alert.type}",
                message = alert.message,
                cooldownMs = ALERT_COOLDOWN_MS,
                now = alert.timestampMs,
                speak = true
            )
        }
    }

    companion object {
        const val DEFAULT_RESPONSE_TIMEOUT_MS = 5_000L
        private const val WATCHDOG_POLL_INTERVAL_MS = 1_000L
        private const val ALERT_COOLDOWN_MS = 15_000L
        const val TYPE_WATCHDOG_TIMEOUT = "system.watchdog_timeout"
    }
}
