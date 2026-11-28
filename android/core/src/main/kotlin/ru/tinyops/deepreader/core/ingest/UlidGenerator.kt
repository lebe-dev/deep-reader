package ru.tinyops.deepreader.core.ingest

import java.security.SecureRandom

/**
 * Generates 26-character ULIDs: a 48-bit millisecond timestamp followed by 80
 * bits of randomness, encoded in Crockford Base32.
 *
 * Identifiers are monotonically increasing within a millisecond so records
 * created in quick succession keep their insertion order when sorted by id.
 */
object UlidGenerator {
    private const val TIME_CHARS = 10
    private const val RANDOM_CHARS = 16
    private const val RANDOM_BYTES = 10
    private const val TIME_BITS = 48
    private const val MAX_TIME = (1L shl TIME_BITS) - 1

    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    private val random = SecureRandom()
    private val entropy = ByteArray(RANDOM_BYTES)
    private var lastTime = -1L

    /** Returns the next ULID. */
    @Synchronized
    fun next(): String {
        var time = System.currentTimeMillis()
        require(time in 0..MAX_TIME) { "timestamp out of ULID range: $time" }
        if (time <= lastTime) {
            time = lastTime
            if (!incrementEntropy()) {
                time = lastTime + 1
                random.nextBytes(entropy)
            }
        } else {
            random.nextBytes(entropy)
        }
        lastTime = time

        val out = CharArray(TIME_CHARS + RANDOM_CHARS)
        for (index in TIME_CHARS - 1 downTo 0) {
            out[index] = ALPHABET[((time ushr (5 * (TIME_CHARS - 1 - index))) and 0x1F).toInt()]
        }
        var buffer = 0
        var bits = 0
        var outIndex = TIME_CHARS
        for (byte in entropy) {
            buffer = (buffer shl 8) or (byte.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                out[outIndex++] = ALPHABET[(buffer ushr bits) and 0x1F]
            }
        }
        return String(out)
    }

    /**
     * Increments the 80-bit entropy as a big-endian counter. Returns false when
     * every bit is set and the counter would overflow.
     */
    private fun incrementEntropy(): Boolean {
        for (index in entropy.indices.reversed()) {
            val value = (entropy[index].toInt() and 0xFF) + 1
            entropy[index] = value.toByte()
            if (value <= 0xFF) return true
        }
        return false
    }
}
