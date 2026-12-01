package com.example.data.local

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.core.protocol.ProtocolActionType
import com.example.core.protocol.ProtocolJsonCodec
import com.example.core.protocol.ProtocolStep

@Database(
    entities = [
        ChatMessageEntity::class,
        LocalModelEntity::class,
        AuditLogEntity::class,
        MemoryEntryEntity::class,
        ContextLinkEntity::class,
        ProtocolEntity::class,
        KnowledgeEntity::class,
        KnowledgeEdgeEntity::class,
        PluginEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class AthensDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    abstract fun localModelDao(): LocalModelDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun memoryDao(): MemoryDao
    abstract fun protocolDao(): ProtocolDao
    abstract fun knowledgeGraphDao(): KnowledgeGraphDao
    abstract fun pluginDao(): PluginDao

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

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `protocols` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `aliases` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `stepsJson` TEXT NOT NULL,
                        `runConcurrently` INTEGER NOT NULL,
                        `speakSummary` INTEGER NOT NULL,
                        `iconKey` TEXT NOT NULL,
                        `isPinned` INTEGER NOT NULL,
                        `isBuiltIn` INTEGER NOT NULL,
                        `lastExecutedAt` INTEGER NOT NULL,
                        `lastResultSummary` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_protocols_isPinned` ON `protocols` (`isPinned`)")
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `knowledge_entities` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `normalizedName` TEXT NOT NULL,
                        `entityType` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                """.trimIndent())
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_knowledge_entities_normalizedName` ON `knowledge_entities` (`normalizedName`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_knowledge_entities_entityType` ON `knowledge_entities` (`entityType`)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `knowledge_edges` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `fromEntityId` TEXT NOT NULL,
                        `toEntityId` TEXT NOT NULL,
                        `relationType` TEXT NOT NULL,
                        `weight` REAL NOT NULL,
                        `validAt` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        FOREIGN KEY(`fromEntityId`) REFERENCES `knowledge_entities`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`toEntityId`) REFERENCES `knowledge_entities`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_knowledge_edges_fromEntityId` ON `knowledge_edges` (`fromEntityId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_knowledge_edges_toEntityId` ON `knowledge_edges` (`toEntityId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_knowledge_edges_relationType` ON `knowledge_edges` (`relationType`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_knowledge_edges_fromEntityId_toEntityId_relationType` ON `knowledge_edges` (`fromEntityId`, `toEntityId`, `relationType`)")
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `plugins` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `endpointOrPath` TEXT NOT NULL,
                        `authHeaderOrEnvJson` TEXT NOT NULL,
                        `toolManifestJson` TEXT NOT NULL,
                        `isEnabled` INTEGER NOT NULL,
                        `installedAt` INTEGER NOT NULL,
                        `lastInvokedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_plugins_sourceType` ON `plugins` (`sourceType`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_plugins_isEnabled` ON `plugins` (`isEnabled`)")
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

        internal fun supportsSqliteFts5(db: SupportSQLiteDatabase): Boolean {
            return runCatching {
                db.query("PRAGMA compile_options").use { cursor ->
                    while (cursor.moveToNext()) {
                        val option = cursor.getString(0).orEmpty()
                        if (option.equals("ENABLE_FTS5", ignoreCase = true) ||
                            option.equals("SQLITE_ENABLE_FTS5", ignoreCase = true)
                        ) {
                            return@runCatching true
                        }
                    }
                    false
                }
            }.getOrDefault(false)
        }

        internal fun ensureFts5VirtualTableAndTriggers(db: SupportSQLiteDatabase): Boolean {
            if (!supportsSqliteFts5(db)) {
                Log.i(TAG, "SQLite FTS5 compile option absent; using LIKE/token Total Recall search.")
                return false
            }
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
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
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

        val defaultProtocols: List<ProtocolEntity> by lazy {
            listOf(
                ProtocolEntity(
                    id = "morning_briefing",
                    name = "Morning Briefing",
                    aliases = "morning,morning briefing,สรุปเช้า,เช็กยามเช้า,เริ่มวันใหม่",
                    description = "ตรวจเช็ก Telemetry เครื่อง, เวลาปัจจุบัน, แจ้งเตือน/บริบทล่าสุดจาก Total Recall และอ่านสรุปด้วยเสียง",
                    stepsJson = ProtocolJsonCodec.encodeSteps(
                        listOf(
                            ProtocolStep(type = ProtocolActionType.TELEMETRY, label = "Check Hardware Telemetry"),
                            ProtocolStep(type = ProtocolActionType.DATETIME, label = "Check Local Clock"),
                            ProtocolStep(type = ProtocolActionType.RECALL_DIGEST, label = "Scan Total Recall Context", queryOrTopic = ""),
                            ProtocolStep(type = ProtocolActionType.SPEAK_SUMMARY, label = "Read Morning Briefing")
                        )
                    ),
                    runConcurrently = true,
                    speakSummary = true,
                    iconKey = "bolt",
                    isPinned = true,
                    isBuiltIn = true
                ),
                ProtocolEntity(
                    id = "focus_vibes",
                    name = "Focus Vibes",
                    aliases = "focus,deep focus,โหมดโฟกัส,เปิดเพลงทำงาน,focus vibes",
                    description = "เช็กความพร้อมเครื่อง เปิดเพลย์ลิสต์ Focus บน YouTube Music และรายงานยืนยันด้วยเสียง",
                    stepsJson = ProtocolJsonCodec.encodeSteps(
                        listOf(
                            ProtocolStep(type = ProtocolActionType.TELEMETRY, label = "Check Device Readiness"),
                            ProtocolStep(
                                type = ProtocolActionType.YOUTUBE_MUSIC,
                                label = "Launch Focus Playlist",
                                queryOrTopic = "Deep Focus Instrumental",
                                isPlaylist = true
                            ),
                            ProtocolStep(type = ProtocolActionType.SPEAK_SUMMARY, label = "Voice Confirmation")
                        )
                    ),
                    runConcurrently = false,
                    speakSummary = true,
                    iconKey = "music",
                    isPinned = true,
                    isBuiltIn = true
                ),
                ProtocolEntity(
                    id = "system_sweep",
                    name = "System Sweep",
                    aliases = "sweep,system sweep,diagnostics,ตรวจระบบ,เช็กสถานะระบบ",
                    description = "ตรวจ Telemetry, สถานะ AMMS/Gemini และบริบทล่าสุดพร้อมกันในรอบเดียว",
                    stepsJson = ProtocolJsonCodec.encodeSteps(
                        listOf(
                            ProtocolStep(type = ProtocolActionType.TELEMETRY, label = "Hardware Diagnostics"),
                            ProtocolStep(type = ProtocolActionType.MODEL_STATUS, label = "AI Router & AMMS Status"),
                            ProtocolStep(type = ProtocolActionType.RECALL_DIGEST, label = "Recent Memory Scan"),
                            ProtocolStep(type = ProtocolActionType.SPEAK_SUMMARY, label = "Voice Diagnostics Report")
                        )
                    ),
                    runConcurrently = true,
                    speakSummary = true,
                    iconKey = "radar",
                    isPinned = true,
                    isBuiltIn = true
                )
            )
        }
    }
}
