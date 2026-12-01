// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.controllers

import com.microsoft.identity.common.java.AuthenticationConstants
import com.microsoft.identity.common.java.authorities.Authority
import com.microsoft.identity.common.java.authscheme.BearerAuthenticationSchemeInternal
import com.microsoft.identity.common.java.cache.CacheRecord
import com.microsoft.identity.common.java.cache.ICacheRecord
import com.microsoft.identity.common.java.commands.parameters.RopcTokenCommandParameters
import com.microsoft.identity.common.java.dto.AccessTokenRecord
import com.microsoft.identity.common.java.dto.AccountRecord
import com.microsoft.identity.common.java.dto.RefreshTokenRecord
import com.microsoft.identity.common.java.exception.ArgumentException
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationRequest
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsOAuth2Strategy
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsTokenRequest
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsTokenResponse
import com.microsoft.identity.common.java.providers.oauth2.OAuth2TokenCache
import com.microsoft.identity.common.java.providers.oauth2.TokenErrorResponse
import com.microsoft.identity.common.java.providers.oauth2.TokenResult
import com.microsoft.identity.common.java.request.SdkType
import com.microsoft.identity.common.java.telemetry.CliTelemInfo
import com.microsoft.identity.common.java.util.IPlatformUtil
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.*
import java.io.IOException

class BaseControllerPasswordFlowTest {
    private val controller = Mockito.mock(BaseController::class.java, Mockito.CALLS_REAL_METHODS)
    private val platform = mock<IPlatformUtil>()
    private val components = mock<IPlatformComponents>()
    private val authority = mock<Authority>()
    private val strategy = mock<MicrosoftStsOAuth2Strategy>()
    private val cache = mock<OAuth2TokenCache<
        MicrosoftStsOAuth2Strategy, MicrosoftStsAuthorizationRequest, MicrosoftStsTokenResponse>>()
    private val request = MicrosoftStsTokenRequest()
    private val authorization = mock<MicrosoftStsAuthorizationRequest>()
    private val account = AccountRecord().apply { homeAccountId = "uid.utid" }
    private val saved = listOf<ICacheRecord>(CacheRecord.builder().account(account)
        .accessToken(AccessTokenRecord().apply { secret = "synthetic-at" })
        .refreshToken(RefreshTokenRecord().apply { secret = "synthetic-rt" }).build())

    @Before
    fun setUp() {
        whenever(components.platformUtil).thenReturn(platform)
        doReturn(strategy).whenever(authority).createOAuth2Strategy(any())
        whenever(strategy.createRopcTokenRequest(any())).thenReturn(request)
        doReturn(authorization).whenever(controller).getAuthorizationRequest(eq(strategy), any())
    }

    @Test
    fun successfulPasswordExchangeAddsDefaultScopesAndReturnsPersistedTokens() = knownAuthority {
        val response = MicrosoftStsTokenResponse()
        val tokenResult = TokenResult(response)
        doReturn(tokenResult).whenever(controller).executeTokenRequest(eq(strategy), same(request), any())
        whenever(cache.saveAndLoadAggregatedAccountData(strategy, authorization, response)).thenReturn(saved)

        val result = controller.acquireTokenWithPassword(parameters())

        assertSame(tokenResult, result.tokenResult)
        assertEquals("synthetic-at", result.localAuthenticationResult.accessToken)
        assertEquals("synthetic-rt", result.localAuthenticationResult.refreshToken)
        assertSame(account, result.localAuthenticationResult.accountRecord)
        assertFalse(result.localAuthenticationResult.isServicedFromCache)
        val actualParameters = argumentCaptor<RopcTokenCommandParameters>()
        verify(strategy).createRopcTokenRequest(actualParameters.capture())
        assertTrue(actualParameters.firstValue.scopes.containsAll(AuthenticationConstants.DEFAULT_SCOPES))
        assertTrue(actualParameters.firstValue.scopes.contains("User.Read"))
        assertEquals("user@example.test", actualParameters.firstValue.username)
        assertEquals("synthetic-password", actualParameters.firstValue.password)
        verify(platform).throwIfNetworkNotAvailable(false)
    }

