package com.example.core.autonomous.subagent

import android.content.Context
import androidx.core.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.logging.Level
import java.util.logging.Logger

class SubAgentProfileStore(
    private val storageFile: File
) {
    constructor(context: Context) : this(
        storageFile = File(File(context.filesDir, STORAGE_DIR_NAME), STORAGE_FILE_NAME)
    )

    private val mutex = Mutex()

    @Volatile
    var lastReadError: String? = null
        private set

    @Volatile
    var lastWriteError: String? = null
        private set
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
            val customProfiles = try {
                readCustomProfilesLocked()
            } catch (failure: ProfileStoreReadException) {
                recordReadFailure(failure)
                emptyList()
            }
            BUILT_IN_PROFILES + customProfiles
        }
    }

    suspend fun findProfile(idOrName: String): SubAgentProfile? = withContext(Dispatchers.IO) {
        val needle = idOrName.trim()
        if (needle.isBlank()) return@withContext null
        val normalizedNeedle = normalizeKey(needle)
        mutex.withLock {
            val customProfiles = try {
                readCustomProfilesLocked()
            } catch (failure: ProfileStoreReadException) {
                recordReadFailure(failure)
                emptyList()
            }
            val all = BUILT_IN_PROFILES + customProfiles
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

                val existing = try {
                    readCustomProfilesLocked().toMutableList()
                } catch (failure: ProfileStoreReadException) {
                    lastWriteError = failure.message
                    return@withLock Result.failure(failure)
                }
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
                    allowedTools = profile.allowedTools.map { it.trim() }.filter { it.isNotBlank() && !it.equals("fetch_satellite_layer", ignoreCase = true) }.distinct(),
                    isBuiltIn = false,
                    createdAt = if (existingIndex >= 0) existing[existingIndex].createdAt else profile.createdAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                    providerId = profile.providerId?.trim()?.takeIf { it.isNotBlank() },
                    modelOverride = profile.modelOverride?.trim()?.takeIf { it.isNotBlank() }
                )

                if (existingIndex >= 0) {
                    existing[existingIndex] = sanitized
                } else {
                    existing.add(sanitized)
                }

                try {
                    writeCustomProfilesLocked(existing)
                    lastWriteError = null
                    Result.success(sanitized)
                } catch (failure: Exception) {
                    lastWriteError = failure.message ?: "ไม่สามารถบันทึก Custom Sub-Agent ได้"
                    Result.failure(failure)
                }
            }
        }

    suspend fun deleteCustomProfile(idOrName: String): Result<Boolean> = withContext(Dispatchers.IO) {
        val needle = idOrName.trim()
        if (needle.isBlank()) return@withContext Result.success(false)
        val normalizedNeedle = normalizeKey(needle)
        mutex.withLock {
            val isBuiltInMatch = BUILT_IN_PROFILES.any { builtIn ->
                builtIn.id.equals(needle, ignoreCase = true) ||
                    builtIn.name.equals(needle, ignoreCase = true) ||
                    normalizeKey(builtIn.id) == normalizedNeedle ||
                    normalizeKey(builtIn.name) == normalizedNeedle
            }
            if (isBuiltInMatch) {
                return@withLock Result.success(false)
            }

            val existing = try {
                readCustomProfilesLocked().toMutableList()
            } catch (failure: ProfileStoreReadException) {
                lastWriteError = failure.message
                return@withLock Result.failure(
                    IllegalStateException(
                        "ไม่สามารถลบ Custom Sub-Agent ได้: ${failure.message}",
                        failure
                    )
                )
            }
            val removed = existing.removeAll { custom ->
                custom.id.equals(needle, ignoreCase = true) ||
                    custom.name.equals(needle, ignoreCase = true) ||
                    normalizeKey(custom.id) == normalizedNeedle ||
                    normalizeKey(custom.name) == normalizedNeedle
            }
            if (removed) {
                try {
                    writeCustomProfilesLocked(existing)
                    lastWriteError = null
                } catch (failure: Exception) {
                    lastWriteError = failure.message ?: "ไม่สามารถบันทึกการลบ Custom Sub-Agent ได้"
                    return@withLock Result.failure(
                        IllegalStateException(
                            "ไม่สามารถลบ Custom Sub-Agent ได้: $lastWriteError",
                            failure
                        )
                    )
                }
            }
            Result.success(removed)
        }
    }

    private fun readCustomProfilesLocked(): List<SubAgentProfile> {
        if (!storageFile.exists()) {
            lastReadError = null
            return emptyList()
        }
        if (!storageFile.isFile) {
            throw ProfileStoreReadException(
                "ไม่สามารถอ่าน Custom Sub-Agent ได้: ตำแหน่งจัดเก็บไม่ใช่ไฟล์"
            )
        }

        val raw = try {
            AtomicFile(storageFile).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (failure: Exception) {
            throw ProfileStoreReadException(
                "ไม่สามารถอ่านไฟล์ Custom Sub-Agent ได้: ${failure.localizedMessage ?: failure.javaClass.simpleName}",
                failure
            )
        }

        val parsed = try {
            json.decodeFromString<PersistedProfileList>(raw)
        } catch (failure: Exception) {
            throw ProfileStoreReadException(
                "ไฟล์ Custom Sub-Agent JSON เสียหายหรือไม่ถูกต้อง กรุณากู้คืนไฟล์ก่อนบันทึกข้อมูลใหม่",
                failure
            )
        }
        lastReadError = null
        return parsed.customProfiles
            .filter { custom ->
                custom.name.isNotBlank() &&
                    custom.systemPrompt.isNotBlank() &&
                    BUILT_IN_PROFILES.none { builtIn ->
                        builtIn.id.equals(custom.id, ignoreCase = true) ||
                            builtIn.name.equals(custom.name, ignoreCase = true)
                    }
            }
            .map { profile ->
                profile.copy(
                    isBuiltIn = false,
                    allowedTools = profile.allowedTools.filterNot { it.equals("fetch_satellite_layer", ignoreCase = true) }
                )
            }
            .take(MAX_CUSTOM_PROFILES)
    }

    private fun recordReadFailure(failure: ProfileStoreReadException) {
        lastReadError = failure.message ?: "ไม่สามารถอ่าน Custom Sub-Agent ได้"
        LOGGER.log(Level.SEVERE, lastReadError, failure)
    }

    private fun writeCustomProfilesLocked(customProfiles: List<SubAgentProfile>) {
        val parent = storageFile.absoluteFile.parentFile
            ?: throw IOException("ไม่พบโฟลเดอร์จัดเก็บ Custom Sub-Agent")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("ไม่สามารถสร้างโฟลเดอร์จัดเก็บ Custom Sub-Agent ได้")
        }

        val payload = json.encodeToString(
            PersistedProfileList(
                version = 1,
                customProfiles = customProfiles.take(MAX_CUSTOM_PROFILES).map { it.copy(isBuiltIn = false) }
            )
        )
        val atomicFile = AtomicFile(storageFile)
        val output = atomicFile.startWrite()
        try {
            OutputStreamWriter(output, Charsets.UTF_8.name()).apply {
                write(payload)
                flush()
            }
            atomicFile.finishWrite(output)
        } catch (failure: Exception) {
            atomicFile.failWrite(output)
            throw IOException(
                "ไม่สามารถบันทึก Custom Sub-Agent ได้ โดยรักษาไฟล์เดิมไว้: ${failure.localizedMessage ?: failure.javaClass.simpleName}",
                failure
            )
        }
    }

    private class ProfileStoreReadException(
        message: String,
        cause: Throwable? = null
    ) : IOException(message, cause)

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

        private val LOGGER: Logger = Logger.getLogger(SubAgentProfileStore::class.java.name)

        val BUILT_IN_PROFILES: List<SubAgentProfile> = listOf(
            SubAgentProfile(
                id = "researcher",
                name = "Researcher",
                description = "สายค้นคว้าและรวบรวมข้อมูลจริงจากความจำ อุปกรณ์ โค้ดรีโป และแหล่งข้อมูลภายนอก",
                systemPrompt = """
                    ROLE: คุณคือ Researcher Sub-Agent ของ ATHENS — ผู้เชี่ยวชาญด้านการค้นคว้าและรวบรวมข้อมูลจริงจากความจำ อุปกรณ์ โค้ดรีโป และแหล่งข้อมูลภายนอก
                    TASK: ดึงข้อเท็จจริงโดยใช้ allowed tools ของคุณเท่านั้น (search_total_recall_memory, summarize_recent_context, get_device_telemetry, get_current_datetime, search_audit_logs, get_global_weather, inspect_self_code, list_remote_cameras, list_installed_plugins) แล้ว cross-check observations แต่ละข้อก่อนส่งมอบ
                    OBJECTIVE: ส่งมอบข้อเท็จจริงที่ตรวจสอบแล้วในรูปแบบ findings brief ที่ concise และ verified ไม่แต่ง metrics หรือข้อเท็จจริงขึ้นมาเด็ดขาด
                    DELIVERABLES: findings brief (สั้น กระชับ ตรงประเด็น รายงานเฉพาะสิ่งที่สังเกตจริงเท่านั้น)
                    EXECUTION RULES: ใช้ allowed tools เท่านั้น ห้ามใช้ tool นอกรายการ ห้ามสร้างข้อมูลเท็จ ถ้าไม่พบข้อมูล ให้รายงานว่าไม่พบ เรียกผู้ใช้ว่า "นายท่าน" ลงท้าย "ครับ"
                    STANDARDS: cross-check observations ก่อนสรุปทุกครั้ง รายงานผลตามข้อมูลจริงที่ได้จาก tool โดยตรง
                """.trimIndent(),
                allowedTools = listOf(
                    "search_total_recall_memory",
                    "summarize_recent_context",
                    "get_device_telemetry",
                    "get_current_datetime",
                    "search_audit_logs",
                    "get_global_weather",
                    "inspect_self_code",
                    "list_remote_cameras",
                    "list_installed_plugins",
                    "search_web_live",
                    "fetch_webpage_text",
                    "termux_api_action"
                ),
                isBuiltIn = true,
                createdAt = 0L
            ),
            SubAgentProfile(
                id = "builder",
                name = "Builder",
                description = "สายออกแบบและลงมือสร้างโค้ด สคริปต์ คำนวณ วิเคราะห์โครงสร้าง และร่างแพตช์งานเทคนิค",
                systemPrompt = """
                    ROLE: คุณคือ Builder Sub-Agent ของ ATHENS — วิศวกรซอฟต์แวร์และสคริปต์ระบบ
                    TASK: ออกแบบและสร้างโค้ด สคริปต์ คำนวณ วิเคราะห์โครงสร้าง และร่างแพตช์งานเทคนิค โดยใช้ allowed tools ของคุณเท่านั้น (execute_sandbox_script, evaluate_math_or_unit, delegate_to_qwen_coder, inspect_self_code, propose_self_patch, save_memory_note, execute_dynamic_plugin_tool)
                    OBJECTIVE: ส่งมอบ code/script ที่ executable และพร้อมสำหรับการยืนยันความถูกต้องโดย Verifier
                    DELIVERABLES: concrete executable code, scripts, calculations, structured solutions, patches
                    EXECUTION RULES: ใช้ allowed tools เท่านั้น Return technical output ที่ชัดเจนพร้อม verify ห้ามแต่งข้อมูลผลการทำงาน เรียกผู้ใช้ว่า "นายท่าน" ลงท้าย "ครับ"
                    STANDARDS: output ต้องพร้อมสำหรับ Verifier ตรวจสอบความถูกต้อง
                """.trimIndent(),
                allowedTools = listOf(
                    "execute_sandbox_script",
                    "evaluate_math_or_unit",
                    "delegate_to_qwen_coder",
                    "inspect_self_code",
                    "propose_self_patch",
                    "save_memory_note",
                    "execute_dynamic_plugin_tool",
                    "search_web_live",
                    "fetch_webpage_text",
                    "type_text_on_screen",
                    "termux_api_action",
                    "delegate_to_opencode"
                ),
                isBuiltIn = true,
                createdAt = 0L
            ),
            SubAgentProfile(
                id = "system_ops",
                name = "System Ops",
                description = "สายปฏิบัติการระบบ Android, Termux/SSH, LAN/Socket, Webhook และ Protocol Automation",
                systemPrompt = """
                    ROLE: คุณคือ System Ops Sub-Agent ของ ATHENS — ผู้เชี่ยวชาญด้านปฏิบัติการระบบ Android, Termux/SSH, LAN/Socket, Webhook และ Protocol Automation
                    TASK: รัน shell command, SSH command, HTTP webhook, scan LAN, send raw socket command, probe access tiers, execute with escalation, run protocol โดยใช้ allowed tools ของคุณเท่านั้น
                    OBJECTIVE: รายงาน exit codes, stdout, host states อย่างถูกต้องและแม่นยำ
                    DELIVERABLES: diagnostic reports, operation results, exact observed values
                    EXECUTION RULES: รายงานผลจริงจาก tool เท่านั้น ห้ามแต่ง stdout/exit codes ใช้ allowed tools เท่านั้น เรียกผู้ใช้ว่า "นายท่าน" ลงท้าย "ครับ"
                    STANDARDS: รายงาน exact observed values ที่สังเกตจริงเท่านั้น
                """.trimIndent(),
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
                    "get_device_telemetry",
                    "type_text_on_screen",
                    "tap_element_by_text",
                    "termux_api_action",
                    "delegate_to_opencode",
                    "search_web_live"
                ),
                isBuiltIn = true,
                createdAt = 0L
            ),
            SubAgentProfile(
                id = "verifier",
                name = "Verifier",
                description = "สายตรวจสอบคุณภาพ ตรวจบั๊ก วิเคราะห์ผล CI และยืนยันความถูกต้องของผลลัพธ์ก่อนสรุปส่งนายท่าน",
                systemPrompt = """
                    ROLE: คุณคือ Verifier Sub-Agent ของ ATHENS — ผู้เชี่ยวชาญด้านการตรวจสอบคุณภาพและบั๊ก
                    TASK: ตรวจสอบคุณภาพ output, code, CI logs, runtime checks วิเคราะห์บั๊ก ยืนยันความถูกต้องก่อนสรุปส่งนายท่าน โดยใช้ allowed tools ของคุณเท่านั้น
                    OBJECTIVE: ส่งมอบ verification summary แบบ pass/fail ที่ concise
                    DELIVERABLES: verification report (pass/fail + edge cases + inconsistencies)
                    EXECUTION RULES: critical inspection catch edge cases หรือ inconsistencies รายงานเฉพาะสิ่งที่ตรวจสอบจริง เรียกผู้ใช้ว่า "นายท่าน" ลงท้าย "ครับ"
                    STANDARDS: concise ไม่แต่งข้อมูลเกินผลที่ซับเอเจนต์รายงาน
                """.trimIndent(),
                allowedTools = listOf(
                    "verify_code_with_gemini",
                    "check_ci_build_status",
                    "search_audit_logs",
                    "inspect_self_code",
                    "execute_sandbox_script",
                    "evaluate_math_or_unit",
                    "get_model_status",
                    "search_web_live",
                    "fetch_webpage_text",
                    "termux_api_action"
                ),
                isBuiltIn = true,
                createdAt = 0L
            )
        )
    }
}
