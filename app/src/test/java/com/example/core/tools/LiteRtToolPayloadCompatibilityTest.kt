package com.example.core.tools

import com.google.ai.edge.litertlm.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

class LiteRtToolPayloadCompatibilityTest {

    @Test
    fun sanitizePayloadConvertsLongValuesRecursively() {
        val input = mapOf(
            "ramBytes" to 8_589_934_592L,
            "timestamp" to 1_798_765_432_100L,
            "nested" to listOf(42L, mapOf("id" to 99L)),
            "enabled" to true
        )

        val sanitized = sanitizePayload(input) as Map<*, *>

        assertEquals("8589934592", sanitized["ramBytes"])
        assertEquals("1798765432100", sanitized["timestamp"])
        assertEquals(listOf("42", mapOf("id" to "99")), sanitized["nested"])
        assertEquals(true, sanitized["enabled"])
    }

    @Test
    fun liteRtOfflineToolsExposeOnlySupportedParameterTypes() {
        val toolSetClass = Class.forName(
            "com.example.core.tools.SovereignToolRegistry\$LiteRtOfflineToolSet"
        )
        val allowedTypes = setOf(
            String::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaObjectType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaObjectType,
            Float::class.javaPrimitiveType,
            Float::class.javaObjectType,
            Double::class.javaPrimitiveType,
            Double::class.javaObjectType
        )

        val unsupported = toolSetClass.declaredMethods
            .filter { Modifier.isPublic(it.modifiers) && it.getAnnotation(Tool::class.java) != null }
            .flatMap { method ->
                method.parameterTypes
                    .filter { parameterType ->
                        parameterType !in allowedTypes && !List::class.java.isAssignableFrom(parameterType)
                    }
                    .map { parameterType -> "${method.name}: ${parameterType.name}" }
            }

        assertTrue(
            "LiteRT-LM @Tool methods contain unsupported parameter types: $unsupported",
            unsupported.isEmpty()
        )
    }
}
