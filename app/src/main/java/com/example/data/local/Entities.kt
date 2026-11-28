package com.example.data.local

import androidx.room.Entity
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
    val category: String, // "ROUTER", "TOOL", "AMMS", "CLOUD", "SYSTEM"
    val actionName: String,
    val inputPayload: String,
    val outputPayload: String,
    val success: Boolean,
    val durationMs: Long,
    val timestamp: Long = System.currentTimeMillis()
)
