package com.example.core.omni

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.SystemClock
import com.example.core.bridge.TermuxSshBridge
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.SovereignPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

internal object BoundedProcessStreamDrainer {
    fun start(
        stream: java.io.InputStream,
        output: ByteArrayOutputStream,
        limit: Int,
        threadName: String
    ): Thread = Thread({
        runCatching {
            stream.use { input ->
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    synchronized(output) {
                        val remaining = limit - output.size()
                        if (remaining > 0) {
                            output.write(buffer, 0, minOf(count, remaining))
                        }
                    }
                }
            }
        }
    }, threadName).apply {
        isDaemon = true
        start()
    }

    fun text(output: ByteArrayOutputStream): String = synchronized(output) {
        output.toString(StandardCharsets.UTF_8.name()).trim()
    }

    fun join(reader: Thread, timeoutMs: Long = 150L) {
        try {
            reader.join(timeoutMs)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    fun close(process: Process) {
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
    }
}

class SystemShellBridge(
    private val preferences: SovereignPreferences,
    private val auditLogDao: AuditLogDao,
    private val termuxSshBridge: TermuxSshBridge? = null
) {
    suspend fun executeCommand(
        command: String,
        modeRaw: String = "AUTO",
        socketName: String = "",
        tcpPort: Int = 0,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        offlineOnly: Boolean = false
    ): SystemShellResult {
        val start = SystemClock.elapsedRealtime()
        val cleanCmd = command.trim()
        val requestedMode = ShellExecutionMode.fromString(modeRaw)
        val effectiveTimeout = timeoutMs.coerceIn(250L, 60_000L)

        if (cleanCmd.isBlank()) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            return SystemShellResult(
                success = false,
                modeUsed = requestedMode,
                command = "",
                durationMs = dur,
                errorMessage = "คำสั่ง Shell ว่างเปล่าครับนายท่าน"
            )
        }

        val resolvedMode = when (requestedMode) {
            ShellExecutionMode.AUTO -> {
                val settings = preferences.currentSettings()
                when {
                    socketName.isNotBlank() || tcpPort in 1..65535 -> ShellExecutionMode.LOCAL_SOCKET
                    !offlineOnly && settings.hasBridgeSshDefaults && termuxSshBridge != null -> ShellExecutionMode.TERMUX_SSH
                    else -> ShellExecutionMode.ANDROID_SH
                }
            }
            else -> requestedMode
        }

        if (offlineOnly && resolvedMode == ShellExecutionMode.TERMUX_SSH) {
            val host = preferences.currentSettings().defaultSshHost.ifBlank { "127.0.0.1" }
            if (host != "127.0.0.1" && !host.equals("localhost", ignoreCase = true)) {
                val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                return SystemShellResult(
                    success = false,
                    modeUsed = resolvedMode,
                    command = cleanCmd,
                    durationMs = dur,
                    errorMessage = "Remote SSH Shell disabled in Offline mode"
                )
            }
        }

        val result = try {
            withTimeout(effectiveTimeout) {
                val shizukuOutput = if (
                    requestedMode == ShellExecutionMode.AUTO &&
                    socketName.isBlank() &&
                    tcpPort !in 1..65535 &&
                    ShizukuUid2000Bridge.isReady()
                ) {
                    withContext(Dispatchers.IO) {
                        ShizukuUid2000Bridge.executeCommand(cleanCmd, effectiveTimeout)
                    }
                } else null

                if (shizukuOutput != null) {
                    val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    val firstLine = shizukuOutput.lineSequence().firstOrNull().orEmpty()
                    val hasExitHeader = firstLine.startsWith("EXIT_CODE:")
                    val exitCode = if (hasExitHeader) {
                        firstLine.removePrefix("EXIT_CODE:").trim().toIntOrNull() ?: 0
                    } else 0
                    val body = if (hasExitHeader) {
                        shizukuOutput.substringAfter('\n', "").trim()
                    } else shizukuOutput.trim()
                    SystemShellResult(
                        success = exitCode == 0,
                        modeUsed = ShellExecutionMode.ANDROID_SH,
                        command = cleanCmd,
                        exitCode = exitCode,
                        stdout = body,
                        stderr = if (exitCode == 0) "" else body,
                        durationMs = dur,
                        errorMessage = if (exitCode == 0) "" else "Shizuku UID 2000 exit code $exitCode"
                    )
                } else {
                    when (resolvedMode) {
                        ShellExecutionMode.LOCAL_SOCKET -> withContext(Dispatchers.IO) {
                            executeViaLocalSocket(cleanCmd, socketName, tcpPort, effectiveTimeout.toInt(), start)
                        }
                        ShellExecutionMode.TERMUX_SSH -> executeViaTermuxSsh(cleanCmd, effectiveTimeout, start)
                        ShellExecutionMode.ANDROID_SH, ShellExecutionMode.AUTO -> withContext(Dispatchers.IO) {
                            executeViaAndroidShell(cleanCmd, effectiveTimeout, start)
                        }
                    }
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            SystemShellResult(
                success = false,
                modeUsed = resolvedMode,
                command = cleanCmd,
                durationMs = dur,
                errorMessage = "System shell timed out after ${effectiveTimeout}ms (${timeout.message ?: "timeout"})"
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            SystemShellResult(
                success = false,
                modeUsed = resolvedMode,
                command = cleanCmd,
                durationMs = dur,
                errorMessage = t.localizedMessage ?: "System shell execution failed"
            )
        }

        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "OMNI",
                    actionName = "system_shell_${result.modeUsed.name.lowercase()}",
                    inputPayload = cleanCmd.take(200),
                    outputPayload = if (result.success) {
                        "exit=${result.exitCode} ${result.stdout.take(400)}"
                    } else {
                        "exit=${result.exitCode} ${result.errorMessage.ifBlank { result.stderr }.take(400)}"
                    },
                    success = result.success,
                    durationMs = result.durationMs
                )
            )
        }
        return result
    }

    private fun executeViaLocalSocket(
        command: String,
        socketName: String,
        tcpPort: Int,
        timeoutMs: Int,
        startMs: Long
    ): SystemShellResult {
        if (tcpPort in 1..65535) {
            val socket = Socket()
            return try {
                socket.soTimeout = timeoutMs
                socket.connect(InetSocketAddress("127.0.0.1", tcpPort), timeoutMs)
                val out = socket.getOutputStream()
                out.write((command.trimEnd('\n') + "\n").toByteArray(StandardCharsets.UTF_8))
                out.flush()
                runCatching { socket.shutdownOutput() }
                val stdout = socket.getInputStream().readBytesBounded(MAX_OUTPUT_BYTES)
                val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                SystemShellResult(
                    success = true,
                    modeUsed = ShellExecutionMode.LOCAL_SOCKET,
                    command = command,
                    exitCode = 0,
                    stdout = stdout,
                    durationMs = dur
                )
            } finally {
                runCatching { socket.close() }
            }
        }

        val targetSocket = socketName.trim().ifBlank { DEFAULT_ABSTRACT_SOCKET }
        val localSocket = LocalSocket()
        return try {
            val namespace = if (targetSocket.startsWith("/")) {
                LocalSocketAddress.Namespace.FILESYSTEM
            } else {
                LocalSocketAddress.Namespace.ABSTRACT
            }
            localSocket.soTimeout = timeoutMs
            localSocket.connect(LocalSocketAddress(targetSocket, namespace))
            localSocket.outputStream.write((command.trimEnd('\n') + "\n").toByteArray(StandardCharsets.UTF_8))
            localSocket.outputStream.flush()
            runCatching { localSocket.shutdownOutput() }
            val stdout = localSocket.inputStream.readBytesBounded(MAX_OUTPUT_BYTES)
            val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            SystemShellResult(
                success = true,
                modeUsed = ShellExecutionMode.LOCAL_SOCKET,
                command = command,
                exitCode = 0,
                stdout = stdout,
                durationMs = dur
            )
        } finally {
            runCatching { localSocket.close() }
        }
    }

    private suspend fun executeViaTermuxSsh(
        command: String,
        timeoutMs: Long,
        startMs: Long
    ): SystemShellResult {
        val bridge = termuxSshBridge ?: return SystemShellResult(
            success = false,
            modeUsed = ShellExecutionMode.TERMUX_SSH,
            command = command,
            durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L),
            errorMessage = "TermuxSshBridge is not initialized"
        )
        val settings = preferences.currentSettings()
        val host = settings.defaultSshHost.ifBlank { "127.0.0.1" }
        val port = if (settings.defaultSshHost.isBlank()) 8022 else settings.defaultSshPort
        val res = bridge.executeCommand(
            command = command,
            host = host,
            port = port,
            username = settings.defaultSshUsername,
            password = settings.defaultSshPassword,
            privateKey = settings.defaultSshPrivateKey,
            timeoutMs = timeoutMs
        )
        return SystemShellResult(
            success = res.success,
            modeUsed = ShellExecutionMode.TERMUX_SSH,
            command = command,
            exitCode = res.exitStatus,
            stdout = res.stdout,
            stderr = res.stderr,
            durationMs = res.durationMs,
            errorMessage = res.errorMessage
        )
    }

    private fun executeViaAndroidShell(
        command: String,
        timeoutMs: Long,
        startMs: Long
    ): SystemShellResult {
        val shellBinary = resolveShellBinary()
        val process = ProcessBuilder(shellBinary, "-c", command)
            .redirectErrorStream(false)
            .start()
        val stdoutBuffer = ByteArrayOutputStream()
        val stderrBuffer = ByteArrayOutputStream()
        val stdoutReader = BoundedProcessStreamDrainer.start(
            process.inputStream, stdoutBuffer, MAX_OUTPUT_BYTES, "athens-shell-stdout"
        )
        val stderrReader = BoundedProcessStreamDrainer.start(
            process.errorStream, stderrBuffer, MAX_OUTPUT_BYTES, "athens-shell-stderr"
        )
        return try {
            val finished = process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { process.destroyForcibly() }
                runCatching { process.waitFor(150L, java.util.concurrent.TimeUnit.MILLISECONDS) }
                BoundedProcessStreamDrainer.join(stdoutReader, 150L)
                BoundedProcessStreamDrainer.join(stderrReader, 150L)
                val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                return SystemShellResult(
                    success = false,
                    modeUsed = ShellExecutionMode.ANDROID_SH,
                    command = command,
                    exitCode = -1,
                    durationMs = dur,
                    errorMessage = "Shell command timed out after ${timeoutMs}ms"
                )
            }
            BoundedProcessStreamDrainer.join(stdoutReader, 500L)
            BoundedProcessStreamDrainer.join(stderrReader, 500L)
            val stdout = BoundedProcessStreamDrainer.text(stdoutBuffer)
            val stderr = BoundedProcessStreamDrainer.text(stderrBuffer)
            val exit = process.exitValue()
            val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            SystemShellResult(
                success = exit == 0,
                modeUsed = ShellExecutionMode.ANDROID_SH,
                command = command,
                exitCode = exit,
                stdout = stdout,
                stderr = stderr,
                durationMs = dur,
                errorMessage = if (exit == 0) "" else stderr.ifBlank { "Shell exited with code $exit" }
            )
        } finally {
            runCatching { process.destroyForcibly() }
            BoundedProcessStreamDrainer.close(process)
            BoundedProcessStreamDrainer.join(stdoutReader, 150L)
            BoundedProcessStreamDrainer.join(stderrReader, 150L)
        }
    }

    private fun resolveShellBinary(): String {
        val androidSh = java.io.File("/system/bin/sh")
        if (androidSh.exists() && androidSh.canExecute()) return androidSh.absolutePath
        val linuxSh = java.io.File("/bin/sh")
        if (linuxSh.exists() && linuxSh.canExecute()) return linuxSh.absolutePath
        return "sh"
    }

    private fun java.io.InputStream.readBytesBounded(limit: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        var total = 0
        while (total < limit) {
            val n = read(buf, 0, minOf(buf.size, limit - total))
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toString(StandardCharsets.UTF_8.name()).trim()
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 15_000L
        const val DEFAULT_ABSTRACT_SOCKET = "athens_termux_bridge"
        private const val MAX_OUTPUT_BYTES = 8192
    }
}
