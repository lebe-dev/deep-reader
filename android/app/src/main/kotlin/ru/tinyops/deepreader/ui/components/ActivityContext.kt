package ru.tinyops.deepreader.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper

/**
 * Walks the context wrapper chain to the hosting activity, which the Credential
 * Manager ceremonies require.
 */
fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        val next = current.baseContext
        if (next == null || next === current) return null
        current = next
    }
    return null
}
