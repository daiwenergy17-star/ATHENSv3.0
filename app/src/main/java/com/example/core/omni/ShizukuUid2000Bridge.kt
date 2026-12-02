package com.example.core.omni

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.content.pm.PackageManager

object ShizukuUid2000Bridge {
    private const val TAG = "ShizukuUid2000Bridge"

    fun isReady(): Boolean {
        return runCatching {
            if (!Shizuku.pingBinder()) return false
            val pm = Shizuku.checkSelfPermission()
            if (pm == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun executeCommand(command: String, timeoutMs: Long = 10000): String? {
        var result: String? = null
        val latch = CountDownLatch(1)

        val userServiceArgs = Shizuku.UserServiceArgs(
            ComponentName("com.example.athens", ShizukuShellUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_shell")
            .version(1)

        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                try {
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

        runCatching {
            Shizuku.bindUserService(userServiceArgs, connection)
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                Log.w(TAG, "Shizuku bindUserService timeout")
            }
            Shizuku.unbindUserService(userServiceArgs, connection, true)
        }.onFailure { e ->
            Log.e(TAG, "Shizuku execution error", e)
        }

        return result
    }

    fun requestPermission(requestCode: Int = 2000) = runCatching {
        if (!Shizuku.pingBinder()) return@runCatching false
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return@runCatching true
        Shizuku.requestPermission(requestCode)
        true
    }.getOrDefault(false)
}
