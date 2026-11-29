package ru.tinyops.deepreader.core.serialization

import kotlinx.serialization.KSerializer
import ru.tinyops.deepreader.core.model.ArticleChat
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ChatMessage
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.GlossaryEntry
import ru.tinyops.deepreader.core.model.Phrase
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.SentenceTranslation
import ru.tinyops.deepreader.core.model.ThreadCollapse
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.VocabEntry

/** List adapters for wire collections that Go may encode as null. */

object ArticleMetaListSerializer :
    KSerializer<List<ArticleMeta>> by NullAsEmptyListSerializer(ArticleMeta.serializer())

object ProgressListSerializer :
    KSerializer<List<Progress>> by NullAsEmptyListSerializer(Progress.serializer())

object ThreadCollapseListSerializer :
    KSerializer<List<ThreadCollapse>> by NullAsEmptyListSerializer(ThreadCollapse.serializer())

object VocabEntryListSerializer :
    KSerializer<List<VocabEntry>> by NullAsEmptyListSerializer(VocabEntry.serializer())

object TokenListSerializer :
    KSerializer<List<Token>> by NullAsEmptyListSerializer(Token.serializer())

object DifficultWordListSerializer :
    KSerializer<List<DifficultWord>> by NullAsEmptyListSerializer(DifficultWord.serializer())

object PhraseListSerializer :
    KSerializer<List<Phrase>> by NullAsEmptyListSerializer(Phrase.serializer())

object SentenceTranslationListSerializer :
    KSerializer<List<SentenceTranslation>> by NullAsEmptyListSerializer(SentenceTranslation.serializer())

object GlossaryEntryListSerializer :
    KSerializer<List<GlossaryEntry>> by NullAsEmptyListSerializer(GlossaryEntry.serializer())

object ChatMessageListSerializer :
    KSerializer<List<ChatMessage>> by NullAsEmptyListSerializer(ChatMessage.serializer())

object ArticleChatListSerializer :
    KSerializer<List<ArticleChat>> by NullAsEmptyListSerializer(ArticleChat.serializer())
