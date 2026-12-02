// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.controllers

import com.microsoft.identity.common.java.authorities.Authority
import com.microsoft.identity.common.java.authscheme.BearerAuthenticationSchemeInternal
import com.microsoft.identity.common.java.authscheme.PopAuthenticationSchemeWithClientKeyInternal
import com.microsoft.identity.common.java.cache.CacheRecord
import com.microsoft.identity.common.java.commands.parameters.BrokerSilentTokenCommandParameters
import com.microsoft.identity.common.java.commands.parameters.InteractiveTokenCommandParameters
import com.microsoft.identity.common.java.commands.parameters.SilentTokenCommandParameters
import com.microsoft.identity.common.java.AuthenticationConstants
import com.microsoft.identity.common.java.dto.AccessTokenRecord
import com.microsoft.identity.common.java.dto.AccountRecord
import com.microsoft.identity.common.java.dto.RefreshTokenRecord
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.logging.DiagnosticContext
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationRequest
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsOAuth2Strategy
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsTokenRequest
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsTokenResponse
import com.microsoft.identity.common.java.providers.oauth2.OpenIdConnectPromptParameter
import com.microsoft.identity.common.java.providers.oauth2.TokenResult
import com.microsoft.identity.common.java.request.SdkType
import com.microsoft.identity.common.java.util.IPlatformUtil
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.*
import java.net.URL
import java.util.UUID

class BaseControllerRequestTest {
    private val controller = Mockito.mock(BaseController::class.java, Mockito.CALLS_REAL_METHODS)
    private val platformUtil = mock<IPlatformUtil>()
    private val components = mock<IPlatformComponents>()
    private val authority = mock<Authority>()
    private val bearer = BearerAuthenticationSchemeInternal()
    private val correlation = UUID.fromString("12345678-1234-1234-1234-123456789012")
    private val strategy = mock<MicrosoftStsOAuth2Strategy>()
    private val tokenRequest = MicrosoftStsTokenRequest()
    private val tokenResult = TokenResult(MicrosoftStsTokenResponse())
    private val refreshToken = RefreshTokenRecord().apply { secret = "synthetic-rt" }

    @Before
    fun setUp() {
        whenever(components.platformUtil).thenReturn(platformUtil)
        DiagnosticContext.INSTANCE.clear()
        DiagnosticContext.INSTANCE.requestContext[DiagnosticContext.CORRELATION_ID] = correlation.toString()
        whenever(strategy.createRefreshTokenRequest(any())).thenReturn(tokenRequest)
        doReturn(tokenResult).whenever(controller).executeTokenRequest(eq(strategy), eq(tokenRequest), any())
    }

    @Test
    fun interactiveScopesToConsentDoNotLeakIntoTokenScopes() {
        val parameters = interactive().toBuilder()
            .extraScopesToConsent(listOf("Mail.Read"))
            .build()
        val request = authorization(parameters)
        assertEquals(setOf("User.Read", "Mail.Read"), request.scope.split(" ").toSet())
        assertEquals("User.Read", request.tokenScope)
        assertEquals("client", request.clientId)
        assertEquals("msauth://test/redirect", request.redirectUri)
        assertEquals(correlation, request.correlationId)
    }

    @Test
    fun explicitLoginHintSuppressesSelectAccountPrompt() {
        val request = authorization(interactive().toBuilder().loginHint("user@example.test").build())
        assertEquals("user@example.test", request.loginHint)
        assertNull(request.prompt)
    }

    @Test
    fun missingLoginHintPreservesSelectAccountPrompt() {
        assertEquals("select_account", authorization(interactive()).prompt)
    }

    @Test
    fun explicitLoginPromptIsNotSuppressedByLoginHint() {
        val request = authorization(interactive().toBuilder()
            .loginHint("user@example.test")
            .prompt(OpenIdConnectPromptParameter.LOGIN)
            .build())
        assertEquals("login", request.prompt)
    }

