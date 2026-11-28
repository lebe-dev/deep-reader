package ru.tinyops.deepreader.core.ingest

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UlidGeneratorTest {
    private val alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    @Test
    fun produces26CrockfordBase32Characters() {
        repeat(100) {
            val id = UlidGenerator.next()
            assertEquals(26, id.length, id)
            assertTrue(id.all { it in alphabet }, id)
            assertTrue(id[0] in alphabet.take(8), "timestamp exceeds 48 bits: $id")
        }
    }

    @Test
    fun encodesTheCurrentTimeInTheFirstTenCharacters() {
        val before = System.currentTimeMillis()
        val id = UlidGenerator.next()
        val after = System.currentTimeMillis()

        val timestamp = decodeTimestamp(id)
        assertTrue(timestamp in (before - 5)..(after + 5), "$timestamp not in $before..$after")
    }

    @Test
    fun isMonotonicForIdsCreatedInTheSameMillisecond() {
        var previous = UlidGenerator.next()
        repeat(5_000) {
            val current = UlidGenerator.next()
            assertTrue(current > previous, "expected $current after $previous")
            previous = current
        }
    }

    @Test
    fun isUniqueAcrossThreads() {
        val pool = Executors.newFixedThreadPool(8)
        try {
            val tasks = (0 until 8).map {
                Callable {
                    (0 until 1_000).map { UlidGenerator.next() }
                }
            }
            val ids = pool.invokeAll(tasks).flatMap { it.get() }
            assertEquals(8_000, ids.size)
            assertEquals(8_000, ids.toSet().size)
        } finally {
            pool.shutdownNow()
        }
    }

    private fun decodeTimestamp(id: String): Long {
        var value = 0L
        for (index in 0 until 10) {
            value = (value shl 5) or alphabet.indexOf(id[index]).toLong()
        }
        return value
    }
}
