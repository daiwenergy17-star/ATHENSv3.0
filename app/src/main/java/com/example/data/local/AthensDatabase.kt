package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ChatMessageEntity::class,
        LocalModelEntity::class,
        AuditLogEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AthensDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    abstract fun localModelDao(): LocalModelDao
    abstract fun auditLogDao(): AuditLogDao

    companion object {
        fun build(context: Context): AthensDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                AthensDatabase::class.java,
                "athens_sovereign.db"
            ).build()
        }

        val defaultCatalogModels: List<LocalModelEntity> = listOf(
            LocalModelEntity(
                id = "gemma-4-e2b-it-litert",
                name = "Gemma 4 E2B IT (LiteRT-LM)",
                description = "Google AI Edge compact multimodal-ready instruction model in .litertlm format for offline sovereign reasoning.",
                downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
                backend = "CPU",
                status = "CATALOG"
            ),
            LocalModelEntity(
                id = "qwen3-4b-litert",
                name = "Qwen 3 4B Thinking (LiteRT-LM)",
                description = "High-precision on-device reasoning and tool-calling bundle in .litertlm format.",
                downloadUrl = "https://huggingface.co/litert-community/Qwen3-4B-Thinking-2507/resolve/main/Qwen3-4B-Thinking-2507.litertlm",
                backend = "GPU",
                status = "CATALOG"
            )
        )
    }
}
