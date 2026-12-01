package ru.tinyops.deepreader.core.vocab

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VocabPendingTest {
    @Test
    fun pendingLabelsDistinguishOnlineAndOffline() {
        assertTrue(pendingTranslationLabel(online = true).contains("Translating"))
        assertTrue(pendingTranslationLabel(online = false).contains("Offline"))

        assertTrue(pendingTranslationShortLabel(online = true).contains("Translating"))
        assertTrue(pendingTranslationShortLabel(online = false).contains("Waiting"))

        assertEquals(pendingTranslationLabel(true), pendingTranslationShortLabel(true))
    }

    @Test
    fun savedMessageReportsWhetherTheTranslationIsReady() {
        val translated = savedTermMessage(surface = "run", translated = true, online = true)
        val waitingOnline = savedTermMessage(surface = "run", translated = false, online = true)
        val waitingOffline = savedTermMessage(surface = "run", translated = false, online = false)

        assertTrue(translated.contains("run"))
        assertTrue(waitingOnline.contains("translating"))
        assertTrue(waitingOffline.contains("online"))
        assertTrue(waitingOnline != waitingOffline)
        assertTrue(translated != waitingOnline)
    }
}
