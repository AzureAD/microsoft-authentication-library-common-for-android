// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.adal.internal.util

import com.microsoft.identity.common.internal.util.StringUtil
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Protects legacy authentication header and URL encoding contracts. */
@RunWith(RobolectricTestRunner::class)
class LegacyProtocolStringContractTest {
    @Test
    fun quotedAuthenticationHeaderDoesNotSplitAtEmbeddedComma() {
        assertEquals(listOf("realm=\"synthetic,tenant\"", " nonce=\"abc\"", "version=1"),
            StringExtensions.splitWithQuotes("realm=\"synthetic,tenant\", nonce=\"abc\", ,version=1", ','))
        assertEquals("synthetic-value", StringExtensions.removeQuoteInHeaderValue("\"synthetic-value\""))
        assertNull(StringExtensions.removeQuoteInHeaderValue(" "))
    }

    @Test
    fun headerPrefixRequiresWhitespaceAndChallengeBody() {
        assertTrue(StringExtensions.hasPrefixInHeader("PKeyAuth nonce=value", "PKeyAuth"))
        assertFalse(StringExtensions.hasPrefixInHeader("PKeyAuth", "PKeyAuth"))
        assertFalse(StringExtensions.hasPrefixInHeader("PKeyAuthentication nonce=value", "PKeyAuth"))
        assertFalse(StringExtensions.hasPrefixInHeader("Bearer nonce=value", "PKeyAuth"))
    }

    @Test
    fun queryParametersAreDecodedWithoutTreatingFragmentsAsAuthorizationResult() {
        val values = StringExtensions.getUrlParameters(
            "msauth://synthetic?code=a%2Bb%3Dc&state=two+words#code=fragment-code")
        assertEquals(mapOf("code" to "a+b=c", "state" to "two words"), values)
    }

    @Test
    fun queryAppendPreservesExistingParameterAndRoundTripsReservedCharacters() {
        val url = StringExtensions.appendQueryParameterToUrl("https://example.test/auth?existing=1",
            linkedMapOf("state" to "a+b c", "redirect_uri" to "msauth://synthetic/callback"))
        assertEquals(mapOf("existing" to "1", "state" to "a+b c",
            "redirect_uri" to "msauth://synthetic/callback"), StringExtensions.getUrlParameters(url))
        assertEquals("https://example.test/auth#fragment",
            StringExtensions.removeQueryParameterFromUrl("https://example.test/auth?code=secret#fragment"))
    }

    @Test
    fun emptyQueryAppendLeavesUrlUnchangedAndBlankEndpointIsRejected() {
        val url = "https://example.test/auth?existing=1"
        assertEquals(url, StringExtensions.appendQueryParameterToUrl(url, emptyMap()))
        assertThrows(IllegalArgumentException::class.java) {
            StringExtensions.appendQueryParameterToUrl(" ", mapOf("state" to "synthetic"))
        }
    }

    @Test
    fun urlFormEncodingDistinguishesLiteralPlusFromSpace() {
        val text = "synthetic+a b&c=d"
        assertEquals("synthetic%2Ba+b%26c%3Dd", StringExtensions.urlFormEncode(text))
        assertEquals(text, StringExtensions.urlFormDecode(StringExtensions.urlFormEncode(text)))
    }

    @Test
    fun scopeSerializationHonorsIterationOrderAndAvoidsTrailingDelimiter() {
        assertEquals("User.Read openid profile",
            StringUtil.convertSetToString(linkedSetOf("User.Read", "openid", "profile"), " "))
        assertEquals("one,two,three", StringUtil.join(',', listOf("one", "two", "three")))
        assertEquals("", StringUtil.join(',', emptyList()))
        assertEquals("", StringUtil.convertSetToString(emptySet(), " "))
        assertEquals("", StringUtil.convertSetToString(setOf("scope"), null))
    }

    @Test
    fun tenantExtractionRejectsPartialOrAmbiguousHomeAccountIds() {
        val valid = StringUtil.getTenantInfo("synthetic-user.synthetic-tenant")
        assertEquals("synthetic-user", valid.key)
        assertEquals("synthetic-tenant", valid.value)
        for (invalid in listOf("single", ".tenant", "user.", "user.tenant.extra")) {
            val result = StringUtil.getTenantInfo(invalid)
            assertNull(result.key)
            assertNull(result.value)
        }
    }

    @Test
    fun hashUsesStableSha256Base64WithoutLineBreaks() {
        assertEquals("ungWv48Bz+pBQUDeXa4iI7ADYaOWF3qctBD/YfIAFa0=", StringExtensions.createHash("abc"))
        assertEquals("", StringExtensions.createHash(""))
        assertNull(StringExtensions.createHash(null))
    }
}