    @Test
    fun interactiveRequestCarriesClaimsDomainHintAndApplicationIdentifier() {
        val parameters = interactive().toBuilder()
            .claimsRequestJson("""{"id_token":{}}""")
            .domainHint("organizations")
            .build()
        val request = authorization(parameters)
        assertEquals("""{"id_token":{}}""", request.claims)
        assertEquals("organizations", request.domainHint)
        assertEquals(parameters.applicationIdentifier, request.applicationIdentifier)
    }

    @Test
    fun interactiveHeadersIncludeCallerHeadersAndAuthoritativeApplicationMetadata() {
        val headers = hashMapOf("custom" to "value", AuthenticationConstants.AAD.APP_VERSION to "spoof")
        val request = authorization(interactive().toBuilder().requestHeaders(headers).build())
        assertEquals("value", request.requestHeaders["custom"])
        assertEquals("test.app", request.requestHeaders[AuthenticationConstants.AAD.APP_PACKAGE_NAME])
        assertEquals("1.2.3", request.requestHeaders[AuthenticationConstants.AAD.APP_VERSION])
        assertEquals("spoof", headers[AuthenticationConstants.AAD.APP_VERSION])
    }

    @Test
    fun malformedDiagnosticCorrelationDoesNotFailAuthorizationConstruction() {
        DiagnosticContext.INSTANCE.requestContext[DiagnosticContext.CORRELATION_ID] = "malformed"
        val request = authorization(interactive())
        assertNull(request.correlationId)
        assertEquals("client", request.clientId)
    }

    @Test
    fun defaultScopesAreMergedWithoutBlankScopesOrDuplicates() {
        val parameters = silent().toBuilder().scopes(linkedSetOf("", "openid", "User.Read")).build()
        val scopes = controller.addDefaultScopes(parameters)
        assertTrue(scopes.containsAll(AuthenticationConstants.DEFAULT_SCOPES))
        assertTrue(scopes.contains("User.Read"))
        assertFalse(scopes.contains(""))
        assertEquals(AuthenticationConstants.DEFAULT_SCOPES.size + 1, scopes.size)
    }

    @Test
    fun silentRequestPreservesRefreshSecretClaimsAndCallerMetadata() = withKnownAuthority {
        val parameters = silent().toBuilder().claimsRequestJson("{}").build()
        val result = controller.performSilentTokenRequest(strategy, refreshToken, parameters)
        assertSame(tokenResult, result)
        assertEquals("client", tokenRequest.clientId)
        assertEquals("User.Read", tokenRequest.scope)
        assertEquals("synthetic-rt", tokenRequest.refreshToken)
        assertEquals("{}", tokenRequest.claims)
        assertEquals("test.app", tokenRequest.clientAppName)
        assertEquals("1.2.3", tokenRequest.clientAppVersion)
        verify(platformUtil).throwIfNetworkNotAvailable(parameters.isPowerOptCheckEnabled)
    }

    @Test
    fun adalRefreshRequestsV1IdToken() = withKnownAuthority {
        controller.performSilentTokenRequest(strategy, refreshToken, silent().toBuilder().sdkType(SdkType.ADAL).build())
        assertEquals("1", tokenRequest.idTokenVersion)
    }

    @Test
    fun msalRefreshDoesNotForceV1IdToken() = withKnownAuthority {
        controller.performSilentTokenRequest(strategy, refreshToken, silent())
        assertNull(tokenRequest.idTokenVersion)
    }

    @Test
    fun brokerRefreshIncludesBrokerVersionPkeyAuthAndMamEnrollment() = withKnownAuthority {
        val parameters = BrokerSilentTokenCommandParameters.builder()
            .platformComponents(components)
            .clientId("client")
            .authority(authority)
            .scopes(setOf("User.Read"))
            .authenticationScheme(bearer)
            .sdkType(SdkType.MSAL)
            .brokerVersion("7.0")
            .pKeyAuthHeaderAllowed(true)
            .mamEnrollmentId("enrollment")
            .build()
        controller.performSilentTokenRequest(strategy, refreshToken, parameters)
        assertEquals("7.0", tokenRequest.brokerVersion)
        assertTrue(tokenRequest.isPKeyAuthHeaderAllowed)
        assertEquals("enrollment", tokenRequest.microsoftEnrollmentId)
    }

