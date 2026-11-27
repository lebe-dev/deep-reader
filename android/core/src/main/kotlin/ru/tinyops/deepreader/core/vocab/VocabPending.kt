package ru.tinyops.deepreader.core.vocab

/** Full-width label for the reader popover while a translation is pending. */
fun pendingTranslationLabel(online: Boolean): String =
    if (online) "Translating\u2026" else "Offline \u2014 will translate when you reconnect"

/** Short label for a words row while a translation is pending. */
fun pendingTranslationShortLabel(online: Boolean): String =
    if (online) "Translating\u2026" else "Waiting for connection"

/** The toast shown right after a manual save. */
fun savedTermMessage(surface: String, translated: Boolean, online: Boolean): String {
    val saved = "Saved \u201C$surface\u201D"
    if (translated) return "$saved."
    return if (online) "$saved \u2014 translating\u2026" else "$saved \u2014 will translate when you're back online."
}
