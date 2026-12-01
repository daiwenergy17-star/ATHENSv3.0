package com.example.core.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalQwenPromptAndStopFilterTest {

    @Test
    fun stopSequenceSplitAcrossChunksIsDetectedAndNeverDisplayed() {
        val filter = LocalStopSequenceFilter(LocalInferenceEngine.LOCAL_STOP_SEQUENCES)
        assertEquals("คำตอบ", filter.append("คำตอบ<|im_").visibleText)
        val result = filter.append("end|>ข้อความที่ไม่ควรแสดง")
        assertTrue(result.shouldStop)
        assertEquals("", result.visibleText)
        assertEquals("", filter.finish())
    }

    @Test
    fun userPrefixStopsGenerationAndStripsMarker() {
        val filter = LocalStopSequenceFilter(LocalInferenceEngine.LOCAL_STOP_SEQUENCES)
        val result = filter.append("ตอบแล้ว User: ข้อความต่อ")
        assertTrue(result.shouldStop)
        assertEquals("ตอบแล้ว ", result.visibleText)
    }

    @Test
    fun newChatMlRoleStopsGenerationAndStripsRoleTag() {
        val filter = LocalStopSequenceFilter(LocalInferenceEngine.LOCAL_STOP_SEQUENCES)
        val result = filter.append("คำตอบสุดท้าย\n<|im_start|>user\nข้อความอื่น")
        assertTrue(result.shouldStop)
        assertEquals("คำตอบสุดท้าย", result.visibleText)
    }

    @Test
    fun partialStopPrefixIsBufferedUntilItCanBeResolved() {
        val filter = LocalStopSequenceFilter(LocalInferenceEngine.LOCAL_STOP_SEQUENCES)
        assertEquals("Hello ", filter.append("Hello <|im_").visibleText)
        assertEquals("<|im_", filter.finish())
    }

    @Test
    fun localSamplingUsesSessionSupportedQwenValues() {
        assertEquals(40, LocalInferenceEngine.LOCAL_TOP_K)
        assertEquals(0.8, LocalInferenceEngine.LOCAL_TOP_P, 0.0)
        assertEquals(0.35, LocalInferenceEngine.LOCAL_TEMPERATURE, 0.0)
    }

    @Test
    fun chatMlPromptIsBuiltInKotlinWithSystemHistoryAndLatestUserTurn() {
        val prompt = LocalInferenceEngine.buildChatMlPrompt(
            systemInstruction = "  ATHENS system rules  ",
            history = listOf(
                LocalChatTurn("user", "  ก่อนหน้า  "),
                LocalChatTurn("model", "  คำตอบก่อนหน้า  "),
                LocalChatTurn("tool", "must not be injected")
            ),
            userPrompt = "  คำถามล่าสุด  "
        )
        assertEquals(
            "<|im_start|>system\nATHENS system rules<|im_end|>\n" +
                "<|im_start|>user\nก่อนหน้า<|im_end|>\n" +
                "<|im_start|>assistant\nคำตอบก่อนหน้า<|im_end|>\n" +
                "<|im_start|>user\nคำถามล่าสุด<|im_end|>\n" +
                "<|im_start|>assistant\n",
            prompt
        )
        assertFalse(prompt.contains("must not be injected"))
        assertFalse(prompt.contains("{{"))
    }

    @Test
    fun localToolCallParserHandlesTaggedFencedStandaloneAndInvalidOutputs() {
        val tagged = LocalToolCallParser.parse(
            """<tool_call>{"name":"evaluate_math_or_unit","arguments":{"expression":"6*7"}}</tool_call>"""
        )
        assertEquals("evaluate_math_or_unit", tagged?.name)
        assertEquals("6*7", tagged?.arguments?.get("expression")?.toString()?.trim('"'))

        val fenced = LocalToolCallParser.parse(
            """
            ```json
            {"name":"get_device_telemetry","args":{}}
            ```
            """.trimIndent()
        )
        assertEquals("get_device_telemetry", fenced?.name)
        assertTrue(fenced?.arguments?.isEmpty() == true)

        val standalone = LocalToolCallParser.parse("""{"name":"get_current_datetime","arguments":{}}""")
        assertEquals("get_current_datetime", standalone?.name)

        assertEquals(null, LocalToolCallParser.parse(""))
        assertEquals(null, LocalToolCallParser.parse("สวัสดีครับนายท่าน"))
        assertEquals(null, LocalToolCallParser.parse("""{"arguments":{"x":1}}"""))
    }

    @Test
    fun chatMlPromptCapsLocalHistoryToTwoTurnsAnd250CharsPerTurn() {
        val longContent = "ก".repeat(400)
        val prompt = LocalInferenceEngine.buildChatMlPrompt(
            systemInstruction = "ATHENS local",
            history = listOf(
                LocalChatTurn("user", "ข้อความเก่าเกิน 1"),
                LocalChatTurn("assistant", "ข้อความเก่าเกิน 2"),
                LocalChatTurn("user", longContent),
                LocalChatTurn("assistant", "ตอบสั้นล่าสุด")
            ),
            userPrompt = "คำถามใหม่"
        )
        assertFalse(prompt.contains("ข้อความเก่าเกิน 1"))
        assertFalse(prompt.contains("ข้อความเก่าเกิน 2"))
        assertTrue(prompt.contains("ก".repeat(250)))
        assertFalse(prompt.contains("ก".repeat(251)))
        assertTrue(prompt.contains("ตอบสั้นล่าสุด"))
        assertEquals(2, "<\\|im_start\\|>user".toRegex().findAll(prompt).count())
        assertEquals(2, "<\\|im_start\\|>assistant".toRegex().findAll(prompt).count())
    }

    @Test
    fun thaiToneLoopBreakerCatchesRealDeviceLoopAndStackedDiacritics() {
        val singleChunkFilter = LocalStopSequenceFilter(LocalInferenceEngine.LOCAL_STOP_SEQUENCES)
        val singleResult = singleChunkFilter.append("สวัสดีครับ นั้น้น้น้น่น้น้")
        assertTrue(singleResult.shouldStop)
        assertTrue(singleResult.loopBroken)
        assertEquals("สวัสดีครับ ", singleResult.visibleText)
        assertEquals("", singleChunkFilter.finish())

        val splitFilter = LocalStopSequenceFilter(LocalInferenceEngine.LOCAL_STOP_SEQUENCES)
        assertEquals("OK ", splitFilter.append("OK นั").visibleText)
        val loopResult = splitFilter.append("้น้น้น้น่น้น้")
        assertTrue(loopResult.shouldStop)
        assertTrue(loopResult.loopBroken)
        assertFalse(loopResult.visibleText.contains("น้"))

        val stackedFilter = LocalStopSequenceFilter(LocalInferenceEngine.LOCAL_STOP_SEQUENCES)
        val stacked = stackedFilter.append("ผลลัพธ์ กิุ้ึี")
        assertTrue(stacked.shouldStop)
        assertTrue(stacked.loopBroken)
        assertEquals("ผลลัพธ์ ก", stacked.visibleText)

        val repeatFilter = LocalStopSequenceFilter(LocalInferenceEngine.LOCAL_STOP_SEQUENCES)
        val repeated = repeatFilter.append("ปกติ กกกกกก")
        assertTrue(repeated.shouldStop)
        assertTrue(repeated.loopBroken)
        assertEquals("ปกติ ", repeated.visibleText)
    }

    @Test
    fun filterPreservesUtf16SurrogatePairsAndThaiClustersAcrossChunks() {
        val filter = LocalStopSequenceFilter(emptyList())
        val emoji = "\uD83D\uDE80"
        val r1 = filter.append("Go ${emoji[0]}")
        assertEquals("Go ", r1.visibleText)
        val r2 = filter.append("${emoji[1]} น้ำ")
        assertEquals("$emoji น้ำ", r2.visibleText)

        val thaiFilter = LocalStopSequenceFilter(emptyList())
        val t1 = thaiFilter.append("กั")
        assertEquals("", t1.visibleText)
        val t2 = thaiFilter.append("น ")
        assertEquals("กัน ", t2.visibleText)
    }

    @Test
    fun offlineIntentFastPathDetectsMultiIntentAndSystemCommands() {
        val multi = OfflineIntentFastPath.detect("เช็กเวลา/สถานะเครื่อง")
        assertEquals(listOf("get_current_datetime", "get_device_telemetry"), multi.map { it.toolName })

        val protocol = OfflineIntentFastPath.detect("ATHENS, เริ่มโปรโตคอล Morning Briefing ครับ")
        assertEquals(listOf("run_protocol"), protocol.map { it.toolName })
        assertEquals("Morning Briefing", protocol.single().arguments["protocol_name"]?.toString()?.trim('"'))

        val openApp = OfflineIntentFastPath.detect("เปิดแอป YouTube ให้หน่อย")
        assertEquals(listOf("open_app"), openApp.map { it.toolName })
        assertEquals("YouTube", openApp.single().arguments["package_or_name"]?.toString()?.trim('"'))

        val alarm = OfflineIntentFastPath.detect("ตั้งปลุกเวลา 07:30 ประชุมเช้า")
        assertEquals(listOf("set_alarm"), alarm.map { it.toolName })
        assertEquals("7", alarm.single().arguments["hour"]?.toString())
        assertEquals("30", alarm.single().arguments["minute"]?.toString())

        val chat = OfflineIntentFastPath.detect("สวัสดี เอเธนส์ วันนี้สบายดีไหม")
        assertTrue(chat.isEmpty())
    }
}
