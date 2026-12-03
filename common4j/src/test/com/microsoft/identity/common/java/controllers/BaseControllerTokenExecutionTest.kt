// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.controllers

import com.microsoft.identity.common.java.authorities.Authority
import com.microsoft.identity.common.java.authorities.AzureActiveDirectoryAudience
import com.microsoft.identity.common.java.authorities.AzureActiveDirectoryAuthority
import com.microsoft.identity.common.java.authscheme.BearerAuthenticationSchemeInternal
import com.microsoft.identity.common.java.cache.*
import com.microsoft.identity.common.java.commands.parameters.DeviceCodeFlowCommandParameters
import com.microsoft.identity.common.java.commands.parameters.InteractiveTokenCommandParameters
import com.microsoft.identity.common.java.commands.parameters.SilentTokenCommandParameters
import com.microsoft.identity.common.java.dto.AccessTokenRecord
import com.microsoft.identity.common.java.dto.AccountRecord
import com.microsoft.identity.common.java.dto.RefreshTokenRecord
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.java.exception.ServiceException
import com.microsoft.identity.common.java.foci.FociQueryUtilities
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.*
import com.microsoft.identity.common.java.providers.oauth2.TokenErrorResponse
import com.microsoft.identity.common.java.providers.oauth2.TokenResult
import com.microsoft.identity.common.java.util.IPlatformUtil
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.*
import java.io.IOException
import java.net.URL

private typealias ExecutionTokenCache = MsalOAuth2TokenCache<
    MicrosoftStsOAuth2Strategy, MicrosoftStsAuthorizationRequest, MicrosoftStsTokenResponse,
    MicrosoftStsAccount, MicrosoftStsRefreshToken>

/** Covers token exchanges, cache loading, family fallback, and authority realm matching. */
class BaseControllerTokenExecutionTest {
    private val controller = Mockito.mock(BaseController::class.java, Mockito.CALLS_REAL_METHODS)
    private val strategy = mock<MicrosoftStsOAuth2Strategy>()
    private val request = MicrosoftStsTokenRequest()
    private val authorizationRequest = mock<MicrosoftStsAuthorizationRequest>()
    private val authorizationResponse = mock<MicrosoftStsAuthorizationResponse>()
    private val components = mock<IPlatformComponents>()
    private val platform = mock<IPlatformUtil>()
    private val scheme = BearerAuthenticationSchemeInternal()
    private val interactive = mock<InteractiveTokenCommandParameters>()
    private val device = mock<DeviceCodeFlowCommandParameters>()
    private val silent = mock<SilentTokenCommandParameters>()
    private val cache = mock<ExecutionTokenCache>()
    private val account = AccountRecord().apply {
        environment = "login.example.test"
        homeAccountId = "synthetic-user.synthetic-tenant"
        localAccountId = "synthetic-local"
    }

    @Before
    fun setUp() {
        whenever(components.platformUtil).thenReturn(platform)
        whenever(interactive.platformComponents).thenReturn(components)
        whenever(interactive.authenticationScheme).thenReturn(scheme)
        whenever(interactive.applicationName).thenReturn("synthetic-app")
        whenever(interactive.applicationVersion).thenReturn("1.2.3")
        whenever(device.platformComponents).thenReturn(components)
        whenever(device.authenticationScheme).thenReturn(scheme)
        whenever(silent.platformComponents).thenReturn(components)
        whenever(silent.authenticationScheme).thenReturn(scheme)
        whenever(silent.oAuth2TokenCache).thenReturn(cache)
        whenever(silent.account).thenReturn(account)
        whenever(silent.clientId).thenReturn("synthetic-client")
        whenever(silent.redirectUri).thenReturn("msauth://synthetic-client/callback")
        whenever(strategy.createTokenRequest(authorizationRequest, authorizationResponse, scheme)).thenReturn(request)
    }

    @Test
    fun interactiveExchangeChecksNetworkAndAddsAppMetadataToProtocolRequest() {
        val result = TokenResult(MicrosoftStsTokenResponse())
        whenever(strategy.requestToken(request)).thenReturn(result)

        assertSame(result, controller.performTokenRequest(strategy, authorizationRequest, authorizationResponse, interactive))

        assertEquals("synthetic-app", request.clientAppName)
        assertEquals("1.2.3", request.clientAppVersion)
        inOrder(platform, strategy) {
            verify(platform).throwIfNetworkNotAvailable(false)
            verify(strategy).createTokenRequest(authorizationRequest, authorizationResponse, scheme)
            verify(strategy).requestToken(request)
        }
    }

