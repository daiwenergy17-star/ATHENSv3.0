package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Update
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_messages ORDER BY timestamp ASC, id ASC")
    fun observeMessages(): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun getRecentMessages(limit: Int): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: ChatMessageEntity): Long

    @Query("DELETE FROM chat_messages")
    suspend fun clearMessages()
}

@Dao
interface LocalModelDao {
    @Query("SELECT * FROM local_models ORDER BY isActive DESC, updatedAt DESC")
    fun observeModels(): Flow<List<LocalModelEntity>>

    @Query("SELECT * FROM local_models WHERE id = :id LIMIT 1")
    suspend fun getModelById(id: String): LocalModelEntity?

    @Query("SELECT * FROM local_models WHERE isActive = 1 LIMIT 1")
    suspend fun getActiveModel(): LocalModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModel(model: LocalModelEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(models: List<LocalModelEntity>)

    @Update
    suspend fun updateModel(model: LocalModelEntity)

    @Query("UPDATE local_models SET isActive = 0, status = CASE WHEN status = 'LOADED' THEN 'VERIFIED' ELSE status END")
    suspend fun clearActiveFlags()

    @Transaction
    suspend fun setActiveModel(model: LocalModelEntity) {
        clearActiveFlags()
        upsertModel(model)
    }

    @Query("DELETE FROM local_models WHERE id = :id")
    suspend fun deleteModel(id: String)
}

@Dao
interface AuditLogDao {
    @Query("SELECT * FROM audit_logs ORDER BY timestamp DESC, id DESC LIMIT 300")
    fun observeAuditLogs(): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs WHERE category = :category ORDER BY timestamp DESC, id DESC LIMIT 300")
    fun observeByCategory(category: String): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun getLatestLogs(limit: Int): List<AuditLogEntity>

    @Query("SELECT * FROM audit_logs WHERE actionName LIKE '%' || :query || '%' OR inputPayload LIKE '%' || :query || '%' OR outputPayload LIKE '%' || :query || '%' ORDER BY timestamp DESC LIMIT :limit")
    suspend fun searchLogs(query: String, limit: Int = 10): List<AuditLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: AuditLogEntity): Long

    @Query("DELETE FROM audit_logs")
    suspend fun clearLogs()
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memory_entries ORDER BY createdAt DESC, id DESC LIMIT :limit")
    fun observeRecentMemories(limit: Int = 60): Flow<List<MemoryEntryEntity>>

    @Query("SELECT COUNT(*) FROM memory_entries")
    fun observeMemoryCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM memory_entries")
    suspend fun countMemories(): Int

    @Query("SELECT * FROM memory_entries ORDER BY createdAt DESC, id DESC LIMIT :limit")
    suspend fun getRecentMemories(limit: Int = 8): List<MemoryEntryEntity>

    @Query("SELECT * FROM memory_entries WHERE sourcePackage = :sourcePackage ORDER BY createdAt DESC, id DESC LIMIT :limit")
    suspend fun getRecentByPackage(sourcePackage: String, limit: Int = 3): List<MemoryEntryEntity>

    @Query("SELECT * FROM memory_entries WHERE contentHash = :contentHash AND createdAt >= :sinceTimestamp ORDER BY createdAt DESC LIMIT 1")
    suspend fun findRecentDuplicate(contentHash: String, sinceTimestamp: Long): MemoryEntryEntity?

    @Query(
        """
        SELECT * FROM memory_entries
        WHERE title LIKE '%' || :query || '%'
           OR content LIKE '%' || :query || '%'
           OR sourceAppLabel LIKE '%' || :query || '%'
           OR tags LIKE '%' || :query || '%'
        ORDER BY importance DESC, createdAt DESC
        LIMIT :limit
        """
    )
    suspend fun searchMemoriesLike(query: String, limit: Int = 8): List<MemoryEntryEntity>

    @RawQuery
    suspend fun searchMemoriesFtsRaw(query: SupportSQLiteQuery): List<MemoryEntryEntity>

