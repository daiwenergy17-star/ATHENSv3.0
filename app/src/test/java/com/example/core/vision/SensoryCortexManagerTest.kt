package com.example.core.vision

import android.content.Context
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.memory.TotalRecallMemoryManager
import com.example.data.local.AthensDatabase
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SensoryCortexManagerTest {
    private lateinit var database: AthensDatabase
    private lateinit var manager: SensoryCortexManager

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AthensDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .addCallback(AthensDatabase.TOTAL_RECALL_CALLBACK)
            .build()
        val auditDao = database.auditLogDao()
        val memoryManager = TotalRecallMemoryManager(
            memoryDao = database.memoryDao(),
            auditLogDao = auditDao,
            selfPackageName = context.packageName,
            knowledgeGraphDao = database.knowledgeGraphDao()
        )
        manager = SensoryCortexManager(auditDao, memoryManager)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun peekDoesNotConsumeAttachmentAndMatchingTimestampControlsRemoval() = runBlocking {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val attachment = try {
            withTimeout(5_000L) { manager.attachCapturedBitmap(bitmap, "CAMERA", "first frame") }
        } finally {
            bitmap.recycle()
        }
        assertEquals(attachment, manager.peekPendingAttachment())
        assertEquals(attachment, manager.peekPendingAttachment())
        assertFalse(manager.clearPendingAttachmentIfMatches(attachment.capturedAtMs + 1L))
        assertEquals(attachment, manager.peekPendingAttachment())
        assertTrue(manager.clearPendingAttachmentIfMatches(attachment.capturedAtMs))
        assertNull(manager.peekPendingAttachment())
    }

    @Test
    fun completionForOlderStreamCannotClearNewerCapturedAttachment() = runBlocking {
        val firstBitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val first = try {
            withTimeout(5_000L) { manager.attachCapturedBitmap(firstBitmap, "CAMERA", "older frame") }
        } finally {
            firstBitmap.recycle()
        }
        delay(2L)
        val secondBitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val second = try {
            withTimeout(5_000L) { manager.attachCapturedBitmap(secondBitmap, "SCREEN", "newer frame") }
        } finally {
            secondBitmap.recycle()
        }
        assertTrue(second.capturedAtMs > first.capturedAtMs)
        assertFalse(manager.clearPendingAttachmentIfMatches(first.capturedAtMs))
        assertNotNull(manager.peekPendingAttachment())
        assertEquals(second, manager.peekPendingAttachment())
        assertTrue(manager.clearPendingAttachmentIfMatches(second.capturedAtMs))
        assertNull(manager.peekPendingAttachment())
    }
}
