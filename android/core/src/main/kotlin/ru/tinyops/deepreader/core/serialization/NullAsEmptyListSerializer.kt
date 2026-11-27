package ru.tinyops.deepreader.core.serialization

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Deserializes a JSON null as an empty list.
 *
 * Go encodes a nil slice as null, so collection fields need this adapter to keep
 * DTO properties non-null. Encoding is unchanged and always writes an array.
 */
class NullAsEmptyListSerializer<T>(
    private val elementSerializer: KSerializer<T>
) : KSerializer<List<T>> {
    private val delegate: KSerializer<List<T>> = ListSerializer(elementSerializer)

    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: List<T>) {
        delegate.serialize(encoder, value)
    }

    override fun deserialize(decoder: Decoder): List<T> {
        val jsonDecoder = decoder as? JsonDecoder ?: return delegate.deserialize(decoder)
        val element = jsonDecoder.decodeJsonElement()
        if (element is JsonNull) return emptyList()
        return jsonDecoder.json.decodeFromJsonElement(delegate, element)
    }
}

/** A list of strings where a Go nil slice may arrive as null. */
object StringListSerializer : KSerializer<List<String>> by NullAsEmptyListSerializer(String.serializer())

/** A list of ints where a Go nil slice may arrive as null. */
object IntListSerializer : KSerializer<List<Int>> by NullAsEmptyListSerializer(Int.serializer())
