package com.example.core.ai

import com.example.core.tools.SovereignToolRegistry
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

object UniversalToolSchemaAdapter {
    fun toOpenAiTools(registry: SovereignToolRegistry): JsonArray =
        toOpenAiTools(registry.geminiToolDeclarations())

    fun toAnthropicTools(registry: SovereignToolRegistry): JsonArray =
        toAnthropicTools(registry.geminiToolDeclarations())

    fun toOpenAiTools(geminiDeclarations: JsonArray): JsonArray = buildJsonArray {
        extractDeclarations(geminiDeclarations).forEach { declaration ->
            val name = declaration["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (name.isBlank()) return@forEach
            add(buildJsonObject {
                put("type", "function")
                putJsonObject("function") {
                    put("name", name)
                    declaration["description"]?.let { put("description", it) }
                    put("parameters", normalizedParameters(declaration["parameters"]))
                }
            })
        }
    }

    fun toAnthropicTools(geminiDeclarations: JsonArray): JsonArray = buildJsonArray {
        extractDeclarations(geminiDeclarations).forEach { declaration ->
            val name = declaration["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (name.isBlank()) return@forEach
            add(buildJsonObject {
                put("name", name)
                declaration["description"]?.let { put("description", it) }
                put("input_schema", normalizedParameters(declaration["parameters"]))
            })
        }
    }

    private fun extractDeclarations(geminiDeclarations: JsonArray): List<JsonObject> =
        geminiDeclarations.flatMap { group ->
            group.jsonObject["functionDeclarations"]?.jsonArray
                ?.mapNotNull { it as? JsonObject }
                .orEmpty()
        }

    private fun normalizedParameters(parameters: JsonElement?): JsonObject {
        val source = parameters as? JsonObject ?: buildJsonObject {
            put("type", "OBJECT")
            putJsonObject("properties") {}
        }
        return normalizeSchema(source) as? JsonObject ?: buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {}
        }
    }

    private fun normalizeSchema(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> buildJsonObject {
            element.forEach { (key, value) ->
                if (key == "type" && value is JsonPrimitive && value.isString) {
                    put(key, value.content.lowercase())
                } else {
                    put(key, normalizeSchema(value))
                }
            }
        }
        is JsonArray -> JsonArray(element.map(::normalizeSchema))
        else -> element
    }
}
