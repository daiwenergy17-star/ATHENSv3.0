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
    fun partialStopPrefixIsBufferedUntilItCanBeResolved() {
        val filter = LocalStopSequenceFilter(LocalInferenceEngine.LOCAL_STOP_SEQUENCES)

        assertEquals("Hello ", filter.append("Hello <|im_").visibleText)
        assertEquals("<|im_", filter.finish())
    }

    @Test
    fun localSamplingUsesRequestedQwenValuesAndBoundedOutput() {
        assertEquals(40, LocalInferenceEngine.LOCAL_TOP_K)
        assertEquals(0.8, LocalInferenceEngine.LOCAL_TOP_P, 0.0)
        assertEquals(0.35, LocalInferenceEngine.LOCAL_TEMPERATURE, 0.0)
        assertEquals(384, LocalInferenceEngine.LOCAL_MAX_OUTPUT_TOKENS)
        assertEquals(1.15f, LocalInferenceEngine.LOCAL_REPETITION_PENALTY)
    }

    @Test
    fun chatTemplateContainsQwenRolesAndAssistantGenerationPrefix() {
        val template = LocalInferenceEngine.QWEN_CHATML_TEMPLATE

        assertTrue(template.contains("<|im_start|>system"))
        assertTrue(template.contains("<|im_start|>assistant"))
        assertTrue(template.contains("<|im_end|>"))
        assertFalse(template.contains("Message.user("))
    }
}
