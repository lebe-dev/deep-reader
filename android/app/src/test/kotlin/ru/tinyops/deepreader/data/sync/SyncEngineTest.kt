package ru.tinyops.deepreader.data.sync

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.db.LocalPipelineMode
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.ProgressEntity
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.db.ThreadCollapseEntity
import ru.tinyops.deepreader.data.db.VocabEntryEntity

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncEngineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness

    private val database get() = harness.database
    private val server get() = harness.server
    private val engine get() = harness.engine

    @Before
    fun setUp() {
        harness = SyncHarness(File(tempFolder.root, "sync"))
    }

    @After
    fun tearDown() {
        harness.close()
    }

    @Test
    fun fullSyncSendsNoSinceAndStoresServerTimeAsCursor() = runBlocking {
        harness.enqueue(configJson(serverTime = "2026-08-01T00:00:00Z"))

        assertEquals(SyncResult.SYNCED, engine.pull())

        assertNull(harness.takeRequest().requestUrl?.queryParameter("since"))
        assertEquals("2026-08-01T00:00:00Z", database.syncStateDao().get()?.cursor)
    }

    @Test
    fun deltaSyncSendsTheStoredCursorAndAdvancesIt() = runBlocking {
        database.syncStateDao().upsert(SyncStateEntity(cursor = "2026-07-01T00:00:00Z"))
        harness.enqueue(configJson(serverTime = "2026-08-01T00:00:00Z"))

        assertEquals(SyncResult.SYNCED, engine.pull())

        assertEquals("2026-07-01T00:00:00Z", harness.takeRequest().requestUrl?.queryParameter("since"))
        assertEquals("2026-08-01T00:00:00Z", database.syncStateDao().get()?.cursor)
    }

    @Test
    fun importUploadsALocalPipelineArticleAndClearsTheMarker() = runBlocking {
        val articleId = "local-1"
        database.articleMetaDao().upsert(
            articleMetaEntity(articleId, status = ArticleStatus.ENRICHED).copy(localPipeline = LocalPipelineMode.ALL)
        )
        database.articlePayloadDao().upsert(
            articlePayloadEntity(articleId).copy(
                tokens = listOf(Token(index = 0, text = "body", start = 0, end = 4))
            )
        )
        insertOutbox(OutboxKind.IMPORT_ARTICLE, OutboxPayload.ImportArticle(articleId, enriched = true))
        harness.enqueue(
            articleJson(articleId, status = ArticleStatus.ENRICHED, enrichedAt = "2026-08-01T00:00:00Z"),
            code = 201
        )
        harness.enqueue("", code = 200)

        assertEquals(FlushStop.DRAINED, engine.flushOutbox())

        val meta = requireNotNull(database.articleMetaDao().getById(articleId))
        assertEquals("", meta.localPipeline)
        assertEquals(ArticleStatus.ENRICHED, meta.status)
        assertEquals(0, database.outboxDao().count())
    }

    @Test
    fun aPinToggledWhileTheImportIsInFlightIsNotLost() = runBlocking {
        val articleId = "local-1"
        database.articleMetaDao().upsert(
            articleMetaEntity(articleId, status = ArticleStatus.ENRICHED).copy(localPipeline = LocalPipelineMode.ALL)
        )
        database.articlePayloadDao().upsert(
            articlePayloadEntity(articleId).copy(
                tokens = listOf(Token(index = 0, text = "body", start = 0, end = 4))
            )
        )
        insertOutbox(OutboxKind.IMPORT_ARTICLE, OutboxPayload.ImportArticle(articleId, enriched = true))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/articles/import") {
                    runBlocking { database.articleMetaDao().setPinned(articleId, true) }
                    return MockResponse()
                        .setResponseCode(201)
                        .setHeader("Content-Type", "application/json")
                        .setBody(
                            articleJson(
                                articleId,
                                status = ArticleStatus.ENRICHED,
                                enrichedAt = "2026-08-01T00:00:00Z"
                            )
                        )
                }
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"applied":true}""")
            }
        }

        assertEquals(FlushStop.DRAINED, engine.flushOutbox())

        assertTrue(requireNotNull(database.articleMetaDao().getById(articleId)).pinned)
        val requests = (0 until server.requestCount).map { harness.takeRequest() }
        val pinRequest = requests.single { it.path == "/api/articles/$articleId/pin" }
        assertTrue(pinRequest.body.readUtf8().contains("\"pinned\":true"))
    }

    @Test
    fun fullSyncDeletesServerRemovedArticlesAndCascades() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("gone"))
        database.articlePayloadDao().upsert(articlePayloadEntity("gone"))
        database.progressDao().upsert(ProgressEntity("gone", 3, false, "2026-01-01T00:00:00Z"))
        database.threadCollapseDao().upsert(ThreadCollapseEntity("gone", listOf(2), "2026-01-01T00:00:00Z"))
        database.articleMetaDao().upsert(articleMetaEntity("kept"))
        harness.enqueue(configJson(articles = "[${articleJson("kept")}]"))

        assertEquals(SyncResult.SYNCED, engine.pull())

        assertNull(database.articleMetaDao().getById("gone"))
        assertNull(database.articlePayloadDao().getById("gone"))
        assertNull(database.progressDao().getById("gone"))
        assertNull(database.threadCollapseDao().getById("gone"))
        assertEquals("kept", database.articleMetaDao().getById("kept")?.id)
    }

    @Test
    fun deltaSyncKeepsArticlesAbsentFromTheResponse() = runBlocking {
        database.syncStateDao().upsert(SyncStateEntity(cursor = "2026-07-01T00:00:00Z"))
        database.articleMetaDao().upsert(articleMetaEntity("old1"))
        database.articleMetaDao().upsert(articleMetaEntity("old2"))
        harness.enqueue(
            configJson(
                articles = "[${articleJson("changed")}]",
                serverTime = "2026-08-01T00:00:00Z"
            )
        )

        assertEquals(SyncResult.SYNCED, engine.pull())

        assertEquals("old1", database.articleMetaDao().getById("old1")?.id)
        assertEquals("old2", database.articleMetaDao().getById("old2")?.id)
        assertEquals("changed", database.articleMetaDao().getById("changed")?.id)
    }

    @Test
    fun pendingDeleteIsNotReinsertedByAPull() = runBlocking {
        insertOutbox(OutboxKind.DELETE_ARTICLE, OutboxPayload.DeleteArticle("p"))
        harness.enqueue(configJson(articles = "[${articleJson("p")},${articleJson("q")}]"))

        assertEquals(SyncResult.SYNCED, engine.pull())

        assertNull(database.articleMetaDao().getById("p"))
        assertEquals("q", database.articleMetaDao().getById("q")?.id)
    }

    @Test
    fun fullSyncLeavesAPendingDeleteToTheOutbox() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("p"))
        insertOutbox(OutboxKind.DELETE_ARTICLE, OutboxPayload.DeleteArticle("p"))
        harness.enqueue(configJson(articles = "[]"))

        assertEquals(SyncResult.SYNCED, engine.pull())

        assertEquals("p", database.articleMetaDao().getById("p")?.id)
    }

    @Test
    fun pullKeepsLocalOnlyArticleColumns() = runBlocking {
        database.articleMetaDao().upsert(
            articleMetaEntity("a").copy(
                urlHash = "hash-a",
                updatedAt = "2026-07-01T00:00:00Z",
                rawResponse = """{"boom":true}""",
                error = "provider failed"
            )
        )
        harness.enqueue(configJson(articles = "[${articleJson("a")}]"))

        assertEquals(SyncResult.SYNCED, engine.pull())

        val stored = database.articleMetaDao().getById("a")
        assertEquals("hash-a", stored?.urlHash)
        assertEquals("2026-07-01T00:00:00Z", stored?.updatedAt)
        assertEquals("""{"boom":true}""", stored?.rawResponse)
        assertEquals("provider failed", stored?.error)
    }

    @Test
    fun progressMergesWhenTheServerInstantIsNewer() = runBlocking {
        database.progressDao().upsert(ProgressEntity("a", 1, false, "2026-01-01T00:00:00.999Z"))
        harness.enqueue(
            configJson(progress = "[${progressJson("a", 7, true, "2026-01-01T00:00:01.000000001Z")}]")
        )

        assertEquals(SyncResult.SYNCED, engine.pull())

        assertEquals(7, database.progressDao().getById("a")?.position)
    }

    @Test
    fun progressKeepsTheNewerLocalRow() = runBlocking {
        database.progressDao().upsert(ProgressEntity("a", 9, true, "2026-01-02T00:00:00.000Z"))
        harness.enqueue(configJson(progress = "[${progressJson("a", 1, false, "2026-01-01T00:00:00Z")}]"))

        assertEquals(SyncResult.SYNCED, engine.pull())

        assertEquals(9, database.progressDao().getById("a")?.position)
    }

    @Test
    fun collapsedBranchesMergeLastWriterWins() = runBlocking {
        database.threadCollapseDao().upsert(
            ThreadCollapseEntity("a", listOf(1), "2026-06-10T10:00:00.000Z")
        )
        database.threadCollapseDao().upsert(
            ThreadCollapseEntity("b", listOf(1), "2026-06-10T12:00:00.000Z")
        )
        harness.enqueue(
            configJson(
                collapsed = "[${collapsedJson("a", listOf(1, 7), "2026-06-10T11:00:00Z")}," +
                    "${collapsedJson("b", emptyList(), "2026-06-10T09:00:00Z")}]"
            )
        )

        assertEquals(SyncResult.SYNCED, engine.pull())

        assertEquals(listOf(1, 7), database.threadCollapseDao().getById("a")?.collapsed)
        assertEquals(listOf(1), database.threadCollapseDao().getById("b")?.collapsed)
    }

    @Test
    fun vocabUpsertsLiveEntriesAndAppliesTombstones() = runBlocking {
        database.vocabDao().upsert(vocabEntity("word:ru:deleted"))
        harness.enqueue(
            configJson(
                vocab = "[${vocabJson(entryKey = "word:ru:resilient", count = 3)}," +
                    "${vocabJson(entryKey = "word:ru:deleted", deletedAt = "2026-08-01T00:00:00Z")}]"
            )
        )

        assertEquals(SyncResult.SYNCED, engine.pull())

        assertEquals(3, database.vocabDao().getByKey("word:ru:resilient")?.count)
        assertNull(database.vocabDao().getByKey("word:ru:deleted"))
    }

    @Test
    fun vocabAbsenceNeverDeletesEntries() = runBlocking {
        database.vocabDao().upsert(vocabEntity("word:ru:resilient"))
        harness.enqueue(configJson(vocab = "[]"))

        assertEquals(SyncResult.SYNCED, engine.pull())

        assertEquals("word:ru:resilient", database.vocabDao().getByKey("word:ru:resilient")?.entryKey)
    }

    @Test
    fun unauthenticatedPullClearsTheSessionAndKeepsTheLibrary() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("kept"))
        harness.enqueue(anonymousConfigJson())

        assertEquals(SyncResult.UNAUTHORIZED, engine.pull())

        assertNull(harness.authStore.snapshot().authToken)
        assertEquals("kept", database.articleMetaDao().getById("kept")?.id)
        assertNull(database.syncStateDao().get())
    }

    @Test
    fun pullWithoutConnectivityReportsOffline() = runBlocking {
        server.shutdown()

        assertEquals(SyncResult.OFFLINE, engine.pull())
    }

    @Test
    fun pullMapsServerAndClientErrors() = runBlocking {
        harness.enqueue("""{"error":"boom"}""", code = 500)
        assertEquals(SyncResult.SERVER_ERROR, engine.pull())

        harness.enqueue("""{"error":"bad request"}""", code = 400)
        assertEquals(SyncResult.CLIENT_ERROR, engine.pull())

        harness.enqueue("""{"error":"slow down"}""", code = 429)
        assertEquals(SyncResult.RATE_LIMITED, engine.pull())
    }

    @Test
    fun prefetchCachesAStalePayloadAndStampsTheEnrichedAt() = runBlocking {
        val enrichedAt = "2026-02-03T00:00:00Z"
        database.articleMetaDao().upsert(
            articleMetaEntity("a", ArticleStatus.ENRICHED, enrichedAt, enrichmentVersion = 3)
        )
        database.articlePayloadDao().upsert(
            articlePayloadEntity("a", syncedUpdatedAt = "2026-02-02T00:00:00Z", enrichmentVersion = 3)
        )
        harness.enqueue(
            configJson(
                articles = "[${articleJson("a", ArticleStatus.ENRICHED, enrichedAt, 3)}]"
            )
        )
        harness.enqueue(articlePayloadJson("a", enrichmentVersion = 3))

        assertEquals(SyncResult.SYNCED, engine.pull())

        harness.takeRequest()
        val articleRequest = harness.takeRequest()
        assertEquals("/api/articles/a", articleRequest.requestUrl?.encodedPath)
        assertEquals(enrichedAt, articleRequest.requestUrl?.queryParameter("v"))
        assertEquals(enrichedAt, database.articlePayloadDao().getById("a")?.syncedUpdatedAt)
    }

    @Test
    fun prefetchSkipsAFreshPayload() = runBlocking {
        val enrichedAt = "2026-02-03T00:00:00Z"
        database.articleMetaDao().upsert(
            articleMetaEntity("a", ArticleStatus.ENRICHED, enrichedAt, enrichmentVersion = 3)
        )
        database.articlePayloadDao().upsert(
            articlePayloadEntity("a", syncedUpdatedAt = enrichedAt, enrichmentVersion = 3)
        )
        harness.enqueue(
            configJson(
                articles = "[${articleJson("a", ArticleStatus.ENRICHED, enrichedAt, 3)}]"
            )
        )

        assertEquals(SyncResult.SYNCED, engine.pull())

        assertEquals(1, server.requestCount)
    }

    @Test
    fun prefetchStopsAtTheFirstOfflineFailure() = runBlocking {
        database.articleMetaDao().upsert(
            articleMetaEntity("a", ArticleStatus.ENRICHED, "2026-02-03T00:00:00Z", enrichmentVersion = 3)
        )
        database.articleMetaDao().upsert(
            articleMetaEntity("b", ArticleStatus.ENRICHED, "2026-02-03T00:00:00Z", enrichmentVersion = 3)
        )
        harness.enqueue(
            configJson(
                articles = "[" +
                    "${articleJson("a", ArticleStatus.ENRICHED, "2026-02-03T00:00:00Z", 3)}," +
                    "${articleJson("b", ArticleStatus.ENRICHED, "2026-02-03T00:00:00Z", 3)}]"
            )
        )
        harness.enqueueDisconnect()

        assertEquals(SyncResult.SYNCED, engine.pull())

        val requested = (1..server.requestCount).map { harness.takeRequest().requestUrl?.encodedPath }
        assertEquals(1, requested.count { it == "/api/config" })
        // A retry may repeat the same article request, but the loop must not
        // advance to the second stale article once the network is gone.
        assertEquals(1, requested.drop(1).distinct().size, "paths=$requested")
        assertNull(database.articlePayloadDao().getById("a"))
        assertNull(database.articlePayloadDao().getById("b"))
    }

    @Test
    fun lookupsDrainInBatchesOfTwoHundredBeforeOtherMutations() = runBlocking {
        for (index in 1..250) {
            insertOutbox(
                OutboxKind.LOOKUP,
                OutboxPayload.Lookup(lookupEvent(id = "evt-$index"))
            )
        }
        insertOutbox(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle("https://example.com"))
        harness.enqueue("""{"accepted":200}""")
        harness.enqueue("""{"accepted":50}""")
        harness.enqueue("""{"id":"new","status":"queued"}""")

        assertEquals(FlushStop.DRAINED, engine.flushOutbox())

        val first = harness.takeRequest()
        val second = harness.takeRequest()
        val third = harness.takeRequest()
        assertEquals("/api/lookups", first.requestUrl?.encodedPath)
        assertEquals(200, first.bodyEventCount())
        assertEquals("/api/lookups", second.requestUrl?.encodedPath)
        assertEquals(50, second.bodyEventCount())
        assertEquals("/api/articles", third.requestUrl?.encodedPath)
        assertEquals(0, database.outboxDao().count())
    }

    @Test
    fun lookupsKeepEverythingWhenOffline() = runBlocking {
        insertOutbox(OutboxKind.LOOKUP, OutboxPayload.Lookup(lookupEvent("evt-1")))
        insertOutbox(OutboxKind.PIN, OutboxPayload.Pin("a1", pinned = true))
        harness.enqueueDisconnect()

        assertEquals(FlushStop.OFFLINE, engine.flushOutbox())

        assertEquals(2, database.outboxDao().count())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun rejectedLookupBatchIsDroppedSoLaterMutationsStillGoOut() = runBlocking {
        insertOutbox(OutboxKind.LOOKUP, OutboxPayload.Lookup(lookupEvent("evt-1")))
        insertOutbox(OutboxKind.PIN, OutboxPayload.Pin("a1", pinned = true))
        harness.enqueue("""{"error":"bad event"}""", code = 400)
        harness.enqueueNoContent()

        assertEquals(FlushStop.DRAINED, engine.flushOutbox())

        assertEquals(0, database.outboxDao().count())
        assertEquals("/api/lookups", harness.takeRequest().requestUrl?.encodedPath)
        assertEquals("/api/articles/a1/pin", harness.takeRequest().requestUrl?.encodedPath)
        assertTrue(harness.reporter.captures.any { it.attributes["kind"] == "lookup" })
    }

    @Test
    fun unauthorizedKeepsTheOutboxAndClearsTheToken() = runBlocking {
        insertOutbox(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle("u1"))
        insertOutbox(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle("u2"))
        harness.enqueue("""{"error":"unauthorized"}""", code = 401)

        assertEquals(FlushStop.UNAUTHORIZED, engine.flushOutbox())

        assertNull(harness.authStore.snapshot().authToken)
        assertEquals(2, database.outboxDao().count())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun rateLimitedKeepsTheEntryAndStopsTheDrain() = runBlocking {
        insertOutbox(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle("u1"))
        insertOutbox(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle("u2"))
        harness.enqueue("""{"error":"slow down"}""", code = 429)

        assertEquals(FlushStop.RATE_LIMITED, engine.flushOutbox())

        assertEquals(2, database.outboxDao().count())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun serverErrorKeepsTheEntryStopsAndReports() = runBlocking {
        insertOutbox(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle("u1"))
        insertOutbox(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle("u2"))
        harness.enqueue("""{"error":"boom"}""", code = 500)

        assertEquals(FlushStop.SERVER_ERROR, engine.flushOutbox())

        assertEquals(2, database.outboxDao().count())
        assertEquals(1, server.requestCount)
        val capture = harness.reporter.captures.single()
        assertEquals("sync", capture.area)
        assertEquals(500, capture.attributes["http_status"])
    }

    @Test
    fun clientErrorDropsTheEntryContinuesAndReportsRedacted() = runBlocking {
        insertOutbox(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle("https://secret.example/article"))
        insertOutbox(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle("u2"))
        harness.enqueue("""{"error":"unprocessable"}""", code = 422)
        harness.enqueue("""{"id":"u2","status":"queued"}""")

        assertEquals(FlushStop.DRAINED, engine.flushOutbox())

        assertEquals(0, database.outboxDao().count())
        assertEquals(2, server.requestCount)
        val capture = harness.reporter.captures.single()
        assertEquals("add_article", capture.attributes["kind"])
        assertEquals(422, capture.attributes["http_status"])
        assertEquals(listOf("type", "url"), capture.attributes["payload_keys"])
        assertTrue(capture.attributes["payload_bytes"] is Int)
        assertFalse(capture.attributes.toString().contains("secret.example"))
    }

    @Test
    fun progressEntrySupersededByANewerLocalRowIsNotSent() = runBlocking {
        database.progressDao().upsert(ProgressEntity("a", 9, true, "2026-01-02T00:00:00.000Z"))
        insertOutbox(
            OutboxKind.PROGRESS,
            OutboxPayload.ProgressState("a", 1, false, "2026-01-01T00:00:00.000Z")
        )

        assertEquals(FlushStop.DRAINED, engine.flushOutbox())

        assertEquals(0, server.requestCount)
        assertEquals(0, database.outboxDao().count())
    }

    @Test
    fun progressEntryNewerThanTheLocalRowIsSent() = runBlocking {
        database.progressDao().upsert(ProgressEntity("a", 1, false, "2026-01-01T00:00:00.000Z"))
        insertOutbox(
            OutboxKind.PROGRESS,
            OutboxPayload.ProgressState("a", 5, false, "2026-01-03T00:00:00.000Z")
        )
        harness.enqueue("""{"applied":true}""")

        assertEquals(FlushStop.DRAINED, engine.flushOutbox())

        val request = harness.takeRequest()
        assertEquals("/api/articles/a/progress", request.requestUrl?.encodedPath)
        assertEquals(5, request.bodyJson().getValue("position").jsonPrimitive.content.toInt())
    }

    @Test
    fun settingsFlushPersistsTheServerSnapshot() = runBlocking {
        insertOutbox(OutboxKind.SETTINGS, OutboxPayload.Settings(SettingsPatch(cefrLevel = "C1")))
        harness.enqueue(settingsJson(cefrLevel = "C1"))

        assertEquals(FlushStop.DRAINED, engine.flushOutbox())

        assertEquals("C1", database.syncStateDao().get()?.settings?.cefrLevel)
        assertEquals("C1", harness.takeRequest().bodyJson().getValue("cefr_level").jsonPrimitive.content)
    }

    @Test
    fun eachKindReachesItsEndpoint() = runBlocking {
        insertOutbox(
            OutboxKind.ADD_TEXT,
            OutboxPayload.AddText(text = "body", title = "T", url = "https://example.com")
        )
        insertOutbox(OutboxKind.DELETE_ARTICLE, OutboxPayload.DeleteArticle("d1"))
        insertOutbox(OutboxKind.RETRY, OutboxPayload.Retry("r1"))
        insertOutbox(OutboxKind.REENRICH, OutboxPayload.ReEnrich("e1", "topup"))
        insertOutbox(OutboxKind.PIN, OutboxPayload.Pin("p1", pinned = true))
        insertOutbox(OutboxKind.VOCAB_DELETE, OutboxPayload.VocabDelete("word:ru:resilient"))
        repeat(6) { harness.enqueue("""{"id":"x","status":"queued"}""") }

        assertEquals(FlushStop.DRAINED, engine.flushOutbox())

        val paths = (1..6).map { harness.takeRequest().requestUrl?.encodedPath }
        assertEquals(
            listOf(
                "/api/articles",
                "/api/articles/d1",
                "/api/articles/r1/retry",
                "/api/articles/e1/reenrich",
                "/api/articles/p1/pin",
                "/api/vocab/delete"
            ),
            paths
        )
    }

    @Test
    fun lookupEnqueuedAfterVocabDeleteDoesNotReorderBeforeDelete() = runBlocking {
        insertOutbox(OutboxKind.VOCAB_DELETE, OutboxPayload.VocabDelete("word:ru:resilient"))
        insertOutbox(OutboxKind.LOOKUP, OutboxPayload.Lookup(lookupEvent("evt-after-delete")))
        harness.enqueue("""{}""")
        harness.enqueue("""{"accepted":1}""")

        assertEquals(FlushStop.DRAINED, engine.flushOutbox())

        assertEquals("/api/vocab/delete", harness.takeRequest().requestUrl?.encodedPath)
        assertEquals("/api/lookups", harness.takeRequest().requestUrl?.encodedPath)
    }

    @Test
    fun malformedServerResponseRetainsOutboxEntryInsteadOfDroppingIt() = runBlocking {
        insertOutbox(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle("https://example.com/a"))
        harness.enqueue("<html>captive portal</html>", code = 200)

        assertEquals(FlushStop.SERVER_ERROR, engine.flushOutbox())
        assertEquals(1, database.outboxDao().count())
    }

    @Test
    fun manualLookupTranslatesPostsAndFillsTheLocalEntry() = runBlocking {
        database.vocabDao().upsert(vocabEntity("word:ru:resilient", count = 0, translation = ""))
        insertOutbox(
            OutboxKind.MANUAL_LOOKUP,
            OutboxPayload.Lookup(lookupEvent("evt-1", translation = "", source = "manual"))
        )
        harness.enqueue("""{"translation":"устойчивый","cefr_level":"B2"}""")
        harness.enqueue("""{"accepted":1}""")

        assertEquals(FlushStop.DRAINED, engine.flushOutbox())

        assertEquals("/api/translate", harness.takeRequest().requestUrl?.encodedPath)
        val lookup = harness.takeRequest()
        assertEquals("/api/lookups", lookup.requestUrl?.encodedPath)
        val event = lookup.bodyJson().getValue("events").jsonArray.single().jsonObject
        assertEquals("устойчивый", event.getValue("translation").jsonPrimitive.content)
        assertEquals("устойчивый", database.vocabDao().getByKey("word:ru:resilient")?.latestTranslation)
        assertEquals(0, database.outboxDao().count())
    }

    @Test
    fun manualLookupSkipsTranslationWhenTheTermAlreadyCarriesOne() = runBlocking {
        insertOutbox(OutboxKind.MANUAL_LOOKUP, OutboxPayload.Lookup(lookupEvent("evt-1")))
        harness.enqueue("""{"accepted":1}""")

        assertEquals(FlushStop.DRAINED, engine.flushOutbox())

        assertEquals("/api/lookups", harness.takeRequest().requestUrl?.encodedPath)
    }

    @Test
    fun rejectedTranslationStillSavesTheWordUntranslated() = runBlocking {
        insertOutbox(
            OutboxKind.MANUAL_LOOKUP,
            OutboxPayload.Lookup(lookupEvent("evt-1", translation = ""))
        )
        harness.enqueue("""{"error":"text is too long"}""", code = 400)
        harness.enqueue("""{"accepted":1}""")

        assertEquals(FlushStop.DRAINED, engine.flushOutbox())

        assertEquals("/api/translate", harness.takeRequest().requestUrl?.encodedPath)
        val lookup = harness.takeRequest()
        assertEquals("/api/lookups", lookup.requestUrl?.encodedPath)
        val event = lookup.bodyJson().getValue("events").jsonArray.single().jsonObject
        assertEquals("", event.getValue("translation").jsonPrimitive.content)
        assertEquals("vocab", harness.reporter.captures.single().area)
        assertEquals(0, database.outboxDao().count())
    }

    @Test
    fun manualLookupUnauthorizedKeepsTheSave() = runBlocking {
        insertOutbox(
            OutboxKind.MANUAL_LOOKUP,
            OutboxPayload.Lookup(lookupEvent("evt-1", translation = ""))
        )
        harness.enqueue("""{"error":"unauthorized"}""", code = 401)

        assertEquals(FlushStop.UNAUTHORIZED, engine.flushOutbox())

        assertEquals(1, database.outboxDao().count())
        assertNull(harness.authStore.snapshot().authToken)
    }

    @Test
    fun manualLookupServerErrorKeepsTheSaveForLater() = runBlocking {
        insertOutbox(
            OutboxKind.MANUAL_LOOKUP,
            OutboxPayload.Lookup(lookupEvent("evt-1", translation = ""))
        )
        harness.enqueue("""{"error":"provider down"}""", code = 502)

        assertEquals(FlushStop.SERVER_ERROR, engine.flushOutbox())

        assertEquals(1, database.outboxDao().count())
    }

    @Test
    fun reEnrichPendingMatchesOnlyTheQueuedArticle() = runBlocking {
        insertOutbox(OutboxKind.REENRICH, OutboxPayload.ReEnrich("a2", "full"))
        insertOutbox(OutboxKind.RETRY, OutboxPayload.Retry("a1"))

        assertTrue(engine.isReEnrichPending("a2"))
        assertFalse(engine.isReEnrichPending("a1"))

        database.outboxDao().deleteByIds(database.outboxDao().getAll().map { it.id })

        assertFalse(engine.isReEnrichPending("a2"))
    }

    @Test
    fun syncStopsBeforeThePullWhenTheDrainIsRateLimited() = runBlocking {
        insertOutbox(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle("u1"))
        harness.enqueue("""{"error":"slow down"}""", code = 429)

        assertEquals(SyncResult.RATE_LIMITED, engine.sync())

        assertEquals(1, server.requestCount)
        assertEquals(1, database.outboxDao().count())
    }

    @Test
    fun syncPullsAfterADrainedOutbox() = runBlocking {
        harness.enqueue(configJson(articles = "[${articleJson("a")}]"))

        assertEquals(SyncResult.SYNCED, engine.sync())

        assertEquals("a", database.articleMetaDao().getById("a")?.id)
    }

    private suspend fun insertOutbox(kind: OutboxKind, payload: OutboxPayload) {
        database.outboxDao().insert(
            OutboxEntity(kind = kind, payloadJson = OutboxPayloads.encode(payload), createdAt = "c")
        )
    }

    private fun vocabEntity(entryKey: String, count: Int = 3, translation: String = "устойчивый"): VocabEntryEntity =
        VocabEntryEntity(
            entryKey = entryKey,
            kind = "word",
            lemma = "resilient",
            targetLang = "ru",
            surfaceForms = listOf("resilient"),
            count = count,
            firstSeen = "2026-07-30T10:00:00Z",
            lastSeen = "2026-07-31T10:00:00Z",
            latestTranslation = translation,
            latestCefrLevel = null,
            latestPhraseType = null,
            latestContext = "context",
            latestArticleId = "a1",
            latestArticleTitle = "Article",
            latestSource = "tap",
            updatedAt = "2026-07-31T10:00:00Z"
        )

    private fun lookupEvent(id: String, translation: String = "устойчивый", source: String? = null): LookupEvent =
        DeepReaderJson.decodeFromString(
            lookupEventJson(id = id, translation = translation, source = source)
        )

    private fun RecordedRequest.bodyJson(): JsonObject = DeepReaderJson.parseToJsonElement(body.readUtf8()).jsonObject

    private fun RecordedRequest.bodyEventCount(): Int = bodyJson().getValue("events").jsonArray.size
}