    @RawQuery
    suspend fun countRaw(query: SupportSQLiteQuery): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMemory(entry: MemoryEntryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertContextLink(link: ContextLinkEntity): Long

    @Query("SELECT * FROM context_links WHERE fromMemoryId = :memoryId OR toMemoryId = :memoryId ORDER BY weight DESC, createdAt DESC LIMIT :limit")
    suspend fun getLinksForMemory(memoryId: Long, limit: Int = 10): List<ContextLinkEntity>

    @Query("SELECT * FROM context_links ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecentLinks(limit: Int = 60): Flow<List<ContextLinkEntity>>

    @Query("DELETE FROM memory_entries WHERE id IN (SELECT id FROM memory_entries ORDER BY importance ASC, createdAt ASC LIMIT :deleteCount)")
    suspend fun pruneExcessMemories(deleteCount: Int)

    @Query("DELETE FROM context_links")
    suspend fun clearLinks()

    @Query("DELETE FROM memory_entries")
    suspend fun clearAllMemories()
}

@Dao
interface ProtocolDao {
    @Query("SELECT * FROM protocols ORDER BY isPinned DESC, isBuiltIn DESC, createdAt ASC")
    fun observeProtocols(): Flow<List<ProtocolEntity>>

    @Query("SELECT * FROM protocols WHERE isPinned = 1 ORDER BY isBuiltIn DESC, createdAt ASC")
    fun observePinnedProtocols(): Flow<List<ProtocolEntity>>

    @Query("SELECT * FROM protocols ORDER BY isPinned DESC, createdAt ASC")
    suspend fun getAllProtocols(): List<ProtocolEntity>

    @Query("SELECT * FROM protocols WHERE id = :id LIMIT 1")
    suspend fun getProtocolById(id: String): ProtocolEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(protocols: List<ProtocolEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProtocol(protocol: ProtocolEntity)

    @Query("DELETE FROM protocols WHERE id = :id")
    suspend fun deleteProtocol(id: String)
}


@Dao
interface KnowledgeGraphDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEntityIfAbsent(entity: KnowledgeEntity): Long

    @Update
    suspend fun updateEntity(entity: KnowledgeEntity)

    @Transaction
    suspend fun upsertEntity(entity: KnowledgeEntity) {
        if (insertEntityIfAbsent(entity) == -1L) {
            updateEntity(entity)
        }
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEdge(edge: KnowledgeEdgeEntity): Long

    @Transaction
    suspend fun upsertRelation(
        fromEntity: KnowledgeEntity,
        toEntity: KnowledgeEntity,
        edge: KnowledgeEdgeEntity
    ) {
        upsertEntity(fromEntity)
        upsertEntity(toEntity)
        upsertEdge(edge)
    }

    @Query("SELECT * FROM knowledge_entities WHERE normalizedName = :normalizedName LIMIT 1")
    suspend fun findEntity(normalizedName: String): KnowledgeEntity?

    @Query("""
        SELECT e.* FROM knowledge_entities e
        INNER JOIN knowledge_edges r ON (r.fromEntityId = e.id OR r.toEntityId = e.id)
        WHERE r.fromEntityId = :entityId OR r.toEntityId = :entityId
        ORDER BY r.weight DESC, r.validAt DESC LIMIT :limit
    """)
    suspend fun getRelatedEntities(entityId: String, limit: Int = 12): List<KnowledgeEntity>

    @Query("""
        SELECT r.* FROM knowledge_edges r
        WHERE r.fromEntityId = :entityId OR r.toEntityId = :entityId
        ORDER BY r.weight DESC, r.validAt DESC LIMIT :limit
    """)
    suspend fun getRelations(entityId: String, limit: Int = 12): List<KnowledgeEdgeEntity>

    @Query("""
        SELECT e.* FROM knowledge_entities e
        WHERE e.normalizedName LIKE '%' || :query || '%'
           OR e.name LIKE '%' || :query || '%'
           OR e.description LIKE '%' || :query || '%'
           OR e.entityType LIKE '%' || :query || '%'
        ORDER BY e.updatedAt DESC LIMIT :limit
    """)
    suspend fun searchEntities(query: String, limit: Int = 12): List<KnowledgeEntity>
}

@Dao
interface PluginDao {
    @Query("SELECT * FROM plugins ORDER BY isEnabled DESC, installedAt DESC")
    fun observePlugins(): Flow<List<PluginEntity>>

    @Query("SELECT * FROM plugins WHERE isEnabled = 1 ORDER BY installedAt DESC")
    suspend fun getEnabledPlugins(): List<PluginEntity>

    @Query("SELECT * FROM plugins ORDER BY installedAt DESC")
    suspend fun getAllPlugins(): List<PluginEntity>

    @Query("SELECT * FROM plugins WHERE id = :id LIMIT 1")
    suspend fun getPluginById(id: String): PluginEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlugin(plugin: PluginEntity)

    @Query("UPDATE plugins SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("UPDATE plugins SET lastInvokedAt = :timestamp WHERE id = :id")
    suspend fun markInvoked(id: String, timestamp: Long)

    @Query("DELETE FROM plugins WHERE id = :id")
    suspend fun deletePlugin(id: String)
}

