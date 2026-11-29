@file:Suppress("LongParameterList")

package ru.tinyops.deepreader.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot

/** Everything the reader overlays render. */
data class ReaderOverlays(
    val popover: ReaderPopover? = null,
    val menu: ReaderSentenceMenu? = null,
    val sheet: ReaderSentenceSheet? = null,
    val phraseAnchor: Int? = null,
    val highlight: TokenHighlight? = null,
    /** Whether the device is online, which picks the pending translation copy. */
    val online: Boolean = true,
    /** The install runs standalone, so server-only actions are hidden. */
    val localMode: Boolean = false,
    /** A standalone provider is active and can translate saved terms. */
    val hasActiveLocalProvider: Boolean = true
)

/** What the overlay host needs from the screen. */
internal data class ReaderOverlayUi(
    val overlays: ReaderOverlays,
    /** Root rectangle of the token the open overlay is glued to. */
    val anchor: Rect?,
    val languageTag: String,
    val onDismissPopover: () -> Unit,
    val onDismissMenu: () -> Unit,
    val onSaveWord: () -> Unit,
    val onSavePhrase: () -> Unit,
    val onCopySentence: (String) -> Unit,
    val onTranslateSentence: () -> Unit,
    val onAskSentence: (String) -> Unit = {},
    val onCancelPhrase: () -> Unit,
    val onDismissSheet: () -> Unit
)

/**
 * Renders the anchored popover and sentence menu, the phrase banner, and the
 * sentence sheet over the reading column.
 *
 * The card is placed inside the same box as the list, so a tap on any other
 * word still reaches the text and retargets the popover in one gesture.
 */
@Composable
internal fun ReaderOverlaysHost(ui: ReaderOverlayUi, modifier: Modifier = Modifier) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val anchor = ui.anchor
    val popover = ui.overlays.popover
    val menu = ui.overlays.menu

    Box(modifier = modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
        if (anchor != null && popover != null) {
            WordPopover(
                popover = popover,
                anchor = anchor,
                origin = origin,
                online = ui.overlays.online,
                localMode = ui.overlays.localMode,
                hasActiveLocalProvider = ui.overlays.hasActiveLocalProvider,
                languageTag = ui.languageTag
            )
        }
        if (anchor != null && menu != null) {
            SentenceMenu(
                menu = menu,
                anchor = anchor,
                origin = origin,
                onSaveWord = ui.onSaveWord,
                onSavePhrase = ui.onSavePhrase,
                onCopySentence = { ui.onCopySentence(menu.original) },
                onTranslateSentence = ui.onTranslateSentence,
                onAskSentence = { ui.onAskSentence(menu.quote) }
            )
        }
        PhraseSelectionBannerHost(
            visible = ui.overlays.phraseAnchor != null,
            onCancel = ui.onCancelPhrase,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    SentenceSheet(sheet = ui.overlays.sheet, languageTag = ui.languageTag, onDismiss = ui.onDismissSheet)

    if (popover != null && anchor != null) {
        BackHandler { ui.onDismissPopover() }
    }
    if (menu != null && anchor != null) {
        BackHandler { ui.onDismissMenu() }
    }
    if (ui.overlays.phraseAnchor != null) {
        BackHandler { ui.onCancelPhrase() }
    }
}
