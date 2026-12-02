package com.example.core.plugins

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Locale

data class SchemaValidationResult(
    val isValid: Boolean,
    val reason: String = ""
)

object PluginSchemaSanitizer {

    private val VALID_GEMINI_TYPES = setOf(
        "STRING",
        "NUMBER",
        "INTEGER",
        "BOOLEAN",
        "ARRAY",
        "OBJECT"
    )

    internal val FORBIDDEN_SCHEMA_KEYS = setOf(
        "\$ref",
        "\$schema",
        "\$id",
        "\$defs",
        "definitions",
        "additionalProperties",
        "default",
        "example",
        "examples",
        "oneOf",
        "anyOf",
        "allOf",
        "nullable",
        "discriminator",
        "xml",
        "readOnly",
        "writeOnly",
        "deprecated",
        "title",
        "externalDocs",
        "patternProperties",
        "minLength",
        "maxLength",
        "minimum",
        "maximum",
        "exclusiveMinimum",
        "exclusiveMaximum",
        "minItems",
        "maxItems",
        "uniqueItems",
        "pattern",
        "multipleOf",
        "const",
        "not",
        "if",
        "then",
        "else",
        "dependentRequired",
        "dependentSchemas",
        "unevaluatedProperties"
    )

    private val GEMINI_FUNCTION_NAME_REGEX = Regex("^[a-zA-Z_][a-zA-Z0-9_.-]{0,63}$")

