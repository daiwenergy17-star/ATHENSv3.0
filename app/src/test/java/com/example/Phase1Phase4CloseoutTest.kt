package com.example

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import com.example.core.automation.SystemIntentFactory
import com.example.core.bridge.MqttIoTBridge
import com.example.core.bridge.MqttPacketCodec
import com.example.core.persona.AthensPersona
import com.example.core.proactive.ProactiveAlertBus
import com.example.core.protocol.ProtocolActionType
import com.example.core.protocol.ProtocolEngine
import com.example.core.protocol.serializeProtocolAutomationError
import com.example.core.tools.SovereignToolRegistry
import com.example.data.local.BritishWitLevel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase1Phase4CloseoutTest {

    @After
    fun tearDown() {
        runBlocking {
            ProactiveAlertBus.resetForTests()
            val app = ApplicationProvider.getApplicationContext<Context>() as? AthensApplication
            if (app != null) {
                withTimeout(5_000) { app.shutdownForTests() }
            }
        }
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun protocolAutomationError_withQuotesBackslashesAndNewlinesProducesValidJson() {
        val originalMessage = """Automation failed for "ATHENS": C:\\cache
second line"""
        val result = Json.parseToJsonElement(
            serializeProtocolAutomationError(IllegalStateException(originalMessage))
        ).jsonObject

        assertEquals(false, result["success"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(originalMessage, result["error"]?.jsonPrimitive?.content)
    }

    @Test
    fun `local persona is concise Thai and enforces ATHENS address protocol`() {
        val prompt = AthensPersona.buildLocalSystemInstruction("memory snippet")
        assertTrue(prompt.contains("นายท่าน"))
        assertTrue(prompt.contains("\"ผม\""))
        assertTrue(prompt.contains("\"ครับ\""))
        assertTrue(prompt.contains("ห้ามใช้ \"ค่ะ\""))
        assertTrue(prompt.contains("memory snippet"))
        assertFalse(prompt.contains("unrestricted access"))
        assertTrue(prompt.length < AthensPersona.buildSystemInstruction(BritishWitLevel.REFINED).length)
        assertEquals(0.35, com.example.core.ai.LocalInferenceEngine.LOCAL_TEMPERATURE, 0.0)
        assertEquals(listOf("GPU", "CPU"), com.example.core.ai.LocalInferenceEngine.backendCandidates("AUTO"))
        assertEquals(listOf("GPU", "CPU"), com.example.core.ai.LocalInferenceEngine.backendCandidates("GPU"))
        assertEquals(listOf("CPU"), com.example.core.ai.LocalInferenceEngine.backendCandidates("CPU"))
    }

    @Test
    fun `local tool allowlist excludes network bridges and retains offline tools`() {
        val allowed = SovereignToolRegistry.OFFLINE_TOOL_NAMES
        assertTrue(allowed.containsAll(setOf(
            "get_device_telemetry", "get_current_datetime", "read_screen_ui", "open_app",
            "run_protocol", "dial_phone", "send_sms", "set_alarm", "create_calendar_event"
        )))
        assertFalse(allowed.contains("http_webhook_request"))
        assertFalse(allowed.contains("execute_ssh_command"))
        assertFalse(allowed.contains("play_youtube_music"))
        assertFalse(allowed.contains("publish_mqtt_message"))
    }

    @Test
    fun `offline protocol gate rejects network actions`() {
        assertTrue(ProtocolEngine.OFFLINE_SAFE_ACTIONS.contains(ProtocolActionType.TELEMETRY))
        assertTrue(ProtocolEngine.OFFLINE_SAFE_ACTIONS.contains(ProtocolActionType.CROSS_APP_AUTOMATION))
        assertFalse(ProtocolEngine.OFFLINE_SAFE_ACTIONS.contains(ProtocolActionType.HTTP_WEBHOOK))
        assertFalse(ProtocolEngine.OFFLINE_SAFE_ACTIONS.contains(ProtocolActionType.SSH_COMMAND))
        assertFalse(ProtocolEngine.OFFLINE_SAFE_ACTIONS.contains(ProtocolActionType.MQTT_PUBLISH))
    }

    @Test
    fun `dial phone builds ACTION_DIAL intent with tel URI`() {
        val intent = SystemIntentFactory.dialPhone("+66812345678")
        assertEquals(Intent.ACTION_DIAL, intent.action)
        assertEquals("tel", intent.data?.scheme)
        assertEquals("+66812345678", intent.data?.schemeSpecificPart)
    }

    @Test
    fun `send sms builds SENDTO smsto intent with prefilled body`() {
        val intent = SystemIntentFactory.sendSms("+66812345678", "Hello")
        assertEquals(Intent.ACTION_SENDTO, intent.action)
        assertEquals("smsto", intent.data?.scheme)
        assertEquals("+66812345678", intent.data?.schemeSpecificPart)
        assertEquals("Hello", intent.getStringExtra("sms_body"))
    }

    @Test
    fun `navigation intent encodes destination`() {
        val intent = SystemIntentFactory.openNavigation("Central World Bangkok")
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("google.navigation", intent.data?.scheme)
        assertEquals("google.navigation:q=Central%20World%20Bangkok", intent.dataString)
    }

    @Test
    fun `set alarm intent carries hour minute and label`() {
        val intent = SystemIntentFactory.setAlarm(6, 45, "Morning")
        assertEquals(AlarmClock.ACTION_SET_ALARM, intent.action)
        assertEquals(6, intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1))
        assertEquals(45, intent.getIntExtra(AlarmClock.EXTRA_MINUTES, -1))
        assertEquals("Morning", intent.getStringExtra(AlarmClock.EXTRA_MESSAGE))
        assertFalse(intent.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, true))
    }

    @Test
    fun `calendar intent carries title and time range`() {
        val intent = SystemIntentFactory.createCalendarEvent("Planning", 1_800_000_000_000L, 1_800_003_600_000L)
        assertEquals(Intent.ACTION_INSERT, intent.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, intent.data)
        assertEquals("Planning", intent.getStringExtra(CalendarContract.Events.TITLE))
        assertEquals(1_800_000_000_000L, intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0L))
        assertEquals(1_800_003_600_000L, intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, 0L))
    }

    @Test
    fun `OS intent builders reject invalid values before launching`() {
        assertTrue(runCatching { SystemIntentFactory.dialPhone(" ") }.isFailure)
        assertTrue(runCatching { SystemIntentFactory.openNavigation("") }.isFailure)
        assertTrue(runCatching { SystemIntentFactory.setAlarm(24, 0, "bad") }.isFailure)
        assertTrue(runCatching { SystemIntentFactory.setAlarm(12, 60, "bad") }.isFailure)
        assertTrue(runCatching { SystemIntentFactory.createCalendarEvent("", 1L, 2L) }.isFailure)
        assertTrue(runCatching { SystemIntentFactory.createCalendarEvent("x", 2L, 1L) }.isFailure)
    }

    @Test
    fun `MQTT remaining length uses MQTT variable byte integer encoding`() {
        assertArrayEquals(byteArrayOf(0x7F), MqttPacketCodec.encodeRemainingLength(127))
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x01), MqttPacketCodec.encodeRemainingLength(128))
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x7F), MqttPacketCodec.encodeRemainingLength(2_097_151))
    }

    @Test
    fun `MQTT CONNECT packet sets protocol level and optional credential flags`() {
        val packet = MqttPacketCodec.encodeConnect("athens-test", "user", "secret")
        assertEquals(0x10, packet[0].toInt() and 0xFF)
        assertEquals(4, packet[8].toInt() and 0xFF)
        assertEquals(0xC2, packet[9].toInt() and 0xFF)
    }

    @Test
    fun `MQTT PUBLISH packet encodes qos zero and qos one headers`() {
        val qos0 = MqttPacketCodec.encodePublish("athens/test", "hello", 0)
        val qos1 = MqttPacketCodec.encodePublish("athens/test", "hello", 1)
        assertEquals(0x30, qos0[0].toInt() and 0xFF)
        assertEquals(0x32, qos1[0].toInt() and 0xFF)
        assertTrue(qos1.size == qos0.size + 2)
    }

    @Test
    fun `MQTT CONNACK parser accepts success and reports broker rejection`() {
        assertEquals(0, MqttPacketCodec.readConnack(ByteArrayInputStream(byteArrayOf(0x20, 0x02, 0x00, 0x00))))
        assertEquals(5, MqttPacketCodec.readConnack(ByteArrayInputStream(byteArrayOf(0x20, 0x02, 0x00, 0x05))))
        assertTrue(runCatching { MqttPacketCodec.readConnack(ByteArrayInputStream(byteArrayOf(0x20, 0x02, 0x00))) }.isFailure)
    }

    @Test
    fun `MQTT packet codec rejects invalid QoS topic and credentials`() {
        assertTrue(runCatching { MqttPacketCodec.encodePublish("", "x", 0) }.isFailure)
        assertTrue(runCatching { MqttPacketCodec.encodePublish("topic", "x", 2) }.isFailure)
        assertTrue(runCatching { MqttPacketCodec.encodeConnect("id", null, "password") }.isFailure)
        assertTrue(runCatching { MqttPacketCodec.encodeRemainingLength(268_435_456) }.isFailure)
        assertTrue(runCatching { MqttPacketCodec.validateUtf8Field("bad\u0000topic", "topic") }.isFailure)
    }

    @Test
    fun `MQTT bridge rejects invalid request without opening a network socket`() {
        val bridge = MqttIoTBridge(object : com.example.data.local.AuditLogDao {
            override fun observeAuditLogs(): kotlinx.coroutines.flow.Flow<List<com.example.data.local.AuditLogEntity>> =
                kotlinx.coroutines.flow.flowOf(emptyList())
            override fun observeByCategory(category: String): kotlinx.coroutines.flow.Flow<List<com.example.data.local.AuditLogEntity>> =
                kotlinx.coroutines.flow.flowOf(emptyList())
            override suspend fun getLatestLogs(limit: Int): List<com.example.data.local.AuditLogEntity> = emptyList()
            override suspend fun searchLogs(query: String, limit: Int): List<com.example.data.local.AuditLogEntity> = emptyList()
            override suspend fun insertLog(log: com.example.data.local.AuditLogEntity): Long = 1L
            override suspend fun clearLogs() = Unit
        })
        val invalid = com.example.core.bridge.MqttPublishRequest(
            host = "localhost", port = 1883, topic = "", payload = "no network",
            timeoutMs = 1_000
        )
        assertTrue(runCatching { bridge.validate(invalid) }.isFailure)
    }
}
