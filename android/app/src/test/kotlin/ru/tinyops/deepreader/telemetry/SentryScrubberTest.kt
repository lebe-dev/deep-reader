package ru.tinyops.deepreader.telemetry

import io.sentry.Breadcrumb
import io.sentry.SentryEvent
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SentryScrubberTest {
    @Test
    fun audioAreaTagMapsToTheAudioArea() {
        assertEquals(TelemetryArea.AUDIO, TelemetryArea.fromTag("audio"))
        assertEquals("audio", TelemetryArea.AUDIO.tag)
    }

    @Test
    fun audioAndTranscriptKeysAreSensitive() {
        assertTrue(SentryScrubber.isSensitiveKey("audio"))
        assertTrue(SentryScrubber.isSensitiveKey("transcript"))
        assertTrue(SentryScrubber.isSensitiveKey("Transcript"))
        assertFalse(SentryScrubber.isSensitiveKey("stage"))
        assertFalse(SentryScrubber.isSensitiveKey("chunk_index"))
    }

    @Test
    fun audioAndTranscriptExtrasAreDropped() {
        val event = SentryEvent()
        event.setExtra("audio", "raw mp3 bytes")
        event.setExtra("transcript", "full spoken transcript")
        event.setExtra("stage", "transcribe")
        event.setExtra("nested", mapOf("transcript" to "nested transcript", "chunk_index" to 2))

        val scrubbed = SentryScrubber.scrub(event)

        assertNull(scrubbed.getExtra("audio"))
        assertNull(scrubbed.getExtra("transcript"))
        assertEquals("transcribe", scrubbed.getExtra("stage"))
        val nested = scrubbed.getExtra("nested") as Map<*, *>
        assertFalse(nested.containsKey("transcript"))
        assertEquals(2, nested["chunk_index"])
    }

    @Test
    fun audioAndTranscriptBreadcrumbDataAreDropped() {
        val breadcrumb = Breadcrumb().apply {
            category = "audio"
            message = "transcribe chunk 1"
            setData("audio", "raw mp3 bytes")
            setData("transcript", "full spoken transcript")
            setData("chunk_index", 1)
        }

        val scrubbed = SentryScrubber.scrubBreadcrumb(breadcrumb)

        assertFalse(scrubbed.data.containsKey("audio"))
        assertFalse(scrubbed.data.containsKey("transcript"))
        assertEquals(1, scrubbed.data["chunk_index"])
        assertEquals("transcribe chunk 1", scrubbed.message)
    }

    @Test
    fun audioAndTranscriptAttributesAreDropped() {
        val scrubbed = SentryScrubber.scrubAttributes(
            mapOf(
                "audio" to "raw mp3 bytes",
                "transcript" to "full spoken transcript",
                "stage" to "transcribe",
                "chunk_count" to 2
            )
        )

        assertEquals(setOf("stage", "chunk_count"), scrubbed.keys)
        assertEquals("transcribe", scrubbed["stage"])
        assertEquals(2, scrubbed["chunk_count"])
    }
}
