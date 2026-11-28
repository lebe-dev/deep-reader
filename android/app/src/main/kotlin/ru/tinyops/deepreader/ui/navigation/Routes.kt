package ru.tinyops.deepreader.ui.navigation

import kotlinx.serialization.Serializable

/** Server onboarding: the address of the Deep Reader instance. */
@Serializable
data object ConnectRoute

/** First-run account creation on a server that is not initialized yet. */
@Serializable
data object SetupRoute

/** Password or passkey sign in on a configured server. */
@Serializable
data object LoginRoute

/** The article library, the signed-in start destination. */
@Serializable
data object LibraryRoute

/** The reader for one article. */
@Serializable
data class ReaderRoute(val articleId: String)

/** The saved vocabulary list. */
@Serializable
data object WordsRoute

/**
 * The settings hub, optionally opened on one section.
 *
 * [section] is the [SettingsSection] name a caller wants to show first, and
 * [requestId] distinguishes repeated jumps to the same section.
 */
@Serializable
data class SettingsRoute(val section: String? = null, val requestId: Long = 0L)
