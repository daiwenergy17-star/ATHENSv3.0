package com.example.core.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class SovereignToolRegistryJsonTest {
    @Test
    fun toolExceptionWithQuotesBackslashesAndNewlinesProducesValidJson() {
        val originalMessage = """Invalid "quoted" path: C:\ATHENS\cache
second line"""
        val thrown = runCatching {
            throw IllegalStateException(originalMessage)
        }.exceptionOrNull() ?: error("Expected simulated tool exception")

        val result = Json.parseToJsonElement(serializeToolExecutionError(thrown)).jsonObject

        assertEquals(originalMessage, result["error"]?.jsonPrimitive?.content)
    }
}
