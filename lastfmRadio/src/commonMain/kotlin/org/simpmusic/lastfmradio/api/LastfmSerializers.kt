/*
 * Ported from Pano Scrobbler by kawaiiDango (https://github.com/kawaiiDango/pano-scrobbler), files
 * ArrayOrObjectSerializers.kt, StringToPrimitiveSerializers.kt, ArtistOrStringSerializer.kt and
 * LastfmUnixTimestampSerializer.kt in composeApp/src/commonMain/kotlin/com/arn/scrobble/api/lastfm/.
 * Pano Scrobbler is licensed under the GNU General Public License v3, and so is this file.
 *
 * Changes for Last.fm Radio: trimmed to the types it reads; a value that doesn't parse becomes null
 * instead of 0 (an unknown listener count must not read as "no listeners"); timestamps stay in
 * epoch seconds; JSON-only, since these models are never decoded from anything else.
 */
@file:OptIn(ExperimentalSerializationApi::class)

package org.simpmusic.lastfmradio.api

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/*
 * Last.fm's JSON is a mechanical translation of its XML API. Any response can hit three quirks:
 *  - a list with one element arrives as a bare object, and an empty list as "" or not at all;
 *  - numbers arrive as strings ("1234", "0.85"), and occasionally as real JSON numbers;
 *  - an artist is an object ({"name": …} or {"#text": …}) in most places and a bare string in others.
 */

internal val LastfmJson =
    Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

private fun Decoder.jsonElement(): JsonElement =
    (this as? JsonDecoder)?.decodeJsonElement()
        ?: throw SerializationException("Last.fm models decode from JSON only")

private fun Decoder.primitiveContentOrNull(): String? = (jsonElement() as? JsonPrimitive)?.contentOrNull

/** A list that Last.fm may send as an array, a single object, or a placeholder string. */
internal open class ArrayOrObjectSerializer<T>(
    element: KSerializer<T>,
) : KSerializer<List<T>> {
    private val listSerializer = ListSerializer(element)

    override val descriptor: SerialDescriptor = listSerializer.descriptor

    override fun deserialize(decoder: Decoder): List<T> {
        val items =
            when (val element = decoder.jsonElement()) {
                is JsonArray -> element
                is JsonObject -> JsonArray(listOf(element))
                else -> JsonArray(emptyList())
            }
        return (decoder as JsonDecoder).json.decodeFromJsonElement(listSerializer, items)
    }

    override fun serialize(
        encoder: Encoder,
        value: List<T>,
    ) = listSerializer.serialize(encoder, value)
}

internal object ArtistListSerializer : ArrayOrObjectSerializer<LfmArtist>(LfmArtist.serializer())

internal object TrackListSerializer : ArrayOrObjectSerializer<LfmTrack>(LfmTrack.serializer())

internal object TagListSerializer : ArrayOrObjectSerializer<LfmTag>(LfmTag.serializer())

internal object LenientIntSerializer : KSerializer<Int?> {
    override val descriptor = Int.serializer().nullable.descriptor

    override fun deserialize(decoder: Decoder): Int? = decoder.primitiveContentOrNull()?.toIntOrNull()

    override fun serialize(
        encoder: Encoder,
        value: Int?,
    ) = encoder.encodeNullableSerializableValue(Int.serializer(), value)
}

internal object LenientLongSerializer : KSerializer<Long?> {
    override val descriptor = Long.serializer().nullable.descriptor

    override fun deserialize(decoder: Decoder): Long? = decoder.primitiveContentOrNull()?.toLongOrNull()

    override fun serialize(
        encoder: Encoder,
        value: Long?,
    ) = encoder.encodeNullableSerializableValue(Long.serializer(), value)
}

internal object LenientFloatSerializer : KSerializer<Float?> {
    override val descriptor = Float.serializer().nullable.descriptor

    override fun deserialize(decoder: Decoder): Float? = decoder.primitiveContentOrNull()?.toFloatOrNull()

    override fun serialize(
        encoder: Encoder,
        value: Float?,
    ) = encoder.encodeNullableSerializableValue(Float.serializer(), value)
}

/** "1"/"true" and "0"/"false", as Last.fm writes flags such as `loved` and `nowplaying`. */
internal object LenientBooleanSerializer : KSerializer<Boolean?> {
    override val descriptor = Boolean.serializer().nullable.descriptor

    override fun deserialize(decoder: Decoder): Boolean? =
        when (decoder.primitiveContentOrNull()?.lowercase()) {
            "1", "true" -> true
            "0", "false" -> false
            else -> null
        }

    override fun serialize(
        encoder: Encoder,
        value: Boolean?,
    ) = encoder.encodeNullableSerializableValue(Boolean.serializer(), value)
}

/** `{"uts": "1700000000", "#text": "…"}` (or `unixtime`, or a bare number) as epoch seconds. */
internal object LastfmDateSerializer : KSerializer<Long?> {
    override val descriptor = Long.serializer().nullable.descriptor

    override fun deserialize(decoder: Decoder): Long? =
        when (val element = decoder.jsonElement()) {
            is JsonObject -> {
                val field = element["uts"] ?: element["unixtime"]
                (field as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
            }
            is JsonPrimitive -> element.contentOrNull?.toLongOrNull()
            else -> null
        }

    override fun serialize(
        encoder: Encoder,
        value: Long?,
    ) = encoder.encodeNullableSerializableValue(Long.serializer(), value)
}

/** An artist given either as an object or as a bare name. */
internal object ArtistOrNameSerializer : KSerializer<LfmArtist> {
    override val descriptor = LfmArtist.serializer().descriptor

    override fun deserialize(decoder: Decoder): LfmArtist =
        when (val element = decoder.jsonElement()) {
            is JsonObject -> (decoder as JsonDecoder).json.decodeFromJsonElement(LfmArtist.serializer(), element)
            is JsonPrimitive -> LfmArtist(name = element.content)
            else -> throw SerializationException("Expected an artist object or name, got $element")
        }

    override fun serialize(
        encoder: Encoder,
        value: LfmArtist,
    ) = encoder.encodeSerializableValue(LfmArtist.serializer(), value)
}
