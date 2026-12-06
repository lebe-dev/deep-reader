package ru.tinyops.deepreader.ui.settings

import ru.tinyops.deepreader.data.prefs.AppMode

/** Sections of the settings hub, in display order. */
enum class SettingsSection {
    READING,
    APPEARANCE,
    LLM,
    PROCESSING,
    AUDIO,
    PUBLIC_PAGES,
    SECURITY,
    API,
    DEVICE,
    STORAGE,
    APP_LOG,
    SERVER
}

/** Groups that the hub lists the sections in. */
internal enum class SettingsGroup {
    READER,
    TRANSLATION,
    DEVICE,
    SERVER
}

/** The group that owns this section. */
internal val SettingsSection.group: SettingsGroup
    get() = when (this) {
        SettingsSection.READING,
        SettingsSection.APPEARANCE -> SettingsGroup.READER

        SettingsSection.LLM,
        SettingsSection.PROCESSING,
        SettingsSection.AUDIO -> SettingsGroup.TRANSLATION

        SettingsSection.DEVICE,
        SettingsSection.STORAGE,
        SettingsSection.APP_LOG -> SettingsGroup.DEVICE

        SettingsSection.PUBLIC_PAGES,
        SettingsSection.SECURITY,
        SettingsSection.API,
        SettingsSection.SERVER -> SettingsGroup.SERVER
    }

/** Hidden sections that only make sense against a server. */
internal val ServerOnlySettingsSections = setOf(
    SettingsSection.PROCESSING,
    SettingsSection.PUBLIC_PAGES,
    SettingsSection.SECURITY,
    SettingsSection.API,
    SettingsSection.SERVER
)

/** The sections a mode offers; a standalone install hides every server-only one. */
internal fun settingsSectionsFor(mode: AppMode): List<SettingsSection> =
    SettingsSection.entries.filterNot { mode == AppMode.LOCAL && it in ServerOnlySettingsSections }

/** The sections of [group] that [mode] offers, in display order. */
internal fun settingsSectionsIn(group: SettingsGroup, mode: AppMode): List<SettingsSection> =
    settingsSectionsFor(mode).filter { it.group == group }
