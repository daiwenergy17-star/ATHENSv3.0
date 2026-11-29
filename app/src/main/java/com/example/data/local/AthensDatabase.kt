package com.example.data.local

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ChatMessageEntity::class,
        LocalModelEntity::class,
        AuditLogEntity::class,
        MemoryEntryEntity::class,
        ContextLinkEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AthensDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    abstract fun localModelDao(): LocalModelDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun memoryDao(): MemoryDao

    companion object {
        private const val TAG = "AthensDatabase"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `memory_entries` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `sourcePackage` TEXT NOT NULL,
                        `sourceAppLabel` TEXT NOT NULL,
                        `tags` TEXT NOT NULL,
                        `importance` INTEGER NOT NULL,
                        `contentHash` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_entries_contentHash` ON `memory_entries` (`contentHash`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_entries_createdAt` ON `memory_entries` (`createdAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_entries_sourceType` ON `memory_entries` (`sourceType`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_entries_sourcePackage` ON `memory_entries` (`sourcePackage`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `context_links` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `fromMemoryId` INTEGER NOT NULL,
                        `toMemoryId` INTEGER NOT NULL,
                        `relationType` TEXT NOT NULL,
                        `weight` REAL NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        FOREIGN KEY(`fromMemoryId`) REFERENCES `memory_entries`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`toMemoryId`) REFERENCES `memory_entries`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_context_links_fromMemoryId` ON `context_links` (`fromMemoryId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_context_links_toMemoryId` ON `context_links` (`toMemoryId`)")

                ensureFts5VirtualTableAndTriggers(db)
            }
        }

        val TOTAL_RECALL_CALLBACK: Callback = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                ensureFts5VirtualTableAndTriggers(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                ensureFts5VirtualTableAndTriggers(db)
            }
        }

        internal fun ensureFts5VirtualTableAndTriggers(db: SupportSQLiteDatabase): Boolean {
            return runCatching {
                db.execSQL(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS `memory_entries_fts`
                    USING fts5(
                        title,
                        content,
                        sourceAppLabel,
                        tags,
                        content='memory_entries',
                        content_rowid='id',
                        tokenize='unicode61'
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `memory_entries_ai` AFTER INSERT ON `memory_entries` BEGIN
                        INSERT INTO `memory_entries_fts`(rowid, title, content, sourceAppLabel, tags)
                        VALUES (new.id, new.title, new.content, new.sourceAppLabel, new.tags);
                    END
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `memory_entries_ad` AFTER DELETE ON `memory_entries` BEGIN
                        INSERT INTO `memory_entries_fts`(`memory_entries_fts`, rowid, title, content, sourceAppLabel, tags)
                        VALUES ('delete', old.id, old.title, old.content, old.sourceAppLabel, old.tags);
                    END
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `memory_entries_au` AFTER UPDATE ON `memory_entries` BEGIN
                        INSERT INTO `memory_entries_fts`(`memory_entries_fts`, rowid, title, content, sourceAppLabel, tags)
                        VALUES ('delete', old.id, old.title, old.content, old.sourceAppLabel, old.tags);
                        INSERT INTO `memory_entries_fts`(rowid, title, content, sourceAppLabel, tags)
                        VALUES (new.id, new.title, new.content, new.sourceAppLabel, new.tags);
                    END
                    """.trimIndent()
                )
                true
            }.onFailure { err ->
                Log.w(TAG, "FTS5 virtual table unavailable on this SQLite build; LIKE fallback remains active", err)
            }.getOrDefault(false)
        }

        fun build(context: Context): AthensDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                AthensDatabase::class.java,
                "athens_sovereign.db"
            )
                .addMigrations(MIGRATION_1_2)
                .addCallback(TOTAL_RECALL_CALLBACK)
                .build()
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
