package ru.tinyops.deepreader.ui.navigation

import android.content.Intent
import android.net.Uri
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.ui.settings.SettingsSection

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeepLinkTest {
    @Test
    fun readsAnArticleLink() {
        assertEquals(
            DeepLink.Article("article-1"),
            Uri.parse("deepreader://article/article-1").toDeepLink()
        )
    }

    @Test
    fun readsTheLibraryLink() {
        assertEquals(DeepLink.Library, Uri.parse("deepreader://library").toDeepLink())
    }

    @Test
    fun readsTheSettingsLinkWithAndWithoutASection() {
        assertEquals(DeepLink.Settings("AUDIO"), Uri.parse("deepreader://settings/AUDIO").toDeepLink())
        assertEquals(DeepLink.Settings("AUDIO"), Uri.parse("deepreader://settings/audio").toDeepLink())
        assertEquals(DeepLink.Settings(), Uri.parse("deepreader://settings").toDeepLink())
        assertEquals(DeepLink.Settings(), Uri.parse("deepreader://settings/UNKNOWN").toDeepLink())
    }

    @Test
    fun buildsTheSettingsLinkForASection() {
        assertEquals(
            "deepreader://settings/AUDIO",
            DeepLink.settingsUri(SettingsSection.AUDIO).toString()
        )
        assertEquals(DeepLink.Settings("AUDIO"), DeepLink.settingsUri(SettingsSection.AUDIO).toDeepLink())
    }

    @Test
    fun ignoresAnArticleLinkWithoutAnId() {
        assertNull(Uri.parse("deepreader://article").toDeepLink())
        assertNull(Uri.parse("deepreader://article/").toDeepLink())
    }

    @Test
    fun ignoresForeignSchemesAndHosts() {
        assertNull(Uri.parse("https://reader.example.com/article/1").toDeepLink())
        assertNull(Uri.parse("deepreader://unknown/1").toDeepLink())
    }

    @Test
    fun readsTheDestinationFromAnIntent() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("deepreader://library"))

        assertEquals(DeepLink.Library, intent.toDeepLink())
        assertNull(Intent(Intent.ACTION_MAIN).toDeepLink())
    }
}
