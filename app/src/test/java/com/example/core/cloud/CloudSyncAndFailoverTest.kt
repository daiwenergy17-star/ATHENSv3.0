package com.example.core.cloud

import com.example.core.proactive.ProactiveAlertBus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CloudSyncAndFailoverTest {

    private var activeFailoverManager: FailoverManager? = null
    private var activeCloudSyncService: CloudSyncService? = null

    @Before
    fun setUp() = runBlocking {
        ProactiveAlertBus.resetForTests()
    }

    @After
    fun tearDown() = runBlocking {
        activeFailoverManager?.stopMonitoring()
        activeCloudSyncService?.disconnect()
        activeFailoverManager = null
        activeCloudSyncService = null
        ProactiveAlertBus.resetForTests()
    }

    @Test
    fun cloudMessageEnvelopeRoundTripForPingHeartbeatAndPreShutdownAlert() {
        val pingEnvelope = CloudMessageEnvelope(
            msgId = "msg-ping-1",
            ts = 1_700_000_001L,
            src = "android-test",
            dst = "athens-engine",
            type = "ping",
            payload = JSONObject().put("client_id", "android-test"),
            seq = 1L,
            correlationId = null
        )
        val pingParsed = CloudMessageEnvelope.fromJson(pingEnvelope.toJson())
        assertEquals("msg-ping-1", pingParsed.msgId)
        assertEquals(1_700_000_001L, pingParsed.ts)
        assertEquals("android-test", pingParsed.src)
        assertEquals("athens-engine", pingParsed.dst)
        assertEquals("ping", pingParsed.type)
        assertEquals("android-test", pingParsed.payload.getString("client_id"))
        assertEquals(1L, pingParsed.seq)
        assertNull(pingParsed.correlationId)

        val heartbeatJson = JSONObject().apply {
            put("msg_id", "msg-hb-2")
            put("ts", 1_700_000_015L)
            put("src", "athens-engine")
            put("dst", "broadcast")
            put("type", CloudSyncService.TYPE_SYSTEM_HEARTBEAT)
            put("payload", JSONObject().put("status", "active").put("connected_clients", 2))
            put("seq", 2L)
            put("correlation_id", "corr-hb")
        }
        val heartbeatParsed = CloudMessageEnvelope.fromJson(heartbeatJson)
        assertEquals(CloudSyncService.TYPE_SYSTEM_HEARTBEAT, heartbeatParsed.type)
        assertEquals("active", heartbeatParsed.payload.getString("status"))
        assertEquals(2, heartbeatParsed.payload.getInt("connected_clients"))
        assertEquals("corr-hb", heartbeatParsed.correlationId)

        val shutdownEnvelope = CloudMessageEnvelope(
            msgId = "msg-shutdown-3",
            ts = 1_700_000_030L,
            src = "athens-engine",
            dst = "broadcast",
            type = CloudSyncService.TYPE_PRE_SHUTDOWN_ALERT,
            payload = JSONObject()
                .put("reason", "cloud_instance_shutting_down")
                .put("status", "warning")
                .put("message", "Cloud Engine กำลังจะปิดตัวหรือสเกลลง"),
            seq = 3L,
            correlationId = "shutdown-corr"
        )
        val shutdownParsed = CloudMessageEnvelope.fromJson(shutdownEnvelope.toJson())
        assertEquals(CloudSyncService.TYPE_PRE_SHUTDOWN_ALERT, shutdownParsed.type)
        assertEquals("cloud_instance_shutting_down", shutdownParsed.payload.getString("reason"))
        assertEquals("warning", shutdownParsed.payload.getString("status"))
        assertEquals("Cloud Engine กำลังจะปิดตัวหรือสเกลลง", shutdownParsed.payload.getString("message"))
        assertEquals("shutdown-corr", shutdownParsed.correlationId)
    }

    @Test
    fun failoverManagerReactsToPreShutdownAlertAndPublishesToProactiveAlertBus() = runBlocking {
        val cloudSync = CloudSyncService(wsBaseUrl = "wss://localhost/ws")
        activeCloudSyncService = cloudSync
        val receivedCallback = AtomicReference<CloudRealtimeAlert?>(null)
        val failover = FailoverManager(
            cloudSyncService = cloudSync,
            responseTimeoutMs = 5_000L,
            onAlertCallback = { receivedCallback.set(it) }
        )
        activeFailoverManager = failover
        failover.startMonitoring()
        delay(80L)

        val alert = CloudRealtimeAlert(
            type = CloudSyncService.TYPE_PRE_SHUTDOWN_ALERT,
            message = "Cloud Engine กำลังจะปิดตัวหรือสเกลลง",
            isCritical = true
        )
        emitRealtimeAlert(cloudSync, alert)

        val state = withTimeout(2_000L) {
            failover.state.first { it.isFallbackLocalMode && it.isAlerting }
        }
        assertFalse(state.isCloudHealthy)
        assertTrue(state.isFallbackLocalMode)
        assertTrue(state.isAlerting)
        assertEquals(CloudSyncService.TYPE_PRE_SHUTDOWN_ALERT, state.lastAlertType)
        assertEquals("Cloud Engine กำลังจะปิดตัวหรือสเกลลง", state.lastAlertMessage)
        assertEquals(alert.type, receivedCallback.get()?.type)

        val busEvent = withTimeout(2_000L) {
            ProactiveAlertBus.events.first {
                it.key == "athens-cloud-failover:${CloudSyncService.TYPE_PRE_SHUTDOWN_ALERT}"
            }
        }
        assertTrue(busEvent.speak)
        assertEquals("Cloud Engine กำลังจะปิดตัวหรือสเกลลง", busEvent.message)
    }

    @Test
    fun failoverManagerWatchdogTriggersFallbackWhenHeartbeatTimeoutExceeds5000ms() = runBlocking {
        val cloudSync = CloudSyncService(wsBaseUrl = "wss://localhost/ws")
        activeCloudSyncService = cloudSync
        setConnectionState(cloudSync, CloudConnectionState.CONNECTED)
        setCloudActive(cloudSync, true)
        setLastPongTimestamp(
            cloudSync,
            System.currentTimeMillis() - (CloudSyncService.HEARTBEAT_INTERVAL_MS + 6_000L)
        )

        val failover = FailoverManager(
            cloudSyncService = cloudSync,
            responseTimeoutMs = 5_000L
        )
        activeFailoverManager = failover
        failover.startMonitoring()

        val state = withTimeout(3_000L) {
            failover.state.first {
                it.isFallbackLocalMode && it.lastAlertType == FailoverManager.TYPE_WATCHDOG_TIMEOUT
            }
        }
        assertFalse(state.isCloudHealthy)
        assertTrue(state.isFallbackLocalMode)
        assertTrue(state.isAlerting)
        assertEquals(FailoverManager.TYPE_WATCHDOG_TIMEOUT, state.lastAlertType)

        val busEvent = withTimeout(2_000L) {
            ProactiveAlertBus.events.first {
                it.key == "athens-cloud-failover:${FailoverManager.TYPE_WATCHDOG_TIMEOUT}"
            }
        }
        assertTrue(busEvent.message.contains("5 วินาที"))
    }

    @Suppress("UNCHECKED_CAST")
    private fun emitRealtimeAlert(service: CloudSyncService, alert: CloudRealtimeAlert) {
        val field = CloudSyncService::class.java.getDeclaredField("_realtimeAlerts")
        field.isAccessible = true
        val flow = field.get(service) as MutableSharedFlow<CloudRealtimeAlert>
        assertTrue(flow.tryEmit(alert))
    }

    @Suppress("UNCHECKED_CAST")
    private fun setConnectionState(service: CloudSyncService, state: CloudConnectionState) {
        val field = CloudSyncService::class.java.getDeclaredField("_connectionState")
        field.isAccessible = true
        val flow = field.get(service) as MutableStateFlow<CloudConnectionState>
        flow.value = state
    }

    @Suppress("UNCHECKED_CAST")
    private fun setCloudActive(service: CloudSyncService, active: Boolean) {
        val field = CloudSyncService::class.java.getDeclaredField("_isCloudActive")
        field.isAccessible = true
        val flow = field.get(service) as MutableStateFlow<Boolean>
        flow.value = active
    }

    private fun setLastPongTimestamp(service: CloudSyncService, tsMs: Long) {
        val field = CloudSyncService::class.java.getDeclaredField("lastPongTimestampMs")
        field.isAccessible = true
        field.setLong(service, tsMs)
    }
}
