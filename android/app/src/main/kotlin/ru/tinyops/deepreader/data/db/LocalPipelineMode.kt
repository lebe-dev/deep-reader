package ru.tinyops.deepreader.data.db

/**
 * Local-only marker for a server-mode article whose pipeline partly runs on
 * this device before it is uploaded through the import endpoint.
 *
 * The value lives in `articles_meta.local_pipeline` and never reaches the wire:
 * [NONE] is the ordinary server-owned article.
 */
object LocalPipelineMode {
    const val NONE = ""

    /** This device extracts the page; the server enriches the uploaded text. */
    const val FETCH = "local_fetch"

    /** The server extracts the page; this device enriches it before upload. */
    const val ENRICH = "local_enrich"

    /** This device extracts and enriches the page before upload. */
    const val ALL = "local_all"

    fun isSet(value: String): Boolean = value.isNotBlank()

    fun enrichesOnDevice(value: String): Boolean = value == ENRICH || value == ALL

    fun fetchesOnDevice(value: String): Boolean = value == FETCH || value == ALL
}
