// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.util

import com.google.gson.annotations.Expose
import com.microsoft.identity.common.java.commands.parameters.IHasExtraParameters
import org.junit.Assert.*
import org.junit.Test

/** Covers typed protocol payloads, extension parameters, and form/query encoding. */
class ObjectMapperProtocolContractTest {
    @Test
    fun extensionAwarePayloadRetainsTypedFieldsAndOnlyUnknownStringParameters() {
        val payload = ObjectMapper.deserializeJsonStringToObject(
            """{"text":"known","flag":true,"integer":7,"longValue":2147483648,"decimal":1.25,
                "nested":{"label":"child"},"items":["one","two"],"nullable":null,
                "extension":"preserved","unknown_number":3,"unknown_object":{"ignored":true}}""",
            Payload::class.java)
        assertEquals("known", payload.text)
        assertTrue(payload.flag)
        assertEquals(7, payload.integer)
        assertEquals(2147483648L, payload.longValue)
        assertEquals(1.25, payload.decimal, 0.0)
        assertEquals("child", requireNotNull(payload.nested).label)
        assertEquals(listOf("one", "two"), payload.items)
        assertNull(payload.nullable)
        assertEquals(mapOf("extension" to "preserved"), payload.extraParameters.associate { it.key to it.value })
    }

    @Test
    fun serializationOfExtensionAwarePayloadUsesKnownFields() {
        val payload = Payload().apply { text = "synthetic" }
        val restored = ObjectMapper.deserializeJsonStringToObject(
            ObjectMapper.serializeObjectToJsonString(payload), Payload::class.java)
        assertEquals("synthetic", restored.text)
        assertTrue(restored.extraParameters.none())
    }

    @Test
    fun exposedSerializationOmitsUnmarkedFields() {
        val value = ExposedPayload()
        val json = ObjectMapper.serializeExposedFieldsOfObjectToJsonString(value)
        assertEquals("""{"included":"synthetic"}""", json)
    }

    @Test
    fun formEncodingSortsKeysPreservesReservedCharactersAndOmitsNulls() {
        val encoded = ObjectMapper.serializeObjectToFormUrlEncoded(
            linkedMapOf("z" to "a+b=c", "a" to "two words", "omitted" to null))
        assertEquals("a=two+words&z=a%2Bb%3Dc", encoded)
        assertEquals(mapOf("a" to "two words", "z" to "a+b=c"),
            ObjectMapper.deserializeQueryStringToMap(encoded))
    }

    @Test
    fun queryDecoderSkipsIncompletePairsAndRetainsLastDuplicateValue() {
        val result = ObjectMapper.deserializeQueryStringToMap(
            "first=one&missing&empty=&=value&duplicate=before&duplicate=after&reserved=a%2Bb%3Dc")
        assertEquals(listOf("first", "duplicate", "reserved"), result.keys.toList())
        assertEquals(mapOf("first" to "one", "duplicate" to "after", "reserved" to "a+b=c"), result)
        assertTrue(ObjectMapper.deserializeQueryStringToMap(null).isEmpty())
    }

    @Test
    fun objectMapPreservesNestedDataAndBooleanTypes() {
        val result = ObjectMapper.serializeObjectHashMap(mapOf(
            "enabled" to true, "nested" to mapOf("name" to "synthetic")))
        assertEquals(true, result["enabled"])
        assertEquals(mapOf("name" to "synthetic"), result["nested"])
    }

    /** A protocol DTO with typed fields and separately retained extension parameters. */
    class Payload : IHasExtraParameters {
        var text: String? = null
        var flag = false
        var integer = 0
        var longValue = 0L
        var decimal = 0.0
        var nested: Nested? = null
        var items: List<String>? = null
        var nullable: String? = "initial"
        @Transient private var extensions: Iterable<Map.Entry<String, String>> = emptyList()

        override fun getExtraParameters(): Iterable<Map.Entry<String, String>> = extensions
        override fun setExtraParameters(params: Iterable<Map.Entry<String, String>>) { extensions = params }
    }

    /** Nested protocol data used to verify object-reader delegation. */
    class Nested { var label: String? = null }

    /** Deliberately separates explicitly exposed wire fields from implementation state. */
    class ExposedPayload {
        @Expose val included = "synthetic"
        val excluded = "internal"
    }
}
