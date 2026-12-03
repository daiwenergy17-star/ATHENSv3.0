package com.example.core.omni

import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

class ShizukuShellUserService : IShizukuShellService.Stub() {
    override fun destroy() {
        System.exit(0)
    }

    override fun executeCommand(command: String?): String {
        if (command.isNullOrBlank()) return "EXIT_CODE:-1\nCommand is blank"

        var process: Process? = null
        val output = ByteArrayOutputStream()
        val reader = try {
            val started = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            process = started
            Thread({
                runCatching {
                    started.inputStream.use { input ->
                        val buffer = ByteArray(1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            synchronized(output) {
                                val remaining = MAX_OUTPUT_BYTES - output.size()
                                if (remaining > 0) {
                                    output.write(buffer, 0, minOf(count, remaining))
                                }
                            }
                        }
                    }
                }
            }, "athens-shizuku-output").apply {
                isDaemon = true
                start()
            }
        } catch (error: Exception) {
            process?.destroyForcibly()
            return "EXIT_CODE:-1\n${error.localizedMessage ?: "Shell process failed"}"
        }

        val running = process ?: return "EXIT_CODE:-1\nShell process unavailable"
        return try {
            val completed = running.waitFor(MAX_EXECUTION_MS, TimeUnit.MILLISECONDS)
            if (!completed) {
                running.destroyForcibly()
                running.waitFor(150, TimeUnit.MILLISECONDS)
                reader.join(150)
                "EXIT_CODE:124\nCommand timed out after ${MAX_EXECUTION_MS}ms"
            } else {
                reader.join(150)
                val text = synchronized(output) {
                    output.toString(Charsets.UTF_8.name())
                }.trim()
                "EXIT_CODE:${running.exitValue()}\n$text"
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            running.destroyForcibly()
            "EXIT_CODE:130\nShell execution interrupted"
        } finally {
            if (running.isAlive) running.destroyForcibly()
        }
    }

    companion object {
        private const val MAX_EXECUTION_MS = 3_000L
        private const val MAX_OUTPUT_BYTES = 16 * 1024
    }
}
