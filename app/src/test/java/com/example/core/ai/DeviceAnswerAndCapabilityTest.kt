package com.example.core.ai

import com.example.core.telemetry.DeviceTelemetrySnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceAnswerAndCapabilityTest {
    private fun snapshot(): DeviceTelemetrySnapshot = DeviceTelemetrySnapshot(
        deviceModel = "OPPO Test",
        androidVersion = "17",
        cpuCores = 8,
        availableRamMb = 2048L,
        totalRamMb = 8192L,
        ramUsagePercent = 75,
        isLowMemory = false,
        freeStorageGb = 12.5,
        totalStorageGb = 128.0,
        batteryPercent = 80,
        isCharging = false,
        batteryTempCelsius = 42.5,
        networkStatus = "Wi-Fi",
        isOnline = true
    )

    @Test
    fun isDeviceStatusQuery_detectsDeviceQuestionsOnly() {
        assertTrue(isDeviceStatusQuery("เช็คแบตเหลือเท่าไหร่"))
        assertTrue(isDeviceStatusQuery("battery status"))
        assertTrue(isDeviceStatusQuery("เครื่องร้อนไหม"))
        assertFalse(isDeviceStatusQuery("ช่วยแต่งกลอน"))
    }

    @Test
    fun buildDeterministicDeviceAnswer_reportsRealValuesInThai() {
        val answer = buildDeterministicDeviceAnswer(snapshot())
        assertTrue(answer.contains("80%"))
        assertTrue(answer.contains("42.5"))
        assertTrue(answer.contains("OPPO Test"))
        assertTrue(answer.contains("ครับนายท่าน"))
    }

    @Test
    fun isCapabilityQuestion_detectsCapabilityQuestion() {
        assertTrue(isCapabilityQuestion("เธอทำอะไรได้บ้าง"))
        assertTrue(isCapabilityQuestion("what can you do"))
        assertFalse(isCapabilityQuestion("ช่วยแต่งกลอน"))
    }

    @Test
    fun buildCapabilityReport_listsSixCategoriesFromRegisteredToolsOnly() {
        val registered = setOf("get_device_telemetry", "search_web_live", "run_closed_loop_swarm")
        val report = buildCapabilityReport(registered)
        val bullets = report.lines().filter { it.startsWith("• ") }
        assertEquals(6, bullets.size)
        assertTrue(report.contains("search_web_live"))
        assertTrue(report.contains("get_device_telemetry"))
        assertTrue(report.contains("run_closed_loop_swarm"))
        assertFalse(report.contains("delegate_to_sub_agents"))
        assertTrue(report.contains("รวม 3 tools"))
    }
}
