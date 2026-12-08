package com.example.core.ai

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.telemetry.ResourceGuard
import com.example.core.tools.SovereignToolRegistry
import com.example.data.local.AthensDatabase
import com.example.data.local.LocalModelEntity
import com.example.data.local.SovereignPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.ServerSocket
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AmmsModelManagerAtomicDownloadTest {
    private lateinit var context: Context
    private lateinit var database: AthensDatabase
    private lateinit var manager: AmmsModelManager
    private lateinit var testScope: CoroutineScope
    private val servers = mutableListOf<ServerSocket>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        database = Room.inMemoryDatabaseBuilder(context, AthensDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .addCallback(AthensDatabase.TOTAL_RECALL_CALLBACK)
            .build()

        val telemetry = DeviceTelemetryCollector(context)
        val resourceGuard = ResourceGuard(telemetry)
        val registry = SovereignToolRegistry(
            telemetryCollector = telemetry,
            auditLogDao = database.auditLogDao(),
            localModelDao = database.localModelDao(),
            preferences = SovereignPreferences(context)
        )
        manager = AmmsModelManager(
            context = context,
            localModelDao = database.localModelDao(),
            auditLogDao = database.auditLogDao(),
            resourceGuard = resourceGuard,
            localInferenceEngine = LocalInferenceEngine(resourceGuard, registry)
        )
        manager.httpClientOverrideForTests = OkHttpClient.Builder().build()
    }

    @After
    fun tearDown() {
        testScope.cancel()
        servers.forEach { runCatching { it.close() } }
        servers.clear()
        runCatching { manager.httpClientOverrideForTests?.dispatcher?.executorService?.shutdown() }
        runCatching { database.close() }
    }

    @Test
    fun shaMismatchKeepsPreviouslyVerifiedModelFileAndCleansTemporaryFile() = runBlocking {
        val payload = "new-model-payload".toByteArray(StandardCharsets.UTF_8)
        val server = serveOnce(200, payload)
        val destination = seedVerifiedModel("existing-model", "previous-verified-model")

        val result = withTimeout(5_000L) {
            manager.downloadAndVerifyModel(
                modelId = "existing-model",
                downloadUrl = "http://127.0.0.1:${server.localPort}/model",
                expectedSha256 = "0".repeat(64)
            )
        }

        assertTrue(result.isFailure)
        assertEquals("previous-verified-model", destination.readText())
        val stored = database.localModelDao().getModelById("existing-model")!!
        assertEquals("VERIFIED", stored.status)
        assertEquals(destination.absolutePath, stored.filePath)
        assertFalse(manager.modelsDir.listFiles().orEmpty().any { it.name.endsWith(".part") })
    }

    @Test
    fun httpFailureKeepsPreviouslyVerifiedModelFileAndCleansTemporaryFile() = runBlocking {
        val server = serveOnce(503, "temporarily unavailable".toByteArray(StandardCharsets.UTF_8))
        val destination = seedVerifiedModel("existing-model", "previous-verified-model")

        val result = withTimeout(5_000L) {
            manager.downloadAndVerifyModel(
                modelId = "existing-model",
                downloadUrl = "http://127.0.0.1:${server.localPort}/model",
                expectedSha256 = ""
            )
        }

        assertTrue(result.isFailure)
        assertEquals("previous-verified-model", destination.readText())
        val stored = database.localModelDao().getModelById("existing-model")!!
        assertEquals("VERIFIED", stored.status)
        assertEquals(destination.absolutePath, stored.filePath)
        assertFalse(manager.modelsDir.listFiles().orEmpty().any { it.name.endsWith(".part") })
    }

    private fun seedVerifiedModel(modelId: String, originalContents: String): java.io.File {
        val destination = java.io.File(manager.modelsDir, "$modelId.litertlm")
        destination.writeText(originalContents)
        runBlocking {
            database.localModelDao().upsertModel(
                LocalModelEntity(
                    id = modelId,
                    name = "Existing verified model",
                    description = "Regression fixture",
                    filePath = destination.absolutePath,
                    fileSizeBytes = destination.length(),
                    actualSha256 = "previous-sha",
                    status = "VERIFIED"
                )
            )
        }
        return destination
    }

    private fun serveOnce(statusCode: Int, body: ByteArray): ServerSocket {
        val server = ServerSocket(0)
        servers += server
        Thread {
            try {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (reader.readLine()?.isNotEmpty() == true) Unit
                    val reason = if (statusCode == 200) "OK" else "Service Unavailable"
                    val headers = "HTTP/1.1 $statusCode $reason\\r\\n" +
                        "Content-Length: ${body.size}\\r\\n" +
                        "Connection: close\\r\\n\\r\\n"
                    socket.getOutputStream().apply {
                        write(headers.toByteArray(StandardCharsets.UTF_8))
                        write(body)
                        flush()
                    }
                }
            } catch (_: IOException) {
                // The test closes the server socket during teardown.
            }
        }.apply {
            isDaemon = true
            start()
        }
        return server
    }
}
