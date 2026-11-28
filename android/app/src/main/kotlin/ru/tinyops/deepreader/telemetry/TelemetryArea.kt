package ru.tinyops.deepreader.telemetry

/** Logical subsystem an event came from, mirrored into the Sentry `area` tag. */
enum class TelemetryArea(val tag: String) {
    API("api"),
    DB("db"),
    SYNC("sync"),
    READER("reader"),
    VOCAB("vocab"),
    AUTH("auth"),
    AUDIO("audio"),
    UI("ui"),
    WORK("work")
    ;

    companion object {
        /** Maps a raw tag to a known area, defaulting to [UI] for unknown values. */
        fun fromTag(tag: String): TelemetryArea {
            val normalized = tag.trim().lowercase()
            return entries.firstOrNull { it.tag == normalized } ?: UI
        }
    }
}
