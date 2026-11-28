package ru.tinyops.deepreader.data.audio

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.Test
import ru.tinyops.deepreader.core.transcript.VideoChapter

class YoutubeProbeParserTest {
    @Test
    fun videoWithChaptersKeepsTitleAuthorAndTimedChapters() {
        val metadata = YoutubeProbeParser.parse(
            """
            {
              "id": "dQw4w9WgXcQ",
              "title": "  Memory allocators  ",
              "uploader": "  Some Channel  ",
              "duration": 630.4,
              "is_live": false,
              "live_status": "not_live",
              "chapters": [
                {"start_time": 0.0, "end_time": 120.0, "title": "Introduction"},
                {"start_time": 120.0, "end_time": 630.0, "title": "Slab Allocation"}
              ]
            }
            """.trimIndent()
        )

        assertEquals("dQw4w9WgXcQ", metadata.videoId)
        assertEquals("Memory allocators", metadata.title)
        assertEquals("Some Channel", metadata.author)
        assertEquals(630, metadata.durationSeconds)
        assertEquals(false, metadata.isLive)
        assertEquals(
            listOf(
                VideoChapter(0.0, 120.0, "Introduction"),
                VideoChapter(120.0, 630.0, "Slab Allocation")
            ),
            metadata.chapters
        )
    }

    @Test
    fun videoWithoutChaptersHasEmptyChapterList() {
        val metadata = YoutubeProbeParser.parse(
            """
            {"id": "abc12345678", "title": "Short talk", "uploader": "Speaker", "duration": 42.0}
            """.trimIndent()
        )

        assertEquals(emptyList(), metadata.chapters)
    }

    @Test
    fun missingUploaderFallsBackToChannel() {
        val metadata = YoutubeProbeParser.parse(
            """
            {"id": "abc12345678", "title": "Short talk", "channel": "  Channel Name  ", "duration": 42}
            """.trimIndent()
        )

        assertEquals("Channel Name", metadata.author)
    }

    @Test
    fun isLiveFlagIsRejected() {
        val metadata = YoutubeProbeParser.parse(
            """
            {"id": "abc12345678", "title": "Live", "is_live": true, "duration": 0}
            """.trimIndent()
        )

        assertFailsWith<AudioExtractionException.LiveStreamNotSupported> {
            YoutubeProbeParser.validate(metadata)
        }
    }

    @Test
    fun liveStatusIsRejected() {
        val metadata = YoutubeProbeParser.parse(
            """
            {"id": "abc12345678", "title": "Live", "live_status": "is_live", "duration": 0}
            """.trimIndent()
        )

        assertFailsWith<AudioExtractionException.LiveStreamNotSupported> {
            YoutubeProbeParser.validate(metadata)
        }
    }

    @Test
    fun videoLongerThanFourHoursIsRejected() {
        assertFailsWith<AudioExtractionException.VideoTooLong> {
            YoutubeProbeParser.requireDurationWithinLimit(14_401)
        }
    }

    @Test
    fun exactFourHourVideoIsAccepted() {
        YoutubeProbeParser.requireDurationWithinLimit(14_400)
    }

    @Test
    fun shortVideoRequiresTheFiftyMegabyteFloor() {
        assertEquals(50L * 1024 * 1024, YoutubeProbeParser.requiredFreeSpaceBytes(60))
        assertEquals(50L * 1024 * 1024, YoutubeProbeParser.requiredFreeSpaceBytes(0))
    }

    @Test
    fun threeHourVideoRequiresProportionalSpace() {
        val threeHours = 3 * 60 * 60
        val expected = threeHours.toLong() * 25 * 1024

        assertEquals(expected, YoutubeProbeParser.requiredFreeSpaceBytes(threeHours))
        assertFailsWith<AudioExtractionException.InsufficientStorage> {
            YoutubeProbeParser.requireFreeSpace(threeHours, expected - 1)
        }
        YoutubeProbeParser.requireFreeSpace(threeHours, expected)
    }

    @Test
    fun singleChunkStartsAtZero() {
        val specs = YoutubeProbeParser.chunkSpecs(
            listOf(AudioChunkInput("/tmp/chunk_000.mp3", 754.25, 2_048L))
        )

        assertEquals(1, specs.size)
        assertEquals(0, specs.single().index)
        assertEquals("/tmp/chunk_000.mp3", specs.single().filePath)
        assertEquals(0.0, specs.single().offsetSeconds, 0.000_1)
        assertEquals(754.25, specs.single().durationSeconds, 0.000_1)
        assertEquals(2_048L, specs.single().sizeBytes)
    }

    @Test
    fun fourChunksAccumulateFractionalOffsets() {
        val specs = YoutubeProbeParser.chunkSpecs(
            listOf(
                AudioChunkInput("/tmp/chunk_000.mp3", 10.5, 100L),
                AudioChunkInput("/tmp/chunk_001.mp3", 20.25, 200L),
                AudioChunkInput("/tmp/chunk_002.mp3", 30.125, 300L),
                AudioChunkInput("/tmp/chunk_003.mp3", 40.0, 400L)
            )
        )

        assertEquals(listOf(0, 1, 2, 3), specs.map { it.index })
        assertEquals(listOf(0.0, 10.5, 30.75, 60.875), specs.map { it.offsetSeconds })
        assertEquals(listOf(10.5, 20.25, 30.125, 40.0), specs.map { it.durationSeconds })
        assertEquals(listOf(100L, 200L, 300L, 400L), specs.map { it.sizeBytes })
    }
}
