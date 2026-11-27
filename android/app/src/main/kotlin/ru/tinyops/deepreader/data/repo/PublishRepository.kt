package ru.tinyops.deepreader.data.repo

import javax.inject.Inject
import javax.inject.Singleton
import ru.tinyops.deepreader.core.model.PublishRequest
import ru.tinyops.deepreader.core.model.PublishStatus
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall

/**
 * Public share links.
 *
 * Publishing needs an immediate server answer, so these calls are online-only
 * and never enter the outbox.
 */
@Singleton
class PublishRepository @Inject constructor(private val api: DeepReaderApi) {
    suspend fun status(articleId: String): PublishStatus = safeApiCall { api.getPublication(articleId) }

    suspend fun publish(articleId: String, title: String, description: String): PublishStatus =
        safeApiCall { api.publishArticle(articleId, PublishRequest(title = title, description = description)) }

    suspend fun unpublish(articleId: String) = safeApiCall { api.unpublishArticle(articleId) }
}
