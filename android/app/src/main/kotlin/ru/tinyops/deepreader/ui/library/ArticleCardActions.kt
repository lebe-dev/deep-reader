package ru.tinyops.deepreader.ui.library

/** The library actions a card can trigger. */
data class ArticleCardActions(
    val onOpen: (String) -> Unit,
    val onTogglePin: (String, Boolean) -> Unit,
    val onSetRead: (String, Boolean) -> Unit,
    val onResetProgress: (String) -> Unit,
    val onRetry: (String) -> Unit,
    val onDelete: (String) -> Unit
)
