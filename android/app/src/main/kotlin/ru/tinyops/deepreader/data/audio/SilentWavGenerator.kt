package ru.tinyops.deepreader.data.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Builds a short silent WAV file in memory for provider connectivity checks.
 *
 * The result is a complete RIFF/WAVE stream with a 44-byte header and zeroed
 * PCM samples, so any provider that accepts WAV handles it without a decoder
 * error.
 */
internal object SilentWavGenerator {
    private const val SAMPLE_RATE = 16_000
    private const val CHANNELS = 1
    private const val BITS_PER_SAMPLE = 16
    private const val BYTES_PER_SAMPLE = BITS_PER_SAMPLE / 8
    private const val HEADER_SIZE = 44
    private const val DEFAULT_DURATION_SECONDS = 0.2

    /** Generates [durationSeconds] of 16 kHz mono 16-bit PCM silence. */
    fun silentWav(durationSeconds: Double = DEFAULT_DURATION_SECONDS): ByteArray {
        val sampleCount = (SAMPLE_RATE * durationSeconds).toInt()
        val dataSize = sampleCount * BYTES_PER_SAMPLE * CHANNELS
        val buffer = ByteBuffer.allocate(HEADER_SIZE + dataSize).order(ByteOrder.LITTLE_ENDIAN)

        buffer.putAscii("RIFF")
        buffer.putInt(HEADER_SIZE - 8 + dataSize)
        buffer.putAscii("WAVE")
        buffer.putAscii("fmt ")
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(CHANNELS.toShort())
        buffer.putInt(SAMPLE_RATE)
        buffer.putInt(SAMPLE_RATE * CHANNELS * BYTES_PER_SAMPLE)
        buffer.putShort((CHANNELS * BYTES_PER_SAMPLE).toShort())
        buffer.putShort(BITS_PER_SAMPLE.toShort())
        buffer.putAscii("data")
        buffer.putInt(dataSize)

        return buffer.array()
    }

    private fun ByteBuffer.putAscii(value: String): ByteBuffer = put(value.toByteArray(Charsets.US_ASCII))
}
