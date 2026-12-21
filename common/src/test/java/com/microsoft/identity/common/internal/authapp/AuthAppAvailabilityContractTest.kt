// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.internal.authapp

import android.webkit.WebView
import com.microsoft.identity.common.internal.ui.webview.AzureActiveDirectoryWebViewClient
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationRequest
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.never
import org.mockito.Mockito.`when`
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.verifyNoInteractions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class AuthAppAvailabilityContractTest {
    @Test
    fun parseAuthorizeDestination_usesOnlyValidPublicCloudHints() {
        val noHint = AuthAppAvailabilityRequestValidator.parse(
            "https://login.microsoftonline.com/common/oauth2/v2.0/authorize?prompt=select_account"
        )
        val emptyHintUrl = "https://login.microsoftonline.com/common/oauth2/authorize?login_hint="
        val emptyHint = AuthAppAvailabilityRequestValidator.parse(emptyHintUrl)
        val plusHint = AuthAppAvailabilityRequestValidator.parse(
            "https://login.microsoftonline.com/common/oauth2/v2.0/authorize?login_hint=User+Tag%40contoso.com"
        )

        assertNull(noHint?.upn)
        // Add account sends login_hint= with no value; it must stay eligible and enumerate all accounts.
        assertEquals(AuthAppAvailabilityDestination(emptyHintUrl, null), emptyHint)
        assertEquals("user+tag@contoso.com", plusHint?.upn)
        assertNull(AuthAppAvailabilityRequestValidator.parse(
            "https://login.microsoftonline.com/common/oauth2/authorize?login_hint=one%40contoso.com&LOGIN_HINT=two%40contoso.com"
        ))
        assertNull(AuthAppAvailabilityRequestValidator.parse(
            "https://login.microsoftonline.com/common/oauth2/authorize?prompt=login+none"
        ))
    }

    @Test
    fun parseAuthorizeDestination_rejectsUnapprovedDestinationsAndMalformedHints() {
        listOf(
            "http://login.microsoftonline.com/common/oauth2/authorize",
            "https://login.microsoftonline.com.attacker.test/common/oauth2/authorize",
            "https://login.microsoftonline.com:444/common/oauth2/authorize",
            "https://user@login.microsoftonline.com/common/oauth2/authorize",
            "https://login.microsoftonline.com/common/oauth2/authorize/extra",
            "https://login.microsoftonline.com/common/oauth2/authorize#fragment",
            "https://login.microsoftonline.com/common/oauth2/authorize?login_hint=user%ZZ%40contoso.com",
            "https://login.microsoftonline.com/common/oauth2/authorize?login_hint=not-an-upn",
            "https://login.microsoftonline.com/common/oauth2/authorize?login_hint=%20",
            "https://login.microsoftonline.com/common/oauth2/authorize?login_hint=&login_hint=user%40contoso.com"
        ).forEach { url ->
            assertNull(url, AuthAppAvailabilityRequestValidator.parse(url))
        }
    }

    @Test
    fun parse_loginHintFromRequestBuilder_trimsPaddingAndTreatsEmptyAsAllAccounts() {
        // Real apps reach the parser through Common's serializer; hand-written URLs hid the empty-hint bug.
        mapOf<String?, String?>(
            null to null,
            "" to null,
            " user@contoso.com" to "user@contoso.com",
            "User@Contoso.com " to "user@contoso.com"
        ).forEach { (hint, upn) ->
            val url = authorizeUrl(hint)
            assertEquals("hint=[$hint]", AuthAppAvailabilityDestination(url, upn), AuthAppAvailabilityRequestValidator.parse(url))
        }
        listOf(" ", "  ", "user @contoso.com").forEach { hint ->
            assertNull("hint=[$hint]", AuthAppAvailabilityRequestValidator.parse(authorizeUrl(hint)))
        }
    }

    @Test
    fun serializeHeader_encodesAccountsAndUsesEmptyOnlyForNoQualifyingAccounts() {
        val empty = AuthAppLocalHeader.serialize(emptySet()) as AvailabilityResult.Header
        val accounts = AuthAppLocalHeader.serialize(
            linkedSetOf("user+tag@contoso.com", "user+tag@contoso.com", "other@example.com")
        ) as AvailabilityResult.Header

        assertEquals("empty", empty.value)
        assertEquals("\"user%2Btag%40contoso.com\", \"other%40example.com\"", accounts.value)
    }

    @Test
    fun serializeHeader_enforcesTheCompleteHeaderByteLimit() {
        val at511 = AuthAppLocalHeader.serialize(linkedSetOf(upn(240), upn(241)))
        val at512 = AuthAppLocalHeader.serialize(linkedSetOf(upn(241), upn(241, "b")))
        val at513 = AuthAppLocalHeader.serialize(linkedSetOf(upn(241), upn(242, "b")))

        assertTrue(at511 is AvailabilityResult.Header)
        assertTrue(at512 is AvailabilityResult.Header)
        assertEquals(AvailabilityOutcome.OVERSIZED, (at513 as AvailabilityResult.Omitted).outcome)
    }

    @Test
    fun localHeader_isNotConsumedWhenMasterFlightTurnsOffAndIsSingleUseAfterReenablement() {
        val webView = mock(WebView::class.java)
        val client = mock(AzureActiveDirectoryWebViewClient::class.java)
        val destination = "https://login.microsoftonline.com/common/oauth2/authorize"
        val reusableHeaders = hashMapOf("Accept" to "application/json")
        val localHeader = AuthAppLocalHeader(destination, "\"user%40contoso.com\"", null)

        AuthAppLocalHeader.loadInitial(
            webView, client, destination, reusableHeaders, localHeader
        ) { false }
        verify(webView).loadUrl(destination, reusableHeaders)

        AuthAppLocalHeader.loadInitial(
            webView, client, destination, reusableHeaders, localHeader
        ) { true }
        verify(client).loadWithOneTimeHeader(
            webView,
            destination,
            hashMapOf(
                "Accept" to "application/json",
                "x-ms-authapp-local" to "\"user%40contoso.com\""
            )
        )

        AuthAppLocalHeader.loadInitial(
            webView, client, destination, reusableHeaders, localHeader
        ) { true }
        verify(webView, times(2)).loadUrl(destination, reusableHeaders)
        verify(client, times(1)).loadWithOneTimeHeader(
            webView,
            destination,
            hashMapOf(
                "Accept" to "application/json",
                "x-ms-authapp-local" to "\"user%40contoso.com\""
            )
        )
    }

    @Test
    fun localHeader_isConsumedByOnlyOneConcurrentMatchingLoad() {
        val webView = mock(WebView::class.java)
        val client = mock(AzureActiveDirectoryWebViewClient::class.java)
        val destination = "https://login.microsoftonline.com/common/oauth2/authorize"
        val headers = hashMapOf("Accept" to "application/json")
        val localHeader = AuthAppLocalHeader(destination, "\"user%40contoso.com\"", null)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)

        try {
            val loads = (1..2).map {
                executor.submit {
                    ready.countDown()
                    start.await()
                    AuthAppLocalHeader.loadInitial(
                        webView, client, destination, headers, localHeader
                    ) { true }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            loads.forEach { it.get(5, TimeUnit.SECONDS) }
        } finally {
            start.countDown()
            executor.shutdownNow()
        }

        verify(client, times(1)).loadWithOneTimeHeader(
            webView,
            destination,
            hashMapOf(
                "Accept" to "application/json",
                "x-ms-authapp-local" to "\"user%40contoso.com\""
            )
        )
        verify(webView, times(1)).loadUrl(destination, headers)
    }

    @Test
    fun localHeader_wrongDestinationDiscardsThePendingHeader() {
        val webView = mock(WebView::class.java)
        val client = mock(AzureActiveDirectoryWebViewClient::class.java)
        val destination = "https://login.microsoftonline.com/common/oauth2/authorize"
        val changedDestination = "$destination?changed=1"
        val headers = hashMapOf("Accept" to "application/json")
        val localHeader = AuthAppLocalHeader(destination, "\"user%40contoso.com\"", null)

        AuthAppLocalHeader.loadInitial(
            webView, client, changedDestination, headers, localHeader
        ) { true }
        AuthAppLocalHeader.loadInitial(
            webView, client, destination, headers, localHeader
        ) { true }

        verify(webView).loadUrl(changedDestination, headers)
        verify(webView).loadUrl(destination, headers)
        verifyNoInteractions(client)
    }

    @Test
    fun reusableHeaders_removeReservedNameWithoutMutatingCallerInput() {
        val input = hashMapOf(
            "X-MS-AUTHAPP-LOCAL" to "caller-value",
            "Accept" to "application/json"
        )

        val reusable = AuthAppLocalHeader.reusableHeaders(input)

        assertEquals(hashMapOf("Accept" to "application/json"), reusable)
        assertEquals(2, input.size)
    }

    @Test
    fun availabilityAttempt_onlyMostRecentEvaluationCanUpdateTelemetry() {
        val span = mock(Span::class.java)
        val spanContext = mock(SpanContext::class.java)
        `when`(span.spanContext).thenReturn(spanContext)
        `when`(spanContext.isValid).thenReturn(true)

        val first = AvailabilityAttempt.begin(span)
        assertEquals(AvailabilityAttempt.FLIGHT, first.assignCohort(true))
        val latest = AvailabilityAttempt.begin(span)
        assertEquals(AvailabilityAttempt.FLIGHT, latest.assignCohort(false))

        first.finish("stale_outcome", 10L)
        first.handoff(AvailabilityOutcome.HEADER_SENT)
        latest.finish(AvailabilityOutcome.HEADER_READY, 20L)
        latest.handoff(AvailabilityOutcome.HEADER_SENT)

        verify(span, never()).setAttribute(
            eq(AttributeName.auth_app_availability_outcome.name),
            eq("stale_outcome")
        )
        verify(span, never()).setAttribute(
            eq(AttributeName.auth_app_availability_duration_ms.name),
            eq(10L)
        )
        verify(span).setAttribute(
            eq(AttributeName.auth_app_availability_group.name),
            eq(AvailabilityAttempt.FLIGHT)
        )
        verify(span).setAttribute(
            eq(AttributeName.auth_app_availability_duration_ms.name),
            eq(20L)
        )
        verify(span).setAttribute(
            eq(AttributeName.auth_app_availability_outcome.name),
            eq(AvailabilityOutcome.HEADER_SENT)
        )
    }

    private fun upn(length: Int, prefix: String = "a"): String =
        prefix + "@" + "x".repeat(length - prefix.length - 1)

    private fun authorizeUrl(loginHint: String?): String = MicrosoftStsAuthorizationRequest.Builder()
        .setAuthority(URL("https://login.microsoftonline.com/organizations"))
        .setLoginHint(loginHint)
        .build()
        .authorizationRequestAsHttpRequest
        .toString()
}
