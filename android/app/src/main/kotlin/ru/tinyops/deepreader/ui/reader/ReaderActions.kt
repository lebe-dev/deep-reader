package ru.tinyops.deepreader.ui.reader

/**
 * Overlays and external actions the reader delegates to the caller.
 *
 * The word overlays, the image lightbox, progress tracking, and publishing are
 * separate features: the base reader reports the interaction and lets the
 * feature decide what to show.
 */
data class ReaderActions(
    val onTokenTap: ((TokenTap) -> Unit)? = null,
    val onTokenLongPress: ((TokenTap) -> Unit)? = null,
    val onLinkTap: ((String) -> Unit)? = null,
    val onImageTap: ((ReaderImageTap) -> Unit)? = null,
    /** Publish or manage the article's public link. */
    val onPublish: (() -> Unit)? = null
)
