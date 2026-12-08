// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.controllers

import android.os.Build
import com.microsoft.identity.common.java.authorities.Authority
import com.microsoft.identity.common.java.authorities.AzureActiveDirectoryB2CAuthority
import com.microsoft.identity.common.java.authscheme.BearerAuthenticationSchemeInternal
import com.microsoft.identity.common.java.cache.CacheRecord
import com.microsoft.identity.common.java.commands.parameters.InteractiveTokenCommandParameters
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.logging.DiagnosticContext
import com.microsoft.identity.common.java.logging.RequestContext
import com.microsoft.identity.common.java.providers.RawAuthorizationResult
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.*
import com.microsoft.identity.common.java.providers.oauth2.AuthorizationResult
import com.microsoft.identity.common.java.providers.oauth2.AuthorizationStatus
import com.microsoft.identity.common.java.providers.oauth2.OAuth2TokenCache
import com.microsoft.identity.common.java.providers.oauth2.OpenIdConnectPromptParameter
import com.microsoft.identity.common.java.providers.oauth2.TokenErrorResponse
import com.microsoft.identity.common.java.providers.oauth2.TokenResult
import com.microsoft.identity.common.java.request.SdkType
import com.microsoft.identity.common.java.ui.AuthorizationAgent
import com.microsoft.identity.internal.testutils.MockRecords
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Answers
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URL
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** Covers interactive authorization, code exchange, cache persistence, and preflight failures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class LocalMsalInteractiveExecutionTest {
    private val controller = LocalMSALController()
    private val components = mock<IPlatformComponents>(defaultAnswer = Answers.RETURNS_DEEP_STUBS)
    private val strategy = mock<MicrosoftStsOAuth2Strategy>()
    private val authority = mock<AzureActiveDirectoryB2CAuthority>()
    private val known = mock<Authority.KnownAuthorityResult>()
    private val cache = mock<OAuth2TokenCache<MicrosoftStsOAuth2Strategy,
        MicrosoftStsAuthorizationRequest, MicrosoftStsTokenResponse>>()
    private val tokenRequest = MicrosoftStsTokenRequest()
    private val tokenResponse = MicrosoftStsTokenResponse()
    private val record = CacheRecord.builder().account(MockRecords.getMockAccountRecord_AAD())
        .idToken(MockRecords.getMockIdTokenRecord_AAD())
        .accessToken(MockRecords.getMockAccessTokenRecord_AAD())
        .refreshToken(MockRecords.getMockRefreshTokenRecord_AAD()).build()
    private var authorization = MicrosoftStsAuthorizationResult(AuthorizationStatus.SUCCESS,
        MicrosoftStsAuthorizationResponse("synthetic-code", "state", emptyMap()))
    private lateinit var authorities: MockedStatic<Authority>
    private lateinit var parameters: InteractiveTokenCommandParameters

    @Before
    fun setUp() {
        val manager = mock<IFlightsManager>()
        whenever(manager.getFlightsProvider(any())).thenReturn(mock<IFlightsProvider>())
        CommonFlightsManager.initializeCommonFlightsManager(manager)
        DiagnosticContext.INSTANCE.setRequestContext(RequestContext().apply {
            put(DiagnosticContext.CORRELATION_ID, UUID.randomUUID().toString())
        })
        whenever(known.known).thenReturn(true)
        authorities = Mockito.mockStatic(Authority::class.java)
        authorities.`when`<Authority.KnownAuthorityResult> {
            Authority.getKnownAuthorityResult(authority)
        }.thenReturn(known)
        whenever(authority.authorityURL).thenReturn(URL("https://login.example.test/policy"))
        doReturn(strategy).whenever(authority).createOAuth2Strategy(any())
        whenever(strategy.createAuthorizationRequestBuilder(anyOrNull())).thenAnswer {
            MicrosoftStsAuthorizationRequest.Builder().setAuthority(
                URL("https://login.example.test/policy"))
        }
        doAnswer { CompletableFuture.completedFuture(authorization) }
            .whenever(strategy).requestAuthorization(any(), any())
        whenever(strategy.createTokenRequest(any(), any(), any())).thenReturn(tokenRequest)
        whenever(strategy.requestToken(tokenRequest)).thenReturn(TokenResult(tokenResponse))
        whenever(cache.saveAndLoadAggregatedAccountData(same(strategy), any(), same(tokenResponse)))
            .thenReturn(listOf(record))
        parameters = InteractiveTokenCommandParameters.builder().platformComponents(components)
            .authority(authority).clientId("synthetic-client")
            .redirectUri("msauth://synthetic-client/callback").scopes(mutableSetOf("User.Read"))
            .applicationName("synthetic-app").applicationVersion("1.0")
            .authenticationScheme(BearerAuthenticationSchemeInternal()).sdkType(SdkType.MSAL)
            .authorizationAgent(AuthorizationAgent.WEBVIEW).prompt(OpenIdConnectPromptParameter.SELECT_ACCOUNT)
            .oAuth2TokenCache(cache).build()
    }

    @After
    fun tearDown() {
        authorities.close()
        CommonFlightsManager.resetFlightsManager()
        DiagnosticContext.INSTANCE.clear()
    }

    @Test
    fun successfulAuthorizationExchangesCodePersistsTokensAndReturnsSavedAccount() {
        val result = controller.acquireToken(parameters)

        assertTrue(result.succeeded)
        assertSame(authorization, result.authorizationResult)
        assertEquals(record.accessToken.secret, result.localAuthenticationResult.accessToken)
        assertSame(record.account, result.localAuthenticationResult.accountRecord)
        assertFalse(result.localAuthenticationResult.isServicedFromCache)
        verify(strategy).requestToken(tokenRequest)
        verify(cache).saveAndLoadAggregatedAccountData(same(strategy), any(), same(tokenResponse))
    }

    @Test
    fun authorizationRequestIncludesDefaultScopesWithoutDroppingRequestedScope() {
        controller.acquireToken(parameters)
        val request = argumentCaptor<MicrosoftStsAuthorizationRequest>()
        verify(strategy).requestAuthorization(request.capture(), any())

        assertTrue(request.firstValue.scope.split(" ").containsAll(
            listOf("User.Read", "openid", "profile", "offline_access")))
        assertEquals("synthetic-client", request.firstValue.clientId)
        assertEquals("msauth://synthetic-client/callback", request.firstValue.redirectUri)
    }

    @Test
    fun codeExchangeIncludesCallingApplicationMetadata() {
        controller.acquireToken(parameters)

        assertEquals("synthetic-app", tokenRequest.clientAppName)
        assertEquals("1.0", tokenRequest.clientAppVersion)
    }

    @Test
    fun userCancellationDoesNotExchangeCodeOrMutateTokenCache() {
        authorization = MicrosoftStsAuthorizationResult(AuthorizationStatus.USER_CANCEL,
            MicrosoftStsAuthorizationErrorResponse("user_cancelled", "synthetic cancellation"))

        val result = controller.acquireToken(parameters)

        assertSame(authorization, result.authorizationResult)
        assertNull(result.tokenResult)
        assertNull(result.localAuthenticationResult)
        verify(strategy, never()).requestToken(any())
        verifyNoInteractions(cache)
    }

    @Test
    fun authorizationServerFailureDoesNotAttemptCodeExchange() {
        authorization = MicrosoftStsAuthorizationResult(AuthorizationStatus.FAIL,
            MicrosoftStsAuthorizationErrorResponse("access_denied", "synthetic decline"))

        val result = controller.acquireToken(parameters)

        assertEquals("access_denied", result.authorizationResult.authorizationErrorResponse.error)
        verify(strategy, never()).requestToken(any())
        verifyNoInteractions(cache)
    }

    @Test
    fun tokenEndpointFailurePreservesErrorWithoutSavingAnyCredentials() {
        val failure = TokenResult(TokenErrorResponse().apply {
            error = "invalid_grant"
            errorDescription = "synthetic expired authorization code"
        })
        whenever(strategy.requestToken(tokenRequest)).thenReturn(failure)

        val result = controller.acquireToken(parameters)

        assertSame(failure, result.tokenResult)
        assertNull(result.localAuthenticationResult)
        verifyNoInteractions(cache)
    }

    @Test
    fun networkPreflightFailureStopsBeforeAuthorizationAndCacheAccess() {
        val failure = ClientException("network_error", "synthetic network unavailable")
        val platformUtil = components.platformUtil
        doThrow(failure).whenever(platformUtil).throwIfNetworkNotAvailable(any())

        assertSame(failure, assertThrows(ClientException::class.java) {
            controller.acquireToken(parameters)
        })
        verifyNoInteractions(strategy, cache)
    }

    @Test
    fun unknownAuthorityStopsBeforeAuthorizationOrTokenExchange() {
        val failure = ClientException("unknown_authority", "synthetic untrusted authority")
        whenever(known.known).thenReturn(false)
        whenever(known.clientException).thenReturn(failure)

        assertSame(failure, assertThrows(ClientException::class.java) {
            controller.acquireToken(parameters)
        })
        verifyNoInteractions(strategy, cache)
    }

    @Test
    fun failedAuthorizationFutureIsPropagatedAndDoesNotMutateCache() {
        val failure = ClientException("authorization_failed", "synthetic UI failure")
        val future = CompletableFuture<AuthorizationResult<*, *>>()
        future.completeExceptionally(failure)
        doReturn(future).whenever(strategy).requestAuthorization(any(), any())

        val error = assertThrows(ExecutionException::class.java) {
            controller.acquireToken(parameters)
        }

        assertSame(failure, error.cause)
        verify(strategy, never()).requestToken(any())
        verifyNoInteractions(cache)
    }

    @Test
    fun tokenTransportFailureIsNotReportedAsASuccessfulAuthorization() {
        val failure = ClientException("network_error", "synthetic token transport failure")
        whenever(strategy.requestToken(tokenRequest)).thenThrow(failure)

        assertSame(failure, assertThrows(ClientException::class.java) {
            controller.acquireToken(parameters)
        })
        verifyNoInteractions(cache)
    }

    @Test
    fun cacheWriteFailureDoesNotReturnAnUnpersistedLocalAuthenticationResult() {
        val failure = ClientException("cache_write_failed", "synthetic cache failure")
        whenever(cache.saveAndLoadAggregatedAccountData(same(strategy), any(), same(tokenResponse)))
            .thenThrow(failure)

        assertSame(failure, assertThrows(ClientException::class.java) {
            controller.acquireToken(parameters)
        })
        verify(strategy).requestToken(tokenRequest)
    }

    @Test
    fun authorizationCompletionUsesSelectedPlatformAuthorizationStrategy() {
        controller.acquireToken(parameters)
        val raw = RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED)
        val selected = requireNotNull(components.authorizationStrategyFactory).getAuthorizationStrategy(
            parameters.authorizationAgent, parameters.browserSafeList, parameters.preferredBrowser, false)

        controller.onFinishAuthorizationSession(100, 200, RawAuthorizationResult.toPropertyBag(raw))

        verify(selected).completeAuthorization(eq(100), argThat {
            resultCode == RawAuthorizationResult.ResultCode.CANCELLED
        })
    }
}
