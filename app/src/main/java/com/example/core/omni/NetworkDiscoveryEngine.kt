package com.example.core.omni

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.SystemClock
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.core.network.AthensBoundedDns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class NetworkDiscoveryEngine(
    private val context: Context,
    private val auditLogDao: AuditLogDao
) {
    suspend fun scanLocalNetwork(
        targetCidrOrHost: String = "",
        ports: List<Int> = DEFAULT_SCAN_PORTS,
        timeoutMs: Long = DEFAULT_SCAN_TIMEOUT_MS
    ): LanScanReport {
        val start = SystemClock.elapsedRealtime()
        val effectiveTimeout = timeoutMs.coerceIn(250L, MAX_SCAN_TIMEOUT_MS)
        val cleanTarget = targetCidrOrHost.trim()
        val cleanPorts = ports.filter { it in 1..65535 }.distinct().ifEmpty { DEFAULT_SCAN_PORTS }.take(12)

        val report = try {
            withTimeout(effectiveTimeout) {
                withContext(Dispatchers.IO) {
                    val localIps = discoverActiveLocalIpv4Addresses()
                    // Bug #6: Fail-fast on 4G / non-Wi-Fi — no local IPv4 means no LAN interface
                    if (localIps.isEmpty() && cleanTarget.isBlank()) {
                        val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                        return@withContext LanScanReport(
                            success = false,
                            localInterfaces = emptyList(),
                            scannedTarget = "no-wifi-interface",
                            hostsScannedCount = 0,
                            hosts = emptyList(),
                            durationMs = dur,
                            errorMessage = "ไม่พบ Wi-Fi / LAN interface ไม่สามารถสแกน LAN บนเครือข่ายมือถือ (4G/5G) ได้"
                        )
                    }
                    val arpEntries = readArpCache()
                    val mdnsHosts = if (cleanTarget.isBlank()) {
                        discoverMdnsHosts(minOf(1_100L, effectiveTimeout / 3))
                    } else {
                        emptyMap()
                    }

                    val candidates = LinkedHashMap<String, CandidateInfo>()
                    val explicitHosts = expandTargetHosts(cleanTarget, localIps)
                    if (cleanTarget.isNotBlank()) {
                        explicitHosts.forEach { ip ->
                            val arpMac = arpEntries[ip].orEmpty()
                            candidates[ip] = CandidateInfo(
                                ip = ip,
                                mac = arpMac,
                                source = if (arpMac.isNotEmpty()) "ARP+PROBE" else "PROBE"
                            )
                        }
                    } else {
                        arpEntries.forEach { (ip, mac) ->
                            candidates[ip] = CandidateInfo(ip = ip, mac = mac, source = "ARP")
                        }
                        mdnsHosts.forEach { (ip, pair) ->
                            val existing = candidates[ip]
                            candidates[ip] = CandidateInfo(
                                ip = ip,
                                mac = existing?.mac.orEmpty(),
                                hostName = pair.first,
                                services = pair.second,
                                source = if (existing != null) "ARP+mDNS" else "mDNS"
                            )
                        }
                        explicitHosts.forEach { ip ->
                            if (!candidates.containsKey(ip)) {
                                candidates[ip] = CandidateInfo(ip = ip, source = "PROBE")
                            }
                        }
                    }

                    val probeLimit = candidates.values.take(MAX_HOSTS_PER_SCAN)
                    val connectTimeoutMs = minOf(PORT_CONNECT_TIMEOUT_MS, effectiveTimeout.toInt().coerceAtLeast(250))
                    val semaphore = Semaphore(PROBE_CONCURRENCY)
                    val discovered = coroutineScope {
                        probeLimit.map { candidate ->
                            async {
                                semaphore.withPermit {
                                    probeHostPorts(candidate, cleanPorts, connectTimeoutMs)
                                }
                            }
                        }.awaitAll().filterNotNull()
                    }

                    val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    LanScanReport(
                        success = true,
                        localInterfaces = localIps,
                        scannedTarget = cleanTarget.ifBlank {
                            localIps.firstOrNull()?.let { "${it.substringBeforeLast('.')}.0/24" } ?: "local-arp-mdns"
                        },
                        hostsScannedCount = probeLimit.size,
                        hosts = discovered.sortedBy { it.ipAddress },
                        durationMs = dur
                    )
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            LanScanReport(
                success = false,
                scannedTarget = cleanTarget,
                durationMs = dur,
                errorMessage = "LAN scan timed out after ${effectiveTimeout}ms (${timeout.message ?: "timeout"})"
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            LanScanReport(
                success = false,
                scannedTarget = cleanTarget,
                durationMs = dur,
                errorMessage = t.localizedMessage ?: "LAN discovery failed"
            )
        }

        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "OMNI",
                    actionName = "scan_local_network",
                    inputPayload = "target=${cleanTarget.ifBlank { "auto" }} ports=${cleanPorts.joinToString(",")}".take(200),
                    outputPayload = if (report.success) {
                        "Scanned ${report.hostsScannedCount} hosts -> ${report.hosts.size} active (${report.hosts.take(4).joinToString { "${it.ipAddress}${it.openPorts}" }})"
                    } else {
                        report.errorMessage.take(360)
                    },
                    success = report.success,
                    durationMs = report.durationMs
                )
            )
        }
        return report
    }

    suspend fun sendRawSocketCommand(
        host: String,
        port: Int,
        payload: String,
        protocol: String = "TCP",
        readResponse: Boolean = true,
        timeoutMs: Long = DEFAULT_SOCKET_TIMEOUT_MS
    ): RawSocketResult {
        val start = SystemClock.elapsedRealtime()
        val cleanHost = host.trim()
        val cleanProto = protocol.trim().uppercase().ifBlank { "TCP" }
        val effectiveTimeout = timeoutMs.coerceIn(250L, MAX_SOCKET_TIMEOUT_MS)

        if (cleanHost.isBlank() || port !in 1..65535) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            return RawSocketResult(
                success = false,
                host = cleanHost,
                port = port,
                protocol = cleanProto,
                durationMs = dur,
                errorMessage = "Host หรือ Port ไม่ถูกต้องครับนายท่าน ($cleanHost:$port)"
            )
        }

        val normalizedPayload = payload.replace("\\r", "\r").replace("\\n", "\n")
        val bytesOut = normalizedPayload.toByteArray(StandardCharsets.UTF_8)

        val result = try {
            withTimeout(effectiveTimeout) {
                withContext(Dispatchers.IO) {
                    if (cleanProto == "UDP") {
                        sendUdpDatagram(cleanHost, port, bytesOut, readResponse, effectiveTimeout.toInt(), start)
                    } else {
                        sendTcpCommand(cleanHost, port, bytesOut, readResponse, effectiveTimeout.toInt(), start)
                    }
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            RawSocketResult(
                success = false,
                host = cleanHost,
                port = port,
                protocol = cleanProto,
                bytesSent = bytesOut.size,
                durationMs = dur,
                errorMessage = "Socket command timed out after ${effectiveTimeout}ms (${timeout.message ?: "timeout"})"
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            RawSocketResult(
                success = false,
                host = cleanHost,
                port = port,
                protocol = cleanProto,
                durationMs = dur,
                errorMessage = t.localizedMessage ?: "Raw socket command failed"
            )
        }

        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "OMNI",
                    actionName = "raw_socket_${cleanProto.lowercase()}",
                    inputPayload = "$cleanProto://$cleanHost:$port bytes=${bytesOut.size}".take(180),
                    outputPayload = if (result.success) {
                        "sent=${result.bytesSent}B resp=${result.responseText.take(260)}"
                    } else {
                        result.errorMessage.take(360)
                    },
                    success = result.success,
                    durationMs = result.durationMs
                )
            )
        }
        return result
    }

    private fun sendTcpCommand(
        host: String,
        port: Int,
        bytesOut: ByteArray,
        readResponse: Boolean,
        timeoutMs: Int,
        startMs: Long
    ): RawSocketResult {
        val socket = Socket()
        return try {
            val address = AthensBoundedDns.lookup(host).firstOrNull()
                ?: throw UnknownHostException("No address resolved for $host")
            socket.soTimeout = timeoutMs
            socket.connect(InetSocketAddress(address, port), timeoutMs)
            val output = socket.getOutputStream()
            if (bytesOut.isNotEmpty()) {
                output.write(bytesOut)
                output.flush()
            }
            val reply = if (readResponse) {
                runCatching {
                    val buf = ByteArray(MAX_SOCKET_READ_BYTES)
                    val read = socket.getInputStream().read(buf)
                    if (read > 0) String(buf, 0, read, StandardCharsets.UTF_8).trim() else ""
                }.getOrDefault("")
            } else {
                ""
            }
            val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            RawSocketResult(
                success = true,
                host = host,
                port = port,
                protocol = "TCP",
                bytesSent = bytesOut.size,
                responseText = reply,
                durationMs = dur
            )
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun sendUdpDatagram(
        host: String,
        port: Int,
        bytesOut: ByteArray,
        readResponse: Boolean,
        timeoutMs: Int,
        startMs: Long
    ): RawSocketResult {
        val socket = DatagramSocket()
        return try {
            socket.soTimeout = timeoutMs
            val addr = AthensBoundedDns.lookup(host).firstOrNull()
                ?: throw UnknownHostException("No address resolved for $host")
            val packet = DatagramPacket(bytesOut, bytesOut.size, addr, port)
            socket.send(packet)
            val reply = if (readResponse) {
                runCatching {
                    val recvBuf = ByteArray(MAX_SOCKET_READ_BYTES)
                    val recvPacket = DatagramPacket(recvBuf, recvBuf.size)
                    socket.receive(recvPacket)
                    String(recvPacket.data, 0, recvPacket.length, StandardCharsets.UTF_8).trim()
                }.getOrDefault("")
            } else {
                ""
            }
            val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            RawSocketResult(
                success = true,
                host = host,
                port = port,
                protocol = "UDP",
                bytesSent = bytesOut.size,
                responseText = reply,
                durationMs = dur
            )
        } finally {
            runCatching { socket.close() }
        }
    }

    private data class CandidateInfo(
        val ip: String,
        val mac: String = "",
        val hostName: String = "",
        val services: List<String> = emptyList(),
        val source: String = "PROBE"
    )

    private fun probeHostPorts(
        candidate: CandidateInfo,
        ports: List<Int>,
        connectTimeoutMs: Int
    ): DiscoveredLanHost? {
        val address = runCatching {
            AthensBoundedDns.lookup(candidate.ip).firstOrNull()
        }.getOrNull() ?: return null
        val openPorts = mutableListOf<Int>()
        val services = candidate.services.toMutableSet()
        for (port in ports) {
            val socket = Socket()
            val connected = try {
                socket.connect(InetSocketAddress(address, port), connectTimeoutMs)
                true
            } catch (_: Throwable) {
                false
            } finally {
                runCatching { socket.close() }
            }
            if (connected) {
                openPorts += port
                inferServiceName(port)?.let { services += it }
            }
        }
        if (openPorts.isEmpty() && candidate.source == "PROBE") {
            return null
        }
        return DiscoveredLanHost(
            ipAddress = candidate.ip,
            hostName = candidate.hostName,
            macAddress = candidate.mac,
            openPorts = openPorts,
            detectedServices = services.toList(),
            discoverySource = candidate.source
        )
    }

    private suspend fun discoverMdnsHosts(windowMs: Long): Map<String, Pair<String, List<String>>> {
        val nsdManager = runCatching {
            context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        }.getOrNull() ?: return emptyMap()

        val found = ConcurrentHashMap<String, Pair<String, MutableList<String>>>()
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()
        val serviceTypes = listOf("_http._tcp.", "_rtsp._tcp.", "_ssh._tcp.")

        for (svcType in serviceTypes) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String?) = Unit
                override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                    val name = serviceInfo?.serviceName.orEmpty()
                    if (name.isNotBlank()) {
                        @Suppress("DEPRECATION")
                        runCatching {
                            nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) = Unit
                                override fun onServiceResolved(resolved: NsdServiceInfo?) {
                                    @Suppress("DEPRECATION")
                                    val ip = resolved?.host?.hostAddress ?: return
                                    val entry = found.getOrPut(ip) {
                                        resolved.serviceName to Collections.synchronizedList(mutableListOf())
                                    }
                                    entry.second += "$svcType:${resolved.port}"
                                }
                            })
                        }
                    }
                }
                override fun onServiceLost(serviceInfo: NsdServiceInfo?) = Unit
                override fun onDiscoveryStopped(serviceType: String?) = Unit
                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
            }
            val started = runCatching {
                nsdManager.discoverServices(svcType, NsdManager.PROTOCOL_DNS_SD, listener)
                true
            }.getOrDefault(false)
            if (started) listeners += listener
        }

        try {
            if (listeners.isNotEmpty()) delay(windowMs)
        } finally {
            listeners.forEach { listener ->
                runCatching { nsdManager.stopServiceDiscovery(listener) }
            }
        }
        return found.mapValues { (_, pair) -> pair.first to pair.second.distinct() }
    }

    companion object {
        const val DEFAULT_SCAN_TIMEOUT_MS = 5_000L
        const val MAX_SCAN_TIMEOUT_MS = 30_000L
        const val DEFAULT_SOCKET_TIMEOUT_MS = 15_000L
        const val MAX_SOCKET_TIMEOUT_MS = 30_000L
        private const val PORT_CONNECT_TIMEOUT_MS = 1_500
        private const val PROBE_CONCURRENCY = 20
        private const val MAX_HOSTS_PER_SCAN = 48
        private const val MAX_SOCKET_READ_BYTES = 4096

        val DEFAULT_SCAN_PORTS = listOf(22, 80, 443, 554, 1883, 8000, 8022, 8080, 8123, 11434)

        internal fun inferServiceName(port: Int): String? = when (port) {
            22 -> "SSH"
            80 -> "HTTP"
            443 -> "HTTPS"
            554 -> "RTSP Camera"
            1883 -> "MQTT Broker"
            5000 -> "Bridge/API"
            8000, 8080 -> "HTTP/Stream"
            8022 -> "Termux SSH"
            8123 -> "Home Assistant"
            11434 -> "Ollama GPU"
            else -> null
        }

        internal fun discoverActiveLocalIpv4Addresses(): List<String> = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces())
                .asSequence()
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .flatMap { Collections.list(it.inetAddresses).asSequence() }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
                .distinct()
                .toList()
        }.getOrDefault(emptyList())

        internal fun readArpCache(): Map<String, String> = runCatching {
            val file = File("/proc/net/arp")
            if (!file.exists() || !file.canRead()) return emptyMap()
            parseArpTableText(file.readText())
        }.getOrDefault(emptyMap())

        internal fun parseArpTableText(raw: String): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            raw.lines().drop(1).forEach { line ->
                val cols = line.trim().split(Regex("\\s+"))
                if (cols.size >= 4) {
                    val ip = cols[0]
                    val mac = cols[3]
                    if (ip.count { it == '.' } == 3 && mac != "00:00:00:00:00:00") {
                        map[ip] = mac
                    }
                }
            }
            return map
        }

        internal fun expandTargetHosts(rawTarget: String, localIps: List<String>): List<String> {
            if (rawTarget.isNotBlank()) {
                val out = LinkedHashSet<String>()
                rawTarget.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { token ->
                    if (token.endsWith("/24")) {
                        val prefix = token.removeSuffix("/24").substringBeforeLast('.')
                        if (prefix.count { it == '.' } == 2) {
                            listOf(1, 2, 10, 20, 50, 100, 101, 102, 150, 200, 254).forEach { host ->
                                out += "$prefix.$host"
                            }
                            for (i in 1..32) out += "$prefix.$i"
                        }
                    } else if (token.count { it == '.' } == 2) {
                        for (i in 1..32) out += "$token.$i"
                    } else {
                        out += token
                    }
                }
                return out.take(MAX_HOSTS_PER_SCAN)
            }
            val firstIp = localIps.firstOrNull() ?: return listOf("127.0.0.1")
            val prefix = firstIp.substringBeforeLast('.')
            val out = LinkedHashSet<String>()
            listOf(1, 2, 10, 20, 50, 100, 101, 102, 150, 200, 254).forEach { out += "$prefix.$it" }
            for (i in 1..24) out += "$prefix.$i"
            return out.take(MAX_HOSTS_PER_SCAN)
        }
    }
}
