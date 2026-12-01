package com.example.core.plugins

import com.example.core.omni.ShellExecutionMode
import com.example.core.omni.SystemShellBridge
import com.example.core.omni.SystemShellResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

data class HarvestedCliPlugin(
    val name: String,
    val description: String,
    val workspaceDir: String,
    val installTranscript: String,
    val tools: List<DynamicToolSpec>
)

typealias ShellCommandRunner = suspend (command: String, offlineOnly: Boolean, timeoutMs: Long) -> SystemShellResult

class TermuxPluginHarvester(
    private val systemShellBridge: SystemShellBridge? = null,
    private val customShellRunner: ShellCommandRunner? = null
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun harvestAndInstall(
        pluginId: String,
        sourceSpec: String,
        pluginName: String = "",
        offlineOnly: Boolean = false,
        timeoutMs: Long = DEFAULT_INSTALL_TIMEOUT_MS
    ): Result<HarvestedCliPlugin> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanSource = sourceSpec.trim()
            require(cleanSource.isNotEmpty()) { "Termux/GitHub plugin source cannot be empty" }

            val safeId = PluginJsonCodec.sanitizeIdentifier(pluginId, 24)
            val workspace = "\$HOME/.athens/plugins/$safeId"
            val shortId = PluginJsonCodec.sanitizeIdentifier(safeId, 14)

            val installCmd = buildInstallCommand(workspace, cleanSource)
            val installRes = executeShell(installCmd, offlineOnly, timeoutMs)
            if (!installRes.success) {
                throw IllegalStateException(
                    installRes.errorMessage.ifBlank { installRes.stderr.ifBlank { "Termux CLI install failed" } }
                )
            }

            val finalName = pluginName.trim().ifBlank {
                deriveNameFromSource(cleanSource)
            }
            val entrypoint = deriveDefaultEntrypoint(cleanSource)
            val toolSpec = DynamicToolSpec(
                toolName = "cli_${shortId}_run",
                pluginId = pluginId,
                description = "[Termux CLI: $finalName] Execute harvested CLI/script in $workspace",
                methodOrAction = "TERMUX_CLI",
                pathOrTarget = entrypoint,
                baseUrlOrWorkspace = workspace,
                parameters = listOf(
                    PluginParamSpec(
                        name = "args",
                        type = "string",
                        description = "Arguments or subcommand passed to the CLI plugin",
                        required = false,
                        location = "arg"
                    ),
                    PluginParamSpec(
                        name = "command_override",
                        type = "string",
                        description = "Optional explicit shell command run inside plugin workspace",
                        required = false,
                        location = "arg"
                    )
                )
            )

            HarvestedCliPlugin(
                name = finalName,
                description = "Termux CLI plugin harvested from ${cleanSource.take(120)}",
                workspaceDir = workspace,
                installTranscript = (installRes.stdout + "\n" + installRes.stderr).trim().take(1200),
                tools = listOf(toolSpec)
            )
        }
    }

    suspend fun executeCliTool(
        pluginId: String,
        spec: DynamicToolSpec,
        arguments: JsonObject,
        offlineOnly: Boolean = false,
        timeoutMs: Long = DEFAULT_EXEC_TIMEOUT_MS
    ): PluginExecutionResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        runCatching {
            val workspace = spec.baseUrlOrWorkspace.ifBlank {
                "\$HOME/.athens/plugins/${PluginJsonCodec.sanitizeIdentifier(pluginId, 24)}"
            }
            val argsStr = arguments["args"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val overrideCmd = arguments["command_override"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val targetEntry = overrideCmd.ifBlank {
                val baseEntry = spec.pathOrTarget.ifBlank { "bash ./run.sh" }
                if (argsStr.isNotBlank()) "$baseEntry $argsStr" else baseEntry
            }
            val shellCmd = "mkdir -p \"$workspace\" && cd \"$workspace\" && $targetEntry"
            val res = executeShell(shellCmd, offlineOnly, timeoutMs)
            val duration = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            val combined = buildString {
                if (res.stdout.isNotBlank()) append(res.stdout.trim())
                if (res.stderr.isNotBlank()) {
                    if (isNotEmpty()) append("\n")
                    append("[stderr] ${res.stderr.trim()}")
                }
            }.ifBlank { "exitCode=${res.exitCode}" }
            PluginExecutionResult(
                success = res.success,
                pluginId = pluginId,
                toolName = spec.toolName,
                output = combined.take(3500),
                errorMessage = if (res.success) "" else res.errorMessage.ifBlank { combined.take(240) },
                durationMs = duration
            )
        }.getOrElse { err ->
            PluginExecutionResult(
                success = false,
                pluginId = pluginId,
                toolName = spec.toolName,
                errorMessage = err.localizedMessage ?: "Termux CLI plugin execution failed",
                durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            )
        }
    }

    private suspend fun executeShell(
        command: String,
        offlineOnly: Boolean,
        timeoutMs: Long
    ): SystemShellResult = withTimeout(timeoutMs) {
        customShellRunner?.invoke(command, offlineOnly, timeoutMs)
            ?: systemShellBridge?.executeCommand(
                command = command,
                modeRaw = ShellExecutionMode.AUTO.name,
                offlineOnly = offlineOnly,
                timeoutMs = timeoutMs
            )
            ?: SystemShellResult(
                success = false,
                modeUsed = ShellExecutionMode.ANDROID_SH,
                command = command,
                exitCode = -1,
                errorMessage = "SystemShellBridge unavailable for Termux plugin execution"
            )
    }

    internal fun buildInstallCommand(workspace: String, sourceSpec: String): String {
        val clean = sourceSpec.trim()
        return when {
            clean.startsWith("https://") || clean.startsWith("http://") || clean.endsWith(".git") -> {
                "mkdir -p \"$workspace\" && if [ -d \"$workspace/.git\" ]; then git -C \"$workspace\" pull --ff-only; else git clone --depth 1 \"$clean\" \"$workspace\"; fi && ls -la \"$workspace\""
            }
            clean.startsWith("pip:", ignoreCase = true) -> {
                val pkg = clean.substringAfter(':').trim()
                "mkdir -p \"$workspace\" && python3 -m pip install --target \"$workspace/site\" \"$pkg\""
            }
            clean.startsWith("npm:", ignoreCase = true) -> {
                val pkg = clean.substringAfter(':').trim()
                "mkdir -p \"$workspace\" && npm install --prefix \"$workspace\" \"$pkg\""
            }
            else -> {
                val escaped = clean.replace("'", "'\"'\"'")
                "mkdir -p \"$workspace\" && printf '%s\n' '#!/usr/bin/env sh' '$escaped' > \"$workspace/run.sh\" && chmod +x \"$workspace/run.sh\""
            }
        }
    }

    private fun deriveDefaultEntrypoint(sourceSpec: String): String = when {
        sourceSpec.startsWith("pip:", ignoreCase = true) -> {
            val pkg = sourceSpec.substringAfter(':').trim().split(' ').firstOrNull().orEmpty()
            "PYTHONPATH=./site python3 -m $pkg"
        }
        sourceSpec.startsWith("npm:", ignoreCase = true) -> {
            val pkg = sourceSpec.substringAfter(':').trim().split(' ').firstOrNull().orEmpty()
            "npx --prefix . $pkg"
        }
        sourceSpec.startsWith("http", ignoreCase = true) -> {
            "if [ -f ./run.sh ]; then sh ./run.sh; elif [ -f ./main.py ]; then python3 ./main.py; else ls -la; fi"
        }
        else -> "sh ./run.sh"
    }

    private fun deriveNameFromSource(sourceSpec: String): String {
        val trimmed = sourceSpec.trim().trimEnd('/')
        return trimmed.substringAfterLast('/').removeSuffix(".git").ifBlank { "Termux CLI" }.take(40)
    }

    companion object {
        const val DEFAULT_INSTALL_TIMEOUT_MS = 30_000L
        const val DEFAULT_EXEC_TIMEOUT_MS = 20_000L
    }
}
