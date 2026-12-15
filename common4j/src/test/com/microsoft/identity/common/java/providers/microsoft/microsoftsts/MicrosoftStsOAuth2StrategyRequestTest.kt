// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.providers.microsoft.microsoftsts

import com.microsoft.identity.common.java.authscheme.AbstractAuthenticationScheme
import com.microsoft.identity.common.java.authscheme.BearerAuthenticationSchemeInternal
import com.microsoft.identity.common.java.authscheme.PopAuthenticationSchemeInternal
import com.microsoft.identity.common.java.authscheme.PopAuthenticationSchemeWithClientKeyInternal
import com.microsoft.identity.common.java.authscheme.WebAppsPopAuthenticationSchemeInternal
import com.microsoft.identity.common.java.cache.CacheRecord
import com.microsoft.identity.common.java.commands.parameters.RopcTokenCommandParameters
import com.microsoft.identity.common.java.dto.AccessTokenRecord
import com.microsoft.identity.common.java.dto.AccountRecord
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.crypto.IDevicePopManager
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.logging.DiagnosticContext
import com.microsoft.identity.common.java.providers.microsoft.MicrosoftAuthorizationResponse
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectoryCloud
import com.microsoft.identity.common.java.providers.oauth2.OAuth2StrategyParameters
import com.microsoft.identity.common.java.providers.oauth2.TokenRequest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.*
import java.net.URL
import java.util.UUID

class MicrosoftStsOAuth2StrategyRequestTest {
    private val popManager = mock<IDevicePopManager>()
    private val components = mock<IPlatformComponents>()
    private val bearer = BearerAuthenticationSchemeInternal()
    private val correlationId = UUID.fromString("12345678-1234-1234-1234-123456789012")
    private lateinit var config: MicrosoftStsOAuth2Configuration
    private lateinit var strategy: MicrosoftStsOAuth2Strategy

    @Before
    fun setUp() {
        whenever(components.defaultDevicePopManager).thenReturn(popManager)
        config = MicrosoftStsOAuth2Configuration().apply {
            authorityUrl = URL("https://login.example.test/tenant")
        }
        strategy = newStrategy()
        DiagnosticContext.INSTANCE.clear()
        DiagnosticContext.INSTANCE.requestContext[DiagnosticContext.CORRELATION_ID] =
            correlationId.toString()
    }

    @Test
    fun authorizationCodeRequestPreservesPkceClaimsAndOriginalTokenScopes() {
        val authorization = authorization()
        val request = strategy.createTokenRequest(authorization, response(), bearer)

        assertEquals(TokenRequest.GrantTypes.AUTHORIZATION_CODE, request.grantType)
        assertEquals("authorization-code", request.code)
        assertEquals(authorization.pkceCodeVerifier, request.codeVerifier)
        assertEquals("client", request.clientId)
        assertEquals("msauth://test/redirect", request.redirectUri)
        assertEquals("openid profile", request.scope)
        assertEquals("""{"access_token":{"essential":true}}""", request.claims)
        assertEquals(correlationId, request.correlationId)
        assertNull(request.requestConfirmation)
    }

    @Test
    fun deviceCodeResponseSelectsDeviceCodeGrant() {
        val request = strategy.createTokenRequest(
            authorization(),
            response(mapOf(MicrosoftAuthorizationResponse.DEVICE_CODE to "device-code")),
            bearer
        )
        assertEquals(TokenRequest.GrantTypes.DEVICE_CODE, request.grantType)
        assertEquals("device-code", request.deviceCode)
    }

    @Test
    fun invalidCorrelationIdDoesNotPreventTokenRequestConstruction() {
        DiagnosticContext.INSTANCE.requestContext[DiagnosticContext.CORRELATION_ID] = "not-a-uuid"
        val request = strategy.createTokenRequest(authorization(), response(), bearer)
        assertNull(request.correlationId)
        assertEquals("authorization-code", request.code)
    }

    @Test
    fun authorizationCodePopGeneratesMissingKeyBeforeRequestingConfirmation() {
        whenever(popManager.asymmetricKeyExists()).thenReturn(false)
        whenever(popManager.generateAsymmetricKey()).thenReturn("key-id")
        whenever(popManager.requestConfirmation).thenReturn("confirmation")

        val request = strategy.createTokenRequest(authorization(), response(), pop())

        assertEquals(TokenRequest.TokenType.POP, request.tokenType)
        assertEquals("confirmation", request.requestConfirmation)
        inOrder(popManager) {
            verify(popManager).asymmetricKeyExists()
            verify(popManager).generateAsymmetricKey()
            verify(popManager).requestConfirmation
        }
    }

