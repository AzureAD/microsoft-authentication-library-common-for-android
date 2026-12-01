// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory

import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.net.HttpResponse
import com.microsoft.identity.common.java.providers.oauth2.OAuth2StrategyParameters
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.*
import java.net.URL
import java.util.Base64
import java.util.Date

class AzureActiveDirectoryOAuth2StrategyResponseTest {
    private val authority = URL("https://login.example.test/tenant?custom=value")
    private val configuration = AzureActiveDirectoryOAuth2Configuration().apply {
        authorityUrl = authority
    }

    @Test
    fun configuredAuthorityDeterminesTokenEndpoint() {
        configuration.authorityUrl = URL("https://login.example.test/tenant")
        assertEquals("https://login.example.test/tenant/oauth2/token", strategy().endpoint())
    }

    @Test
    fun absentAuthorityUsesDefaultTokenEndpoint() {
        configuration.authorityUrl = null
        assertEquals("https://login.microsoftonline.com/microsoft.com/oauth2/token", strategy().endpoint())
    }

    @Test
    fun unknownAuthorityWithValidationDisabledKeepsOriginalIdentifier() {
        configuration.isAuthorityHostValidationEnabled = false
        withCloud(null) { assertEquals(authority.toString(), strategy().getIssuerCacheIdentifier(request())) }
    }

    @Test
    fun unknownAuthorityWithValidationEnabledFailsExplicitly() {
        configuration.isAuthorityHostValidationEnabled = true
        withCloud(null) {
            val failure = assertThrows(ClientException::class.java) {
                strategy().getIssuerCacheIdentifier(request())
            }
            assertEquals(ErrorStrings.AUTHORITY_URL_NOT_VALID, failure.errorCode)
        }
    }

    @Test
    fun unvalidatedCloudDoesNotRewriteAuthorityWhenValidationDisabled() {
        configuration.isAuthorityHostValidationEnabled = false
        withCloud(AzureActiveDirectoryCloud(false)) {
            assertEquals(authority.toString(), strategy().getIssuerCacheIdentifier(request()))
        }
    }

    @Test
    fun validatedCloudRewritesOnlyHostPreservingTenantAndQuery() {
        configuration.isAuthorityHostValidationEnabled = true
        withCloud(AzureActiveDirectoryCloud("network.example.test", "cache.example.test")) {
            assertEquals(
                "https://cache.example.test/tenant?custom=value",
                strategy().getIssuerCacheIdentifier(request())
            )
        }
    }

    @Test
    fun rejectedHttpResponsePreservesServiceErrorAndCorrelation() {
        val result = strategy().getTokenResultFromHttpResponse(HttpResponse(
            400,
            """{"error":"invalid_grant","error_description":"synthetic rejection","suberror":"bad_token","correlation_id":"correlation"}""",
            emptyMap()
        ))
        assertFalse(result.success)
        assertNull(result.tokenResponse)
        assertEquals("invalid_grant", result.errorResponse.error)
        assertEquals("synthetic rejection", result.errorResponse.errorDescription)
        assertEquals("bad_token", result.errorResponse.subError)
    }

    @Test
    fun serverFailureIsNotMistakenForTokenSuccess() {
        val result = strategy().getTokenResultFromHttpResponse(HttpResponse(
            503, """{"error":"temporarily_unavailable"}""", emptyMap()
        ))
        assertFalse(result.success)
        assertEquals("temporarily_unavailable", result.errorResponse.error)
    }

    @Test
    fun accessTokenConversionRetainsIndependentExpirySnapshots() {
        val expiry = Date(1700000000000)
        val extended = Date(1700003600000)
        val response = AzureActiveDirectoryTokenResponse().apply {
            accessToken = "synthetic-at"
            tokenType = "Bearer"
            expiresIn = 3600L
            expiresOn = expiry
            extExpiresOn = extended
        }
        val token = strategy().getAccessTokenFromResponse(response)
        assertEquals("synthetic-at", token.accessToken)
        assertEquals(expiry, token.expiresOn)
        assertEquals(extended, token.extendedExpiresOn)
        token.expiresOn.time = 0
        assertEquals(expiry, token.expiresOn)
    }

    @Test
    fun refreshTokenConversionRetainsClientFamilyAndResource() {
        val response = AzureActiveDirectoryTokenResponse().apply {
            refreshToken = "synthetic-rt"
            clientInfo = encode("""{"uid":"uid","utid":"utid"}""")
            clientId = "client"
            familyId = "1"
            scope = "User.Read"
        }
        val token = strategy().getRefreshTokenFromResponse(response)
        assertEquals("synthetic-rt", token.refreshToken)
        assertEquals("client", token.clientId)
        assertEquals("1", token.familyId)
    }

    @Test
    fun accountCreationUsesClientInfoAndV1IdentityClaims() {
        val response = accountResponse(
            """{"oid":"object","tid":"tenant","upn":"user@example.test","idp":"identity-provider","name":"Synthetic User"}"""
        )
        val account = strategy().createAccount(response)
        assertEquals("uid.utid", account.homeAccountId)
        assertEquals("user@example.test", account.username)
        assertEquals("tenant", account.realm)
        assertEquals("identity-provider", account.identityProvider)
    }

    @Test
    fun accountCreationFallsBackFromMissingUpnToEmail() {
        val account = strategy().createAccount(accountResponse(
            """{"oid":"object","tid":"tenant","email":"fallback@example.test"}"""
        ))
        assertEquals("fallback@example.test", account.username)
    }

    @Test
    fun malformedIdentityTokenDoesNotCreatePartialAccount() {
        val response = accountResponse("{}").apply { idToken = "invalid-jwt" }
        assertThrows(RuntimeException::class.java) { strategy().createAccount(response) }
    }

    private fun strategy() = TestStrategy(configuration)

    private class TestStrategy(configuration: AzureActiveDirectoryOAuth2Configuration) :
        AzureActiveDirectoryOAuth2Strategy(
            configuration,
            OAuth2StrategyParameters.builder().platformComponents(mock<IPlatformComponents>()).build()
        ) {
        fun endpoint(): String = tokenEndpoint
    }

    private fun request() = AzureActiveDirectoryAuthorizationRequest.Builder()
        .setAuthority(authority)
        .setClientId("client")
        .setRedirectUri("msauth://test/redirect")
        .build()

    private fun accountResponse(claims: String) = AzureActiveDirectoryTokenResponse().apply {
        idToken = "${encode("""{"alg":"none"}""")}.${encode(claims)}."
        clientInfo = encode("""{"uid":"uid","utid":"utid"}""")
    }

    private fun encode(value: String) =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun withCloud(cloud: AzureActiveDirectoryCloud?, assertions: () -> Unit) {
        Mockito.mockStatic(AzureActiveDirectory::class.java).use { discovery ->
            discovery.`when`<AzureActiveDirectoryCloud?> {
                AzureActiveDirectory.getAzureActiveDirectoryCloud(authority)
            }.thenReturn(cloud)
            assertions()
        }
    }
}
