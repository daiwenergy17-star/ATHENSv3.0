package com.example.core.omni

import java.io.BufferedReader
import java.io.InputStreamReader

class ShizukuShellUserService : IShizukuShellService.Stub() {
    override fun destroy() {
        System.exit(0)
    }

    override fun executeCommand(command: String?): String {
        if (command.isNullOrBlank()) return "EXIT_CODE:-1\nCommand is blank"
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = BufferedReader(InputStreamReader(process.inputStream)).readText()
            val exitCode = process.waitFor()
            "EXIT_CODE:$exitCode\n$output"
        } catch (e: Exception) {
            "EXIT_CODE:-1\nException: ${e.message}"
        }
    }
}