    @Test
    fun successfulPasswordExchangePropagatesServerTelemetry() = knownAuthority {
        val response = MicrosoftStsTokenResponse()
        val tokenResult = TokenResult(response).apply {
            cliTelemInfo = CliTelemInfo().apply {
                speRing = "synthetic-ring"
                refreshTokenAge = "42"
            }
        }
        doReturn(tokenResult).whenever(controller).executeTokenRequest(eq(strategy), same(request), any())
        whenever(cache.saveAndLoadAggregatedAccountData(strategy, authorization, response)).thenReturn(saved)
        val result = controller.acquireTokenWithPassword(parameters()).localAuthenticationResult
        assertEquals("synthetic-ring", result.speRing)
        assertEquals("42", result.refreshTokenAge)
    }

    @Test
    fun failedPasswordExchangeNeverWritesToCache() = knownAuthority {
        val tokenResult = TokenResult(null, TokenErrorResponse().apply { error = "invalid_grant" })
        doReturn(tokenResult).whenever(controller).executeTokenRequest(eq(strategy), same(request), any())
        val result = controller.acquireTokenWithPassword(parameters())
        assertSame(tokenResult, result.tokenResult)
        assertNull(result.localAuthenticationResult)
        verifyNoInteractions(cache)
    }

    @Test
    fun missingTokenResultDoesNotProducePartialAuthenticationResult() = knownAuthority {
        doReturn(null).whenever(controller).executeTokenRequest(eq(strategy), same(request), any())
        val result = controller.acquireTokenWithPassword(parameters())
        assertNull(result.tokenResult)
        assertNull(result.localAuthenticationResult)
        verifyNoInteractions(cache)
    }

    @Test
    fun missingUsernameIsRejectedBeforeNetworkOrStrategyCreation() {
        assertThrows(ArgumentException::class.java) {
            controller.acquireTokenWithPassword(parameters().toBuilder().username("").build())
        }
        verifyNoInteractions(platform, authority, strategy, cache)
    }

    @Test
    fun missingPasswordIsRejectedBeforeNetworkOrStrategyCreation() {
        assertThrows(ArgumentException::class.java) {
            controller.acquireTokenWithPassword(parameters().toBuilder().password(null).build())
        }
        verifyNoInteractions(platform, authority, strategy, cache)
    }

    @Test
    fun unavailableNetworkPreventsPasswordRequestConstruction() {
        val failure = ClientException("network_unavailable", "synthetic offline failure")
        doThrow(failure).whenever(platform).throwIfNetworkNotAvailable(any())
        assertSame(failure, assertThrows(ClientException::class.java) {
            controller.acquireTokenWithPassword(parameters())
        })
        verify(authority, never()).createOAuth2Strategy(any())
        verifyNoInteractions(cache)
    }

    @Test
    fun unknownAuthorityRejectsPasswordBeforeRequestConstruction() {
        val failure = ClientException("unknown_authority", "synthetic untrusted authority")
        knownAuthority(failure) {
            assertSame(failure, assertThrows(ClientException::class.java) {
                controller.acquireTokenWithPassword(parameters())
            })
            verify(authority, never()).createOAuth2Strategy(any())
            verifyNoInteractions(cache)
        }
    }

    @Test
    fun transportFailureIsPreservedAndDoesNotMutateCache() = knownAuthority {
        val failure = IOException("synthetic transport failure")
        doThrow(failure).whenever(controller).executeTokenRequest(eq(strategy), same(request), any())
        assertSame(failure, assertThrows(IOException::class.java) {
            controller.acquireTokenWithPassword(parameters())
        })
        verifyNoInteractions(cache)
    }

    private fun parameters() = RopcTokenCommandParameters.builder().platformComponents(components)
        .username("user@example.test").password("synthetic-password")
        .authority(authority).clientId("client").redirectUri("msauth://test/redirect")
        .scopes(mutableSetOf("User.Read")).authenticationScheme(BearerAuthenticationSchemeInternal())
        .sdkType(SdkType.MSAL).oAuth2TokenCache(cache).build()

    private fun knownAuthority(failure: ClientException? = null, block: () -> Unit) {
        val known = mock<Authority.KnownAuthorityResult>()
        whenever(known.known).thenReturn(failure == null)
        whenever(known.clientException).thenReturn(failure)
        Mockito.mockStatic(Authority::class.java).use { authorities ->
            authorities.`when`<Authority.KnownAuthorityResult> {
                Authority.getKnownAuthorityResult(authority)
            }.thenReturn(known)
            block()
        }
    }
}
