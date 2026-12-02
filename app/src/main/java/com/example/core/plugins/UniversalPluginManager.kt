package com.example.core.plugins

import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.PluginDao
import com.example.data.local.PluginEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.ConcurrentHashMap

class UniversalPluginManager(
    private val pluginDao: PluginDao? = null,
    private val auditLogDao: AuditLogDao? = null,
    private val mcpClient: McpPluginClient = McpPluginClient(),
    private val openApiImporter: OpenApiPluginImporter = OpenApiPluginImporter(),
    private val termuxHarvester: TermuxPluginHarvester = TermuxPluginHarvester()
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val _state = MutableStateFlow(UniversalPluginState())
    val state: StateFlow<UniversalPluginState> = _state.asStateFlow()

    private val activePluginMap = ConcurrentHashMap<String, PluginEntity>()
    private val activeToolLookup = ConcurrentHashMap<String, Pair<PluginEntity, DynamicToolSpec>>()

    suspend fun refreshFromDb(): List<PluginEntity> {
        val plugins = runCatching { pluginDao?.getAllPlugins() }.getOrNull()
            ?: activePluginMap.values.sortedByDescending { it.installedAt }
        rebuildHotRegistry(plugins)
        return plugins
    }

    suspend fun installPlugin(
        sourceTypeRaw: String,
        endpointOrSpec: String,
        customName: String = "",
        authHeaderJson: String = "",
        offlineOnly: Boolean = false
    ): PluginInstallResult {
        val start = System.currentTimeMillis()
        val sourceType = PluginSourceType.fromString(sourceTypeRaw)
        val cleanEndpoint = endpointOrSpec.trim()
        if (cleanEndpoint.isBlank()) {
            return PluginInstallResult(
                success = false,
                errorMessage = "กรุณาระบุ URL หรือคำสั่ง/Repo ของ Plugin ก่อนครับนายท่าน",
                durationMs = 1L
            )
        }

        _state.value = _state.value.copy(isBusy = true, activeOperation = "Installing ${sourceType.name} plugin...")
        return try {
            val pluginId = buildPluginId(sourceType, customName.ifBlank { cleanEndpoint })
            val result: PluginInstallResult = when (sourceType) {
                PluginSourceType.MCP -> {
                    if (offlineOnly) {
                        PluginInstallResult(false, errorMessage = "MCP server discovery requires network (blocked in LOCAL_ONLY)")
                    } else {
                        mcpClient.discoverTools(pluginId, cleanEndpoint, authHeaderJson).fold(
                            onSuccess = { rawSpecs ->
                                val (specs, rejectedReasons) = filterValidToolSpecs(rawSpecs)
                                if (rawSpecs.isNotEmpty() && specs.isEmpty()) {
                                    PluginInstallResult(
                                        success = false,
                                        errorMessage = "MCP tools failed Gemini schema validation: ${rejectedReasons.firstOrNull().orEmpty()}",
                                        durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                                    )
                                } else {
                                    val name = customName.trim().ifBlank { "MCP: ${cleanEndpoint.substringAfter("://").take(28)}" }
                                    val entity = PluginEntity(
                                        id = pluginId,
                                        name = name,
                                        description = "MCP Server (${specs.size} tools)",
                                        sourceType = sourceType.name,
                                        endpointOrPath = cleanEndpoint,
                                        authHeaderOrEnvJson = authHeaderJson,
                                        toolManifestJson = PluginJsonCodec.encodeSpecs(specs),
                                        isEnabled = true
                                    )
                                    persistAndReload(entity)
                                    val skipSuffix = if (rejectedReasons.isNotEmpty()) " (ข้าม ${rejectedReasons.size} tool ที่ schema ไม่สมบูรณ์)" else ""
                                    PluginInstallResult(
                                        success = true,
                                        plugin = entity,
                                        discoveredTools = specs,
                                        message = "เชื่อมต่อ MCP '$name' สำเร็จ พบ ${specs.size} เครื่องมือและพร้อมใช้งานทันทีครับ$skipSuffix",
                                        durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                                    )
                                }
                            },
                            onFailure = { err ->
                                PluginInstallResult(
                                    success = false,
                                    errorMessage = err.localizedMessage ?: "MCP connection failed",
                                    durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                                )
                            }
                        )
                    }
                }
                PluginSourceType.OPENAPI -> {
                    if (offlineOnly && cleanEndpoint.startsWith("http")) {
                        PluginInstallResult(false, errorMessage = "OpenAPI URL fetch unavailable in LOCAL_ONLY mode")
                    } else {
                        openApiImporter.importFromUrlOrJson(pluginId, cleanEndpoint, authHeaderJson).fold(
                            onSuccess = { parsed ->
                                val (validTools, rejectedReasons) = filterValidToolSpecs(parsed.tools)
                                if (parsed.tools.isNotEmpty() && validTools.isEmpty()) {
                                    PluginInstallResult(
                                        success = false,
                                        errorMessage = "OpenAPI endpoints failed Gemini schema validation: ${rejectedReasons.firstOrNull().orEmpty()}",
                                        durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                                    )
                                } else {
                                    val name = customName.trim().ifBlank { parsed.title }
                                    val entity = PluginEntity(
                                        id = pluginId,
                                        name = name,
                                        description = parsed.description.ifBlank { "OpenAPI (${validTools.size} endpoints)" },
                                        sourceType = sourceType.name,
                                        endpointOrPath = parsed.baseUrl.ifBlank { cleanEndpoint.take(160) },
                                        authHeaderOrEnvJson = authHeaderJson,
                                        toolManifestJson = PluginJsonCodec.encodeSpecs(validTools),
                                        isEnabled = true
                                    )
                                    persistAndReload(entity)
                                    val skipSuffix = if (rejectedReasons.isNotEmpty()) " (ข้าม ${rejectedReasons.size} endpoint ที่ schema ไม่สมบูรณ์)" else ""
                                    PluginInstallResult(
                                        success = true,
                                        plugin = entity,
                                        discoveredTools = validTools,
                                        message = "นำเข้า OpenAPI '$name' สำเร็จ พบ ${validTools.size} endpoint และ Hot-Load เข้า ATHENS แล้วครับ$skipSuffix",
                                        durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                                    )
                                }
                            },
                            onFailure = { err ->
                                PluginInstallResult(
                                    success = false,
                                    errorMessage = err.localizedMessage ?: "OpenAPI import failed",
                                    durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                                )
                            }
                        )
                    }
                }
                PluginSourceType.TERMUX_CLI -> {
                    termuxHarvester.harvestAndInstall(
                        pluginId = pluginId,
                        sourceSpec = cleanEndpoint,
                        pluginName = customName,
                        offlineOnly = offlineOnly
                    ).fold(
                        onSuccess = { harvested ->
                            val entity = PluginEntity(
                                id = pluginId,
                                name = harvested.name,
                                description = harvested.description,
                                sourceType = sourceType.name,
                                endpointOrPath = harvested.workspaceDir,
                                authHeaderOrEnvJson = authHeaderJson,
                                toolManifestJson = PluginJsonCodec.encodeSpecs(harvested.tools),
                                isEnabled = true
                            )
                            persistAndReload(entity)
                            PluginInstallResult(
                                success = true,
                                plugin = entity,
                                discoveredTools = harvested.tools,
                                message = "ติดตั้ง Termux CLI '${harvested.name}' สำเร็จ พร้อมใช้งานทันทีครับ",
                                durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                            )
                        },
                        onFailure = { err ->
                            PluginInstallResult(
                                success = false,
                                errorMessage = err.localizedMessage ?: "Termux CLI install failed",
                                durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                            )
                        }
                    )
                }
            }

            auditLogDao?.insertLog(
                AuditLogEntity(
                    category = "PLUGIN",
                    actionName = "install_${sourceType.name}",
                    inputPayload = "${customName.ifBlank { sourceType.name }}: ${cleanEndpoint.take(160)}",
                    outputPayload = if (result.success) result.message else result.errorMessage,
                    success = result.success,
                    durationMs = result.durationMs
                )
            )
            _state.value = _state.value.copy(
                isBusy = false,
                activeOperation = "",
                lastInstallResult = result
            )
            result
        } finally {
            if (_state.value.isBusy) {
                _state.value = _state.value.copy(isBusy = false, activeOperation = "")
            }
        }
    }

    suspend fun togglePlugin(pluginId: String, enabled: Boolean): Boolean {
        val current = activePluginMap[pluginId] ?: pluginDao?.getPluginById(pluginId) ?: return false
        val updated = current.copy(isEnabled = enabled)
        pluginDao?.setEnabled(pluginId, enabled)
        activePluginMap[pluginId] = updated
        rebuildHotRegistry(activePluginMap.values.sortedByDescending { it.installedAt })
        auditLogDao?.insertLog(
            AuditLogEntity(
                category = "PLUGIN",
                actionName = if (enabled) "enable_plugin" else "disable_plugin",
                inputPayload = pluginId,
                outputPayload = "name=${updated.name}, enabled=$enabled",
                success = true,
                durationMs = 1L
            )
        )
        return true
    }

    suspend fun removePlugin(pluginId: String): Boolean {
        val existing = activePluginMap.remove(pluginId) ?: pluginDao?.getPluginById(pluginId)
        pluginDao?.deletePlugin(pluginId)
        rebuildHotRegistry(activePluginMap.values.sortedByDescending { it.installedAt })
        auditLogDao?.insertLog(
            AuditLogEntity(
                category = "PLUGIN",
                actionName = "remove_plugin",
                inputPayload = pluginId,
                outputPayload = existing?.name ?: pluginId,
                success = existing != null,
                durationMs = 1L
            )
        )
        return existing != null
    }

    fun hasDynamicTool(toolName: String): Boolean = activeToolLookup.containsKey(toolName.trim())

    fun isOfflineCompatibleDynamicTool(toolName: String): Boolean {
        val pair = activeToolLookup[toolName.trim()] ?: return false
        return PluginSourceType.fromString(pair.first.sourceType) == PluginSourceType.TERMUX_CLI
    }

    fun listInstalledPluginsSnapshot(): List<PluginEntity> =
        activePluginMap.values.sortedByDescending { it.installedAt }

    fun validateToolSchema(declaration: JsonObject): SchemaValidationResult =
        PluginSchemaSanitizer.validateToolSchema(declaration)

    internal fun buildFunctionDeclaration(spec: DynamicToolSpec): JsonObject {
        val rawDecl = buildJsonObject {
            put("name", spec.toolName)
            put("description", spec.description.take(280))
            if (spec.parameters.isNotEmpty()) {
                putJsonObject("parameters") {
                    put("type", "OBJECT")
                    putJsonObject("properties") {
                        spec.parameters.forEach { param ->
                            val rawParamSchema = if (param.schemaJson.isNotBlank()) {
                                runCatching { json.parseToJsonElement(param.schemaJson).jsonObject }.getOrNull()
                            } else {
                                null
                            } ?: buildJsonObject {
                                put("type", param.type)
                                put("description", param.description.ifBlank { param.name })
                            }
                            put(param.name, PluginSchemaSanitizer.sanitizeGeminiToolSchema(rawParamSchema))
                        }
                    }
                    putJsonArray("required") {
                        spec.parameters.filter { it.required }.forEach { add(JsonPrimitive(it.name)) }
                    }
                }
            }
        }
        return PluginSchemaSanitizer.sanitizeFunctionDeclaration(rawDecl)
    }

    fun dynamicGeminiFunctionDeclarations(): List<JsonObject> {
        return activeToolLookup.values.mapNotNull { (_, spec) ->
            val decl = buildFunctionDeclaration(spec)
            if (PluginSchemaSanitizer.validateToolSchema(decl).isValid) decl else null
        }
    }

    suspend fun executeTool(
        toolOrPluginId: String,
        arguments: JsonObject,
        actionNameOverride: String = "",
        offlineOnly: Boolean = false
    ): PluginExecutionResult {
        val key = toolOrPluginId.trim()
        val resolved = activeToolLookup[key] ?: findToolForPlugin(key, actionNameOverride)
        if (resolved == null) {
            return PluginExecutionResult(
                success = false,
                pluginId = key,
                toolName = actionNameOverride.ifBlank { key },
                errorMessage = "ไม่พบ Plugin หรือ Dynamic tool ชื่อ '$key' (หรือถูกปิดใช้งานอยู่)"
            )
        }

        val (plugin, spec) = resolved
        if (!plugin.isEnabled) {
            return PluginExecutionResult(
                success = false,
                pluginId = plugin.id,
                toolName = spec.toolName,
                errorMessage = "Plugin '${plugin.name}' ถูกปิดใช้งานอยู่"
            )
        }

        val sourceType = PluginSourceType.fromString(plugin.sourceType)
        if (offlineOnly && sourceType != PluginSourceType.TERMUX_CLI) {
            return PluginExecutionResult(
                success = false,
                pluginId = plugin.id,
                toolName = spec.toolName,
                errorMessage = "Plugin '${plugin.name}' (${plugin.sourceType}) ต้องใช้อินเทอร์เน็ต"
            )
        }

        val result = when (sourceType) {
            PluginSourceType.MCP -> mcpClient.callTool(
                pluginId = plugin.id,
                endpointUrl = plugin.endpointOrPath,
                spec = spec,
                arguments = arguments,
                authHeaderJson = plugin.authHeaderOrEnvJson
            )
            PluginSourceType.OPENAPI -> openApiImporter.executeEndpoint(
                pluginId = plugin.id,
                spec = spec,
                arguments = arguments,
                authHeaderJson = plugin.authHeaderOrEnvJson
            )
            PluginSourceType.TERMUX_CLI -> termuxHarvester.executeCliTool(
                pluginId = plugin.id,
                spec = spec,
                arguments = arguments,
                offlineOnly = offlineOnly
            )
        }

        val now = System.currentTimeMillis()
        runCatching { pluginDao?.markInvoked(plugin.id, now) }
        activePluginMap[plugin.id] = plugin.copy(lastInvokedAt = now)
        auditLogDao?.insertLog(
            AuditLogEntity(
                category = "PLUGIN",
                actionName = "exec:${spec.toolName}",
                inputPayload = arguments.toString().take(400),
                outputPayload = if (result.success) result.output.take(800) else result.errorMessage.take(400),
                success = result.success,
                durationMs = result.durationMs
            )
        )
        _state.value = _state.value.copy(
            installedPlugins = activePluginMap.values.sortedByDescending { it.installedAt },
            lastExecutionResult = result
        )
        return result
    }

    private fun findToolForPlugin(pluginId: String, actionName: String): Pair<PluginEntity, DynamicToolSpec>? {
        val plugin = activePluginMap[pluginId] ?: return null
        val specs = PluginJsonCodec.decodeSpecs(plugin.toolManifestJson)
        val spec = if (actionName.isNotBlank()) {
            specs.firstOrNull {
                it.toolName.equals(actionName, ignoreCase = true) ||
                    it.pathOrTarget.equals(actionName, ignoreCase = true)
            }
        } else {
            specs.firstOrNull()
        } ?: return null
        return plugin to spec
    }

    private suspend fun persistAndReload(plugin: PluginEntity) {
        pluginDao?.upsertPlugin(plugin)
        activePluginMap[plugin.id] = plugin
        val merged = runCatching { pluginDao?.getAllPlugins() }.getOrNull()
            ?: activePluginMap.values.sortedByDescending { it.installedAt }
        rebuildHotRegistry(merged)
    }

    private fun filterValidToolSpecs(specs: List<DynamicToolSpec>): Pair<List<DynamicToolSpec>, List<String>> {
        val valid = mutableListOf<DynamicToolSpec>()
        val rejected = mutableListOf<String>()
        specs.forEach { spec ->
            val decl = buildFunctionDeclaration(spec)
            val check = PluginSchemaSanitizer.validateToolSchema(decl)
            if (check.isValid) {
                valid += spec
            } else {
                rejected += "${spec.toolName}: ${check.reason}"
            }
        }
        return valid to rejected
    }

    private fun rebuildHotRegistry(plugins: List<PluginEntity>) {
        activePluginMap.clear()
        activeToolLookup.clear()
        plugins.forEach { plugin ->
            activePluginMap[plugin.id] = plugin
            if (plugin.isEnabled) {
                PluginJsonCodec.decodeSpecs(plugin.toolManifestJson).forEach { spec ->
                    val decl = buildFunctionDeclaration(spec)
                    if (PluginSchemaSanitizer.validateToolSchema(decl).isValid) {
                        activeToolLookup[spec.toolName] = plugin to spec
                    }
                }
            }
        }
        _state.value = _state.value.copy(installedPlugins = plugins)
    }

    private fun buildPluginId(sourceType: PluginSourceType, seed: String): String {
        val base = PluginJsonCodec.sanitizeIdentifier(seed.substringAfter("://"), 20)
        return "${sourceType.name.lowercase()}_$base"
    }
}