    @Test
    fun interactiveExchangeNetworkFailurePreventsCreatingOrSendingRequest() {
        val failure = ClientException("synthetic-network-unavailable")
        doThrow(failure).whenever(platform).throwIfNetworkNotAvailable(false)

        assertSame(failure, assertThrows(ClientException::class.java) {
            controller.performTokenRequest(strategy, authorizationRequest, authorizationResponse, interactive)
        })

        verify(strategy, never()).createTokenRequest(any(), any(), any())
        verify(strategy, never()).requestToken(any())
    }

    @Test
    fun interactiveExchangeTransportFailureIsNotReplaced() {
        val failure = IOException("synthetic transport failure")
        whenever(strategy.requestToken(request)).thenThrow(failure)

        assertSame(failure, assertThrows(IOException::class.java) {
            controller.performTokenRequest(strategy, authorizationRequest, authorizationResponse, interactive)
        })
    }

    @Test
    fun deviceExchangeReturnsValidatedTokenResponse() {
        val result = TokenResult(MicrosoftStsTokenResponse())
        whenever(strategy.requestToken(request)).thenReturn(result)

        assertSame(result, controller.performTokenRequest(strategy, authorizationRequest, authorizationResponse, device))

        verify(platform).throwIfNetworkNotAvailable(false)
    }

    @Test
    fun deviceExchangeSurfacesAuthorizationDeclineAsServiceException() {
        whenever(strategy.requestToken(request)).thenReturn(TokenResult(null, TokenErrorResponse().apply {
            error = ErrorStrings.DEVICE_CODE_FLOW_AUTHORIZATION_DECLINED_ERROR_CODE
        }))

        val failure = assertThrows(ServiceException::class.java) {
            controller.performTokenRequest(strategy, authorizationRequest, authorizationResponse, device)
        }

        assertEquals(ErrorStrings.DEVICE_CODE_FLOW_AUTHORIZATION_DECLINED_ERROR_CODE, failure.errorCode)
    }

    @Test
    fun deviceExchangeRespectsPowerOptimizationNetworkCheck() {
        whenever(device.isPowerOptCheckEnabled).thenReturn(true)
        val failure = ClientException("synthetic-power-optimization-block")
        doThrow(failure).whenever(platform).throwIfNetworkNotAvailable(true)

        assertSame(failure, assertThrows(ClientException::class.java) {
            controller.performTokenRequest(strategy, authorizationRequest, authorizationResponse, device)
        })

        verify(strategy, never()).requestToken(any())
    }

    @Test
    fun strategyCreationPreservesPlatformAndAuthenticationScheme() {
        val authority = mock<Authority>()
        whenever(silent.authority).thenReturn(authority)
        doReturn(strategy).whenever(authority).createOAuth2Strategy(any())

        assertSame(strategy, controller.getStrategy(silent))

        val parameters = argumentCaptor<com.microsoft.identity.common.java.providers.oauth2.OAuth2StrategyParameters>()
        verify(authority).createOAuth2Strategy(parameters.capture())
        assertSame(components, parameters.firstValue.platformComponents)
        assertSame(scheme, parameters.firstValue.authenticationScheme)
    }

    @Test
    fun cacheLoadUsesResolvedAccountScopeAndApplicationPartition() {
        val record = CacheRecord.builder().account(account).build()
        doReturn(account).whenever(controller).getCachedAccountRecord(silent)
        whenever(silent.scopes).thenReturn(linkedSetOf("User.Read", "Mail.Read"))
        whenever(silent.applicationIdentifier).thenReturn("synthetic-app-id")
        whenever(silent.mamEnrollmentId).thenReturn("synthetic-mam-id")
        whenever(cache.loadWithAggregatedAccountData(
            "synthetic-client", "synthetic-app-id", "synthetic-mam-id",
            "User.Read Mail.Read", account, scheme
        )).thenReturn(listOf(record))

        assertSame(record, controller.getCacheRecord(silent))
    }

    @Test
    fun cacheSaveReturnsTheAggregatedRecordsWithoutRebuildingThem() {
        val response = MicrosoftStsTokenResponse()
        val records = listOf<ICacheRecord>(CacheRecord.builder().account(account).build())
        whenever(cache.saveAndLoadAggregatedAccountData(strategy, authorizationRequest, response)).thenReturn(records)

        assertSame(records, controller.saveTokens(strategy, authorizationRequest, response, cache))
    }

