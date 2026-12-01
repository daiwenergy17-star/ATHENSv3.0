package com.example.core.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * Small playback abstraction used by the WebSocket client and its unit tests.
 */
interface LiveAudioPlayback {
    suspend fun play(pcm16Mono24k: ByteArray)
    fun interrupt()
    fun release()
}

/**
 * Streams Gemini's PCM16 mono 24 kHz response audio to Android AudioTrack.
 *
 * Writes are non-blocking so an interruption can flush queued audio promptly.
 * A generation counter prevents a previously-started chunk from continuing
 * after interrupt() has been called.
 */
class LiveAudioTrackPlayer(
    private val sampleRateHz: Int = OUTPUT_SAMPLE_RATE_HZ
) : LiveAudioPlayback {
    private val lock = Any()
    private val playbackGeneration = AtomicLong(0L)
    private var released = false

    private val audioTrack: AudioTrack

    init {
        require(sampleRateHz > 0) { "Sample rate must be positive." }
        val minBufferSize = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        check(minBufferSize > 0) {
            "AudioTrack does not support the requested PCM16 output format (code=$minBufferSize)."
        }

        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBufferSize, sampleRateHz / 5))
            .build()

        check(audioTrack.state == AudioTrack.STATE_INITIALIZED) {
            "AudioTrack failed to initialize."
        }
    }

    override suspend fun play(pcm16Mono24k: ByteArray) {
        if (pcm16Mono24k.isEmpty()) return
        val generation = playbackGeneration.get()

        withContext(Dispatchers.IO) {
            var offset = 0
            while (offset < pcm16Mono24k.size) {
                if (generation != playbackGeneration.get()) break

                val written = synchronized(lock) {
                    if (released || generation != playbackGeneration.get()) {
                        -1
                    } else {
                        if (audioTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                            audioTrack.play()
                        }
                        audioTrack.write(
                            pcm16Mono24k,
                            offset,
                            pcm16Mono24k.size - offset,
                            AudioTrack.WRITE_NON_BLOCKING
                        )
                    }
                }

                when {
                    written > 0 -> offset += written
                    written == 0 -> delay(2)
                    generation != playbackGeneration.get() -> break
                    else -> error("AudioTrack write failed (code=$written).")
                }
            }
        }
    }

    override fun interrupt() {
        playbackGeneration.incrementAndGet()
        synchronized(lock) {
            if (!released) {
                runCatching {
                    if (audioTrack.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        audioTrack.pause()
                    }
                    audioTrack.flush()
                }
            }
        }
    }

    override fun release() {
        playbackGeneration.incrementAndGet()
        synchronized(lock) {
            if (released) return
            released = true
            runCatching { audioTrack.pause() }
            runCatching { audioTrack.flush() }
            audioTrack.release()
        }
    }

    companion object {
        const val OUTPUT_SAMPLE_RATE_HZ = 24_000
    }
}
