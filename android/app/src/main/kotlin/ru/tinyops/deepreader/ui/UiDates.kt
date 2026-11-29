package ru.tinyops.deepreader.ui

import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import ru.tinyops.deepreader.core.serialization.TimestampUtils

/**
 * Locale matching the app's UI strings (English).
 *
 * Formatting against this locale instead of [Locale.getDefault] prevents
 * device locales from mixing non-English month names into an English UI.
 */
internal val APP_UI_LOCALE: Locale = Locale.US

private val MEDIUM_DATE_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(APP_UI_LOCALE)

private val MEDIUM_DATE_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withLocale(APP_UI_LOCALE)

private val DAY_MONTH_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMMM", APP_UI_LOCALE)

/** Formats an RFC3339 timestamp as a medium date in [APP_UI_LOCALE], or null when invalid. */
internal fun formatUiDate(iso: String?, zone: ZoneId = ZoneId.systemDefault()): String? {
    val instant = TimestampUtils.parseOrNull(iso) ?: return null
    return MEDIUM_DATE_FORMATTER.withZone(zone).format(instant)
}

/** Formats an RFC3339 timestamp as a medium date and time in [APP_UI_LOCALE], or null when invalid. */
internal fun formatUiDateTime(iso: String?, zone: ZoneId = ZoneId.systemDefault()): String? {
    val instant = TimestampUtils.parseOrNull(iso) ?: return null
    return MEDIUM_DATE_TIME_FORMATTER.withZone(zone).format(instant)
}

/** Formats an RFC3339 timestamp as day and month in [APP_UI_LOCALE], or empty when invalid. */
internal fun formatUiDayMonth(iso: String?, zone: ZoneId = ZoneId.systemDefault()): String {
    val instant = TimestampUtils.parseOrNull(iso) ?: return ""
    return DAY_MONTH_FORMATTER.withZone(zone).format(instant)
}