    @Test
    fun authorizationCodePopReusesExistingKey() {
        whenever(popManager.asymmetricKeyExists()).thenReturn(true)
        whenever(popManager.requestConfirmation).thenReturn("existing-confirmation")
        val request = strategy.createTokenRequest(authorization(), response(), pop())
        assertEquals("existing-confirmation", request.requestConfirmation)
        verify(popManager, never()).generateAsymmetricKey()
    }

    @Test
    fun authorizationCodeClientKeyUsesProvidedConfirmationWithoutDeviceKey() {
        val scheme = PopAuthenticationSchemeWithClientKeyInternal("client-kid")
        val request = strategy.createTokenRequest(authorization(), response(), scheme)
        assertEquals(TokenRequest.TokenType.POP, request.tokenType)
        assertEquals(scheme.requestConfirmation, request.requestConfirmation)
        verifyNoInteractions(popManager)
    }

    @Test
    fun authorizationCodeWebAppUsesPregeneratedConfirmation() {
        val scheme = webAppScheme()
        val request = strategy.createTokenRequest(authorization(), response(), scheme)
        assertEquals(TokenRequest.TokenType.POP, request.tokenType)
        assertEquals(scheme.requestConfirmation, request.requestConfirmation)
        verifyNoInteractions(popManager)
    }

    @Test
    fun refreshBearerDoesNotRequirePopKeys() {
        val request = strategy.createRefreshTokenRequest(bearer)
        assertEquals(TokenRequest.GrantTypes.REFRESH_TOKEN, request.grantType)
        assertNull(request.requestConfirmation)
        verifyNoInteractions(popManager)
    }

    @Test
    fun refreshPopGeneratesMissingKey() {
        whenever(popManager.requestConfirmation).thenReturn("refresh-confirmation")
        val request = strategy.createRefreshTokenRequest(pop())
        assertEquals(TokenRequest.GrantTypes.REFRESH_TOKEN, request.grantType)
        assertEquals(TokenRequest.TokenType.POP, request.tokenType)
        assertEquals("refresh-confirmation", request.requestConfirmation)
        verify(popManager).generateAsymmetricKey()
    }

    @Test
    fun refreshPopRetainsExistingKey() {
        whenever(popManager.asymmetricKeyExists()).thenReturn(true)
        whenever(popManager.requestConfirmation).thenReturn("refresh-confirmation")
        assertEquals("refresh-confirmation", strategy.createRefreshTokenRequest(pop()).requestConfirmation)
        verify(popManager, never()).generateAsymmetricKey()
    }

    @Test
    fun refreshClientKeyAndWebAppDoNotAccessDeviceKeys() {
        val clientKey = PopAuthenticationSchemeWithClientKeyInternal("client-kid")
        val webApp = webAppScheme()
        for (scheme in listOf(clientKey, webApp)) {
            val request = strategy.createRefreshTokenRequest(scheme)
            assertEquals(TokenRequest.TokenType.POP, request.tokenType)
            assertEquals(
                if (scheme === clientKey) clientKey.requestConfirmation else webApp.requestConfirmation,
                request.requestConfirmation
            )
        }
        verifyNoInteractions(popManager)
    }

    @Test
    fun popKeyFailureIsPropagatedWithoutSendingAnUnboundRequest() {
        val failure = ClientException("key-generation-failed", "Synthetic failure")
        whenever(popManager.generateAsymmetricKey()).thenThrow(failure)
        assertSame(failure, assertThrows(ClientException::class.java) {
            strategy.createRefreshTokenRequest(pop())
        })
        verify(popManager, never()).requestConfirmation
    }

    @Test
    fun ropcPreservesCredentialsClaimsScopesAndCorrelation() {
        val request = strategy.createRopcTokenRequest(ropc(bearer)) as MicrosoftStsRopcTokenRequest
        assertEquals(TokenRequest.GrantTypes.PASSWORD, request.grantType)
        assertEquals("synthetic-user", request.username)
        assertEquals("synthetic-password", request.password)
        assertEquals("client", request.clientId)
        assertEquals("msauth://test/redirect", request.redirectUri)
        assertEquals(setOf("openid", "profile"), request.scope.split(" ").toSet())
        assertEquals("{}", request.claims)
        assertEquals(correlationId, request.correlationId)
    }

    @Test
    fun ropcRejectsPopInsteadOfCreatingUnsupportedRequest() {
        assertThrows(UnsupportedOperationException::class.java) {
            strategy.createRopcTokenRequest(ropc(pop()))
        }
    }

