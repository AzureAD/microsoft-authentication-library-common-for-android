// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.cache

import com.microsoft.identity.common.java.dto.CredentialType
import com.microsoft.identity.common.java.providers.microsoft.MicrosoftRefreshToken
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.ClientInfo
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.*
import com.microsoft.identity.common.java.providers.oauth2.IDToken
import com.microsoft.identity.common.java.exception.ServiceException
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.*
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Covers legacy STS credential conversion and scope fallback using real token payloads. */
class MicrosoftStsCredentialConversionContractTest {
    private val adapter = MicrosoftStsAccountCredentialAdapter()
    private val strategy = mock<MicrosoftStsOAuth2Strategy>()
    private val request = mock<MicrosoftStsAuthorizationRequest>()
    private val clientInfo = Base64.getUrlEncoder().withoutPadding()
        .encodeToString("""{"uid":"synthetic-home","utid":"synthetic-tenant"}""".toByteArray())
    private val issuer = "https://login.example.test/synthetic-tenant/v2.0"
    private val rawId = PlainJWT(JWTClaimsSet.Builder()
        .issuer(issuer).subject("synthetic-subject").claim("tid", "synthetic-tenant")
        .claim("oid", "synthetic-object").claim("preferred_username", "synthetic@example.test")
        .claim("ver", "2.0").build()).serialize()
    private val account = MicrosoftStsAccount(IDToken(rawId), ClientInfo(clientInfo)).apply {
        environment = "login.example.test"
    }

    private fun response() = MicrosoftStsTokenResponse().apply {
        idToken = rawId
        clientInfo = this@MicrosoftStsCredentialConversionContractTest.clientInfo
        accessToken = "synthetic-access"
        refreshToken = "synthetic-refresh"
        expiresIn = 3600L
        tokenType = "Bearer"
    }

    private fun configure() {
        whenever(strategy.createAccount(any<MicrosoftStsTokenResponse>())).thenReturn(account)
        whenever(strategy.issuerCacheIdentifierFromTokenEndpoint).thenReturn("login.example.test")
        whenever(strategy.authorityFromTokenEndpoint).thenReturn(issuer)
        whenever(request.clientId).thenReturn("synthetic-client")
        whenever(request.scope).thenReturn("User.Read User.Read openid profile offline_access")
    }

    @Test
    fun createsVersionTwoIdTokenWithHomeTenantClientAndAuthority() {
        configure()

        val result = adapter.createIdToken(strategy, request, response())

        assertEquals("synthetic-home.synthetic-tenant", result.homeAccountId)
        assertEquals("synthetic-tenant", result.realm)
        assertEquals("synthetic-client", result.clientId)
        assertEquals(CredentialType.IdToken.name, result.credentialType)
        assertEquals(rawId, result.secret)
        assertEquals(issuer, result.authority)
    }

    @Test
    fun convertingSsoRefreshTokenPreservesItsFamilyAndResourceScopes() {
        val source = MicrosoftRefreshToken("synthetic-refresh", ClientInfo(clientInfo),
            "User.Read", "synthetic-client", "login.example.test", "1")
        val before = TimeUnit.MILLISECONDS.toSeconds(System.currentTimeMillis())

        val result = adapter.asRefreshToken(source)

        assertEquals(source.homeAccountId, result.homeAccountId)
        assertEquals(source.environment, result.environment)
        assertEquals("synthetic-refresh", result.secret)
        assertEquals("User.Read", result.target)
        assertEquals("1", result.familyId)
        assertEquals("synthetic-client", result.clientId)
        assertTrue(result.cachedAt.toLong() >= before)
    }

    @Test
    fun ssoIdTokenConversionPreservesTheOriginalIdTokenAndIssuer() {
        val refresh = MicrosoftRefreshToken("synthetic-refresh", ClientInfo(clientInfo),
            "User.Read", "synthetic-client", "login.example.test", null)

        val result = adapter.asIdToken(account, refresh)

        assertEquals(rawId, result.secret)
        assertEquals("synthetic-home.synthetic-tenant", result.homeAccountId)
        assertEquals("synthetic-tenant", result.realm)
        assertEquals("login.example.test", result.environment)
        assertEquals(issuer, result.authority)
        assertEquals(CredentialType.IdToken.name, result.credentialType)
    }

    @Test
    fun accountConversionKeepsIdentityWithoutReturningTheMutableSourceObject() {
        val result = adapter.asAccount(account)

        assertEquals(account.homeAccountId, result.homeAccountId)
        assertEquals(account.username, result.username)
        assertEquals(account.localAccountId, result.localAccountId)
        assertEquals(account.environment, result.environment)
        account.environment = "changed.example.test"
        assertEquals("login.example.test", result.environment)
    }

    @Test
    fun emptyAccessTokenResponseScopeFallsBackToRequestWithoutDefaultScopesOrDuplicates() {
        configure()

        val result = adapter.createAccessToken(strategy, request, response())

        assertEquals("User.Read", result.target)
        assertEquals(CredentialType.AccessToken.name, result.credentialType)
        assertEquals("synthetic-access", result.secret)
    }

    @Test
    fun emptyRefreshTokenResponseScopeUsesTheSameResourceScopeFallback() {
        configure()

        val result = adapter.createRefreshToken(strategy, request, response())

        assertEquals("User.Read", result.target)
        assertEquals("synthetic-refresh", result.secret)
    }

    @Test
    fun popAccessTokenStoresTheStrategyKeyAndAuthSchemeCredentialType() {
        configure()
        whenever(strategy.deviceAtPopThumbprint).thenReturn("synthetic-pop-key")
        val response = response().apply { tokenType = "pop"; scope = "User.Write" }

        val result = adapter.createAccessToken(strategy, request, response)

        assertEquals(CredentialType.AccessToken_With_AuthScheme.name, result.credentialType)
        assertEquals("synthetic-pop-key", result.kid)
        assertEquals("User.Write", result.target)
        assertEquals("pop", result.accessTokenType)
    }

    @Test
    fun malformedClientInfoCannotProduceAnIdCredential() {
        configure()
        val response = response().apply {
            clientInfo = Base64.getUrlEncoder().withoutPadding().encodeToString("{".toByteArray())
        }

        val error = assertThrows(RuntimeException::class.java) {
            adapter.createIdToken(strategy, request, response)
        }

        assertTrue(error.cause is ServiceException)
    }
}
