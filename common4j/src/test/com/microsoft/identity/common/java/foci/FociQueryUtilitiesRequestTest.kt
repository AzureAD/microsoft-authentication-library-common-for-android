// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.foci

import com.microsoft.identity.common.java.authscheme.BearerAuthenticationSchemeInternal
import com.microsoft.identity.common.java.cache.CacheRecord
import com.microsoft.identity.common.java.cache.BrokerOAuth2TokenCache
import com.microsoft.identity.common.java.controllers.BaseController
import com.microsoft.identity.common.java.dto.AccountRecord
import com.microsoft.identity.common.java.dto.RefreshTokenRecord
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAccount
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationRequest
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsOAuth2Configuration
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsOAuth2Strategy
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsRefreshToken
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsTokenRequest
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsTokenResponse
import com.microsoft.identity.common.java.providers.microsoft.MicrosoftTokenErrorResponse
import com.microsoft.identity.common.java.providers.oauth2.TokenResult
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.*
import java.io.IOException
import java.net.URL
import java.util.UUID

class FociQueryUtilitiesRequestTest {
    private val cache = mock<BrokerOAuth2TokenCache<MicrosoftStsOAuth2Strategy,
        MicrosoftStsAuthorizationRequest, MicrosoftStsTokenResponse,
        MicrosoftStsAccount, MicrosoftStsRefreshToken>>()
    private val account = AccountRecord().apply {
        realm = "tenant"
        homeAccountId = "uid.utid"
        environment = "login.example.test"
    }
    private val refreshToken = RefreshTokenRecord().apply {
        environment = "login.example.test"
        secret = "synthetic-refresh-token"
    }
    private val request = MicrosoftStsTokenRequest()
    private val response = MicrosoftStsTokenResponse().apply { accessToken = "synthetic-access-token" }
    private lateinit var strategy: MicrosoftStsOAuth2Strategy
    private lateinit var config: MicrosoftStsOAuth2Configuration

    @Test
    fun refreshRequestPreservesCallerParametersAndUsesBearerScheme() {
        val strategy = mock<MicrosoftStsOAuth2Strategy>()
        whenever(strategy.createRefreshTokenRequest(any())).thenReturn(request)
        val correlation = UUID.randomUUID()
        val result = FociQueryUtilities.createTokenRequest(
            "client", "User.Read", "synthetic-rt", "msauth://test/redirect",
            strategy, correlation, "1"
        )
        assertSame(request, result)
        assertEquals("client", result.clientId)
        assertEquals("User.Read", result.scope)
        assertEquals("synthetic-rt", result.refreshToken)
        assertEquals("msauth://test/redirect", result.redirectUri)
        assertEquals(correlation, result.correlationId)
        assertEquals("1", result.idTokenVersion)
        verify(strategy).createRefreshTokenRequest(isA<BearerAuthenticationSchemeInternal>())
    }

    @Test
    fun refreshRequestAcceptsMissingCorrelationWithoutInventingOne() {
        val strategy = mock<MicrosoftStsOAuth2Strategy>()
        whenever(strategy.createRefreshTokenRequest(any())).thenReturn(request)
        assertNull(FociQueryUtilities.createTokenRequest(
            "client", "openid", "synthetic-rt", "msauth://test/redirect",
            strategy, null, "2"
        ).correlationId)
    }

    @Test
    fun successfulQueryUsesTenantAuthorityAndPersistsMatchingAuthorizationContext() {
        withStrategy(TokenResult(response)) {
            assertEquals(FociQueryOutcome.GRANTED, query())
            assertEquals("https://login.example.test/tenant", config.authorityUrl.toString())
            assertEquals("client", request.clientId)
            assertEquals(refreshToken.secret, request.refreshToken)
            assertEquals("2", request.idTokenVersion)
            assertEquals(BaseController.getDelimitedDefaultScopeString(), request.scope)
            assertNotNull(request.correlationId)
            val saved = argumentCaptor<MicrosoftStsAuthorizationRequest>()
            verify(cache).save(eq(strategy), saved.capture(), same(response))
            assertEquals("client", saved.firstValue.clientId)
            assertEquals(request.scope, saved.firstValue.scope)
            assertEquals(request.correlationId, saved.firstValue.correlationId)
            assertEquals(request.redirectUri, saved.firstValue.redirectUri)
            verify(strategy).createAuthorizationRequestBuilder(same(account))
        }
    }