    @Test
    fun multipleCloudResponseRewritesHostButPreservesTenantAndPath() {
        config.multipleCloudsSupported = true
        strategy = newStrategy()
        strategy.createTokenRequest(
            authorization(),
            response(mapOf(MicrosoftAuthorizationResponse.CLOUD_INSTANCE_HOST_NAME to AzureActiveDirectoryCloud.BLEU_CLOUD_HOST)),
            bearer
        )
        assertEquals(AzureActiveDirectoryCloud.BLEU_CLOUD_HOST, strategy.issuerCacheIdentifierFromTokenEndpoint)
    }

    @Test
    fun singleCloudRequestIgnoresResponseHost() {
        strategy.createTokenRequest(
            authorization(),
            response(mapOf(MicrosoftAuthorizationResponse.CLOUD_INSTANCE_HOST_NAME to "other.example.test")),
            bearer
        )
        assertEquals("login.example.test", strategy.issuerCacheIdentifierFromTokenEndpoint)
    }

    @Test
    fun missingCloudHostKeepsConfiguredEndpoint() {
        config.multipleCloudsSupported = true
        strategy = newStrategy()
        strategy.createTokenRequest(authorization(), response(), bearer)
        assertEquals("login.example.test", strategy.issuerCacheIdentifierFromTokenEndpoint)
    }

    @Test
    fun authorizationBuilderExtractsHomeAccountTenantAndUser() {
        val account = AccountRecord().apply { homeAccountId = "user-id.tenant-id" }
        val request = strategy.createAuthorizationRequestBuilder(account).build()
        assertEquals("user-id", request.uid)
        assertEquals("tenant-id", request.utid)
        assertEquals(config.authorityUrl, request.authority)
    }

    @Test
    fun authorizationBuilderDoesNotInventIdsForMalformedHomeAccountId() {
        val account = AccountRecord().apply { homeAccountId = "no-tenant" }
        val request = strategy.createAuthorizationRequestBuilder(account).build()
        assertNull(request.uid)
        assertNull(request.utid)
    }

    @Test
    fun responseRejectsMismatchedSchemeBeforeAcceptingTokens() {
        val request = validTokenRequest().apply { tokenType = "PoP" }
        val exception = assertThrows(ClientException::class.java) {
            strategy.validateTokenResponse(request, validResponse())
        }
        assertEquals(ClientException.AUTH_SCHEME_MISMATCH, exception.errorCode)
    }

    @Test
    fun responseAcceptsCaseInsensitiveSchemeAndCompleteTokens() {
        val request = validTokenRequest().apply { tokenType = "bEaReR" }
        strategy.validateTokenResponse(request, validResponse())
    }

    @Test
    fun responseListsAllMissingTokens() {
        val exception = assertThrows(ClientException::class.java) {
            strategy.validateTokenResponse(validTokenRequest(), MicrosoftStsTokenResponse())
        }
        assertEquals(ClientException.TOKENS_MISSING, exception.errorCode)
        for (token in listOf("access_token", "id_token", "refresh_token")) {
            assertTrue(exception.message!!.contains(token))
        }
    }

    @Test
    fun responseRejectsEachIndividuallyMissingToken() {
        val responses = listOf(
            validResponse().apply { accessToken = "" } to "access_token",
            validResponse().apply { idToken = null } to "id_token",
            validResponse().apply { refreshToken = "" } to "refresh_token"
        )
        for ((response, missing) in responses) {
            val exception = assertThrows(ClientException::class.java) {
                strategy.validateTokenResponse(validTokenRequest(), response)
            }
            assertEquals(ClientException.TOKENS_MISSING, exception.errorCode)
            assertEquals("Missing required tokens of type: $missing", exception.message!!.replace(":  ", ": "))
        }
    }

    @Test
    fun clientCredentialsDoesNotRequireIdOrRefreshToken() {
        val request = validTokenRequest().apply { grantType = "CLIENT_CREDENTIALS" }
        strategy.validateTokenResponse(request, MicrosoftStsTokenResponse().apply { accessToken = "access" })
    }

    @Test
    fun deviceThumbprintComesFromExistingDeviceKey() {
        whenever(popManager.asymmetricKeyExists()).thenReturn(true)
        whenever(popManager.asymmetricKeyThumbprint).thenReturn("device-kid")
        assertEquals("device-kid", strategy.deviceAtPopThumbprint)
    }

    @Test
    fun missingDeviceKeyIsExplicitFailure() {
        assertThrows(RuntimeException::class.java) { strategy.deviceAtPopThumbprint }
    }

