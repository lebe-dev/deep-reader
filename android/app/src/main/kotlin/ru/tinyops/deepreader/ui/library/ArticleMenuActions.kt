package ru.tinyops.deepreader.ui.library

/** Handlers the card menu calls back into. */
internal data class ArticleMenuActions(
    val onDismiss: () -> Unit,
    val onViewSummary: () -> Unit,
    val onDelete: () -> Unit
)
