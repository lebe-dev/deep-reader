package ru.tinyops.deepreader.core.serialization

import kotlinx.serialization.json.Json

/**
 * Shared JSON configuration for the Deep Reader wire contract.
 *
 * Unknown keys are ignored so a newer server does not break older clients, null
 * input values fall back to the declared defaults, and null properties are
 * omitted when encoding request bodies. Defaults are not encoded either, which
 * keeps optional request fields (for example a write-only API key) off the wire.
 */
val DeepReaderJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = false
}
