package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String, // "user", "model", "system"
    val content: String,
    val engineSource: String, // "CLOUD_GEMINI", "LOCAL_LITERT", "SYSTEM"
    val toolCallsJson: String = "",
    val latencyMs: Long = 0L,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "local_models")
data class LocalModelEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val downloadUrl: String = "",
    val filePath: String = "",
    val fileSizeBytes: Long = 0L,
    val expectedSha256: String = "",
    val actualSha256: String = "",
    val backend: String = "CPU", // "CPU" or "GPU"
    val status: String = "CATALOG", // "CATALOG", "DOWNLOADING", "VERIFIED", "LOADED", "ERROR"
    val isActive: Boolean = false,
    val errorMessage: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "audit_logs")
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val category: String, // "ROUTER", "TOOL", "VOICE", "MEMORY", "AMMS", "CLOUD", "SYSTEM"
    val actionName: String,
    val inputPayload: String,
    val outputPayload: String,
    val success: Boolean,
    val durationMs: Long,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "memory_entries",
    indices = [
        Index(value = ["contentHash"]),
        Index(value = ["createdAt"]),
        Index(value = ["sourceType"]),
        Index(value = ["sourcePackage"])
    ]
)
data class MemoryEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val content: String,
    val sourceType: String, // "NOTIFICATION", "CONVERSATION", "MANUAL", "SYSTEM"
    val sourcePackage: String = "",
    val sourceAppLabel: String = "",
    val tags: String = "",
    val importance: Int = 2, // 1=low, 2=normal, 3=high
    val contentHash: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "context_links",
    foreignKeys = [
        ForeignKey(
            entity = MemoryEntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["fromMemoryId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = MemoryEntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["toMemoryId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["fromMemoryId"]),
        Index(value = ["toMemoryId"])
    ]
)
data class ContextLinkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fromMemoryId: Long,
    val toMemoryId: Long,
    val relationType: String, // "SAME_APP", "SHARED_TOPIC", "FOLLOW_UP", "CONVERSATION_CONTEXT"
    val weight: Float = 1.0f,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "protocols",
    indices = [Index(value = ["isPinned"])]
)
data class ProtocolEntity(
    @PrimaryKey val id: String,
    val name: String,
    val aliases: String = "",
    val description: String = "",
    val stepsJson: String,
    val runConcurrently: Boolean = false,
    val speakSummary: Boolean = true,
    val iconKey: String = "bolt",
    val isPinned: Boolean = true,
    val isBuiltIn: Boolean = false,
    val lastExecutedAt: Long = 0L,
    val lastResultSummary: String = "",
    val createdAt: Long = System.currentTimeMillis()
)


@Entity(
    tableName = "knowledge_entities",
    indices = [Index(value = ["normalizedName"], unique = true), Index(value = ["entityType"])]
)
data class KnowledgeEntity(
    @PrimaryKey val id: String,
    val name: String,
    val normalizedName: String,
    val entityType: String,
    val description: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "knowledge_edges",
    foreignKeys = [
        ForeignKey(entity = KnowledgeEntity::class, parentColumns = ["id"], childColumns = ["fromEntityId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = KnowledgeEntity::class, parentColumns = ["id"], childColumns = ["toEntityId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [
        Index(value = ["fromEntityId"]),
        Index(value = ["toEntityId"]),
        Index(value = ["relationType"]),
        Index(value = ["fromEntityId", "toEntityId", "relationType"], unique = true)
    ]
)
data class KnowledgeEdgeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fromEntityId: String,
    val toEntityId: String,
    val relationType: String,
    val weight: Float = 1.0f,
    val validAt: Long = System.currentTimeMillis(),
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "plugins",
    indices = [
        Index(value = ["sourceType"]),
        Index(value = ["isEnabled"])
    ]
)
data class PluginEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val sourceType: String, // "MCP", "OPENAPI", "TERMUX_CLI"
    val endpointOrPath: String,
    val authHeaderOrEnvJson: String = "",
    val toolManifestJson: String = "[]",
    val isEnabled: Boolean = true,
    val installedAt: Long = System.currentTimeMillis(),
    val lastInvokedAt: Long = 0L
)

