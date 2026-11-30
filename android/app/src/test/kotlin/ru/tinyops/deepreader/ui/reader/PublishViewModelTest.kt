package ru.tinyops.deepreader.ui.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.repo.PublishRepository
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.sync.FakeLocalPipelineScheduler
import ru.tinyops.deepreader.data.sync.FakeNetworkMonitor
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.articleMetaEntity

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class PublishViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var viewModel: PublishViewModel
    private lateinit var publishRepository: PublishRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var articleRepository: ArticleRepository
    private lateinit var networkMonitor: FakeNetworkMonitor

    private val database get() = harness.database

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        harness = SyncHarness(File(tempFolder.root, "publish"))
        val writer = OutboxWriter(database, FakeSyncWorkScheduler())
        publishRepository = PublishRepository(harness.api)
        settingsRepository = SettingsRepository(database, writer, harness.authStore)
        val devicePrefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"))
        )
        articleRepository = ArticleRepository(
            database,
            harness.api,
            writer,
            harness.authStore,
            devicePrefs,
            FakeLocalPipelineScheduler()
        )
        networkMonitor = FakeNetworkMonitor(online = true)
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
        harness.close()
    }

    @Test
    fun anExistingLinkLoadsWithItsUrlAndIsMirroredIntoTheLibraryRow() = runBlocking {
        seedArticle()
        harness.enqueue(publicationJson())
        open()

        val state = awaitState { !it.loading }
        assertEquals(URL, state.publication?.url)
        assertEquals("Published title", state.title)
        assertEquals("Published description", state.description)
        assertEquals(URL, database.articleMetaDao().getById(ARTICLE_ID)?.publicUrl)
        assertEquals("GET", harness.takeRequest().method)
    }

    @Test
    fun anUnpublishedArticleOpensTheFormWithTheArticleDefaults() = runBlocking {
        seedArticle()
        harness.enqueue("{}", code = HTTP_NOT_FOUND)
        open()

        val state = awaitState { !it.loading }
        assertNull(state.publication)
        assertEquals("Article $ARTICLE_ID", state.title)
        assertNull(state.notice)
    }

    @Test
    fun publishingStoresTheLinkAndMarksTheArticleAsPublic() = runBlocking {
        seedArticle()
        harness.enqueue("{}", code = HTTP_NOT_FOUND)
        open()
        awaitState { !it.loading }
        harness.takeRequest()

        viewModel.onTitleChange("My title")
        viewModel.onDescriptionChange("My description")
        harness.enqueue(publicationJson(), code = HTTP_CREATED)
        viewModel.publish()

        val state = awaitState { !it.busy && it.publication != null }
        val body = harness.takeRequest().body.readUtf8()
        assertTrue(body.contains(""""title":"My title""""))
        assertTrue(body.contains(""""description":"My description""""))
        assertEquals(PublishNotice.Published, state.notice)
        assertEquals(URL, database.articleMetaDao().getById(ARTICLE_ID)?.publicUrl)
    }

    @Test
    fun theSyncedDefaultLifetimePreFillsTheField() = runBlocking {
        seedArticle()
        seedSettings(ttl = 48)
        harness.enqueue("{}", code = HTTP_NOT_FOUND)
        open()

        val state = awaitState { !it.loading }
        assertEquals("48", state.ttlText)
    }

    @Test
    fun anOutOfRangeLifetimeIsRejectedBeforeAnyRequest() = runBlocking {
        seedArticle()
        harness.enqueue("{}", code = HTTP_NOT_FOUND)
        open()
        awaitState { !it.loading }
        val requestsBefore = harness.server.requestCount

        viewModel.onTtlChange("9000")
        viewModel.publish()

        val state = awaitState { it.notice == PublishNotice.InvalidTtl }
        assertEquals(requestsBefore, harness.server.requestCount)
        assertNull(state.publication)
    }

    @Test
    fun aBlankTitleIsRejectedBeforeAnyRequest() = runBlocking {
        seedArticle()
        harness.enqueue("{}", code = HTTP_NOT_FOUND)
        open()
        awaitState { !it.loading }
        val requestsBefore = harness.server.requestCount

        viewModel.onTitleChange("   ")
        viewModel.publish()

        awaitState { it.notice == PublishNotice.TitleRequired }
        assertEquals(requestsBefore, harness.server.requestCount)
    }

    @Test
    fun aChangedLifetimeReachesTheServerBeforeTheLinkIsMinted() = runBlocking {
        seedArticle()
        seedSettings(ttl = 72)
        harness.enqueue("{}", code = HTTP_NOT_FOUND)
        open()
        awaitState { !it.loading }
        harness.takeRequest()

        viewModel.onTtlChange("24")
        harness.enqueue(settingsJson(ttl = 24))
        harness.enqueue(publicationJson(), code = HTTP_CREATED)
        viewModel.publish()

        awaitState { it.publication != null }
        val patch = harness.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals("/api/settings", patch.path)
        assertTrue(patch.body.readUtf8().contains(""""public_page_ttl_hours":24"""))
        val publish = harness.takeRequest()
        assertEquals("POST", publish.method)
        assertEquals("/api/articles/$ARTICLE_ID/publish", publish.path)
        assertEquals(24, settingsRepository.current()?.publicPageTtlHours)
        assertTrue(database.outboxDao().getByKind(OutboxKind.SETTINGS).isEmpty())
    }

    @Test
    fun revokingDropsTheLinkAndClearsTheLibraryRow() = runBlocking {
        seedArticle()
        harness.enqueue(publicationJson())
        open()
        awaitState { it.publication != null }
        assertEquals(URL, database.articleMetaDao().getById(ARTICLE_ID)?.publicUrl)
        harness.takeRequest()

        harness.enqueueNoContent()
        viewModel.revoke()

        val state = awaitState { !it.busy && it.publication == null }
        assertEquals("DELETE", harness.takeRequest().method)
        assertEquals(PublishNotice.Revoked, state.notice)
        assertEquals("", database.articleMetaDao().getById(ARTICLE_ID)?.publicUrl)
    }

    @Test
    fun offlineShowsTheNoticeWithoutTouchingTheServer() = runBlocking {
        seedArticle()
        networkMonitor.isOnline.value = false
        open()

        val state = awaitState { !it.loading }
        assertTrue(state.offline)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun publishingOfflineReportsTheOfflineNotice() = runBlocking {
        seedArticle()
        networkMonitor.isOnline.value = false
        open()
        awaitState { !it.loading }

        viewModel.publish()

        awaitState { it.notice == PublishNotice.Offline }
        assertEquals(0, harness.server.requestCount)
    }

    private fun open() {
        viewModel = PublishViewModel(
            savedStateHandle = SavedStateHandle(mapOf(ReaderViewModel.ARTICLE_ID_ARG to ARTICLE_ID)),
            publishRepository = publishRepository,
            settingsRepository = settingsRepository,
            articleRepository = articleRepository,
            database = database,
            syncEngine = harness.engine,
            networkMonitor = networkMonitor
        )
    }

    private suspend fun awaitState(predicate: (PublishUiState) -> Boolean): PublishUiState =
        withTimeout(AWAIT_MILLIS) { viewModel.state.first(predicate) }

    private suspend fun seedArticle() {
        database.articleMetaDao().upsert(articleMetaEntity(ARTICLE_ID))
    }

    private suspend fun seedSettings(ttl: Int) {
        database.syncStateDao().upsert(SyncStateEntity(settings = settings(ttl)))
    }

    private fun settings(ttl: Int): Settings = Settings(
        cefrLevel = "B1",
        targetLanguage = "ru",
        llmModel = "gpt-4o-mini",
        minDifficultyToHighlight = "B2",
        markdownWarnThreshold = 5,
        enrichmentPrompt = "",
        summaryPrompt = "",
        normalizePrompt = "",
        translatePrompt = "",
        botWallSignatures = "",
        chunkTokens = 400,
        fontSize = "m",
        lineHeight = "normal",
        vocabAssist = true,
        skipSummary = false,
        publicPageTtlHours = ttl,
        updatedAt = "2026-08-01T00:00:00Z"
    )

    private fun publicationJson(expiresAt: String? = "2026-12-01T00:00:00Z"): String {
        val expiry = if (expiresAt == null) "null" else "\"$expiresAt\""
        return """
            {
              "token": "token-1", "url": "$URL", "article_id": "$ARTICLE_ID",
              "title": "Published title", "description": "Published description",
              "published_at": "2026-11-28T10:00:00Z", "expires_at": $expiry
            }
        """.trimIndent()
    }

    private fun settingsJson(ttl: Int): String = """
        {
          "cefr_level": "B1", "target_language": "ru", "llm_model": "gpt-4o-mini",
          "min_difficulty_to_highlight": "B2", "markdown_warn_threshold": 5,
          "enrichment_prompt": "", "summary_prompt": "", "normalize_prompt": "", "translate_prompt": "",
          "bot_wall_signatures": "", "chunk_tokens": 400, "font_size": "m", "line_height": "normal",
          "vocab_assist": true, "skip_summary": false, "public_page_ttl_hours": $ttl,
          "updated_at": "2026-11-28T10:00:00Z"
        }
    """.trimIndent()

    private companion object {
        const val ARTICLE_ID = "a1"
        const val URL = "https://reader.example.com/p/token-1"
        const val HTTP_NOT_FOUND = 404
        const val HTTP_CREATED = 201
        const val AWAIT_MILLIS = 5_000L
    }
}
