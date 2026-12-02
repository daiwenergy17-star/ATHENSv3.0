package com.example.core.omni

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object ShizukuUid2000Bridge {
    private const val TAG = "ShizukuUid2000Bridge"
    private const val REQUEST_CODE = 2000

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun isReady(): Boolean {
        return runCatching {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    fun requestPermission(requestCode: Int = REQUEST_CODE): Boolean {
        return runCatching {
            if (!Shizuku.pingBinder()) {
                Log.w(TAG, "Shizuku binder not available")
                return@runCatching false
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                Log.i(TAG, "Shizuku permission already granted")
                return@runCatching true
            }
            Log.i(TAG, "Requesting Shizuku permission (code=$requestCode)")
            Shizuku.requestPermission(requestCode)
            true
        }.getOrDefault(false)
    }

    fun executeCommand(command: String, timeoutMs: Long = 12_000L): String? {
        val ctx = appContext ?: run {
            Log.w(TAG, "App context not initialized")
            return null
        }
        return executeCommand(ctx, command, timeoutMs)
    }

    fun executeCommand(
        context: Context,
        command: String,
        timeoutMs: Long = 12_000L
    ): String? {
        if (appContext == null) {
            appContext = context.applicationContext
        }
        if (!isReady()) {
            Log.w(TAG, "Shizuku not ready (binder or permission missing)")
            return null
        }

        Log.i(TAG, "Executing via Shizuku UID 2000: $command")
        var result: String? = null
        val latch = CountDownLatch(1)

        val userServiceArgs = Shizuku.UserServiceArgs(
            ComponentName(
                context.packageName,
                ShizukuShellUserService::class.java.name
            )
        )
            .daemon(false)
            .processNameSuffix("shizuku_shell")
            .version(1)
            .debuggable(false)

        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                try {
                    if (service == null) {
                        Log.e(TAG, "Service binder is null")
                        return
                    }
                    val shizukuService = IShizukuShellService.Stub.asInterface(service)
                    result = shizukuService?.executeCommand(command)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to execute via Shizuku binder", e)
                } finally {
                    latch.countDown()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                latch.countDown()
            }
        }

        return try {
            Shizuku.bindUserService(userServiceArgs, connection)

            val connected = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            if (!connected) {
                Log.w(TAG, "bindUserService timeout after ${timeoutMs}ms")
            }

            runCatching {
                Shizuku.unbindUserService(userServiceArgs, connection, true)
            }

            Log.i(TAG, "Shizuku execution finished (len=${result?.length ?: -1})")
            result
        } catch (e: Exception) {
            Log.e(TAG, "Shizuku execution error", e)
            runCatching {
                Shizuku.unbindUserService(userServiceArgs, connection, true)
            }
            null
        }
    }
}
