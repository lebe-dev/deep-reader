package ru.tinyops.deepreader.ui.settings

import kotlin.test.assertEquals
import org.junit.Test
import ru.tinyops.deepreader.data.prefs.AppMode

class SettingsSectionsTest {
    @Test
    fun everySectionBelongsToOneGroup() {
        val grouped = SettingsGroup.entries.flatMap { group -> settingsSectionsIn(group, AppMode.SERVER) }

        assertEquals(SettingsSection.entries.size, grouped.size)
        assertEquals(SettingsSection.entries.toSet(), grouped.toSet())
    }

    @Test
    fun standaloneHidesTheServerGroup() {
        assertEquals(emptyList(), settingsSectionsIn(SettingsGroup.SERVER, AppMode.LOCAL))
        assertEquals(
            listOf(SettingsSection.PUBLIC_PAGES, SettingsSection.SECURITY, SettingsSection.SERVER),
            settingsSectionsIn(SettingsGroup.SERVER, AppMode.UNCONFIGURED)
        )
    }
}
