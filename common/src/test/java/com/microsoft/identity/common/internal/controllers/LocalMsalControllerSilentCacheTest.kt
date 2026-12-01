// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.controllers

import com.microsoft.identity.common.java.authorities.Authority
import com.microsoft.identity.common.java.authorities.AzureActiveDirectoryB2CAuthority
import com.microsoft.identity.common.java.authscheme.BearerAuthenticationSchemeInternal
import com.microsoft.identity.common.java.cache.AccountDeletionRecord
import com.microsoft.identity.common.java.cache.CacheRecord
import com.microsoft.identity.common.java.cache.ICacheRecord
import com.microsoft.identity.common.java.commands.parameters.CommandParameters
import com.microsoft.identity.common.java.commands.parameters.DeviceCodeFlowCommandParameters
import com.microsoft.identity.common.java.commands.parameters.RemoveAccountCommandParameters
import com.microsoft.identity.common.java.commands.parameters.SilentTokenCommandParameters
import com.microsoft.identity.common.java.dto.AccessTokenRecord
import com.microsoft.identity.common.java.dto.AccountRecord
import com.microsoft.identity.common.java.dto.RefreshTokenRecord
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.java.exception.ServiceException
import com.microsoft.identity.common.java.exception.UiRequiredException
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationRequest
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationResponse
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationResult
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsOAuth2Strategy
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsTokenRequest
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsTokenResponse
import com.microsoft.identity.common.java.providers.oauth2.OAuth2TokenCache
import com.microsoft.identity.common.java.providers.oauth2.AuthorizationStatus
import com.microsoft.identity.common.java.providers.oauth2.TokenErrorResponse
import com.microsoft.identity.common.java.providers.oauth2.TokenResult
import com.microsoft.identity.common.java.request.SdkType
import com.microsoft.identity.common.java.util.IPlatformUtil
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URL

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class LocalMsalControllerSilentCacheTest {
    private val controller = LocalMSALController()
    private val cache = mock<OAuth2TokenCache<
        MicrosoftStsOAuth2Strategy, MicrosoftStsAuthorizationRequest, MicrosoftStsTokenResponse>>()
    private val strategy = mock<MicrosoftStsOAuth2Strategy>()
    private val authority = mock<AzureActiveDirectoryB2CAuthority>()
    private val components = mock<IPlatformComponents>()
    private val platform = mock<IPlatformUtil>()
    private val scheme = BearerAuthenticationSchemeInternal()
    private val account = AccountRecord().apply {
        homeAccountId = "home.tenant"
        localAccountId = "local"
        realm = "tenant"
    }
    private val access = AccessTokenRecord().apply {
        secret = "cached-access"
        expiresOn = "4102444800"
        target = "User.Read"
    }
    private val refresh = RefreshTokenRecord().apply { secret = "synthetic-refresh" }
    private lateinit var authorities: MockedStatic<Authority>
    private lateinit var parameters: SilentTokenCommandParameters

    @Before
    fun setUp() {
        whenever(components.platformUtil).thenReturn(platform)
        whenever(authority.authorityTypeString).thenReturn(Authority.B2C)
        whenever(authority.authorityURL).thenReturn(URL("https://login.example.test/policy"))
        doReturn(strategy).whenever(authority).createOAuth2Strategy(any())
        whenever(cache.getAccountByHomeAccountId(null, "client", "home.tenant")).thenReturn(account)
        whenever(strategy.validateCachedResult(any(), any())).thenReturn(true)
        configureRecord(access, refresh)
        val known = mock<Authority.KnownAuthorityResult>()
        whenever(known.known).thenReturn(true)
        authorities = Mockito.mockStatic(Authority::class.java)
        authorities.`when`<Authority.KnownAuthorityResult> {
            Authority.getKnownAuthorityResult(authority)
        }.thenReturn(known)
        parameters = SilentTokenCommandParameters.builder()
            .platformComponents(components)
            .authority(authority)
            .account(account)
            .clientId("client")
            .scopes(mutableSetOf("User.Read"))
            .authenticationScheme(scheme)
            .sdkType(SdkType.MSAL)
            .oAuth2TokenCache(cache)
            .build()
    }

    @After
    fun tearDown() {
        authorities.close()
    }

    @Test
    fun validUnexpiredCacheEntryIsReturnedWithoutNetworkOrMutation() {
        val result = controller.acquireTokenSilent(parameters).localAuthenticationResult
        assertTrue(result.isServicedFromCache)
        assertEquals("cached-access", result.accessToken)
        assertSame(account, result.accountRecord)
        verify(strategy, never()).requestToken(any())
        verify(cache, never()).removeCredential(any())
        verifyNoInteractions(platform)
    }

    @Test
    fun forceRefreshRenewsTokenEvenWhenCachedAccessTokenIsValid() {
        configureRenewal()
        val result = controller.acquireTokenSilent(parameters.toBuilder().forceRefresh(true).build())
        assertFalse(result.localAuthenticationResult.isServicedFromCache)
        assertEquals("renewed-access", result.localAuthenticationResult.accessToken)
        verify(strategy).requestToken(any())
    }

    @Test
    fun expiredAccessTokenIsRemovedBeforeRenewal() {
        access.expiresOn = "1"
        configureRenewal()
        assertEquals("renewed-access", controller.acquireTokenSilent(parameters).localAuthenticationResult.accessToken)
        verify(cache).removeCredential(access)
        verify(strategy).requestToken(any())
    }

    @Test
    fun missingAccessTokenUsesRefreshToken() {
        configureRecord(null, refresh)
        configureRenewal()
        assertEquals("renewed-access", controller.acquireTokenSilent(parameters).localAuthenticationResult.accessToken)
        verify(strategy).requestToken(any())
    }

    @Test
    fun cachedTokenBoundToWrongKeyIsRenewedRatherThanReturned() {
        whenever(strategy.validateCachedResult(any(), any())).thenReturn(false)
        configureRenewal()
        assertEquals("renewed-access", controller.acquireTokenSilent(parameters).localAuthenticationResult.accessToken)
        verify(strategy).requestToken(any())
    }

    @Test
    fun missingRefreshTokenRequiresInteractionEvenWhenAccessTokenExists() {
        configureRecord(access, null)
        val error = assertThrows(UiRequiredException::class.java) {
            controller.acquireTokenSilent(parameters)
        }
        assertEquals(ErrorStrings.NO_TOKENS_FOUND, error.errorCode)
        verify(strategy, never()).requestToken(any())
    }

    @Test
    fun failedRefreshDoesNotReturnStaleAccessTokenAsSuccess() {
        whenever(strategy.createRefreshTokenRequest(any())).thenReturn(MicrosoftStsTokenRequest())
        whenever(strategy.requestToken(any())).thenReturn(TokenResult(TokenErrorResponse().apply {
            error = "invalid_grant"
            errorDescription = "Synthetic reauthentication requirement"
        }))
        val result = controller.acquireTokenSilent(parameters.toBuilder().forceRefresh(true).build())
        assertFalse(result.tokenResult.success)
        assertNull(result.localAuthenticationResult)
        verify(cache, never()).saveAndLoadAggregatedAccountData(any(), any(), any())
    }

    @Test
    fun enumerationReturnsAggregatedTenantProfilesFromAllEnvironments() {
        val records = listOf<ICacheRecord>(CacheRecord.builder().account(account).build())
        whenever(cache.getAccountsWithAggregatedAccountData(null, "client")).thenReturn(records)
        val command = commandParameters()
        assertSame(records, controller.getAccounts(command))
        assertSame(records, controller.getCurrentAccount(command))
    }

    @Test
    fun accountRemovalUsesHomeIdAndRealmAcrossEnvironments() {
        val deleted = mock<AccountDeletionRecord>()
        whenever(deleted.isEmpty()).thenReturn(false)
        whenever(cache.removeAccount(null, "client", "home.tenant", "tenant")).thenReturn(deleted)
        val command = RemoveAccountCommandParameters.builder()
            .platformComponents(components).clientId("client").account(account).oAuth2TokenCache(cache).build()
        assertTrue(controller.removeAccount(command))
        verify(cache).removeAccount(null, "client", "home.tenant", "tenant")
    }

    @Test
    fun removingAllAccountsReportsNoDeletionWhenCacheWasEmpty() {
        val deleted = mock<AccountDeletionRecord>()
        whenever(deleted.isEmpty()).thenReturn(true)
        whenever(cache.removeAccount(null, "client", null, null)).thenReturn(deleted)
        val command = RemoveAccountCommandParameters.builder()
            .platformComponents(components).clientId("client").oAuth2TokenCache(cache).build()
        assertFalse(controller.removeCurrentAccount(command))
        verify(cache).removeAccount(null, "client", null, null)
    }

    @Test
    fun deviceCodeAuthorizationAddsDefaultsAndReturnsVerificationDetails() {
        configureRenewal()
        val authorization = deviceAuthorization()
        whenever(strategy.getDeviceCode(any())).thenReturn(authorization)
        assertSame(authorization, controller.deviceCodeFlowAuthRequest(deviceParameters()))
        val request = argumentCaptor<MicrosoftStsAuthorizationRequest>()
        verify(strategy).getDeviceCode(request.capture())
        assertTrue(request.firstValue.scope.split(" ").containsAll(listOf("User.Read", "openid", "profile")))
    }

    @Test
    fun deviceCodePollingRetriesPendingThenPersistsCompletedToken() {
        configureRenewal()
        val authorization = deviceAuthorization()
        whenever(strategy.getDeviceCode(any())).thenReturn(authorization)
        val parameters = deviceParameters()
        controller.deviceCodeFlowAuthRequest(parameters)
        val request = MicrosoftStsTokenRequest()
        whenever(strategy.createTokenRequest(any(), any(), any())).thenReturn(request)
        val response = MicrosoftStsTokenResponse()
        val pending = TokenResult(TokenErrorResponse().apply {
            error = ErrorStrings.DEVICE_CODE_FLOW_AUTHORIZATION_PENDING_ERROR_CODE
        })
        whenever(strategy.requestToken(request)).thenReturn(pending, TokenResult(response))
        val saved = CacheRecord.builder().account(account).accessToken(access).refreshToken(refresh).build()
        whenever(cache.saveAndLoadAggregatedAccountData(eq(strategy), any(), eq(response)))
            .thenReturn(listOf(saved))
        val result = controller.acquireDeviceCodeFlowToken(authorization, parameters)
        assertSame(authorization, result.authorizationResult)
        assertEquals("cached-access", result.localAuthenticationResult.accessToken)
        assertFalse(result.localAuthenticationResult.isServicedFromCache)
        verify(strategy, times(2)).requestToken(request)
    }

    @Test
    fun deviceCodePollingStopsOnTerminalFailureWithoutWritingCache() {
        configureRenewal()
        val authorization = deviceAuthorization()
        whenever(strategy.getDeviceCode(any())).thenReturn(authorization)
        val parameters = deviceParameters()
        controller.deviceCodeFlowAuthRequest(parameters)
        val request = MicrosoftStsTokenRequest()
        whenever(strategy.createTokenRequest(any(), any(), any())).thenReturn(request)
        whenever(strategy.requestToken(request)).thenReturn(TokenResult(TokenErrorResponse().apply {
            error = ErrorStrings.DEVICE_CODE_FLOW_AUTHORIZATION_DECLINED_ERROR_CODE
        }))
        val error = assertThrows(ServiceException::class.java) {
            controller.acquireDeviceCodeFlowToken(authorization, parameters)
        }
        assertEquals(ErrorStrings.DEVICE_CODE_FLOW_AUTHORIZATION_DECLINED_ERROR_CODE, error.errorCode)
        verify(strategy).requestToken(request)
        verify(cache, never()).saveAndLoadAggregatedAccountData(any(), any(), any())
    }

    private fun deviceParameters() = DeviceCodeFlowCommandParameters.builder()
        .platformComponents(components).clientId("client").authority(authority)
        .scopes(mutableSetOf("User.Read")).authenticationScheme(scheme).oAuth2TokenCache(cache)
        .build()

    private fun deviceAuthorization() = MicrosoftStsAuthorizationResult(
        AuthorizationStatus.SUCCESS,
        MicrosoftStsAuthorizationResponse(null, null, mapOf("device_code" to "device-code", "interval" to "0"))
    )

    private fun commandParameters() = CommandParameters.builder()
        .platformComponents(components).clientId("client").oAuth2TokenCache(cache).build()

    private fun configureRecord(accessToken: AccessTokenRecord?, refreshToken: RefreshTokenRecord?) {
        val record = CacheRecord.builder().account(account)
            .accessToken(accessToken).refreshToken(refreshToken).build()
        whenever(cache.loadWithAggregatedAccountData(
            eq("client"), anyOrNull(), anyOrNull(), any(), eq(account), any()
        )).thenReturn(listOf(record))
    }

    private fun configureRenewal() {
        val response = MicrosoftStsTokenResponse()
        whenever(strategy.createRefreshTokenRequest(any())).thenReturn(MicrosoftStsTokenRequest())
        whenever(strategy.requestToken(any())).thenReturn(TokenResult(response))
        whenever(strategy.createAuthorizationRequestBuilder(anyOrNull()))
            .thenAnswer { MicrosoftStsAuthorizationRequest.Builder().setAuthority(authority.authorityURL) }
        val renewed = CacheRecord.builder().account(account).refreshToken(refresh)
            .accessToken(AccessTokenRecord().apply {
                secret = "renewed-access"
                expiresOn = "4102444800"
            }).build()
        whenever(cache.saveAndLoadAggregatedAccountData(eq(strategy), any(), eq(response)))
            .thenReturn(listOf(renewed))
    }
}
