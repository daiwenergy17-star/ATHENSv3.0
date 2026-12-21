package com.example.core.bridge

import android.os.SystemClock
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.SovereignPreferences
import com.example.core.network.AthensBoundedDns
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.jvm.Synchronized
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets

internal fun effectiveSshTimeoutMs(timeoutMs: Long): Long =
    timeoutMs.coerceIn(250L, 60_000L)

data class SshExecutionResult(
    val success: Boolean,
    val host: String,
    val port: Int,
    val username: String,
    val command: String,
    val exitStatus: Int,
    val stdout: String,
    val stderr: String,
    val durationMs: Long,
    val errorMessage: String = ""
)

class TermuxSshBridge(
    private val preferences: SovereignPreferences,
    private val auditLogDao: AuditLogDao
) {
    suspend fun executeCommand(
        command: String,
        host: String = "",
        port: Int = 0,
        username: String = "",
        password: String = "",
        privateKey: String = "",
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): SshExecutionResult {
        val start = SystemClock.elapsedRealtime()
        val settings = preferences.currentSettings()
        val effectiveHost = host.trim().ifBlank { settings.defaultSshHost.trim() }
        val effectivePort = (if (port in 1..65535) port else settings.defaultSshPort).coerceIn(1, 65535)
        val effectiveUser = username.trim().ifBlank { settings.defaultSshUsername.trim() }
        val effectivePass = password.ifBlank { settings.defaultSshPassword }
        val effectiveKey = privateKey.trim().ifBlank { settings.defaultSshPrivateKey.trim() }
        val cleanCmd = command.trim()
        val effectiveTimeout = effectiveSshTimeoutMs(timeoutMs)

        if (effectiveHost.isBlank() || effectiveUser.isBlank() || cleanCmd.isBlank()) {
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val err = "กรุณาระบุ SSH Host, Username และ Command ให้ครบ (หรือตั้งค่า Termux/SSH Bridge ไว้ในหน้าตั้งค่า) ครับนายท่าน"
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "BRIDGE",
                    actionName = "ssh_execute",
                    inputPayload = "$effectiveUser@$effectiveHost:$effectivePort -> ${cleanCmd.take(120)}",
                    outputPayload = err,
                    success = false,
                    durationMs = duration
                )
            )
            return SshExecutionResult(
                success = false,
                host = effectiveHost,
                port = effectivePort,
                username = effectiveUser,
                command = cleanCmd,
                exitStatus = -1,
                stdout = "",
                stderr = "",
                durationMs = duration,
                errorMessage = err
            )
        }

        val result = try {
            withTimeout(effectiveTimeout) {
                withContext(Dispatchers.IO) {
                    runSshSession(
                        host = effectiveHost,
                        port = effectivePort,
                        username = effectiveUser,
                        password = effectivePass,
                        privateKey = effectiveKey,
                        command = cleanCmd,
                        timeoutMs = effectiveTimeout.toInt(),
                        startMs = start
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            SshExecutionResult(
                success = false,
                host = effectiveHost,
                port = effectivePort,
                username = effectiveUser,
                command = cleanCmd,
                exitStatus = -1,
                stdout = "",
                stderr = "",
                durationMs = duration,
                errorMessage = t.localizedMessage ?: "SSH execution failed"
            )
        }

        auditLogDao.insertLog(
            AuditLogEntity(
                category = "BRIDGE",
                actionName = "ssh_execute",
                inputPayload = "$effectiveUser@$effectiveHost:$effectivePort cmd=${cleanCmd.take(160)}",
                outputPayload = if (result.success) {
                    "exit=${result.exitStatus} ${result.stdout.take(400)}"
                } else {
                    "exit=${result.exitStatus} ${result.errorMessage.ifBlank { result.stderr }.take(400)}"
                },
                success = result.success,
                durationMs = result.durationMs
            )
        )
        return result
    }

    private fun runSshSession(
        host: String,
        port: Int,
        username: String,
        password: String,
        privateKey: String,
        command: String,
        timeoutMs: Int,
        startMs: Long
    ): SshExecutionResult {
        var session: Session? = null
        var channel: ChannelExec? = null
        return try {
            val resolvedHost = AthensBoundedDns.lookup(host).firstOrNull()?.hostAddress
                ?: throw UnknownHostException("No address resolved for SSH host")
            val jsch = JSch()
            if (privateKey.isNotBlank()) {
                jsch.addIdentity(
                    "athens-sovereign-key",
                    privateKey.toByteArray(StandardCharsets.UTF_8),
                    null,
                    if (password.isNotBlank()) password.toByteArray(StandardCharsets.UTF_8) else null
                )
            }
            session = jsch.getSession(username, resolvedHost, port).apply {
                if (password.isNotBlank() && privateKey.isBlank()) {
                    setPassword(password.toByteArray(StandardCharsets.UTF_8))
                }
                setConfig("StrictHostKeyChecking", "no")
                setConfig("PreferredAuthentications", "publickey,password,keyboard-interactive")
                setConfig("ConnectTimeout", timeoutMs.toString())
                connect(timeoutMs)
            }

            channel = (session.openChannel("exec") as ChannelExec).apply {
                setCommand(command)
                inputStream = null
            }

            val stdoutStream = ByteArrayOutputStream()
            val stderrStream = BoundedByteArrayOutputStream(MAX_OUTPUT_BYTES)
            channel.setErrStream(stderrStream, false)
            val input = channel.inputStream
            channel.connect(timeoutMs)

            val buf = ByteArray(2048)
            val deadline = SystemClock.elapsedRealtime() + timeoutMs.toLong()
            while (true) {
                while (input.available() > 0) {
                    val read = input.read(buf, 0, buf.size)
                    if (read < 0) break
                    if (stdoutStream.size() < MAX_OUTPUT_BYTES) {
                        stdoutStream.write(buf, 0, read)
                    }
                }
                if (channel.isClosed) {
                    if (input.available() > 0) continue
                    break
                }
                if (SystemClock.elapsedRealtime() > deadline) {
                    throw IllegalStateException("SSH command timed out after ${timeoutMs}ms")
                }
                Thread.sleep(50L)
            }

            val exitStatus = channel.exitStatus
            val stdout = stdoutStream.toString(StandardCharsets.UTF_8.name()).trim()
            val stderr = String(stderrStream.toByteArray(), StandardCharsets.UTF_8).trim()
            val duration = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            val ok = exitStatus == 0
            SshExecutionResult(
                success = ok,
                host = host,
                port = port,
                username = username,
                command = command,
                exitStatus = exitStatus,
                stdout = stdout,
                stderr = stderr,
                durationMs = duration,
                errorMessage = if (ok) "" else stderr.ifBlank { "SSH exited with code $exitStatus" }
            )
        } finally {
            runCatching { channel?.disconnect() }
            runCatching { session?.disconnect() }
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L
        private const val MAX_OUTPUT_BYTES = 8192
    }
}

/**
 * OutputStream that stops accepting bytes once [capacity] is reached, so a chatty
 * stderr stream cannot grow past the same memory ceiling as captured stdout.
 */
private class BoundedByteArrayOutputStream(
    private val capacity: Int
) : OutputStream() {
    private val buffer = ByteArrayOutputStream()

    @Synchronized
    override fun write(b: Int) {
        if (buffer.size() < capacity) buffer.write(b)
    }

    @Synchronized
    override fun write(b: ByteArray, off: Int, len: Int) {
        val writable = minOf(len, capacity - buffer.size())
        if (writable > 0) buffer.write(b, off, writable)
    }

    @Synchronized
    fun toByteArray(): ByteArray = buffer.toByteArray()
}