    @Test
    fun networkFailurePreventsRefreshRequestCreation() {
        val failure = ClientException("network-unavailable", "Synthetic failure")
        doThrow(failure).whenever(platformUtil).throwIfNetworkNotAvailable(any())
        assertSame(failure, assertThrows(ClientException::class.java) {
            controller.performSilentTokenRequest(strategy, refreshToken, silent())
        })
        verify(strategy, never()).createRefreshTokenRequest(any())
    }

    @Test
    fun untrustedAuthorityPreventsRefreshRequestCreation() {
        val failure = ClientException("unknown-authority", "Synthetic failure")
        val known = mock<Authority.KnownAuthorityResult>()
        whenever(known.known).thenReturn(false)
        whenever(known.clientException).thenReturn(failure)
        Mockito.mockStatic(Authority::class.java).use { authorities ->
            authorities.`when`<Authority.KnownAuthorityResult> {
                Authority.getKnownAuthorityResult(authority)
            }.thenReturn(known)
            assertSame(failure, assertThrows(ClientException::class.java) {
                controller.performSilentTokenRequest(strategy, refreshToken, silent())
            })
        }
        verify(strategy, never()).createRefreshTokenRequest(any())
    }

    @Test
    fun emptyAccessTokenIsNotPassedToSchemeFormatter() {
        val scheme = mock<PopAuthenticationSchemeWithClientKeyInternal>()
        val record = CacheRecord.builder().account(AccountRecord())
            .accessToken(AccessTokenRecord().apply { secret = "" }).build()
        assertSame(record, controller.finalizeCacheRecordForResult(record, scheme))
        verify(scheme, never()).getAccessTokenForScheme(any())
    }

    @Test
    fun schemeSpecificAccessTokenFormattingPreservesOtherCachedCredentials() {
        val scheme = mock<PopAuthenticationSchemeWithClientKeyInternal>()
        whenever(scheme.getAccessTokenForScheme("raw-access")).thenReturn("scheme-access")
        val record = CacheRecord.builder().account(AccountRecord())
            .refreshToken(refreshToken)
            .accessToken(AccessTokenRecord().apply { secret = "raw-access" }).build()
        assertSame(record, controller.finalizeCacheRecordForResult(record, scheme))
        assertEquals("scheme-access", record.accessToken.secret)
        assertEquals("synthetic-rt", record.refreshToken.secret)
    }

    private fun interactive() = InteractiveTokenCommandParameters.builder()
        .platformComponents(components)
        .clientId("client")
        .redirectUri("msauth://test/redirect")
        .authority(authority)
        .scopes(setOf("User.Read"))
        .prompt(OpenIdConnectPromptParameter.SELECT_ACCOUNT)
        .applicationName("test.app")
        .applicationVersion("1.2.3")
        .build()

    private fun silent() = SilentTokenCommandParameters.builder()
        .platformComponents(components)
        .clientId("client")
        .authority(authority)
        .scopes(setOf("User.Read"))
        .authenticationScheme(bearer)
        .sdkType(SdkType.MSAL)
        .applicationName("test.app")
        .applicationVersion("1.2.3")
        .build()

    private fun authorization(parameters: InteractiveTokenCommandParameters): MicrosoftStsAuthorizationRequest {
        val builder = MicrosoftStsAuthorizationRequest.Builder()
            .setAuthority(URL("https://login.example.test/tenant"))
        controller.initializeAuthorizationRequestBuilder(builder, parameters)
        return builder.build()
    }

    private fun withKnownAuthority(block: () -> Unit) {
        val known = mock<Authority.KnownAuthorityResult>()
        whenever(known.known).thenReturn(true)
        Mockito.mockStatic(Authority::class.java).use { authorities ->
            authorities.`when`<Authority.KnownAuthorityResult> {
                Authority.getKnownAuthorityResult(authority)
            }.thenReturn(known)
            block()
        }
    }
}
