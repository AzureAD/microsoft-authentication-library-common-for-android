// Copyright (c) Microsoft Corporation.
// All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.controllers

import com.microsoft.identity.common.java.authorities.Authority
import com.microsoft.identity.common.java.authscheme.BearerAuthenticationSchemeInternal
import com.microsoft.identity.common.java.cache.CacheRecord
import com.microsoft.identity.common.java.cache.ICacheRecord
import com.microsoft.identity.common.java.commands.parameters.SilentTokenCommandParameters
import com.microsoft.identity.common.java.constants.OAuth2ErrorCode
import com.microsoft.identity.common.java.constants.OAuth2SubErrorCode
import com.microsoft.identity.common.java.dto.AccessTokenRecord
import com.microsoft.identity.common.java.dto.AccountRecord
import com.microsoft.identity.common.java.dto.RefreshTokenRecord
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.java.exception.ServiceException
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationRequest
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsOAuth2Strategy
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsTokenResponse
import com.microsoft.identity.common.java.providers.oauth2.OAuth2TokenCache
import com.microsoft.identity.common.java.providers.oauth2.TokenErrorResponse
import com.microsoft.identity.common.java.providers.oauth2.TokenResult
import com.microsoft.identity.common.java.request.SdkType
import com.microsoft.identity.common.java.result.AcquireTokenResult
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** Covers account selection and refresh-token eviction without network or platform dependencies. */
class BaseControllerCacheTest {
    private val controller = Mockito.mock(BaseController::class.java, Mockito.CALLS_REAL_METHODS)
    private val strategy = mock<MicrosoftStsOAuth2Strategy>()
    private val cache = mock<OAuth2TokenCache<
        MicrosoftStsOAuth2Strategy, MicrosoftStsAuthorizationRequest, MicrosoftStsTokenResponse>>()
    private val account = AccountRecord().apply {
        homeAccountId = "home.tenant"
        localAccountId = "local"
        environment = "login.example.com"
    }
    private val accessToken = AccessTokenRecord().apply {
        secret = "synthetic-old-access-token"
        refreshOn = "100"
        expiresOn = "200"
    }
    private val refreshToken = RefreshTokenRecord().apply { secret = "synthetic-refresh-token" }
    private val record = CacheRecord.builder()
        .account(account)
        .accessToken(accessToken)
        .refreshToken(refreshToken)
        .build()
    private val authority = mock<Authority>()
    private lateinit var parameters: SilentTokenCommandParameters

    @Before
    fun setUp() {
        whenever(authority.authorityTypeString).thenReturn("AAD")
        parameters = SilentTokenCommandParameters.builder()
            .platformComponents(mock<IPlatformComponents>())
            .clientId("client")
            .account(account)
            .authority(authority)
            .oAuth2TokenCache(cache)
            .scopes(setOf("scope"))
            .authenticationScheme(BearerAuthenticationSchemeInternal())
            .sdkType(SdkType.MSAL)
            .build()
        doReturn(strategy).whenever(controller).getStrategy(parameters)
        doReturn(record).whenever(controller).getCacheRecord(parameters)
    }

    @Test
    fun getCachedAccountRecord_aadUsesEnvironmentAndLocalAccountId() {
        whenever(cache.getAccountByLocalAccountId("login.example.com", "client", "local"))
            .thenReturn(account)

        assertSame(account, controller.getCachedAccountRecord(parameters))
        verify(cache, never()).getAccountByHomeAccountId(any(), any(), any())
    }

    @Test
    fun getCachedAccountRecord_b2cUsesPolicySpecificHomeAccountId() {
        whenever(authority.authorityTypeString).thenReturn(Authority.B2C)
        whenever(cache.getAccountByHomeAccountId(null, "client", "home.tenant")).thenReturn(account)

        assertSame(account, controller.getCachedAccountRecord(parameters))
        verify(cache, never()).getAccountByLocalAccountId(any(), any(), any())
    }