    @Test
    fun cacheSaveFailureIsPropagatedToCaller() {
        val response = MicrosoftStsTokenResponse()
        val failure = ClientException("synthetic-cache-save-failure")
        whenever(cache.saveAndLoadAggregatedAccountData(strategy, authorizationRequest, response)).thenThrow(failure)

        assertSame(failure, assertThrows(ClientException::class.java) {
            controller.saveTokens(strategy, authorizationRequest, response, cache)
        })
    }

    @Test
    fun familyFallbackReturnsNoAccountWhenFamilyCredentialDoesNotExist() {
        assertNull(controller.getCachedAccountRecordFromAllCaches(silent))

        verify(cache).getFamilyRefreshTokenForHomeAccountId(account.homeAccountId)
        verify(cache, never()).getAccountByLocalAccountId(anyOrNull(), any(), any())
    }

    @Test
    fun familyFallbackQueriesMembershipThenReloadsAccountForCallingClient() {
        val refresh = RefreshTokenRecord().apply { secret = "synthetic-family-rt" }
        whenever(cache.getFamilyRefreshTokenForHomeAccountId(account.homeAccountId)).thenReturn(refresh)
        whenever(cache.getAccountByLocalAccountId(null, "synthetic-client", account.localAccountId)).thenReturn(account)
        Mockito.mockStatic(FociQueryUtilities::class.java).use { queries ->
            queries.`when`<Boolean> {
                FociQueryUtilities.tryFociTokenWithGivenClientId(
                    cache, "synthetic-client", silent.redirectUri, refresh, account
                )
            }.thenReturn(true)

            assertSame(account, controller.getCachedAccountRecordFromAllCaches(silent))

            queries.verify {
                FociQueryUtilities.tryFociTokenWithGivenClientId(
                    cache, "synthetic-client", silent.redirectUri, refresh, account
                )
            }
        }
    }

    @Test
    fun familyFallbackServiceFailureDoesNotReturnAnUnvalidatedAccount() {
        val refresh = RefreshTokenRecord().apply { secret = "synthetic-family-rt" }
        whenever(cache.getFamilyRefreshTokenForHomeAccountId(account.homeAccountId)).thenReturn(refresh)
        Mockito.mockStatic(FociQueryUtilities::class.java).use { queries ->
            queries.`when`<Boolean> {
                FociQueryUtilities.tryFociTokenWithGivenClientId(
                    cache, "synthetic-client", silent.redirectUri, refresh, account
                )
            }.thenThrow(IOException("synthetic unavailable membership service"))

            assertNull(controller.getCachedAccountRecordFromAllCaches(silent))

            verify(cache, never()).getAccountByLocalAccountId(anyOrNull(), any(), any())
        }
    }

    @Test
    fun homeTenantAuthorityRejectsGuestRealmButAcceptsHomeRealmIgnoringCase() {
        val authority = mock<AzureActiveDirectoryAuthority>()
        val audience = mock<AzureActiveDirectoryAudience>()
        whenever(authority.audience).thenReturn(audience)
        whenever(audience.tenantId).thenReturn("common")
        val access = AccessTokenRecord().apply {
            homeAccountId = "synthetic-user.synthetic-tenant"
            realm = "guest-tenant"
        }

        assertFalse(controller.isRequestAuthorityRealmSameAsATRealm(authority, access))
        access.realm = "SYNTHETIC-TENANT"
        assertTrue(controller.isRequestAuthorityRealmSameAsATRealm(authority, access))
    }

    @Test
    fun tenantAuthorityComparesResolvedTenantUuidInsteadOfAlias() {
        val authority = mock<AzureActiveDirectoryAuthority>()
        val audience = mock<AzureActiveDirectoryAudience>()
        whenever(authority.audience).thenReturn(audience)
        whenever(authority.authorityURL).thenReturn(URL("https://login.example.test/contoso.example"))
        whenever(audience.tenantId).thenReturn("contoso.example")
        whenever(audience.getTenantUuidForAlias("https://login.example.test/contoso.example"))
            .thenReturn("synthetic-tenant")
        val access = AccessTokenRecord().apply { realm = "other-tenant" }

        assertFalse(controller.isRequestAuthorityRealmSameAsATRealm(authority, access))
        access.realm = "SYNTHETIC-TENANT"
        assertTrue(controller.isRequestAuthorityRealmSameAsATRealm(authority, access))
    }

    @Test
    fun nonAadAuthorityDoesNotApplyAadRealmComparison() {
        assertTrue(controller.isRequestAuthorityRealmSameAsATRealm(mock<Authority>(), AccessTokenRecord()))
    }
}