    fun normalizeGeminiType(raw: String?): String = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "integer", "int", "int32", "int64" -> "INTEGER"
        "number", "float", "double" -> "NUMBER"
        "boolean", "bool" -> "BOOLEAN"
        "array" -> "ARRAY"
        "object" -> "OBJECT"
        else -> "STRING"
    }

    /**
     * Recursively sanitizes an OpenAPI/MCP JSON Schema node into a strict subset accepted by
     * Gemini `FunctionDeclaration.parameters`:
     * - Strips unsupported keywords ($ref, additionalProperties, default, example, oneOf, anyOf, allOf, nullable, etc.)
     * - Ensures every ARRAY node always contains a valid `items` schema (defaults to `{"type": "STRING"}`)
     * - Downgrades empty OBJECT nodes (without properties) to `"STRING"` (for nested nodes)
     * - Filters `required` to keys that actually exist in `properties`
     */
    fun sanitizeGeminiToolSchema(
        schema: JsonObject,
        isTopLevelParameters: Boolean = false
    ): JsonObject {
        val rawTypeStr = extractTypeString(schema["type"])
        val hasNonEmptyProps = (schema["properties"] as? JsonObject)?.isNotEmpty() == true
        val hasItems = schema["items"] != null && schema["items"] !is JsonNull

        val inferredType = when {
            !rawTypeStr.isNullOrBlank() -> normalizeGeminiType(rawTypeStr)
            hasNonEmptyProps -> "OBJECT"
            hasItems -> "ARRAY"
            else -> "STRING"
        }

        val description = runCatching {
            schema["description"]?.jsonPrimitive?.contentOrNull?.trim()
        }.getOrNull().orEmpty()

        return when (inferredType) {
            "ARRAY" -> {
                val rawItemsObj = schema["items"] as? JsonObject
                val sanitizedItems = if (rawItemsObj == null || rawItemsObj.isEmpty()) {
                    buildJsonObject { put("type", "STRING") }
                } else {
                    sanitizeGeminiToolSchema(rawItemsObj, isTopLevelParameters = false)
                }
                buildJsonObject {
                    put("type", "ARRAY")
                    if (description.isNotBlank()) {
                        put("description", description.take(280))
                    }
                    put("items", sanitizedItems)
                }
            }

            "OBJECT" -> {
                val rawProps = schema["properties"] as? JsonObject
                val sanitizedProps = linkedMapOf<String, JsonElement>()
                rawProps?.entries?.forEach { (propName, propVal) ->
                    val cleanKey = propName.trim()
                    if (cleanKey.isBlank()) return@forEach
                    val sanitizedChild = if (propVal is JsonObject) {
                        sanitizeGeminiToolSchema(propVal, isTopLevelParameters = false)
                    } else {
                        buildJsonObject { put("type", "STRING") }
                    }
                    sanitizedProps[cleanKey] = sanitizedChild
                }

                if (sanitizedProps.isEmpty()) {
                    if (isTopLevelParameters) {
                        buildJsonObject {
                            put("type", "OBJECT")
                            put("properties", JsonObject(emptyMap()))
                        }
                    } else {
                        buildJsonObject {
                            put("type", "STRING")
                            if (description.isNotBlank()) {
                                put("description", description.take(280))
                            }
                        }
                    }
                } else {
                    val rawReq = schema["required"] as? JsonArray
                    val validRequired = rawReq
                        ?.mapNotNull { el -> runCatching { el.jsonPrimitive.contentOrNull?.trim() }.getOrNull() }
                        ?.filter { it.isNotBlank() && sanitizedProps.containsKey(it) }
                        ?.distinct()
                        .orEmpty()

                    buildJsonObject {
                        put("type", "OBJECT")
                        if (description.isNotBlank()) {
                            put("description", description.take(280))
                        }
                        put("properties", JsonObject(sanitizedProps))
                        if (validRequired.isNotEmpty()) {
                            put("required", JsonArray(validRequired.map { JsonPrimitive(it) }))
                        }
                    }
                }
            }

            else -> {
                val enumValues = if (inferredType == "STRING") {
                    (schema["enum"] as? JsonArray)
                        ?.mapNotNull { el ->
                            runCatching { el.jsonPrimitive.contentOrNull }.getOrNull()?.takeIf { it.isNotBlank() }
                        }
                        ?.distinct()
                        .orEmpty()
                } else {
                    emptyList()
                }

                buildJsonObject {
                    put("type", inferredType)
                    if (description.isNotBlank()) {
                        put("description", description.take(280))
                    }
                    if (enumValues.isNotEmpty()) {
                        put("enum", JsonArray(enumValues.map { JsonPrimitive(it) }))
                    }
                }
            }
        }
    }

    /**
     * Sanitizes a full Gemini `FunctionDeclaration` object (`name`, `description`, optional `parameters`).
     * If `parameters.properties` is empty, `parameters` is omitted cleanly (Gemini API accepts no `parameters`
     * for zero-argument functions, whereas empty `OBJECT.properties` triggers HTTP 400).
     */
    fun sanitizeFunctionDeclaration(declaration: JsonObject): JsonObject {
        val rawName = runCatching { declaration["name"]?.jsonPrimitive?.contentOrNull?.trim() }.getOrNull().orEmpty()
        val safeName = if (GEMINI_FUNCTION_NAME_REGEX.matches(rawName)) {
            rawName
        } else {
            PluginJsonCodec.sanitizeIdentifier(rawName.ifBlank { "plugin_tool" }, maxLen = 64)
        }
        val rawDesc = runCatching { declaration["description"]?.jsonPrimitive?.contentOrNull?.trim() }
            .getOrNull()
            .orEmpty()
            .ifBlank { "Dynamic tool $safeName" }

        val rawParams = declaration["parameters"] as? JsonObject
        val sanitizedParams = rawParams?.let { sanitizeGeminiToolSchema(it, isTopLevelParameters = true) }
        val hasProps = (sanitizedParams?.get("properties") as? JsonObject)?.isNotEmpty() == true

        return buildJsonObject {
            put("name", safeName)
            put("description", rawDesc.take(280))
            if (sanitizedParams != null && hasProps) {
                put("parameters", sanitizedParams)
            }
        }
    }

    /**
     * Validates a Gemini `FunctionDeclaration` before registering into `SovereignToolRegistry`
     * so a single broken plugin schema cannot poison Gemini API requests for the entire app.
     */
    fun validateToolSchema(declaration: JsonObject): SchemaValidationResult {
        val name = runCatching { declaration["name"]?.jsonPrimitive?.contentOrNull?.trim() }.getOrNull().orEmpty()
        if (name.isBlank() || !GEMINI_FUNCTION_NAME_REGEX.matches(name)) {
            return SchemaValidationResult(false, "Invalid Gemini function name: '$name'")
        }
        val desc = runCatching { declaration["description"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        if (desc == null) {
            return SchemaValidationResult(false, "Function '$name' missing description")
        }

        val paramsEl = declaration["parameters"] ?: return SchemaValidationResult(true)
        val paramsObj = paramsEl as? JsonObject
            ?: return SchemaValidationResult(false, "Function '$name' parameters is not a JsonObject")

        val topType = runCatching { paramsObj["type"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        if (topType != "OBJECT") {
            return SchemaValidationResult(false, "Function '$name' top-level parameters.type must be OBJECT (found '$topType')")
        }
        val topProps = paramsObj["properties"] as? JsonObject
        if (topProps == null || topProps.isEmpty()) {
            return SchemaValidationResult(false, "Function '$name' top-level parameters.properties must not be empty")
        }
        return validateSchemaNode(paramsObj, "$name.parameters")
    }

    private fun validateSchemaNode(node: JsonObject, path: String): SchemaValidationResult {
        for (key in node.keys) {
            if (key in FORBIDDEN_SCHEMA_KEYS) {
                return SchemaValidationResult(false, "$path contains forbidden Gemini schema keyword '$key'")
            }
        }
        val type = runCatching { node["type"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        if (type == null || type !in VALID_GEMINI_TYPES) {
            return SchemaValidationResult(false, "$path has invalid or missing Gemini type '$type'")
        }
        when (type) {
            "ARRAY" -> {
                val itemsObj = node["items"] as? JsonObject
                if (itemsObj == null || itemsObj.isEmpty()) {
                    return SchemaValidationResult(false, "$path has type=ARRAY but missing/empty items")
                }
                val itemCheck = validateSchemaNode(itemsObj, "$path.items")
                if (!itemCheck.isValid) return itemCheck
            }
            "OBJECT" -> {
                val props = node["properties"] as? JsonObject
                if (props == null || props.isEmpty()) {
                    return SchemaValidationResult(false, "$path has type=OBJECT without non-empty properties")
                }
                for ((propName, propEl) in props.entries) {
                    val propObj = propEl as? JsonObject
                        ?: return SchemaValidationResult(false, "$path.properties.$propName is not a JsonObject")
                    val childCheck = validateSchemaNode(propObj, "$path.properties.$propName")
                    if (!childCheck.isValid) return childCheck
                }
                val reqEl = node["required"]
                if (reqEl != null) {
                    val reqArr = reqEl as? JsonArray
                        ?: return SchemaValidationResult(false, "$path.required is not a JsonArray")
                    for (item in reqArr) {
                        val reqName = runCatching { item.jsonPrimitive.contentOrNull }.getOrNull().orEmpty()
                        if (!props.containsKey(reqName)) {
                            return SchemaValidationResult(false, "$path.required references unknown property '$reqName'")
                        }
                    }
                }
            }
        }
        return SchemaValidationResult(true)
    }

    private fun extractTypeString(typeEl: JsonElement?): String? {
        if (typeEl == null || typeEl is JsonNull) return null
        if (typeEl is JsonPrimitive) return typeEl.contentOrNull
        if (typeEl is JsonArray) {
            return typeEl.firstNotNullOfOrNull { el ->
                runCatching { el.jsonPrimitive.contentOrNull?.trim() }.getOrNull()
                    ?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            }
        }
        return null
    }
}
