package com.example.core.autonomous.subagent

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

class SubAgentProfileStore(
    private val storageFile: File
) {
    constructor(context: Context) : this(
        storageFile = File(File(context.filesDir, STORAGE_DIR_NAME), STORAGE_FILE_NAME)
    )

    private val mutex = Mutex()
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Serializable
    private data class PersistedProfileList(
        val version: Int = 1,
        val customProfiles: List<SubAgentProfile> = emptyList()
    )

    suspend fun listProfiles(): List<SubAgentProfile> = withContext(Dispatchers.IO) {
        mutex.withLock {
            BUILT_IN_PROFILES + readCustomProfilesLocked()
        }
    }

    suspend fun findProfile(idOrName: String): SubAgentProfile? = withContext(Dispatchers.IO) {
        val needle = idOrName.trim()
        if (needle.isBlank()) return@withContext null
        val normalizedNeedle = normalizeKey(needle)
        mutex.withLock {
            val all = BUILT_IN_PROFILES + readCustomProfilesLocked()
            all.firstOrNull { profile ->
                profile.id.equals(needle, ignoreCase = true) ||
                    profile.name.equals(needle, ignoreCase = true) ||
                    normalizeKey(profile.id) == normalizedNeedle ||
                    normalizeKey(profile.name) == normalizedNeedle
            }
        }
    }

    suspend fun upsertCustomProfile(profile: SubAgentProfile): Result<SubAgentProfile> =
        withContext(Dispatchers.IO) {
            val cleanName = profile.name.trim()
            val cleanPrompt = profile.systemPrompt.trim()
            if (cleanName.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("ชื่อซับเอเจนต์ต้องไม่ว่างเปล่าครับนายท่าน"))
            }
            if (cleanPrompt.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("systemPrompt ของซับเอเจนต์ต้องไม่ว่างเปล่าครับนายท่าน"))
            }

            val rawId = profile.id.trim().ifBlank { slugify(cleanName) }
            val cleanId = slugify(rawId).ifBlank { "custom_${System.currentTimeMillis()}" }
            val cleanDescription = profile.description.trim().ifBlank { "ซับเอเจนต์เฉพาะทาง $cleanName" }

            mutex.withLock {
                val collidesBuiltIn = BUILT_IN_PROFILES.any { builtIn ->
                    builtIn.id.equals(cleanId, ignoreCase = true) ||
                        builtIn.name.equals(cleanName, ignoreCase = true) ||
                        normalizeKey(builtIn.name) == normalizeKey(cleanName)
                }
                if (collidesBuiltIn) {
                    return@withLock Result.failure(
                        IllegalArgumentException("ไม่สามารถสร้างหรือแก้ไขทับซับเอเจนต์สายหลัก (Built-in) '$cleanName' ได้ครับนายท่าน")
                    )
                }

                val existing = readCustomProfilesLocked().toMutableList()
                val existingIndex = existing.indexOfFirst {
                    it.id.equals(cleanId, ignoreCase = true) ||
                        it.name.equals(cleanName, ignoreCase = true)
                }

                if (existingIndex < 0 && existing.size >= MAX_CUSTOM_PROFILES) {
                    return@withLock Result.failure(
                        IllegalStateException("จำนวน Custom Sub-Agent ถึงขีดจำกัดสูงสุด $MAX_CUSTOM_PROFILES ตัวแล้วครับนายท่าน กรุณาลบตัวที่ไม่ใช้งานก่อน")
                    )
                }

                val sanitized = SubAgentProfile(
                    id = if (existingIndex >= 0) existing[existingIndex].id else cleanId,
                    name = cleanName,
                    description = cleanDescription,
                    systemPrompt = cleanPrompt,
                    allowedTools = profile.allowedTools.map { it.trim() }.filter { it.isNotBlank() }.distinct(),
                    isBuiltIn = false,
                    createdAt = if (existingIndex >= 0) existing[existingIndex].createdAt else profile.createdAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                )

                if (existingIndex >= 0) {
                    existing[existingIndex] = sanitized
                } else {
                    existing.add(sanitized)
                }

                writeCustomProfilesLocked(existing)
                Result.success(sanitized)
            }
        }

    suspend fun deleteCustomProfile(idOrName: String): Boolean = withContext(Dispatchers.IO) {
        val needle = idOrName.trim()
        if (needle.isBlank()) return@withContext false
        val normalizedNeedle = normalizeKey(needle)
        mutex.withLock {
            val isBuiltInMatch = BUILT_IN_PROFILES.any { builtIn ->
                builtIn.id.equals(needle, ignoreCase = true) ||
                    builtIn.name.equals(needle, ignoreCase = true) ||
                    normalizeKey(builtIn.id) == normalizedNeedle ||
                    normalizeKey(builtIn.name) == normalizedNeedle
            }
            if (isBuiltInMatch) {
                return@withLock false
            }

            val existing = readCustomProfilesLocked().toMutableList()
            val removed = existing.removeAll { custom ->
                custom.id.equals(needle, ignoreCase = true) ||
                    custom.name.equals(needle, ignoreCase = true) ||
                    normalizeKey(custom.id) == normalizedNeedle ||
                    normalizeKey(custom.name) == normalizedNeedle
            }
            if (removed) {
                writeCustomProfilesLocked(existing)
            }
            removed
        }
    }

    private fun readCustomProfilesLocked(): List<SubAgentProfile> {
        if (!storageFile.exists() || !storageFile.isFile) return emptyList()
        val raw = runCatching { storageFile.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptyList()
        val parsed = runCatching { json.decodeFromString<PersistedProfileList>(raw) }.getOrNull()
            ?: return emptyList()
        return parsed.customProfiles
            .filter { custom ->
                custom.name.isNotBlank() &&
                    custom.systemPrompt.isNotBlank() &&
                    BUILT_IN_PROFILES.none { builtIn ->
                        builtIn.id.equals(custom.id, ignoreCase = true) ||
                            builtIn.name.equals(custom.name, ignoreCase = true)
                    }
            }
            .map { it.copy(isBuiltIn = false) }
            .take(MAX_CUSTOM_PROFILES)
    }

    private fun writeCustomProfilesLocked(customProfiles: List<SubAgentProfile>) {
        val parent = storageFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val payload = json.encodeToString(
            PersistedProfileList(
                version = 1,
                customProfiles = customProfiles.take(MAX_CUSTOM_PROFILES).map { it.copy(isBuiltIn = false) }
            )
        )
        val tmpFile = File(parent ?: storageFile.absoluteFile.parentFile, "${storageFile.name}.tmp")
        tmpFile.writeText(payload, Charsets.UTF_8)
        if (storageFile.exists()) {
            storageFile.delete()
        }
        if (!tmpFile.renameTo(storageFile)) {
            storageFile.writeText(payload, Charsets.UTF_8)
            tmpFile.delete()
        }
    }

    private fun normalizeKey(raw: String): String =
        raw.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9ก-๙]+"), "_")
            .trim('_')

    private fun slugify(raw: String): String =
        raw.trim()
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(40)

    companion object {
        const val STORAGE_DIR_NAME = "athens_subagents"
        const val STORAGE_FILE_NAME = "profiles.json"
        const val MAX_CUSTOM_PROFILES = 16

        val BUILT_IN_PROFILES: List<SubAgentProfile> = listOf(
            SubAgentProfile(
                id = "researcher",
                name = "Researcher",
                description = "สายค้นคว้าและรวบรวมข้อมูลจริงจากความจำ ระบบอุปกรณ์ บันทึกเหตุการณ์ โค้ดรีโป และสภาพอากาศ/แหล่งข้อมูลภายนอก",
                systemPrompt = "You are the ATHENS Researcher sub-agent. Gather factual evidence using your allowed tools, cross-check observations, and return a concise, verified findings brief without fabricating any metrics or facts.",
                allowedTools = listOf(
                    "search_total_recall_memory",
                    "summarize_recent_context",
                    "get_device_telemetry",
                    "get_current_datetime",
                    "search_audit_logs",
                    "get_global_weather",
                    "fetch_satellite_layer",
                    "inspect_self_code",
                    "list_remote_cameras",
                    "list_installed_plugins"
                ),
                isBuiltIn = true,
                createdAt = 0L
            ),
            SubAgentProfile(
                id = "builder",
                name = "Builder",
                description = "สายออกแบบและลงมือสร้างโค้ด สคริปต์ คำนวณ วิเคราะห์โครงสร้าง และร่างแพตช์งานเทคนิค",
                systemPrompt = "You are the ATHENS Builder sub-agent. Produce concrete, executable code, scripts, calculations, or structured solutions using your allowed tools. Return clear technical output ready for verification.",
                allowedTools = listOf(
                    "execute_sandbox_script",
                    "evaluate_math_or_unit",
                    "delegate_to_qwen_coder",
                    "inspect_self_code",
                    "propose_self_patch",
                    "save_memory_note",
                    "execute_dynamic_plugin_tool"
                ),
                isBuiltIn = true,
                createdAt = 0L
            ),
            SubAgentProfile(
                id = "system_ops",
                name = "System Ops",
                description = "สายปฏิบัติการระบบ Android, Termux/SSH, LAN/Socket, Webhook และ Protocol Automation",
                systemPrompt = "You are the ATHENS System Ops sub-agent. Execute real device, shell, network, SSH, webhook, or protocol diagnostics/operations via your allowed tools and report exact observed exit codes, stdout, and host states.",
                allowedTools = listOf(
                    "execute_system_shell",
                    "execute_ssh_command",
                    "http_webhook_request",
                    "scan_local_network",
                    "send_raw_socket_command",
                    "probe_system_access_tiers",
                    "execute_with_escalation",
                    "run_protocol",
                    "list_protocols",
                    "get_device_telemetry"
                ),
                isBuiltIn = true,
                createdAt = 0L
            ),
            SubAgentProfile(
                id = "verifier",
                name = "Verifier",
                description = "สายตรวจสอบคุณภาพ ตรวจบั๊ก วิเคราะห์ผล CI และยืนยันความถูกต้องของผลลัพธ์ก่อนสรุปส่งนายท่าน",
                systemPrompt = "You are the ATHENS Verifier sub-agent. Critically inspect outputs, code, CI logs, or runtime checks using your allowed tools, catch edge cases or inconsistencies, and produce a concise pass/fail verification summary.",
                allowedTools = listOf(
                    "verify_code_with_gemini",
                    "check_ci_build_status",
                    "search_audit_logs",
                    "inspect_self_code",
                    "execute_sandbox_script",
                    "evaluate_math_or_unit",
                    "get_model_status"
                ),
                isBuiltIn = true,
                createdAt = 0L
            )
        )
    }
}
