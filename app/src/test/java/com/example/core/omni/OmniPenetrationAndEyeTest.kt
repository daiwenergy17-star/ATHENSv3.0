package com.example.core.omni

import android.content.Context
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AthensApplication
import com.example.core.automation.CrossAppAutomationController
import com.example.core.bridge.TermuxSshBridge
import com.example.core.bridge.effectiveSshTimeoutMs
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.persona.AthensPersona
import com.example.core.proactive.ProactiveAlertBus
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.tools.SovereignToolRegistry
import com.example.core.vision.SensoryCortexManager
import com.example.data.local.AthensDatabase
import com.example.data.local.BritishWitLevel
import com.example.data.local.SovereignPreferences
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OmniPenetrationAndEyeTest {

    private lateinit var context: Context
    private lateinit var db: AthensDatabase
    private lateinit var preferences: SovereignPreferences
    private lateinit var sensoryCortexManager: SensoryCortexManager
    private val loopbackServers = mutableListOf<LoopbackHttpServer>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AthensDatabase::class.java)
            .allowMainThreadQueries()
            .addMigrations(
                AthensDatabase.MIGRATION_1_2,
                AthensDatabase.MIGRATION_2_3,
                AthensDatabase.MIGRATION_3_4,
                AthensDatabase.MIGRATION_4_5
            )
            .addCallback(AthensDatabase.TOTAL_RECALL_CALLBACK)
            .build()
        preferences = SovereignPreferences(context)
        val memoryManager = TotalRecallMemoryManager(
            memoryDao = db.memoryDao(),
            auditLogDao = db.auditLogDao(),
            selfPackageName = context.packageName,
            knowledgeGraphDao = db.knowledgeGraphDao()
        )
        sensoryCortexManager = SensoryCortexManager(
            auditLogDao = db.auditLogDao(),
            memoryManager = memoryManager
        )
        runBlocking { ProactiveAlertBus.resetForTests() }
    }

    @After
    fun tearDown() {
        loopbackServers.toList().forEach { runCatching { it.close() } }
        loopbackServers.clear()
        runCatching { db.close() }
        runBlocking {
            ProactiveAlertBus.resetForTests()
            val app = context as? AthensApplication
            if (app != null) {
                withTimeout(5_000) { app.shutdownForTests() }
            }
        }
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun loopbackHttpServer_bindsToIpv4Loopback() {
        val server = startLoopbackHttpServer {
            HttpFixture(200, "text/plain", "ipv4-loopback-ok".toByteArray(StandardCharsets.UTF_8))
        }
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", server.port), 2_000)
                socket.soTimeout = 2_000
                socket.getOutputStream().write(
                    "GET /health HTTP/1.1\\r\\nHost: 127.0.0.1\\r\\nConnection: close\\r\\n\\r\\n"
                        .toByteArray(StandardCharsets.US_ASCII)
                )
                val response = socket.getInputStream()
                    .bufferedReader(StandardCharsets.US_ASCII)
                    .readText()
                assertTrue(response.contains("ipv4-loopback-ok"))
            }
        } finally {
            server.close()
        }
    }

    @Test
    fun sshTimeout_defaultIsThreeSeconds_andExplicitLongerTimeoutIsAccepted() {
        assertEquals(3_000L, TermuxSshBridge.DEFAULT_TIMEOUT_MS)
        assertEquals(5_000L, effectiveSshTimeoutMs(5_000L))
        assertEquals(60_000L, effectiveSshTimeoutMs(90_000L))
        assertEquals(250L, effectiveSshTimeoutMs(10L))
    }

    @Test
    fun globalWeather_parsesLoopbackHttpWithoutSatelliteTelemetry() = runBlocking {
        val sampleForecastJson = """
            {
              "latitude": 13.75,
              "longitude": 100.5,
              "timezone": "Asia/Bangkok",
              "current": {
                "temperature_2m": 32.4,
                "relative_humidity_2m": 68,
                "apparent_temperature": 36.1,
                "precipitation": 0.2,
                "weather_code": 2,
                "cloud_cover": 45,
                "surface_pressure": 1009.8,
                "wind_speed_10m": 14.5,
                "wind_direction_10m": 195,
                "wind_gusts_10m": 23.0
              },
              "hourly": { "visibility": [10000.0] }
            }
        """.trimIndent()
        val parsed = GlobalWeatherClient.parseWeatherForecastResponse(sampleForecastJson, "Bangkok, Thailand")
        assertTrue(parsed.success)
        assertEquals(32.4, parsed.temperatureC, 0.01)
        assertEquals(68, parsed.humidityPercent)
        assertEquals(14.5, parsed.windSpeedKmh, 0.01)
        assertEquals(45, parsed.cloudCoverPercent)
        assertEquals("Partly cloudy", parsed.conditionLabel)

        val liveServer = startLoopbackHttpServer { path ->
            when {
                path.startsWith("/v1/search") -> HttpFixture(200, "application/json",
                    """{"results":[{"name":"Bangkok","country":"Thailand","latitude":13.75,"longitude":100.5}]}""".toByteArray())
                path.startsWith("/v1/forecast") -> HttpFixture(200, "application/json", sampleForecastJson.toByteArray())
                else -> HttpFixture(404, "text/plain", "not found".toByteArray())
            }
        }
        try {
            val client = GlobalWeatherClient(
                auditLogDao = db.auditLogDao(),
                sensoryCortexManager = sensoryCortexManager,
                geocodingBaseUrl = "http://127.0.0.1:${liveServer.port}",
                forecastBaseUrl = "http://127.0.0.1:${liveServer.port}"
            )
            val weather = client.getGlobalWeather("Bangkok")
            assertTrue(weather.errorMessage, weather.success)
            assertEquals("Bangkok, Thailand", weather.locationName)
            assertEquals(32.4, weather.temperatureC, 0.01)
            assertEquals(14.5, weather.windSpeedKmh, 0.01)
            assertEquals(45, weather.cloudCoverPercent)
            val logs = db.auditLogDao().getLatestLogs(10)
            assertTrue(logs.any { it.category == "OMNI" && it.actionName == "global_weather" && it.success })
            assertFalse(logs.any { it.category == "OMNI" && it.actionName == "satellite_layer" })
            assertEquals(null, sensoryCortexManager.snapshot.value.pendingAttachment)
        } finally {
            liveServer.close()
        }

        val errorServer = startLoopbackHttpServer { HttpFixture(500, "text/plain", "Internal Failure".toByteArray()) }
        try {
            val errClient = GlobalWeatherClient(
                auditLogDao = db.auditLogDao(),
                forecastBaseUrl = "http://127.0.0.1:${errorServer.port}"
            )
            val failed = errClient.getGlobalWeather("13.75, 100.50")
            assertFalse(failed.success)
            assertTrue(failed.errorMessage.contains("500"))
        } finally {
            errorServer.close()
        }
    }

    @Test
    fun globalWeatherTimeout_usesTwelveSecondDefaultAndFastFailureBounds() {
        assertEquals(12_000L, GlobalWeatherClient.DEFAULT_TIMEOUT_MS)
        assertEquals(250L, GlobalWeatherClient.normalizeTimeoutMs(100L))
        assertEquals(12_000L, GlobalWeatherClient.normalizeTimeoutMs(12_000L))
        assertEquals(15_000L, GlobalWeatherClient.normalizeTimeoutMs(20_000L))
    }

    @Test
    fun omniStreamHarvester_extractsMjpegAndCapturesIntoSensoryCortex() = runBlocking {
        val jpegBytes = createBitmapBytes(Bitmap.CompressFormat.JPEG)
        val mjpegPayload = buildMultipartMjpeg(jpegBytes)

        val extracted = OmniStreamHarvester.extractFirstJpegFromMjpeg(ByteArrayInputStream(mjpegPayload))
        assertNotNull(extracted)
        assertEquals(jpegBytes.size, extracted!!.size)

        val server = startLoopbackHttpServer { path ->
            when (path) {
                "/shot.jpg" -> HttpFixture(200, "image/jpeg", jpegBytes)
                "/live.mjpeg" -> HttpFixture(200, "multipart/x-mixed-replace; boundary=athensframe", mjpegPayload)
                else -> HttpFixture(503, "text/plain", "offline".toByteArray())
            }
        }
        try {
            val harvester = OmniStreamHarvester(
                preferences = preferences,
                auditLogDao = db.auditLogDao(),
                sensoryCortexManager = sensoryCortexManager
            )
            val baseUrl = "http://127.0.0.1:${server.port}"
            val cam = harvester.upsertCamera(
                name = "Front Gate",
                streamUrl = "$baseUrl/shot.jpg",
                locationTag = "Perimeter"
            )
            assertEquals(RemoteCameraKind.HTTP_SNAPSHOT, cam.kind)
            assertEquals(1, harvester.listCameras().size)

            val snapResult = harvester.captureStreamFeed("Front Gate", attachToVision = true)
            assertTrue(snapResult.errorMessage, snapResult.success)
            assertFalse(snapResult.attachedToVision)
            assertEquals(null, sensoryCortexManager.snapshot.value.pendingAttachment)

            val mjpegResult = harvester.captureStreamFeed("$baseUrl/live.mjpeg", attachToVision = true, label = "Lab MJPEG")
            assertTrue(mjpegResult.errorMessage, mjpegResult.success)
            assertEquals(RemoteCameraKind.MJPEG_STREAM, mjpegResult.sourceKind)
            assertTrue(mjpegResult.widthPx > 0)
            assertFalse(mjpegResult.attachedToVision)
            assertEquals(null, sensoryCortexManager.snapshot.value.pendingAttachment)

            val errResult = harvester.captureStreamFeed("$baseUrl/missing", attachToVision = true)
            assertFalse(errResult.success)
            assertTrue(errResult.errorMessage.contains("503"))

            assertTrue(harvester.removeCamera("Front Gate"))
            assertTrue(harvester.listCameras().isEmpty())
        } finally {
            server.close()
        }
    }

    @Test
    fun networkDiscoveryEngine_parsesArpScansLoopbackPortsAndSendsRawTcpUdp() = runBlocking {
        val arpSample = """
            IP address       HW type     Flags       HW address            Mask     Device
            192.168.1.1      0x1         0x2         aa:bb:cc:dd:ee:01     *        wlan0
            192.168.1.42     0x1         0x0         00:00:00:00:00:00     *        wlan0
            192.168.1.99     0x1         0x2         11:22:33:44:55:66     *        wlan0
        """.trimIndent()
        val arpMap = NetworkDiscoveryEngine.parseArpTableText(arpSample)
        assertEquals(2, arpMap.size)
        assertEquals("aa:bb:cc:dd:ee:01", arpMap["192.168.1.1"])
        assertFalse(arpMap.containsKey("192.168.1.42"))

        val expanded = NetworkDiscoveryEngine.expandTargetHosts("10.0.0.5, 10.0.0.9", emptyList())
        assertEquals(listOf("10.0.0.5", "10.0.0.9"), expanded)

        val engine = NetworkDiscoveryEngine(context, db.auditLogDao())

        // Bind both test servers explicitly to IPv4 loopback. getLoopbackAddress() may
        // select ::1 on Linux while the engine under test connects to 127.0.0.1.
        val loopbackV4 = InetAddress.getByName("127.0.0.1")

        // The TCP socket is bound before its worker starts; ready/handled latches confirm
        // accept readiness and full request/response completion before shutdown or assertion.
        val tcpPool = Executors.newSingleThreadExecutor()
        val tcpReady = CountDownLatch(1)
        val tcpHandled = CountDownLatch(1)
        val tcpSocket = ServerSocket().apply {
            reuseAddress = true
            soTimeout = 45_000
            bind(InetSocketAddress(loopbackV4, 0), 16)
        }
        val tcpFuture = tcpPool.submit {
            tcpReady.countDown()
            var done = false
            while (!done && !tcpSocket.isClosed) {
                runCatching {
                    tcpSocket.accept().use { conn ->
                        conn.soTimeout = 10_000
                        val req = runCatching {
                            BufferedReader(
                                InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8)
                            ).readLine()?.trim()
                        }.getOrNull()
                        if (!req.isNullOrEmpty()) {
                            runCatching {
                                conn.getOutputStream().write("ACK:$req\n".toByteArray(StandardCharsets.UTF_8))
                                conn.getOutputStream().flush()
                                runCatching { conn.shutdownOutput() }
                            }.onSuccess {
                                done = true
                                tcpHandled.countDown()
                            }
                        }
                    }
                }
            }
        }

        // UDP uses the same IPv4 loopback address with runCatching and a completion latch.
        val udpPool = Executors.newSingleThreadExecutor()
        val udpReady = CountDownLatch(1)
        val udpHandled = CountDownLatch(1)
        val udpSocket = DatagramSocket(null).apply {
            reuseAddress = true
            soTimeout = 45_000
            bind(InetSocketAddress(loopbackV4, 0))
        }
        val udpFuture = udpPool.submit {
            udpReady.countDown()
            var done = false
            while (!done && !udpSocket.isClosed) {
                runCatching {
                    val recvBuf = ByteArray(256)
                    val pkt = DatagramPacket(recvBuf, recvBuf.size)
                    udpSocket.receive(pkt)
                    val msg = "UDP_OK:" + String(pkt.data, 0, pkt.length, StandardCharsets.UTF_8)
                    val outBytes = msg.toByteArray(StandardCharsets.UTF_8)
                    udpSocket.send(DatagramPacket(outBytes, outBytes.size, pkt.address, pkt.port))
                    done = true
                    udpHandled.countDown()
                }
            }
        }

        try {
            assertTrue("TCP accept loop did not become ready", tcpReady.await(10, TimeUnit.SECONDS))
            assertTrue("UDP receive loop did not become ready", udpReady.await(10, TimeUnit.SECONDS))

            val scan = engine.scanLocalNetwork(
                targetCidrOrHost = "127.0.0.1",
                ports = listOf(tcpSocket.localPort),
                timeoutMs = 15_000L
            )
            assertTrue(scan.errorMessage, scan.success)
            assertTrue(scan.hosts.any { it.ipAddress == "127.0.0.1" && tcpSocket.localPort in it.openPorts })

            val tcpCmd = engine.sendRawSocketCommand(
                host = "127.0.0.1",
                port = tcpSocket.localPort,
                payload = "RELAY_ON\\n",
                protocol = "TCP",
                timeoutMs = 15_000L
            )
            assertTrue("TCP server did not finish handling payload", tcpHandled.await(15, TimeUnit.SECONDS))
            assertTrue(tcpCmd.errorMessage, tcpCmd.success)
            assertEquals("ACK:RELAY_ON", tcpCmd.responseText)
            tcpFuture.get(15, TimeUnit.SECONDS)

            val udpCmd = engine.sendRawSocketCommand(
                host = "127.0.0.1",
                port = udpSocket.localPort,
                payload = "PING_IOT",
                protocol = "UDP",
                timeoutMs = 15_000L
            )
            assertTrue("UDP server did not finish handling payload", udpHandled.await(15, TimeUnit.SECONDS))
            assertTrue(udpCmd.errorMessage, udpCmd.success)
            assertEquals("UDP_OK:PING_IOT", udpCmd.responseText)
            udpFuture.get(15, TimeUnit.SECONDS)

            val closedFail = engine.sendRawSocketCommand(host = "", port = 99999, payload = "X")
            assertFalse(closedFail.success)
        } finally {
            runCatching { tcpSocket.close() }
            runCatching { udpSocket.close() }
            tcpFuture.cancel(true)
            udpFuture.cancel(true)
            tcpPool.shutdownNow()
            udpPool.shutdownNow()
            tcpPool.awaitTermination(5, TimeUnit.SECONDS)
            udpPool.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun systemShellBridge_executesAndroidShLocalSocketTcpAndHandlesTimeouts() = runBlocking {
        val bridge = SystemShellBridge(preferences = preferences, auditLogDao = db.auditLogDao())

        val ok = bridge.executeCommand(command = "echo athens_omni_ok", modeRaw = "ANDROID_SH")
        assertTrue(ok.errorMessage, ok.success)
        assertEquals(ShellExecutionMode.ANDROID_SH, ok.modeUsed)
        assertEquals("athens_omni_ok", ok.stdout)

        val timedOut = bridge.executeCommand(command = "sleep 2", modeRaw = "ANDROID_SH", timeoutMs = 500L)
        assertFalse(timedOut.success)
        assertTrue(timedOut.errorMessage.contains("timed out", ignoreCase = true))

        // LocalSocket TCP daemon bridge fallback test on 127.0.0.1
        val pool = Executors.newSingleThreadExecutor()
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val fut = pool.submit {
            runCatching {
                server.accept().use { s ->
                    val cmdLine = s.getInputStream().bufferedReader().readLine().orEmpty()
                    s.getOutputStream().write("DAEMON:$cmdLine\n".toByteArray(StandardCharsets.UTF_8))
                    s.getOutputStream().flush()
                }
            }
        }
        try {
            val sockRes = bridge.executeCommand(
                command = "status",
                modeRaw = "LOCAL_SOCKET",
                tcpPort = server.localPort
            )
            assertTrue(sockRes.errorMessage, sockRes.success)
            assertEquals(ShellExecutionMode.LOCAL_SOCKET, sockRes.modeUsed)
            assertEquals("DAEMON:status", sockRes.stdout)
        } finally {
            runCatching { server.close() }
            fut.cancel(true)
            pool.shutdownNow()
        }

        // Offline SSH remote host rejection
        preferences.setSshBridgeConfig("192.168.1.90", 22, "root", "pw")
        val offlineBlocked = bridge.executeCommand(command = "ls", modeRaw = "TERMUX_SSH", offlineOnly = true)
        assertFalse(offlineBlocked.success)
        assertTrue(offlineBlocked.errorMessage.contains("Offline", ignoreCase = true))
    }

    @Test
    fun automationTapSwipeAndSovereignToolRegistryStage2Integration() = runBlocking {
        val automation = CrossAppAutomationController(context, db.auditLogDao())
        val tapUnavailable = automation.tapCoordinates(120f, 240f).getOrThrow()
        assertTrue(tapUnavailable.contains("\"available\":false"))

        val swipeUnavailable = automation.swipeGesture(100f, 800f, 100f, 200f).getOrThrow()
        assertTrue(swipeUnavailable.contains("\"available\":false"))

        val registry = SovereignToolRegistry(
            telemetryCollector = DeviceTelemetryCollector(context),
            auditLogDao = db.auditLogDao(),
            localModelDao = db.localModelDao(),
            preferences = preferences,
            context = context,
            automationController = automation,
            omniStreamHarvester = OmniStreamHarvester(preferences, db.auditLogDao(), sensoryCortexManager),
            networkDiscoveryEngine = NetworkDiscoveryEngine(context, db.auditLogDao()),
            systemShellBridge = SystemShellBridge(preferences, db.auditLogDao())
        )

        val declNames = registry.geminiToolDeclarations()
            .first().jsonObject["functionDeclarations"]!!.jsonArray
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            .toSet()

        assertTrue(declNames.contains("get_global_weather"))
        assertFalse(declNames.contains("fetch_satellite_layer"))
        assertTrue(
            declNames.containsAll(
                setOf(
                    "get_global_weather",
                    "list_remote_cameras",
                    "capture_stream_feed",
                    "scan_local_network",
                    "send_raw_socket_command",
                    "execute_system_shell",
                    "tap_screen_coordinates",
                    "swipe_screen_gesture"
                )
            )
        )

        val addCamRes = registry.executeCloudTool(
            "list_remote_cameras",
            buildJsonObject {
                put("action", "add")
                put("name", "Roof Cam")
                put("url", "http://127.0.0.1:8080/shot.jpg")
            }
        )
        assertTrue(addCamRes.success)

        val listCamOffline = registry.executeOfflineTool("list_remote_cameras", buildJsonObject {})
        assertTrue(listCamOffline.success)
        assertTrue(listCamOffline.resultJson.contains("Roof Cam"))

        val shellCloud = registry.executeCloudTool(
            "execute_system_shell",
            buildJsonObject {
                put("command", "echo tool_shell_ok")
                put("mode", "ANDROID_SH")
            }
        )
        assertTrue(shellCloud.success)
        assertTrue(shellCloud.resultJson.contains("tool_shell_ok"))

        val offlineWeatherBlocked = registry.executeOfflineTool(
            "get_global_weather",
            buildJsonObject { put("location", "Bangkok") }
        )
        assertFalse(offlineWeatherBlocked.success)
        assertTrue(offlineWeatherBlocked.resultJson.contains("Offline"))

        val cloudPersona = AthensPersona.buildSystemInstruction(BritishWitLevel.DRY_SARCASM)
        assertTrue(cloudPersona.contains("get_global_weather"))
        assertTrue(cloudPersona.contains("capture_stream_feed"))
        assertTrue(cloudPersona.contains("scan_local_network"))
        assertTrue(cloudPersona.contains("execute_system_shell"))

        val livePersona = AthensPersona.buildLiveSystemInstruction(BritishWitLevel.REFINED)
        assertTrue(livePersona.contains("tap_screen_coordinates"))
    }

    private fun createBitmapBytes(format: Bitmap.CompressFormat): ByteArray {
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.CYAN)
        return ByteArrayOutputStream().use { baos ->
            bmp.compress(format, 90, baos)
            bmp.recycle()
            baos.toByteArray()
        }
    }

    private fun buildMultipartMjpeg(jpegBytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val header = "--athensframe\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpegBytes.size}\r\n\r\n"
        out.write(header.toByteArray(StandardCharsets.US_ASCII))
        out.write(jpegBytes)
        out.write("\r\n--athensframe--\r\n".toByteArray(StandardCharsets.US_ASCII))
        return out.toByteArray()
    }

    private data class HttpFixture(
        val status: Int,
        val contentType: String,
        val body: ByteArray
    )

    private class LoopbackHttpServer(
        private val serverSocket: ServerSocket,
        private val executor: java.util.concurrent.ExecutorService
    ) : AutoCloseable {
        val port: Int = serverSocket.localPort

        override fun close() {
            runCatching { serverSocket.close() }
            executor.shutdownNow()
            runCatching { executor.awaitTermination(1, TimeUnit.SECONDS) }
        }
    }

    private fun startLoopbackHttpServer(handler: (String) -> HttpFixture): LoopbackHttpServer {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newCachedThreadPool()
        executor.submit {
            runCatching {
                while (!server.isClosed) {
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    executor.submit {
                        runCatching {
                            client.use { sock ->
                                val reader = sock.getInputStream().bufferedReader(StandardCharsets.US_ASCII)
                                val requestLine = reader.readLine().orEmpty()
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                }
                                val path = requestLine.split(' ').getOrNull(1) ?: "/"
                                val resp = handler(path)
                                val headers = buildString {
                                    append("HTTP/1.1 ${resp.status} OK\r\n")
                                    append("Content-Type: ${resp.contentType}\r\n")
                                    append("Content-Length: ${resp.body.size}\r\n")
                                    append("Connection: close\r\n\r\n")
                                }
                                val out = sock.getOutputStream()
                                out.write(headers.toByteArray(StandardCharsets.US_ASCII))
                                out.write(resp.body)
                                out.flush()
                            }
                        }
                    }
                }
            }
        }
        return LoopbackHttpServer(server, executor).also(loopbackServers::add)
    }
}
