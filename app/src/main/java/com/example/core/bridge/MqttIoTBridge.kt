package com.example.core.bridge

import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.core.network.AthensBoundedDns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.system.measureTimeMillis

data class MqttPublishRequest(
    val host: String,
    val port: Int = 1883,
    val topic: String,
    val payload: String,
    val username: String = "",
    val password: String = "",
    val qos: Int = 0,
    val useTls: Boolean = false,
    val timeoutMs: Int = 3_000
)

data class MqttPublishResult(
    val success: Boolean,
    val errorMessage: String = "",
    val durationMs: Long = 0L
) {
    fun toJson(): String = kotlinx.serialization.json.buildJsonObject {
        put("success", success)
        put("protocol", "MQTT 3.1.1")
        if (errorMessage.isNotBlank()) put("error", errorMessage)
        put("durationMs", durationMs)
    }.toString()
}

class MqttIoTBridge(private val auditLogDao: AuditLogDao) {
    suspend fun publish(request: MqttPublishRequest): MqttPublishResult = withContext(Dispatchers.IO) {
        var outcome = MqttPublishResult(success = false)
        val elapsed = measureTimeMillis {
            outcome = runCatching {
                validate(request)
                publishBlocking(request)
            }.fold(
                onSuccess = { MqttPublishResult(true) },
                onFailure = { MqttPublishResult(false, it.localizedMessage ?: "MQTT publish failed") }
            )
        }
        outcome = outcome.copy(durationMs = elapsed)
        auditLogDao.insertLog(
            AuditLogEntity(
                category = "MQTT",
                actionName = "publish_mqtt_message",
                inputPayload = "host=" + request.host + ",port=" + request.port + ",topic=" +
                    request.topic.take(120) + ",qos=" + request.qos + ",tls=" + request.useTls +
                    ",payload=[REDACTED],credentials=[REDACTED]",
                outputPayload = outcome.toJson(),
                success = outcome.success,
                durationMs = elapsed.coerceAtLeast(1L)
            )
        )
        outcome
    }

    private fun publishBlocking(request: MqttPublishRequest) {
        val timeout = request.timeoutMs
        val rawSocket = Socket()
        rawSocket.use { raw ->
            val address = AthensBoundedDns.lookup(request.host).firstOrNull()
                ?: throw UnknownHostException("No address resolved for MQTT host")
            raw.connect(InetSocketAddress(address, request.port), timeout)
            raw.soTimeout = timeout
            val socket: Socket = if (request.useTls) {
                val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(raw, request.host, request.port, true) as SSLSocket
                tls.soTimeout = timeout
                tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                tls.startHandshake()
                tls
            } else raw

            socket.use { connected ->
                val input = connected.getInputStream()
                val output = connected.getOutputStream()
                output.write(MqttPacketCodec.encodeConnect(
                    clientId = "ATHENS-" + java.util.UUID.randomUUID(),
                    username = request.username.takeIf { it.isNotBlank() },
                    password = request.password.takeIf { it.isNotEmpty() }
                ))
                output.flush()
                val connack = MqttPacketCodec.readConnack(input)
                check(connack == 0) { "MQTT broker rejected CONNECT (return code $connack)" }

                output.write(MqttPacketCodec.encodePublish(request.topic, request.payload, request.qos))
                output.flush()
                if (request.qos == 1) {
                    val ack = MqttPacketCodec.readPacket(input)
                    check(ack.first == 0x40 && ack.second.size == 2 &&
                        (ack.second[0].toInt() and 0xFF) == 0 && (ack.second[1].toInt() and 0xFF) == 1
                    ) { "Invalid MQTT PUBACK packet" }
                }
                output.write(byteArrayOf(0xE0.toByte(), 0x00))
                output.flush()
            }
        }
    }

    internal fun validate(request: MqttPublishRequest) {
        require(request.host.isNotBlank()) { "MQTT host is required" }
        require(request.port in 1..65535) { "MQTT port must be between 1 and 65535" }
        require(request.topic.isNotBlank()) { "MQTT topic is required" }
        require(request.qos in 0..1) { "Only MQTT QoS 0 and 1 are supported" }
        require(request.username.isNotBlank() || request.password.isEmpty()) { "MQTT password requires a username" }
        require(request.timeoutMs in MIN_TIMEOUT_MS..MAX_TIMEOUT_MS) {
            "MQTT timeout must be between " + MIN_TIMEOUT_MS + " and " + MAX_TIMEOUT_MS + " ms"
        }
        require(request.payload.toByteArray(Charsets.UTF_8).size <= MAX_PAYLOAD_BYTES) {
            "MQTT payload exceeds " + MAX_PAYLOAD_BYTES + " bytes"
        }
        MqttPacketCodec.validateUtf8Field(request.topic, "topic")
        MqttPacketCodec.validateUtf8Field(request.username, "username")
        MqttPacketCodec.validateUtf8Field(request.password, "password")
    }

