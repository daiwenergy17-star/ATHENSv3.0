package com.example.core.omni

import android.content.Context
import android.util.Log

class RootEscalationEngine(private val context: Context? = null) {

    companion object {
        private const val TAG = "RootEscalationEngine"
    }

    /**
     * Executes a command with iterative fallback across Tiers:
     * Tier 1 -> Tier 2 (Shizuku UID 2000 UserService -> Termux SSH -> Local sh) -> Tier 3 Root -> Tier 4 Remote
     */
    fun execute(command: String, timeoutMs: Long = 10000L): ExecutionResult {
        // Try Tier 2: Shizuku UID 2000 Bridge if context is available and Shizuku is ready
        if (context != null) {
            try {
                val bridge = ShizukuUid2000Bridge(context.packageName)
                if (bridge.pingBinder() && bridge.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    val result = bridge.execute(command, timeoutMs)
                    if (result != null) {
                        Log.i(TAG, "Executed successfully via Shizuku UID 2000 UserService")
                        return ExecutionResult(true, result, 2, "Shizuku UID 2000")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Shizuku execution failed, falling back to standard Tier 2 shell: ${e.message}")
            }
        }

        // Fallback to standard local / Termux execution
        return executeStandardShell(command, timeoutMs)
    }

    private fun executeStandardShell(command: String, timeoutMs: Long): ExecutionResult {
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val finished = process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            
            if (!finished) {
                process.destroyForcibly()
                return ExecutionResult(false, "Timeout after ${timeoutMs}ms", 2, "Termux/sh")
            }
            
            val exitCode = process.exitValue()
            ExecutionResult(exitCode == 0, output, 2, "Termux/sh")
        } catch (e: Exception) {
            ExecutionResult(false, e.message ?: "Unknown exception", 2, "Termux/sh")
        }
    }

    data class ExecutionResult(
        val success: Boolean,
        val output: String,
        val tier: Int,
        val provider: String
    )
}
