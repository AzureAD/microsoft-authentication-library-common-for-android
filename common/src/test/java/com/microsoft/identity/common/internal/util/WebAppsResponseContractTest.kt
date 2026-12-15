// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.util

import com.google.gson.JsonParser
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.*
import com.microsoft.identity.common.java.base64.Base64Util
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ErrorStrings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Covers Web Apps protocol responses, required values, and account/expiry conversion. */
@RunWith(RobolectricTestRunner::class)
class WebAppsResponseContractTest {
    @Test
    fun successfulResponseIsJsonEncodedUnderSuccessKeyOnly() {
        val bundle = WebAppsUtil.getResponseBundle(mapOf("access_token" to "synthetic-token", "expires_in" to 600))
        val json = JsonParser.parseString(bundle.getString(BROKER_WEB_APPS_SUCCESSFUL_RESULT)).asJsonObject
        assertEquals("synthetic-token", json["access_token"].asString)
        assertEquals(600, json["expires_in"].asInt)
        assertFalse(bundle.containsKey(BROKER_WEB_APPS_ERROR_RESULT))
    }

    @Test
    fun errorResponsePreservesCustomDescriptionAndExceptionDetails() {
        val bundle = WebAppsUtil.createErrorResponseBundle(
            ClientException("synthetic_failure", "synthetic detail"), "Unable to acquire token")
        val json = JsonParser.parseString(bundle.getString(BROKER_WEB_APPS_ERROR_RESULT)).asJsonObject
        val serialized = json.toString()
        assertEquals("OSError", json["code"].asString)
        assertTrue(serialized.contains("Unable to acquire token: ClientException: synthetic detail"))
        assertFalse(bundle.containsKey(BROKER_WEB_APPS_SUCCESSFUL_RESULT))
    }

    @Test
    fun blankDescriptionUsesDefaultErrorContext() {
        val result = WebAppsUtil.createErrorResponseString(IllegalStateException("synthetic"), " ")
        assertTrue(result.contains("Error occurred during operation: IllegalStateException: synthetic"))
    }

    @Test
    fun nullEmptyTextAndEmptyCollectionAreRejectedWithParameterName() {
        for (value in listOf(null, "", emptyList<String>())) {
            val failure = assertThrows(ClientException::class.java) {
                WebAppsUtil.requireNotNullOrEmpty(value, "synthetic_parameter")
            }
            assertEquals(ClientException.MISSING_PARAMETER, failure.errorCode)
            assertTrue(requireNotNull(failure.message).contains("synthetic_parameter"))
        }
    }

    @Test
    fun nonemptyValuesAreReturnedWithoutCopyOrTypeConversion() {
        val values = listOf("scope")
        assertSame(values, WebAppsUtil.requireNotNullOrEmpty(values, "scopes"))
        assertEquals(0, WebAppsUtil.requireNotNullOrEmpty(0, "count"))
    }

    @Test
    fun futureEpochReturnsRemainingTimeAndExpiredOrMalformedValuesReturnZero() {
        val before = System.currentTimeMillis() / 1000
        val target = before + 600
        val remaining = WebAppsUtil.computeRemainingSeconds(target.toString())
        val after = System.currentTimeMillis() / 1000
        assertTrue(remaining in (target - after)..(target - before))
        for (value in listOf(null, "", " ", "not-an-epoch", "0")) {
            assertEquals(0L, WebAppsUtil.computeRemainingSeconds(value))
        }
    }

    @Test
    fun homeAccountConvertsToUnpaddedBase64UrlClientInfo() {
        val encoded = requireNotNull(WebAppsUtil.homeAccountIdToClientInfo("synthetic-user.synthetic-tenant"))
        assertFalse(encoded.contains("="))
        val json = JsonParser.parseString(Base64Util.decodeUrlSafeStringToString(encoded)).asJsonObject
        assertEquals("synthetic-user", json["uid"].asString)
        assertEquals("synthetic-tenant", json["utid"].asString)
    }

    @Test
    fun incompleteOrAmbiguousHomeAccountIdsDoNotProduceClientInfo() {
        for (value in listOf(null, "", " ", "one", ".tenant", "user.", "user.tenant.extra")) {
            assertNull(WebAppsUtil.homeAccountIdToClientInfo(value))
        }
    }

    @Test
    fun redirectValidationNormalizesSchemeAndHostWithoutComparingPaths() {
        WebAppsUtil.validateMsalJsRedirectOrigin("HTTPS://EXAMPLE.TEST/callback", "https://example.test/sender")
        assertEquals("https://example.test", WebAppsUtil.getSchemeAndHost(" https://EXAMPLE.TEST/path "))
    }

    @Test
    fun schemeAndHostMismatchesCannotPassRedirectValidation() {
        for (redirect in listOf("http://example.test/callback", "https://different.test/callback")) {
            val failure = assertThrows(ClientException::class.java) {
                WebAppsUtil.validateMsalJsRedirectOrigin(redirect, "https://example.test/sender")
            }
            assertEquals(ErrorStrings.INVALID_REQUEST, failure.errorCode)
        }
    }

    @Test
    fun malformedOrRelativeUrlsCannotBeValidatedAsOrigins() {
        for (url in listOf("https://invalid host", "/relative/path", "https:/no-host")) {
            assertThrows(IllegalArgumentException::class.java) { WebAppsUtil.getSchemeAndHost(url) }
        }
    }
}
