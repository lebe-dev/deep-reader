package ru.tinyops.deepreader.data.db

import androidx.room.TypeConverter
import ru.tinyops.deepreader.core.model.ChatMessage
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.MarkdownBudget
import ru.tinyops.deepreader.core.model.SentryConfig
import ru.tinyops.deepreader.core.model.ServerInfo
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.serialization.DeepReaderJson

/**
 * Stores structured columns as JSON.
 *
 * All payloads go through [DeepReaderJson] so the local representation matches
 * the wire contract and tolerates unknown fields written by a newer version.
 * The class is one converter bag for the whole database, hence the member count.
 */
@Suppress("TooManyFunctions")
class StorageTypeConverters {
    @TypeConverter
    fun encodeTokens(value: List<Token>?): String? = value?.let { DeepReaderJson.encodeToString(it) }

    @TypeConverter
    fun decodeTokens(value: String?): List<Token>? = value?.let { DeepReaderJson.decodeFromString(it) }

    @TypeConverter
    fun encodeEnrichment(value: Enrichment?): String? = value?.let { DeepReaderJson.encodeToString(it) }

    @TypeConverter
    fun decodeEnrichment(value: String?): Enrichment? = value?.let { DeepReaderJson.decodeFromString(it) }

    @TypeConverter
    fun encodeIntList(value: List<Int>?): String? = value?.let { DeepReaderJson.encodeToString(it) }

    @TypeConverter
    fun decodeIntList(value: String?): List<Int>? = value?.let { DeepReaderJson.decodeFromString(it) }

    @TypeConverter
    fun encodeStringList(value: List<String>?): String? = value?.let { DeepReaderJson.encodeToString(it) }

    @TypeConverter
    fun decodeStringList(value: String?): List<String>? = value?.let { DeepReaderJson.decodeFromString(it) }

    @TypeConverter
    fun encodeSettings(value: Settings?): String? = value?.let { DeepReaderJson.encodeToString(it) }

    @TypeConverter
    fun decodeSettings(value: String?): Settings? = value?.let { DeepReaderJson.decodeFromString(it) }

    @TypeConverter
    fun encodeMarkdownBudget(value: MarkdownBudget?): String? = value?.let { DeepReaderJson.encodeToString(it) }

    @TypeConverter
    fun decodeMarkdownBudget(value: String?): MarkdownBudget? = value?.let { DeepReaderJson.decodeFromString(it) }

    @TypeConverter
    fun encodeServerInfo(value: ServerInfo?): String? = value?.let { DeepReaderJson.encodeToString(it) }

    @TypeConverter
    fun decodeServerInfo(value: String?): ServerInfo? = value?.let { DeepReaderJson.decodeFromString(it) }

    @TypeConverter
    fun encodeSentryConfig(value: SentryConfig?): String? = value?.let { DeepReaderJson.encodeToString(it) }

    @TypeConverter
    fun decodeSentryConfig(value: String?): SentryConfig? = value?.let { DeepReaderJson.decodeFromString(it) }

    @TypeConverter
    fun encodeOutboxKind(value: OutboxKind): String = value.wireName

    @TypeConverter
    fun decodeOutboxKind(value: String): OutboxKind = OutboxKind.fromWireName(value)

    @TypeConverter
    fun encodeChatMessages(value: List<ChatMessage>?): String? = value?.let { DeepReaderJson.encodeToString(it) }

    @TypeConverter
    fun decodeChatMessages(value: String?): List<ChatMessage>? = value?.let { DeepReaderJson.decodeFromString(it) }
}
