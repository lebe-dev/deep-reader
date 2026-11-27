package ru.tinyops.deepreader.ui.library

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Hands an http(s) URL to the browser or the default handler.
 *
 * Non-web schemes and devices without a handler are ignored instead of crashing.
 */
internal fun Context.openUri(url: String) {
    if (!isWebUrl(url)) return
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    runCatching { startActivity(intent) }
}