    @Test
    fun getCachedAccountRecord_fallsBackToOtherCachesWhenAppCacheMisses() {
        doReturn(account).whenever(controller).getCachedAccountRecordFromAllCaches(parameters)

        assertSame(account, controller.getCachedAccountRecord(parameters))
    }

    @Test
    fun getCachedAccountRecord_missingAccountFailsWithoutLookingUpCache() {
        val noAccount = parameters.toBuilder().account(null).build()

        val error = assertThrows(ClientException::class.java) {
            controller.getCachedAccountRecord(noAccount)
        }

        assertEquals(ErrorStrings.NO_ACCOUNT_FOUND, error.errorCode)
        Mockito.verifyNoInteractions(cache)
    }

    @Test
    fun getCachedAccountRecord_missingFromAllCachesReportsCorrectIdentifier() {
        for ((type, identifier) in listOf("AAD" to "localAccountId", Authority.B2C to "homeAccountId")) {
            whenever(authority.authorityTypeString).thenReturn(type)

            val error = assertThrows(ClientException::class.java) {
                controller.getCachedAccountRecord(parameters)
            }

            assertEquals(ErrorStrings.NO_ACCOUNT_FOUND, error.errorCode)
            assertTrue(error.message.orEmpty().contains(identifier))
        }
    }

    @Test
    fun renewAccessToken_badRefreshTokenIsEvictedButOtherFailuresKeepIt() {
        for ((error, subError, evicted) in listOf(
            Triple(OAuth2ErrorCode.INVALID_GRANT, OAuth2SubErrorCode.BAD_TOKEN, true),
            Triple(OAuth2ErrorCode.INVALID_GRANT, "other", false),
            Triple("other", OAuth2SubErrorCode.BAD_TOKEN, false)
        )) {
            Mockito.clearInvocations(cache)
            val result = failure(error, subError)
            doReturn(result).whenever(controller).performSilentTokenRequest(strategy, refreshToken, parameters)

            assertSame(result, controller.renewAccessToken(parameters))

            verify(cache, Mockito.times(if (evicted) 1 else 0)).removeCredential(refreshToken)
            verify(cache, never()).removeCredential(accessToken)
        }
    }

    @Test
    fun renewAccessToken_serviceUnavailablePropagatesStatusWithoutEviction() {
        val result = failure(ServiceException.SERVICE_NOT_AVAILABLE, null, 503)
        doReturn(result).whenever(controller).performSilentTokenRequest(strategy, refreshToken, parameters)

        val error = assertThrows(ServiceException::class.java) { controller.renewAccessToken(parameters) }

        assertEquals(ServiceException.SERVICE_NOT_AVAILABLE, error.errorCode)
        assertEquals(503, error.httpStatusCode)
        verify(cache, never()).removeCredential(any())
    }

    @Test
    fun renewAccessToken_missingErrorResponseDoesNotDeleteCachedCredentials() {
        val result = TokenResult()
        doReturn(result).whenever(controller).performSilentTokenRequest(strategy, refreshToken, parameters)

        assertSame(result, controller.renewAccessToken(parameters))
        verify(cache, never()).removeCredential(any())
    }

    @Test
    fun renewAccessToken_successReplacesAccessTokenAndKeepsRefreshToken() {
        val response = MicrosoftStsTokenResponse()
        val result = TokenResult(response)
        val request = mock<MicrosoftStsAuthorizationRequest>()
        val savedRecords = listOf<ICacheRecord>(record)
        doReturn(result).whenever(controller).performSilentTokenRequest(strategy, refreshToken, parameters)
        doReturn(request).whenever(controller).getAuthorizationRequest(strategy, parameters)
        whenever(cache.saveAndLoadAggregatedAccountData(strategy, request, response)).thenReturn(savedRecords)

        assertSame(result, controller.renewAccessToken(parameters))

        val order = Mockito.inOrder(cache)
        order.verify(cache).removeCredential(accessToken)
        order.verify(cache).saveAndLoadAggregatedAccountData(strategy, request, response)
        verify(cache, never()).removeCredential(refreshToken)
    }