    @Test
    fun missingRealmUsesCommonAuthority() {
        account.realm = null
        withStrategy(error("invalid_grant", "client_mismatch")) {
            assertEquals(FociQueryOutcome.CLIENT_MISMATCH, query())
            assertEquals("/common", config.authorityUrl.path)
            verifyNoInteractions(cache)
        }
    }

    @Test
    fun emptyRealmUsesCommonAuthority() {
        account.realm = ""
        withStrategy(error("invalid_grant", "bad_token")) {
            assertEquals(FociQueryOutcome.BAD_TOKEN, query())
            assertEquals("/common", config.authorityUrl.path)
        }
    }

    @Test
    fun teamsAgentRequestsPreauthorizedResourceAlongsideDefaultScopes() {
        withStrategy(TokenResult(response)) {
            assertEquals(FociQueryOutcome.GRANTED, query("87749df4-7ccf-48f8-aa87-704bad0e0e16"))
            assertEquals(
                "https://devicemgmt.teams.microsoft.com/.default " +
                    BaseController.getDelimitedDefaultScopeString(),
                request.scope
            )
        }
    }

    @Test
    fun rejectedQueryNeverWritesTokensToCache() {
        withStrategy(error("unauthorized_client", "protection_policy_required")) {
            assertEquals(FociQueryOutcome.PROTECTION_POLICY_REQUIRED, query())
            verifyNoInteractions(cache)
            verify(strategy, never()).createAuthorizationRequestBuilder(any())
        }
    }

    @Test
    fun booleanCacheRecordOverloadReturnsTrueOnlyWhenGranted() {
        withStrategy(TokenResult(response)) {
            val record = CacheRecord.builder().account(account).refreshToken(refreshToken).build()
            assertTrue(FociQueryUtilities.tryFociTokenWithGivenClientId(
                cache, "client", "msauth://test/redirect", record
            ))
            verify(cache).save(eq(strategy), any(), same(response))
        }
    }

    @Test
    fun booleanTokenOverloadReturnsFalseWithoutDiscardingFailedQuerySafety() {
        withStrategy(error("invalid_grant", "client_mismatch")) {
            assertFalse(FociQueryUtilities.tryFociTokenWithGivenClientId(
                cache, "client", "msauth://test/redirect", refreshToken, account
            ))
            verifyNoInteractions(cache)
        }
    }

    @Test
    fun transportFailurePropagatesWithoutSaving() {
        val failure = IOException("synthetic offline failure")
        withStrategy(TokenResult(response), transportFailure = failure) {
            assertSame(failure, assertThrows(IOException::class.java) { query() })
            verifyNoInteractions(cache)
        }
    }

    @Test
    fun cacheWriteFailurePropagatesRatherThanReportingMembershipSuccess() {
        withStrategy(TokenResult(response)) {
            val failure = ClientException("cache_failure", "synthetic cache failure")
            whenever(cache.save(any(), any(), same(response))).thenThrow(failure)
            assertSame(failure, assertThrows(ClientException::class.java) { query() })
        }
    }

    private fun query(clientId: String = "client"): FociQueryOutcome =
        FociQueryUtilities.queryFociMembership(
            cache, clientId, "msauth://test/redirect", refreshToken, account
        )

    private fun error(code: String, subError: String) = TokenResult(null,
        MicrosoftTokenErrorResponse().apply {
            statusCode = 400
            error = code
            setSubError(subError)
        })

    private fun withStrategy(
        result: TokenResult,
        transportFailure: IOException? = null,
        assertions: () -> Unit
    ) {
        Mockito.mockConstruction(MicrosoftStsOAuth2Strategy::class.java) { constructed, context ->
            strategy = constructed
            config = context.arguments()[0] as MicrosoftStsOAuth2Configuration
            whenever(constructed.createRefreshTokenRequest(any())).thenReturn(request)
            whenever(constructed.requestToken(any())).thenAnswer {
                if (transportFailure != null) throw transportFailure
                result
            }
            whenever(constructed.createAuthorizationRequestBuilder(any())).thenAnswer {
                MicrosoftStsAuthorizationRequest.Builder()
                    .setAuthority(URL("https://login.example.test/tenant"))
            }
        }.use { assertions() }
    }
}
