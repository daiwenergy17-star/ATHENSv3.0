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
}