    @Test
    fun renewAccessToken_resultOverloadReturnsPersistedAuthenticationResult() {
        val response = MicrosoftStsTokenResponse()
        val result = TokenResult(response)
        val request = mock<MicrosoftStsAuthorizationRequest>()
        val output = AcquireTokenResult()
        val savedRecords = listOf<ICacheRecord>(record)
        doReturn(result).whenever(controller).performSilentTokenRequest(strategy, refreshToken, parameters)
        doReturn(request).whenever(controller).getAuthorizationRequest(strategy, parameters)
        whenever(cache.saveAndLoadAggregatedAccountData(strategy, request, response)).thenReturn(savedRecords)

        controller.renewAccessToken(parameters, output, cache, strategy, record)

        assertSame(result, output.tokenResult)
        assertEquals("synthetic-old-access-token", output.localAuthenticationResult.accessToken)
        assertEquals("synthetic-refresh-token", output.localAuthenticationResult.refreshToken)
        assertSame(account, output.localAuthenticationResult.accountRecord)
        assertSame(savedRecords, output.localAuthenticationResult.cacheRecordWithTenantProfileData)
        assertFalse(output.localAuthenticationResult.isServicedFromCache)
        verify(cache, never()).removeCredential(any())
    }

    @Test
    fun renewAccessToken_resultOverloadEvictsOnlyInvalidRefreshTokens() {
        val result = failure(OAuth2ErrorCode.INVALID_GRANT, OAuth2SubErrorCode.BAD_TOKEN)
        val output = AcquireTokenResult()
        doReturn(result).whenever(controller).performSilentTokenRequest(strategy, refreshToken, parameters)

        controller.renewAccessToken(parameters, output, cache, strategy, record)

        assertSame(result, output.tokenResult)
        assertNull(output.localAuthenticationResult)
        verify(cache).removeCredential(refreshToken)
        verify(cache, never()).removeCredential(accessToken)
    }

    @Test
    fun validateDeviceCodeFlowServiceResult_mapsKnownFailuresAndPreservesErrorCode() {
        val expectedMessages = mapOf(
            ErrorStrings.DEVICE_CODE_FLOW_AUTHORIZATION_DECLINED_ERROR_CODE to
                ErrorStrings.DEVICE_CODE_FLOW_AUTHORIZATION_DECLINED_ERROR_MESSAGE,
            ErrorStrings.DEVICE_CODE_FLOW_EXPIRED_TOKEN_ERROR_CODE to
                ErrorStrings.DEVICE_CODE_FLOW_EXPIRED_TOKEN_ERROR_MESSAGE,
            ErrorStrings.DEVICE_CODE_FLOW_BAD_VERIFICATION_ERROR_CODE to
                ErrorStrings.DEVICE_CODE_FLOW_BAD_VERIFICATION_ERROR_MESSAGE,
            OAuth2ErrorCode.INVALID_GRANT to ErrorStrings.DEVICE_CODE_FLOW_INVALID_GRANT_ERROR_MESSAGE,
            ErrorStrings.INVALID_SCOPE to ErrorStrings.DEVICE_CODE_FLOW_INVALID_SCOPE_ERROR_MESSAGE,
            "unknown" to ErrorStrings.DEVICE_CODE_FLOW_DEFAULT_ERROR_MESSAGE
        )
        for ((code, message) in expectedMessages) {
            val error = assertThrows(ServiceException::class.java) {
                controller.validateDeviceCodeFlowServiceResult(failure(code, null))
            }
            assertEquals(code, error.errorCode)
            assertEquals(message, error.message)
        }
        controller.validateDeviceCodeFlowServiceResult(TokenResult(MicrosoftStsTokenResponse()))
    }

    private fun failure(code: String, subError: String?, status: Int = 400) =
        TokenResult(TokenErrorResponse().apply {
            error = code
            this.subError = subError
            errorDescription = "synthetic-error"
            statusCode = status
        })
}
