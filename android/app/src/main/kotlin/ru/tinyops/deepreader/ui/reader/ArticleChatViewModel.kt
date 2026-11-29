package ru.tinyops.deepreader.ui.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ru.tinyops.deepreader.core.model.ChatMessage
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.local.ChatError
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.repo.ChatRepository
import ru.tinyops.deepreader.data.sync.NetworkMonitor

/** Optimistic user turn displayed while the model answer streams. */
data class PendingChatTurn(
    val question: String,
    val quote: String = ""
)

/** UI state of the per-article Q&A bottom sheet. */
data class ArticleChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val isStreaming: Boolean = false,
    val pendingUserTurn: PendingChatTurn? = null,
    val streamingAnswer: String = "",
    val error: String? = null,
    val restoreDraft: String? = null,
    val online: Boolean = true,
    val localMode: Boolean = false,
    val hasActiveLocalProvider: Boolean = true
) {
    val canAsk: Boolean
        get() = online && (!localMode || hasActiveLocalProvider) && !isStreaming

    val latestModel: String?
        get() = messages.lastOrNull { it.model.isNotBlank() }?.model
}

@HiltViewModel
class ArticleChatViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val chatRepository: ChatRepository,
    networkMonitor: NetworkMonitor,
    authStore: EncryptedAuthStore,
    localProviders: LocalLlmProviderStore
) : ViewModel() {
    private val articleId: String = checkNotNull(savedStateHandle.get<String>(ReaderViewModel.ARTICLE_ID_ARG))

    private val streamState = MutableStateFlow(StreamState())
    private var streamJob: Job? = null

    val state: StateFlow<ArticleChatUiState> = combine(
        chatRepository.observeMessages(articleId),
        streamState,
        networkMonitor.isOnline,
        authStore.mode,
        localProviders.observeAll()
    ) { messages, stream, online, mode, providers ->
        ArticleChatUiState(
            messages = messages,
            isStreaming = stream.isStreaming,
            pendingUserTurn = stream.pendingUserTurn,
            streamingAnswer = stream.streamingAnswer,
            error = stream.error,
            restoreDraft = stream.restoreDraft,
            online = online,
            localMode = mode == AppMode.LOCAL,
            hasActiveLocalProvider = providers.any { it.isActive }
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = ArticleChatUiState()
    )

    fun sendQuestion(question: String, quote: String?, onQuoteConsumed: () -> Unit = {}) {
        val trimmed = question.trim()
        if (trimmed.isEmpty() || streamState.value.isStreaming) return
        val cleanQuote = quote?.trim().orEmpty()
        if (cleanQuote.isNotEmpty()) onQuoteConsumed()

        streamState.value = StreamState(
            isStreaming = true,
            pendingUserTurn = PendingChatTurn(question = trimmed, quote = cleanQuote)
        )
        val job = viewModelScope.launch {
            try {
                chatRepository.askQuestion(
                    articleId = articleId,
                    question = trimmed,
                    quote = cleanQuote.ifEmpty { null }
                ) { delta ->
                    streamState.update { current ->
                        current.copy(streamingAnswer = current.streamingAnswer + delta)
                    }
                }
                streamState.value = StreamState()
            } catch (error: CancellationException) {
                streamState.value = StreamState()
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                streamState.value = StreamState(
                    error = formatChatError(error),
                    restoreDraft = trimmed
                )
            }
        }
        streamJob = job
    }

    fun stopStreaming() {
        streamJob?.cancel()
        streamJob = null
        streamState.value = StreamState()
    }

    fun clearChat() {
        if (streamState.value.isStreaming) return
        streamState.update { it.copy(error = null) }
        viewModelScope.launch {
            chatRepository.clearChat(articleId)
        }
    }

    fun consumeRestoredDraft() {
        streamState.update { it.copy(restoreDraft = null) }
    }

    private data class StreamState(
        val isStreaming: Boolean = false,
        val pendingUserTurn: PendingChatTurn? = null,
        val streamingAnswer: String = "",
        val error: String? = null,
        val restoreDraft: String? = null
    )

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        internal fun formatChatError(error: Throwable): String = when (error) {
            is ApiError.OfflineError -> "You are offline. Reconnect to ask questions."
            is ApiError.UnauthorizedError -> "Your session expired. Sign in again."
            is ApiError.RateLimitedError -> "Too many questions in a short period; wait a moment and try again."
            is ApiError.ClientError -> extractServerMessage(error.body) ?: "Request rejected (${error.status})."
            is ApiError.ServerError -> extractServerMessage(error.body)
                ?: error.body.takeIf { it.isNotBlank() }
                ?: "The model provider failed; try again."
            is ChatError.NoActiveProviderError -> "Configure a model provider in Settings to ask questions."
            is ChatError -> "Could not reach the model provider; try again."
            else -> error.message?.takeIf { it.isNotBlank() } ?: "Could not reach the model provider; try again."
        }

        private fun extractServerMessage(raw: String): String? = runCatching {
            DeepReaderJson.parseToJsonElement(raw)
                .jsonObject["error"]
                ?.jsonPrimitive
                ?.content
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}