    @Test
    fun thumbprintLoadingFailureRetainsOriginalCause() {
        val failure = ClientException("key-unavailable", "Synthetic failure")
        whenever(popManager.asymmetricKeyExists()).thenReturn(true)
        whenever(popManager.asymmetricKeyThumbprint).thenThrow(failure)
        val exception = assertThrows(RuntimeException::class.java) { strategy.deviceAtPopThumbprint }
        assertSame(failure, exception.cause)
    }

    @Test
    fun unavailableDeviceManagerReturnsNoThumbprint() {
        whenever(components.defaultDevicePopManager).thenThrow(ClientException("no-keystore", "Synthetic failure"))
        assertNull(strategy.deviceAtPopThumbprint)
    }

    @Test
    fun clientOwnedKeyDoesNotConsultDeviceManager() {
        strategy = newStrategy(PopAuthenticationSchemeWithClientKeyInternal("owned-kid"))
        assertEquals("owned-kid", strategy.deviceAtPopThumbprint)
        verifyNoInteractions(popManager)
    }

    @Test
    fun cachedPopTokenRequiresExactDeviceKeyMatch() {
        whenever(popManager.asymmetricKeyExists()).thenReturn(true)
        whenever(popManager.asymmetricKeyThumbprint).thenReturn("device-kid")
        assertTrue(strategy.validateCachedResult(pop(), cache("device-kid")))
        assertFalse(strategy.validateCachedResult(pop(), cache("other-kid")))
        assertFalse(strategy.validateCachedResult(pop(), cache(null)))
    }

    @Test
    fun cachedPopTokenIsDiscardedWhenThumbprintUnavailable() {
        whenever(components.defaultDevicePopManager).thenThrow(ClientException("no-keystore", "Synthetic failure"))
        assertFalse(strategy.validateCachedResult(pop(), cache("old-key")))
    }

    @Test
    fun clientOwnedCachedKeyComparisonIsCaseInsensitive() {
        val scheme = PopAuthenticationSchemeWithClientKeyInternal("client-kid")
        assertTrue(strategy.validateCachedResult(scheme, cache("CLIENT-KID")))
        assertFalse(strategy.validateCachedResult(scheme, cache("other-kid")))
        verifyNoInteractions(popManager)
    }

    @Test
    fun bearerCacheDoesNotRequireDeviceKey() {
        assertTrue(strategy.validateCachedResult(bearer, cache(null)))
        verifyNoInteractions(popManager)
    }

    private fun newStrategy(scheme: AbstractAuthenticationScheme = bearer) =
        MicrosoftStsOAuth2Strategy(config, OAuth2StrategyParameters.builder()
            .platformComponents(components)
            .authenticationScheme(scheme)
            .usingOpenIdConfiguration(false)
            .build())

    private fun authorization() = strategy.createAuthorizationRequestBuilder()
        .setClientId("client")
        .setRedirectUri("msauth://test/redirect")
        .setScope("openid profile consent-only")
        .setTokenScope("openid profile")
        .setClaims("""{"access_token":{"essential":true}}""")
        .build()

    private fun response(parameters: Map<String, String> = emptyMap()) =
        MicrosoftStsAuthorizationResponse("authorization-code", "state", parameters)

    private fun pop() = PopAuthenticationSchemeInternal(
        popManager, "GET", URL("https://resource.example.test"), null, null
    )

    private fun webAppScheme() =
        WebAppsPopAuthenticationSchemeInternal("eyJraWQiOiJ3ZWItb2F1dGgta2V5In0")

    private fun ropc(scheme: AbstractAuthenticationScheme) = RopcTokenCommandParameters.builder()
        .platformComponents(components)
        .authenticationScheme(scheme)
        .username("synthetic-user")
        .password("synthetic-password")
        .clientId("client")
        .redirectUri("msauth://test/redirect")
        .scopes(linkedSetOf("openid", "profile"))
        .claimsRequestJson("{}")
        .build()

    private fun validTokenRequest() = MicrosoftStsTokenRequest().apply {
        grantType = TokenRequest.GrantTypes.AUTHORIZATION_CODE
        scope = "openid profile"
    }

    private fun validResponse() = MicrosoftStsTokenResponse().apply {
        tokenType = "Bearer"
        accessToken = "access"
        idToken = "id"
        refreshToken = "refresh"
    }

    private fun cache(key: String?) = CacheRecord.builder()
        .account(AccountRecord())
        .accessToken(AccessTokenRecord().apply { kid = key })
        .build()
}