    companion object {
        const val MIN_TIMEOUT_MS = 500
        const val MAX_TIMEOUT_MS = 3_000
        const val MAX_PAYLOAD_BYTES = 1_048_576
    }
}

internal object MqttPacketCodec {
    private const val MAX_ACK_PACKET_BYTES = 1_048_576
    fun encodeConnect(clientId: String, username: String? = null, password: String? = null): ByteArray {
        validateUtf8Field(clientId, "clientId")
        username?.let { validateUtf8Field(it, "username") }
        password?.let { validateUtf8Field(it, "password") }
        require(password == null || username != null) { "MQTT password requires username" }
        val body = ByteArrayOutputStream()
        writeUtf8(body, "MQTT")
        body.write(4)
        var flags = 0x02
        if (username != null) flags = flags or 0x80
        if (password != null) flags = flags or 0x40
        body.write(flags)
        body.write(0)
        body.write(30)
        writeUtf8(body, clientId)
        username?.let { writeUtf8(body, it) }
        password?.let { writeUtf8(body, it) }
        return frame(0x10, body.toByteArray())
    }

    fun encodePublish(topic: String, payload: String, qos: Int): ByteArray {
        require(topic.isNotBlank()) { "MQTT topic is required" }
        require(qos in 0..1) { "Only MQTT QoS 0 and 1 are supported" }
        validateUtf8Field(topic, "topic")
        val body = ByteArrayOutputStream()
        writeUtf8(body, topic)
        if (qos == 1) {
            body.write(0)
            body.write(1)
        }
        body.write(payload.toByteArray(Charsets.UTF_8))
        return frame(0x30 or (qos shl 1), body.toByteArray())
    }

    fun encodeRemainingLength(length: Int): ByteArray {
        require(length in 0..268_435_455) { "MQTT packet is too large" }
        var value = length
        val out = ByteArrayOutputStream(4)
        do {
            var digit = value % 128
            value /= 128
            if (value > 0) digit = digit or 0x80
            out.write(digit)
        } while (value > 0)
        return out.toByteArray()
    }

    fun readConnack(input: InputStream): Int {
        val packet = readPacket(input)
        require(packet.first == 0x20 && packet.second.size == 2) { "Invalid MQTT CONNACK packet" }
        return packet.second[1].toInt() and 0xFF
    }

    fun readPacket(input: InputStream): Pair<Int, ByteArray> {
        val header = input.read()
        require(header >= 0) { "MQTT broker closed the connection" }
        var multiplier = 1
        var remaining = 0
        var digit: Int
        var count = 0
        do {
            digit = input.read()
            require(digit >= 0) { "Incomplete MQTT remaining length" }
            remaining += (digit and 0x7F) * multiplier
            multiplier *= 128
            count++
            require(count <= 4) { "Malformed MQTT remaining length" }
            require(remaining <= MAX_ACK_PACKET_BYTES) { "MQTT control packet exceeds safe limit" }
        } while ((digit and 0x80) != 0)
        val body = ByteArray(remaining)
        var offset = 0
        while (offset < remaining) {
            val read = input.read(body, offset, remaining - offset)
            require(read > 0) { "Incomplete MQTT packet body" }
            offset += read
        }
        return header to body
    }

    fun validateUtf8Field(value: String, name: String) {
        require(value.toByteArray(Charsets.UTF_8).size <= 65_535) { "MQTT " + name + " exceeds 65535 UTF-8 bytes" }
        require(!value.contains('\u0000')) { "MQTT " + name + " must not contain NUL" }
    }

    private fun writeUtf8(out: OutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= 65_535) { "MQTT UTF-8 field is too long" }
        out.write((bytes.size ushr 8) and 0xFF)
        out.write(bytes.size and 0xFF)
        out.write(bytes)
    }

    private fun frame(header: Int, body: ByteArray): ByteArray =
        byteArrayOf(header.toByte()) + encodeRemainingLength(body.size) + body
}
