package com.example.core.omni

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeoutException
import rikka.shizuku.Shizuku
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Shizuku UID 2000 gateway.
 *
 * isReady() is deliberately cache-only and safe for Compose/Main-thread reads.
 * Binder probes and shell execution must use the suspending APIs or an IO worker.
 */
object ShizukuUid2000Bridge {
    private const val TAG = "ShizukuUid2000Bridge"
    private const val REQUEST_CODE = 2000
    const val MAX_OPERATION_TIMEOUT_MS = 3_000L

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedReady: Boolean = false

    // Binder transactions can ignore coroutine cancellation. Keep the number of
    // potentially stuck workers strictly bounded instead of creating threads per call.
    private val binderExecutor = ThreadPoolExecutor(
        1,
        2,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(4),
        ThreadFactory { task ->
            Thread(task, "athens-shizuku-binder").apply { isDaemon = true }
        },
        ThreadPoolExecutor.AbortPolicy()
    )

    // Binder control calls (ping, permission, bind/unbind) are isolated from command workers.
    private val controlExecutor = ThreadPoolExecutor(
        1,
        1,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(1),
        ThreadFactory { task ->
            Thread(task, "athens-shizuku-control").apply { isDaemon = true }
        },
        ThreadPoolExecutor.AbortPolicy()
    )

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** Non-blocking cached state only. Never performs a Binder transaction. */
    fun isReady(): Boolean = cachedReady

    suspend fun refreshReady(
        timeoutMs: Long = MAX_OPERATION_TIMEOUT_MS
    ): Boolean = withContext(Dispatchers.IO) {
        val bounded = timeoutMs.coerceIn(250L, MAX_OPERATION_TIMEOUT_MS)
        val ready = runControlCall(bounded) {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } ?: false
        cachedReady = ready
        ready
    }

    fun requestPermission(requestCode: Int = REQUEST_CODE): Boolean {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "Shizuku permission Binder calls must never run on the Main Thread"
        }
        return runCatching {
            if (!Shizuku.pingBinder()) {
                cachedReady = false
                Log.w(TAG, "Shizuku binder unavailable")
                return@runCatching false
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                cachedReady = true
                return@runCatching true
            }
            Shizuku.requestPermission(requestCode)
            true
        }.getOrDefault(false)
    }

    suspend fun requestPermissionSuspending(
        requestCode: Int = REQUEST_CODE
    ): Boolean = withContext(Dispatchers.IO) {
        runControlCall(MAX_OPERATION_TIMEOUT_MS) {
            requestPermission(requestCode)
        } ?: false
    }

    suspend fun executeCommandSuspending(
        command: String,
        timeoutMs: Long = MAX_OPERATION_TIMEOUT_MS
    ): String? = withContext(Dispatchers.IO) {
        val bounded = timeoutMs.coerceIn(250L, MAX_OPERATION_TIMEOUT_MS)
        withTimeout(bounded) {
            executeCommand(command, bounded)
        }
    }

    /**
     * Blocking API retained for existing system-tier callers.
     * It fails fast if a caller accidentally invokes it from the Main Thread.
     */
    fun executeCommand(
        command: String,
        timeoutMs: Long = MAX_OPERATION_TIMEOUT_MS
    ): String? {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "Shizuku UID 2000 execution must never run on the Main Thread"
        }
        val context = appContext ?: run {
            Log.w(TAG, "App context not initialized")
            return null
        }
        return executeCommand(context, command, timeoutMs)
    }

    fun executeCommand(
        context: Context,
        command: String,
        timeoutMs: Long = MAX_OPERATION_TIMEOUT_MS
    ): String? {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "Shizuku UID 2000 execution must never run on the Main Thread"
        }
        if (appContext == null) appContext = context.applicationContext
        if (!cachedReady || command.isBlank()) return null

        val safeTimeout = timeoutMs.coerceIn(250L, MAX_OPERATION_TIMEOUT_MS)
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(safeTimeout)
        val contextLatch = CountDownLatch(1)
        val resultLatch = CountDownLatch(1)
        val output = AtomicReference<String?>(null)

        val args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuShellUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_shell")
            .version(1)
            .debuggable(false)

        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val remote = service?.let { IShizukuShellService.Stub.asInterface(it) }
                if (remote == null) {
                    contextLatch.countDown()
                    resultLatch.countDown()
                    return
                }
                contextLatch.countDown()
                try {
                    binderExecutor.execute {
                        try {
                            output.set(remote.executeCommand(command))
                        } catch (error: Exception) {
                            Log.e(TAG, "Remote shell transaction failed", error)
                        } finally {
                            resultLatch.countDown()
                        }
                    }
                } catch (error: Exception) {
                    Log.e(TAG, "Shizuku worker capacity exhausted", error)
                    resultLatch.countDown()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                contextLatch.countDown()
                resultLatch.countDown()
                cachedReady = false
            }
        }

        return try {
            val bindRemaining = remainingMillis(deadlineNanos)
            if (bindRemaining <= 0L ||
                runControlCall(bindRemaining) {
                    Shizuku.bindUserService(args, connection)
                    true
                } != true
            ) {
                Log.w(TAG, "Shizuku bind transaction timed out or was rejected")
                return null
            }

            val connectRemaining = remainingMillis(deadlineNanos)
            if (connectRemaining <= 0L ||
                !contextLatch.await(connectRemaining, TimeUnit.MILLISECONDS)
            ) {
                Log.w(TAG, "Shizuku bind timed out")
                return null
            }

            val executionRemaining = remainingMillis(deadlineNanos)
            if (executionRemaining <= 0L ||
                !resultLatch.await(executionRemaining, TimeUnit.MILLISECONDS)
            ) {
                Log.w(TAG, "Shizuku command timed out")
                return null
            }

            output.get()
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (error: Exception) {
            Log.e(TAG, "Shizuku execution failed", error)
            null
        } finally {
            runControlCall(250L) {
                Shizuku.unbindUserService(args, connection, true)
                true
            }
        }
    }

    private fun remainingMillis(deadlineNanos: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(
            (deadlineNanos - System.nanoTime()).coerceAtLeast(0L)
        )

    private fun <T> runControlCall(timeoutMs: Long, block: () -> T): T? {
        val future: Future<T> = try {
            controlExecutor.submit<T> { block() }
        } catch (error: Exception) {
            Log.w(TAG, "Shizuku control executor is saturated", error)
            return null
        }
        return try {
            future.get(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        } catch (error: TimeoutException) {
            future.cancel(true)
            Log.w(TAG, "Shizuku control Binder call timed out")
            null
        } catch (error: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            null
        } catch (error: ExecutionException) {
            Log.e(TAG, "Shizuku control Binder call failed", error.cause ?: error)
            null
        }
    }
}
