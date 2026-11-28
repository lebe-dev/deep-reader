package ru.tinyops.deepreader

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Guards the startup contract with the Sentry SDK.
 *
 * The SDK ships a content provider that initialises telemetry from manifest
 * metadata. Telemetry is installed from BuildConfig instead, so the provider
 * must stay disabled: with auto init on and no DSN in the manifest the provider
 * throws during application startup.
 */
@RunWith(AndroidJUnit4::class)
class SentryBootstrapTest {
    @Test
    fun sentryAutoInitStaysDisabled() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getApplicationInfo(
            context.packageName,
            PackageManager.GET_META_DATA
        )
        val autoInit = info.metaData?.getBoolean("io.sentry.auto-init", true) ?: true
        assertFalse("io.sentry.auto-init must be false", autoInit)
    }
}
