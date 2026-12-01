package com.example.core.voice

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * Captures microphone audio as signed PCM16, mono, little-endian at 16 kHz.
 *
 * A 100 ms chunk contains 1,600 samples (3,200 bytes). The returned Flow owns
 * the AudioRecord lifecycle and releases the recorder when collection stops.
 */
class LiveAudioRecordManager(
    private val sampleRateHz: Int = INPUT_SAMPLE_RATE_HZ,
    private val chunkDurationMs: Int = DEFAULT_CHUNK_DURATION_MS
) {
    init {
        require(sampleRateHz > 0) { "Sample rate must be positive." }
        require(chunkDurationMs > 0) { "Chunk duration must be positive." }
    }

    fun audioChunks(): Flow<ByteArray> = flow {
        val bytesPerSample = 2
        val chunkSizeBytes = sampleRateHz * chunkDurationMs / 1_000 * bytesPerSample
        val minBufferSize = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        check(minBufferSize > 0) {
            "AudioRecord does not support the requested PCM16 input format (code=$minBufferSize)."
        }

        val recorder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBufferSize, chunkSizeBytes * 2))
            .build()

        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED) {
                "AudioRecord failed to initialize."
            }
            recorder.startRecording()
            val chunkBuffer = ByteArray(chunkSizeBytes)

            while (true) {
                val bytesRead = recorder.read(
                    chunkBuffer,
                    0,
                    chunkBuffer.size,
                    AudioRecord.READ_BLOCKING
                )
                when {
                    bytesRead > 0 -> emit(chunkBuffer.copyOf(bytesRead))
                    bytesRead == 0 -> Unit
                    else -> error("AudioRecord read failed (code=$bytesRead).")
                }
            }
        } finally {
            runCatching {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    recorder.stop()
                }
            }
            recorder.release()
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        const val INPUT_SAMPLE_RATE_HZ = 16_000
        const val DEFAULT_CHUNK_DURATION_MS = 100
    }
}
