package com.example.core.network

import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * A bounded system DNS adapter for network clients.
 *
 * InetAddress.getAllByName is synchronous and may block in the platform resolver.
 * The single-worker executor bounds stuck lookups and the caller fails within 3s.
 */
object AthensBoundedDns : Dns {
    const val LOOKUP_TIMEOUT_MS = 3_000L

    private val resolverExecutor = ThreadPoolExecutor(
        2,
        4,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(32),
        ThreadFactory { task ->
            Thread(task, "athens-bounded-dns").apply { isDaemon = true }
        },
        ThreadPoolExecutor.AbortPolicy()
    )

    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname.isBlank()) throw UnknownHostException("DNS hostname is blank")

        val future: Future<List<InetAddress>> = try {
            resolverExecutor.submit<List<InetAddress>> {
                runCatching {
                    InetAddress.getAllByName(hostname).toList()
                }.getOrElse { cause ->
                    throw UnknownHostException(
                        cause.localizedMessage ?: "DNS resolution failed for $hostname"
                    ).apply { initCause(cause) }
                }
            }
        } catch (error: Exception) {
            throw UnknownHostException("DNS resolver is busy; request rejected").apply {
                initCause(error)
            }
        }

        return try {
            future.get(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .takeIf { it.isNotEmpty() }
                ?: throw UnknownHostException("DNS returned no addresses for $hostname")
        } catch (error: TimeoutException) {
            future.cancel(true)
            throw UnknownHostException(
                "DNS lookup for $hostname timed out after ${LOOKUP_TIMEOUT_MS}ms"
            ).apply { initCause(error) }
        } catch (error: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw UnknownHostException("DNS lookup interrupted for $hostname").apply {
                initCause(error)
            }
        } catch (error: ExecutionException) {
            throw (error.cause as? UnknownHostException)
                ?: UnknownHostException("DNS resolution failed for $hostname").apply {
                    initCause(error.cause ?: error)
                }
        }
    }
}
