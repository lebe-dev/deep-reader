package ru.tinyops.deepreader.ui.theme

import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode

/**
 * Whether animations should be reduced. Screens use it to collapse transitions
 * and skip animated scrolling when the OS animation scale is off or power save
 * mode is active.
 */
val LocalReducedMotion = staticCompositionLocalOf { false }

/** Applies the selected palette, the Inter type scale, and the shape scale. */
@Composable
fun DeepReaderTheme(variant: ThemeVariant = ThemeVariant.LIGHT, content: @Composable () -> Unit) {
    val reducedMotion = rememberReducedMotion()
    CompositionLocalProvider(
        LocalDeepReaderColors provides variant.deepReaderColors,
        LocalReducedMotion provides reducedMotion
    ) {
        MaterialTheme(
            colorScheme = variant.colorScheme,
            shapes = DeepReaderShapes,
            typography = DeepReaderTypography,
            content = content
        )
    }
}

/** Reads animation and power-saving preferences and keeps them current while composed. */
@Composable
fun rememberReducedMotion(): Boolean {
    if (LocalInspectionMode.current) return false
    val context = LocalContext.current
    val resolver = context.contentResolver
    val powerManager = remember(context) { context.getSystemService(PowerManager::class.java) }
    var reducedMotion by remember(resolver, powerManager) {
        mutableStateOf(shouldReduceMotion(readReducedMotion(resolver), powerManager?.isPowerSaveMode == true))
    }
    DisposableEffect(context, resolver, powerManager) {
        fun refresh() {
            reducedMotion = shouldReduceMotion(
                animationDisabled = readReducedMotion(resolver),
                powerSaveMode = powerManager?.isPowerSaveMode == true
            )
        }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                refresh()
            }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                refresh()
            }
        }
        val registered = runCatching {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false,
                observer
            )
        }.isSuccess
        val powerReceiverRegistered = runCatching {
            context.registerReceiver(
                receiver,
                IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                Context.RECEIVER_NOT_EXPORTED
            )
        }.isSuccess
        onDispose {
            if (registered) runCatching { resolver.unregisterContentObserver(observer) }
            if (powerReceiverRegistered) runCatching { context.unregisterReceiver(receiver) }
        }
    }
    return reducedMotion
}

internal fun readReducedMotion(resolver: ContentResolver): Boolean = runCatching {
    Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE) == 0f
}.getOrDefault(false)

internal fun shouldReduceMotion(animationDisabled: Boolean, powerSaveMode: Boolean): Boolean =
    animationDisabled || powerSaveMode
