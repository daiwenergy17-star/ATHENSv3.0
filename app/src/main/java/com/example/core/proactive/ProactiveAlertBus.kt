package com.example.core.proactive

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ProactiveAlert(
    val key: String,
    val message: String,
    val createdAt: Long = System.currentTimeMillis(),
    val speak: Boolean = true
)

/** Process-wide, bounded alert stream with per-key cooldown protection. */
object ProactiveAlertBus {
    private val mutex = Mutex()
    private val lastPublishedAt = mutableMapOf<String, Long>()
    private val mutableAlerts = MutableSharedFlow<ProactiveAlert>(
        replay = 1,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: SharedFlow<ProactiveAlert> = mutableAlerts
    /** Backwards-compatible alias for existing consumers. */
    val alerts: SharedFlow<ProactiveAlert> = events

    suspend fun publish(
        key: String,
        message: String,
        cooldownMs: Long = DEFAULT_COOLDOWN_MS,
        now: Long = System.currentTimeMillis(),
        speak: Boolean = true
    ): Boolean {
        if (key.isBlank() || message.isBlank()) return false
        val accepted = mutex.withLock {
            val previous = lastPublishedAt[key]
            if (previous != null && now >= previous && now - previous < cooldownMs.coerceAtLeast(0L)) {
                false
            } else {
                lastPublishedAt[key] = now
                if (lastPublishedAt.size > MAX_KEYS) {
                    val oldest = lastPublishedAt.minByOrNull { it.value }?.key
                    if (oldest != null && oldest != key) lastPublishedAt.remove(oldest)
                }
                true
            }
        }
        if (accepted) mutableAlerts.emit(ProactiveAlert(key, message.take(280), now, speak))
        return accepted
    }

    internal suspend fun resetForTests() {
        mutex.withLock { lastPublishedAt.clear() }
    }

    private const val DEFAULT_COOLDOWN_MS = 30 * 60 * 1000L
    private const val MAX_KEYS = 128
}
