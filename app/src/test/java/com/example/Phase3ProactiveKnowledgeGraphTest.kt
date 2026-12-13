package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.proactive.CalendarContextIngestor
import com.example.core.proactive.ProactiveAlertBus
import com.example.data.local.AthensDatabase
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3ProactiveKnowledgeGraphTest {

    private var activeDb: AthensDatabase? = null

    @Before
    fun setUp() {
        runBlocking { ProactiveAlertBus.resetForTests() }
    }

    @After
    fun tearDown() {
        runCatching { activeDb?.close() }
        activeDb = null
        runBlocking {
            ProactiveAlertBus.resetForTests()
            val app = ApplicationProvider.getApplicationContext<Context>() as? AthensApplication
            if (app != null) {
                withTimeout(5_000) { app.shutdownForTests() }
            }
        }
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun proactiveAlertBus_enforcesPerKeyCooldown() = runTest(StandardTestDispatcher()) {
        ProactiveAlertBus.resetForTests()
        try {
            assertTrue(ProactiveAlertBus.publish("battery-low-test", "Battery low", 60_000L, now = 100_000L))
            assertFalse(ProactiveAlertBus.publish("battery-low-test", "Battery low again", 60_000L, now = 120_000L))
            assertTrue(ProactiveAlertBus.publish("battery-low-test", "Battery low again", 60_000L, now = 161_000L))
        } finally {
            ProactiveAlertBus.resetForTests()
        }
    }

    @Test
    fun knowledgeGraph_upsertAndQueryReturnsRelationship() = runTest(StandardTestDispatcher()) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AthensDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .addMigrations(AthensDatabase.MIGRATION_1_2, AthensDatabase.MIGRATION_2_3, AthensDatabase.MIGRATION_3_4, AthensDatabase.MIGRATION_4_5)
            .addCallback(AthensDatabase.TOTAL_RECALL_CALLBACK)
            .build()
        activeDb = db
        try {
            val manager = TotalRecallMemoryManager(
                memoryDao = db.memoryDao(),
                auditLogDao = db.auditLogDao(),
                selfPackageName = context.packageName,
                knowledgeGraphDao = db.knowledgeGraphDao()
            )
            val result = withTimeout(5_000L) {
                manager.upsertKnowledgeRelation("ATHENS", "ASSISTANT_FOR", "นายท่าน", 0.9f)
            }
            assertTrue(result.contains("บันทึกความสัมพันธ์"))
            withTimeout(5_000L) {
                manager.upsertKnowledgeRelation("ATHENS", "ASSISTANT_FOR", "นายท่าน", 0.6f)
            }
            withTimeout(5_000L) {
                manager.upsertKnowledgeRelation("ATHENS", "USES", "ATHENS Studio", 0.8f)
            }
            val athensId = db.knowledgeGraphDao().findEntity("athens")!!.id
            val retainedRelations = db.knowledgeGraphDao().getRelations(athensId)
            assertEquals(2, retainedRelations.size)
            assertTrue(retainedRelations.any { it.relationType == "ASSISTANT_FOR" })
            assertTrue(retainedRelations.any { it.relationType == "USES" })
            val graph = manager.queryKnowledgeGraph("ATHENS")
            assertTrue(graph.contains("ATHENS"))
            assertTrue(graph.contains("นายท่าน"))
            assertTrue(graph.contains("ASSISTANT_FOR"))
        } finally {
            runCatching { db.close() }
            activeDb = null
        }
    }

    @Test
    fun knowledgeGraph_multipleEntitySummaries_useRealNewlineSeparators() = runTest(StandardTestDispatcher()) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AthensDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .addMigrations(AthensDatabase.MIGRATION_1_2, AthensDatabase.MIGRATION_2_3, AthensDatabase.MIGRATION_3_4, AthensDatabase.MIGRATION_4_5)
            .addCallback(AthensDatabase.TOTAL_RECALL_CALLBACK)
            .build()
        activeDb = db
        try {
            val manager = TotalRecallMemoryManager(
                memoryDao = db.memoryDao(),
                auditLogDao = db.auditLogDao(),
                selfPackageName = context.packageName,
                knowledgeGraphDao = db.knowledgeGraphDao()
            )
            manager.upsertKnowledgeRelation("ATHENS", "USES", "ATHENS Studio", 0.9f)
            manager.upsertKnowledgeRelation("ATHENS Studio", "RUNS_ON", "Android 17", 0.8f)

            val graph = withTimeout(5_000L) {
                manager.queryKnowledgeGraph("ATHENS", limit = 10)
            }

            assertTrue("Expected distinct entity summaries", graph.contains("\n"))
            assertFalse("Graph output must contain real line breaks, not escaped slash-n text", graph.contains("\\n"))
            assertTrue(graph.contains("ATHENS Studio"))
            assertTrue(graph.contains("Android 17"))
        } finally {
            runCatching { db.close() }
            activeDb = null
        }
    }

    @Test
    fun calendarAndLocationPermissionDenied_returnsGuidanceWithoutCrash() = runTest(StandardTestDispatcher()) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AthensDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .addCallback(AthensDatabase.TOTAL_RECALL_CALLBACK)
            .build()
        activeDb = db
        try {
            val manager = TotalRecallMemoryManager(db.memoryDao(), db.auditLogDao(), context.packageName, db.knowledgeGraphDao())
            val ingestor = CalendarContextIngestor(context, manager)
            if (!ingestor.hasCalendarPermission()) {
                val calendar = ingestor.upcomingEvents()
                assertTrue(calendar.isFailure)
                assertTrue(calendar.exceptionOrNull()?.message.orEmpty().contains("READ_CALENDAR"))
            }
            if (!ingestor.hasLocationPermission()) {
                assertTrue(ingestor.latestLocationSummary().contains("ACCESS_COARSE_LOCATION"))
            }
        } finally {
            runCatching { db.close() }
            activeDb = null
        }
    }

    @Test
    fun migration3To4_createsKnowledgeGraphTablesAndColumns() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = createMigrationHelper(context, 3)
        try {
            val db = helper.writableDatabase
            AthensDatabase.MIGRATION_3_4.migrate(db)
            assertEquals(
                listOf("id", "name", "normalizedName", "entityType", "description", "createdAt", "updatedAt"),
                columns(db, "knowledge_entities")
            )
            assertEquals(
                listOf("id", "fromEntityId", "toEntityId", "relationType", "weight", "validAt", "createdAt"),
                columns(db, "knowledge_edges")
            )
        } finally {
            helper.close()
        }
    }

    @Test
    fun migration1To4_runsCompleteMigrationChain() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = createMigrationHelper(context, 1)
        try {
            val db = helper.writableDatabase
            AthensDatabase.MIGRATION_1_2.migrate(db)
            AthensDatabase.MIGRATION_2_3.migrate(db)
            AthensDatabase.MIGRATION_3_4.migrate(db)
            assertTrue(tableExists(db, "memory_entries"))
            assertTrue(tableExists(db, "context_links"))
            assertTrue(tableExists(db, "protocols"))
            assertTrue(tableExists(db, "knowledge_entities"))
            assertTrue(tableExists(db, "knowledge_edges"))
        } finally {
            helper.close()
        }
    }

    private fun createMigrationHelper(context: Context, version: Int): SupportSQLiteOpenHelper {
        val callback = object : SupportSQLiteOpenHelper.Callback(version) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS chat_messages (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL, engineSource TEXT NOT NULL, toolCallsJson TEXT NOT NULL, latencyMs INTEGER NOT NULL, timestamp INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS local_models (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, description TEXT NOT NULL, downloadUrl TEXT NOT NULL, filePath TEXT NOT NULL, fileSizeBytes INTEGER NOT NULL, expectedSha256 TEXT NOT NULL, actualSha256 TEXT NOT NULL, backend TEXT NOT NULL, status TEXT NOT NULL, isActive INTEGER NOT NULL, errorMessage TEXT NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS audit_logs (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, category TEXT NOT NULL, actionName TEXT NOT NULL, inputPayload TEXT NOT NULL, outputPayload TEXT NOT NULL, success INTEGER NOT NULL, durationMs INTEGER NOT NULL, timestamp INTEGER NOT NULL)")
            }
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        return FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(callback)
                .build()
        )
    }

    private fun columns(db: SupportSQLiteDatabase, table: String): List<String> {
        val names = mutableListOf<String>()
        db.query("PRAGMA table_info(`$table`)").use { cursor ->
            val index = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) names += cursor.getString(index)
        }
        return names
    }

    private fun tableExists(db: SupportSQLiteDatabase, table: String): Boolean =
        db.query("SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { it.moveToFirst() }
}
