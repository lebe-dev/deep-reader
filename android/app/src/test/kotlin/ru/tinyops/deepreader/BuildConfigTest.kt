package ru.tinyops.deepreader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BuildConfigTest {
    @Test
    fun applicationIdIsPinned() {
        assertEquals("ru.tinyops.deepreader", BuildConfig.APPLICATION_ID)
    }

    @Test
    fun versionIsStampedFromVersionFileAndGit() {
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank(), "versionName must be stamped")
        assertTrue(BuildConfig.VERSION_CODE > 0, "versionCode must be positive")
    }
}
