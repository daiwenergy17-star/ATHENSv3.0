package com.example.core.memory

import android.util.Log
import androidx.sqlite.db.SimpleSQLiteQuery
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.ContextLinkEntity
import com.example.data.local.MemoryDao
import com.example.data.local.MemoryEntryEntity
import com.example.data.local.KnowledgeGraphDao
import com.example.data.local.KnowledgeEntity
import com.example.data.local.KnowledgeEdgeEntity
import com.example.core.cloud.FirestoreSyncManager
import com.example.core.proactive.ProactiveAlertBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface MemoryIngestResult {
    data class Stored(val memoryId: Long, val linkedCount: Int) : MemoryIngestResult
    data class Skipped(val reason: String) : MemoryIngestResult
}

data class CrossContextDigestItem(
    val memory: MemoryEntryEntity,
    val relatedLinksCount: Int
)

class TotalRecallMemoryManager(
    private val memoryDao: MemoryDao,
    private val auditLogDao: AuditLogDao,
    private val selfPackageName: String,
    private val knowledgeGraphDao: KnowledgeGraphDao? = null
) {
    @Volatile
    private var firestoreSyncManager: FirestoreSyncManager? = null

    fun attachFirestoreSyncManager(syncManager: FirestoreSyncManager?) {
        firestoreSyncManager = syncManager
    }

    val recentMemoriesFlow: Flow<List<MemoryEntryEntity>> = memoryDao.observeRecentMemories(60)
    val memoryCountFlow: Flow<Int> = memoryDao.observeMemoryCount()

    suspend fun ingestNotification(candidate: NotificationCandidate): MemoryIngestResult {
        return when (val decision = NotificationFilter.evaluate(candidate, selfPackageName)) {
            is NotificationFilterDecision.Reject -> {
                if (decision.isSensitive) {
                    runCatching {
                        auditLogDao.insertLog(
                            AuditLogEntity(
                                category = "MEMORY",
                                actionName = "notification_filtered_sensitive",
                                inputPayload = candidate.packageName.take(80),
                                outputPayload = "Skipped sensitive notification (OTP/credential pattern excluded)",
                                success = true,
                                durationMs = 1L
                            )
                        )
                    }
                }
                MemoryIngestResult.Skipped(decision.reason)
            }

            is NotificationFilterDecision.Accept -> {
                val now = System.currentTimeMillis()
                val duplicate = memoryDao.findRecentDuplicate(
                    contentHash = decision.contentHash,
                    sinceTimestamp = now - DEDUP_WINDOW_MS
                )
                if (duplicate != null) {
                    return MemoryIngestResult.Skipped("Duplicate notification within dedup window")
                }

                val entry = MemoryEntryEntity(
                    title = decision.cleanTitle,
                    content = decision.cleanContent,
                    sourceType = "NOTIFICATION",
                    sourcePackage = candidate.packageName,
                    sourceAppLabel = decision.cleanAppLabel,
                    tags = decision.tags,
                    importance = decision.importance,
                    contentHash = decision.contentHash,
                    createdAt = now,
                    updatedAt = now
                )
                val insertedId = memoryDao.insertMemory(entry)
                val linkedCount = linkRelatedMemories(insertedId, entry, now)
                if (decision.importance >= 3) {
                    ProactiveAlertBus.publish(
                        key = "important-notification:${candidate.packageName}",
                        message = "มีการแจ้งเตือนสำคัญจาก ${decision.cleanAppLabel}: ${decision.cleanTitle}",
                        cooldownMs = 15L * 60L * 1000L
                    )
                }
                pruneIfNeeded()

                runCatching {
                    auditLogDao.insertLog(
                        AuditLogEntity(
                            category = "MEMORY",
                            actionName = "ingest_notification",
                            inputPayload = "${decision.cleanAppLabel} (${candidate.packageName})".take(180),
                            outputPayload = "${decision.cleanTitle}: ${decision.cleanContent}".take(220),
                            success = true,
                            durationMs = 1L
                        )
                    )
                }

                MemoryIngestResult.Stored(insertedId, linkedCount)
            }
        }
    }

    suspend fun saveManualOrSystemMemory(
        title: String,
        content: String,
        sourceType: String = "MANUAL",
        sourceAppLabel: String = "ATHENS",
        tags: String = "manual",
        importance: Int = 3
    ): MemoryIngestResult {
        val cleanTitle = title.trim().take(120)
        val cleanContent = content.trim().take(600)
        if (cleanTitle.isBlank() && cleanContent.isBlank()) {
            return MemoryIngestResult.Skipped("Empty memory payload")
        }
        if (NotificationFilter.containsSensitiveData("$cleanTitle $cleanContent")) {
            return MemoryIngestResult.Skipped("Sensitive credential pattern excluded from Total Recall")
        }

        val now = System.currentTimeMillis()
        val finalTitle = cleanTitle.ifBlank { cleanContent.take(48) }
        val finalContent = cleanContent.ifBlank { finalTitle }
        val hash = NotificationFilter.computeContentHash(sourceType, finalTitle, finalContent)
        val dedupWindow = when (sourceType.uppercase(Locale.US)) {
            "CALENDAR" -> 24L * 60L * 60L * 1000L
            "LOCATION", "NETWORK" -> 6L * 60L * 60L * 1000L
            else -> DEDUP_WINDOW_MS
        }
        val duplicate = memoryDao.findRecentDuplicate(hash, now - dedupWindow)
        if (duplicate != null) {
            return MemoryIngestResult.Skipped("Duplicate memory entry")
        }

        val entry = MemoryEntryEntity(
            title = finalTitle,
            content = finalContent,
            sourceType = sourceType,
            sourcePackage = selfPackageName,
            sourceAppLabel = sourceAppLabel.take(48),
            tags = tags.trim().take(160),
            importance = importance.coerceIn(1, 3),
            contentHash = hash,
            createdAt = now,
            updatedAt = now
        )
        val insertedId = memoryDao.insertMemory(entry)
        val linkedCount = linkRelatedMemories(insertedId, entry, now)
        pruneIfNeeded()

        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "MEMORY",
                    actionName = "save_memory_${sourceType.lowercase(Locale.US)}",
                    inputPayload = finalTitle.take(160),
                    outputPayload = finalContent.take(220),
                    success = true,
                    durationMs = 1L
                )
            )
        }
        return MemoryIngestResult.Stored(insertedId, linkedCount)
    }

    suspend fun searchMemories(query: String, limit: Int = 6): List<MemoryEntryEntity> {
        val cleanQuery = query.trim()
        val safeLimit = limit.coerceIn(1, 20)
        if (cleanQuery.isBlank()) {
            return memoryDao.getRecentMemories(safeLimit)
        }

        val results = linkedMapOf<Long, MemoryEntryEntity>()
        val ftsMatchExpression = buildFtsMatchExpression(cleanQuery)
        val hasFtsTable = if (ftsMatchExpression != null) {
            runCatching {
                memoryDao.countRaw(
                    SimpleSQLiteQuery(
                        "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'memory_entries_fts'"
                    )
                ) > 0
            }.getOrDefault(false)
        } else {
            false
        }
        if (hasFtsTable && ftsMatchExpression != null) {
            runCatching {
                val sql = SimpleSQLiteQuery(
                    """
                    SELECT m.* FROM memory_entries m
                    INNER JOIN memory_entries_fts f ON m.id = f.rowid
                    WHERE memory_entries_fts MATCH ?
                    ORDER BY bm25(memory_entries_fts), m.createdAt DESC
                    LIMIT ?
                    """.trimIndent(),
                    arrayOf<Any>(ftsMatchExpression, safeLimit)
                )
                memoryDao.searchMemoriesFtsRaw(sql)
            }.onSuccess { ftsHits ->
                ftsHits.forEach { results[it.id] = it }
            }.onFailure { err ->
                Log.d(TAG, "FTS5 query skipped/fallback: ${err.message}")
            }
        }

        if (results.size < safeLimit) {
            val remaining = safeLimit - results.size
            // Try full phrase LIKE first, then individual tokens (useful for Thai/mixed phrases)
            memoryDao.searchMemoriesLike(cleanQuery, remaining).forEach { results[it.id] = it }
            if (results.size < safeLimit) {
                extractQueryTokens(cleanQuery).forEach { token ->
                    if (results.size >= safeLimit) return@forEach
                    memoryDao.searchMemoriesLike(token, safeLimit - results.size).forEach {
                        results[it.id] = it
                    }
                }
            }
        }

        return results.values.take(safeLimit)
    }


    suspend fun upsertKnowledgeRelation(
        subject: String,
        relation: String,
        target: String,
        weight: Float = 1.0f,
        validAt: Long = System.currentTimeMillis()
    ): String {
        val dao = knowledgeGraphDao ?: return "Knowledge Graph ยังไม่พร้อมใช้งาน"
        val cleanSubject = subject.trim().take(120)
        val cleanTarget = target.trim().take(120)
        val cleanRelation = relation.trim().take(80)
        if (cleanSubject.isBlank() || cleanTarget.isBlank() || cleanRelation.isBlank()) {
            return "ต้องระบุ subject, relation และ target ให้ครบ"
        }
        val from = knowledgeEntity(cleanSubject)
        val to = knowledgeEntity(cleanTarget)
        dao.upsertRelation(
            fromEntity = from,
            toEntity = to,
            edge = KnowledgeEdgeEntity(
                fromEntityId = from.id,
                toEntityId = to.id,
                relationType = cleanRelation,
                weight = weight.coerceIn(0f, 1f),
                validAt = validAt
            )
        )
        return "บันทึกความสัมพันธ์แล้ว: ${from.name} —${cleanRelation}→ ${to.name}"
    }

    suspend fun queryKnowledgeGraph(query: String, limit: Int = 8): String {
        val dao = knowledgeGraphDao ?: return "Knowledge Graph ยังไม่พร้อมใช้งาน"
        val clean = query.trim().take(120)
        val safeLimit = limit.coerceIn(1, 20)
        val matches = linkedMapOf<String, KnowledgeEntity>()
        dao.searchEntities(clean, safeLimit).forEach { matches[it.id] = it }
        if (matches.size < safeLimit) {
            extractQueryTokens(clean).take(5).forEach { token ->
                if (matches.size < safeLimit) {
                    dao.searchEntities(token, safeLimit - matches.size).forEach { matches[it.id] = it }
                }
            }
        }
        val entities = matches.values.toList()
        if (entities.isEmpty()) return "ไม่พบ Entity ที่ตรงกับคำค้นใน Knowledge Graph"
        val entitySummaries = mutableListOf<String>()
        for (entity in entities) {
            val relations = dao.getRelations(entity.id, 6)
            val related = dao.getRelatedEntities(entity.id, 6).associateBy { it.id }
            val edges = relations.mapNotNull { edge ->
                val otherId = if (edge.fromEntityId == entity.id) edge.toEntityId else edge.fromEntityId
                related[otherId]?.let { other ->
                    val relationTime = SimpleDateFormat("dd/MM HH:mm", Locale.US).format(Date(edge.validAt))
                    "${edge.relationType} → ${other.name} (weight=${"%.2f".format(Locale.US, edge.weight)}, at=$relationTime)"
                }
            }
            entitySummaries += "${entity.name} [${entity.entityType}]" +
                if (edges.isEmpty()) "" else ": " + edges.joinToString("; ")
        }
        return entitySummaries.joinToString("\n").take(2400)
    }

    private fun knowledgeEntity(name: String): KnowledgeEntity {
        val normalized = name.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        val id = NotificationFilter.computeContentHash("KG", normalized, "").take(40)
        val type = when {
            normalized.startsWith("person:") -> "PERSON"
            normalized.startsWith("place:") -> "PLACE"
            normalized.startsWith("project:") -> "PROJECT"
            normalized.startsWith("event:") -> "EVENT"
            else -> "CONCEPT"
        }
        return KnowledgeEntity(
            id = id,
            name = name.trim().take(120),
            normalizedName = normalized,
            entityType = type
        )
    }

    suspend fun buildCompactContextBlock(userPrompt: String, maxChars: Int = 680): String {
        return buildCrossContextBlock(
            userPrompt = userPrompt,
            activeVisualSummary = "",
            pendingVisualSource = null,
            maxChars = maxChars
        )
    }

    suspend fun buildLiveSessionContextBlock(
        limit: Int = 5,
        activeVisualSummary: String = "",
        maxChars: Int = 720
    ): String {
        val safeLimit = limit.coerceIn(1, 10)
        val total = memoryDao.countMemories()
        val recent = if (total > 0) memoryDao.getRecentMemories(safeLimit) else emptyList()
        return formatCrossContextBlock(
            entries = recent,
            activeVisualSummary = activeVisualSummary,
            pendingVisualSource = null,
            maxChars = maxChars
        )
    }

    suspend fun buildCrossContextBlock(
        userPrompt: String,
        activeVisualSummary: String = "",
        pendingVisualSource: String? = null,
        maxChars: Int = 720
    ): String {
        val total = memoryDao.countMemories()
        val matched = if (total > 0 && userPrompt.isNotBlank()) searchMemories(userPrompt, limit = 4) else emptyList()
        val recent = if (total > 0) memoryDao.getRecentMemories(limit = 4) else emptyList()

        val combined = linkedMapOf<Long, MemoryEntryEntity>()
        matched.forEach { combined[it.id] = it }
        recent.forEach {
            if (combined.size < 6) combined[it.id] = it
        }

        val graphContext = if (knowledgeGraphDao != null && userPrompt.isNotBlank()) {
            runCatching { queryKnowledgeGraph(userPrompt, 5) }.getOrDefault("")
        } else ""
        val graphBlock = graphContext.take(420).takeIf { it.isNotBlank() }?.let { "[KNOWLEDGE GRAPH]\n$it" }
        val baseBudget = (maxChars - (graphBlock?.length ?: 0) - if (graphBlock != null) 1 else 0).coerceAtLeast(0)
        val baseContext = formatCrossContextBlock(
            entries = combined.values.toList(),
            activeVisualSummary = activeVisualSummary,
            pendingVisualSource = pendingVisualSource,
            maxChars = baseBudget
        )
        return listOfNotNull(baseContext.takeIf { it.isNotBlank() }, graphBlock)
            .joinToString("\n")
            .take(maxChars.coerceAtLeast(0))
    }

    suspend fun summarizeRecentContext(topic: String, limit: Int = 8): List<CrossContextDigestItem> {
        val entries = if (topic.isBlank()) {
            memoryDao.getRecentMemories(limit.coerceIn(1, 15))
        } else {
            searchMemories(topic, limit.coerceIn(1, 15))
        }
        return entries.map { entry ->
            val links = runCatching { memoryDao.getLinksForMemory(entry.id, limit = 5).size }.getOrDefault(0)
            CrossContextDigestItem(memory = entry, relatedLinksCount = links)
        }
    }

    suspend fun clearAllMemories() {
        memoryDao.clearLinks()
        memoryDao.clearAllMemories()
        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "MEMORY",
                    actionName = "clear_total_recall",
                    inputPayload = "Owner cleared memory_entries & context_links",
                    outputPayload = "Total Recall Memory store cleared",
                    success = true,
                    durationMs = 1L
                )
            )
        }
    }

    suspend fun syncToFirestore(
        limit: Int = 20,
        syncManager: FirestoreSyncManager? = firestoreSyncManager
    ): Int = withContext(Dispatchers.IO) {
        val client = syncManager ?: return@withContext 0
        val startMs = System.currentTimeMillis()
        val entries = memoryDao.getRecentMemories(limit.coerceIn(1, 100))
        var syncedCount = 0
        for (entry in entries) {
            val docId = entry.contentHash.ifBlank { "mem_${entry.id}" }.take(64)
            val payload = JSONObject().apply {
                put("ownerId", selfPackageName)
                put("agentId", "athens-android")
                put("namespace", entry.sourceType.lowercase(Locale.US))
                put("title", entry.title)
                put("content", entry.content)
                put("sourceType", entry.sourceType)
                put("sourceAppLabel", entry.sourceAppLabel)
                put("tags", entry.tags)
                put("importance", entry.importance)
                put("contentHash", entry.contentHash)
                put("createdAt", entry.createdAt)
                put("updatedAt", entry.updatedAt)
            }
            if (client.writeSubAgentMemory(docId, payload).isSuccess) {
                syncedCount++
            }
        }
        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "MEMORY",
                    actionName = "sync_to_firestore",
                    inputPayload = "entries=${entries.size}",
                    outputPayload = "synced=$syncedCount",
                    success = syncedCount > 0 || entries.isEmpty(),
                    durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                )
            )
        }
        syncedCount
    }

    suspend fun syncFromFirestore(
        limit: Int = 20,
        syncManager: FirestoreSyncManager? = firestoreSyncManager
    ): Int = withContext(Dispatchers.IO) {
        val client = syncManager ?: return@withContext 0
        val startMs = System.currentTimeMillis()
        val remoteDocs = client.listSubAgentMemory(limit.coerceIn(1, 100)).getOrElse { err ->
            Log.w(TAG, "syncFromFirestore failed: ${err.message}")
            return@withContext 0
        }
        var importedCount = 0
        for (doc in remoteDocs) {
            val title = doc.optString("title").ifBlank {
                doc.optString("agentId", "Cloud Memory")
            }
            val content = doc.optString("content")
            if (content.isBlank()) continue
            val sourceType = doc.optString("sourceType").ifBlank { "CLOUD_SYNC" }
            val sourceAppLabel = doc.optString("sourceAppLabel").ifBlank { "ATHENS Cloud" }
            val tags = doc.optString("tags").ifBlank { "cloud_sync" }
            val importance = doc.optInt("importance", 2).coerceIn(1, 3)

            val ingestResult = saveManualOrSystemMemory(
                title = title,
                content = content,
                sourceType = sourceType,
                sourceAppLabel = sourceAppLabel,
                tags = tags,
                importance = importance
            )
            if (ingestResult is MemoryIngestResult.Stored) {
                importedCount++
            }
        }
        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "MEMORY",
                    actionName = "sync_from_firestore",
                    inputPayload = "remote=${remoteDocs.size}",
                    outputPayload = "imported=$importedCount",
                    success = true,
                    durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                )
            )
        }
        importedCount
    }

    private suspend fun linkRelatedMemories(
        newMemoryId: Long,
        newEntry: MemoryEntryEntity,
        now: Long
    ): Int {
        var linksCreated = 0
        if (newEntry.sourcePackage.isNotBlank()) {
            val sameApp = memoryDao.getRecentByPackage(newEntry.sourcePackage, limit = 3)
                .firstOrNull { it.id != newMemoryId && (now - it.createdAt) <= LINK_WINDOW_MS }
            if (sameApp != null) {
                memoryDao.insertContextLink(
                    ContextLinkEntity(
                        fromMemoryId = newMemoryId,
                        toMemoryId = sameApp.id,
                        relationType = "SAME_APP",
                        weight = 0.85f,
                        createdAt = now
                    )
                )
                linksCreated++
            }
        }

        val keywords = extractQueryTokens(newEntry.title).take(2)
        if (keywords.isNotEmpty()) {
            val topicHit = memoryDao.searchMemoriesLike(keywords.first(), limit = 4)
                .firstOrNull { it.id != newMemoryId && it.sourcePackage != newEntry.sourcePackage }
            if (topicHit != null) {
                memoryDao.insertContextLink(
                    ContextLinkEntity(
                        fromMemoryId = newMemoryId,
                        toMemoryId = topicHit.id,
                        relationType = "SHARED_TOPIC",
                        weight = 0.7f,
                        createdAt = now
                    )
                )
                linksCreated++
            }
        }
        return linksCreated
    }

    private suspend fun pruneIfNeeded() {
        val count = memoryDao.countMemories()
        if (count > MAX_STORED_MEMORIES) {
            memoryDao.pruneExcessMemories(count - MAX_STORED_MEMORIES)
        }
    }

    companion object {
        private const val TAG = "TotalRecallMemoryMgr"
        private const val DEDUP_WINDOW_MS = 10 * 60 * 1000L
        private const val LINK_WINDOW_MS = 6 * 60 * 60 * 1000L
        private const val MAX_STORED_MEMORIES = 1000

        internal fun buildFtsMatchExpression(rawQuery: String): String? {
            val tokens = extractQueryTokens(rawQuery).take(5)
            if (tokens.isEmpty()) return null
            return tokens.joinToString(" OR ") { token ->
                val escaped = token.replace("\"", "")
                "\"$escaped\"*"
            }
        }

        internal fun extractQueryTokens(raw: String): List<String> {
            return raw
                .split(Regex("""[\s,.;:!?/\\|()\[\]{}"'`~@#$%^&*+=<>-]+"""))
                .map { it.trim() }
                .filter { it.length >= 2 }
                .distinct()
        }

        fun formatCompactContextBlock(
            entries: List<MemoryEntryEntity>,
            maxChars: Int = 680
        ): String {
            return formatCrossContextBlock(
                entries = entries,
                activeVisualSummary = "",
                pendingVisualSource = null,
                maxChars = maxChars
            )
        }

        fun formatCrossContextBlock(
            entries: List<MemoryEntryEntity>,
            activeVisualSummary: String = "",
            pendingVisualSource: String? = null,
            maxChars: Int = 720
        ): String {
            if (entries.isEmpty() && activeVisualSummary.isBlank() && pendingVisualSource.isNullOrBlank()) {
                return ""
            }
            val timeFormat = SimpleDateFormat("dd/MM HH:mm", Locale.US)
            val sb = StringBuilder("[CROSS-CONTEXT RECALL]\n")
            if (!pendingVisualSource.isNullOrBlank()) {
                sb.append("- [LIVE SENSORY] Attached fresh $pendingVisualSource frame with this turn.\n")
            }
            val cleanVisual = activeVisualSummary.replace('\n', ' ').trim().take(150)
            if (cleanVisual.isNotEmpty() && entries.none { it.sourceType == "VISION" && it.content.contains(cleanVisual.take(24)) }) {
                val visualLine = "- [LAST VISUAL] $cleanVisual\n"
                if (sb.length + visualLine.length <= maxChars) {
                    sb.append(visualLine)
                }
            }
            for (entry in entries) {
                val timeStr = timeFormat.format(Date(entry.createdAt))
                val label = entry.sourceAppLabel.ifBlank { entry.sourceType }
                val snippet = entry.content.replace('\n', ' ').trim().take(115)
                val line = "- [${entry.sourceType} • $label • $timeStr] ${entry.title}: $snippet\n"
                if (sb.length + line.length > maxChars) break
                sb.append(line)
            }
            val result = sb.toString().trim()
            return if (result == "[CROSS-CONTEXT RECALL]") "" else result
        }
    }
}
