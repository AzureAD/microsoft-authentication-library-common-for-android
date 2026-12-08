// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.migration

import com.microsoft.identity.common.adal.internal.cache.ADALTokenCacheItem
import com.microsoft.identity.common.java.controllers.BaseController
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.*
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectory
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectoryCloud
import com.microsoft.identity.common.java.providers.oauth2.TokenErrorResponse
import com.microsoft.identity.common.java.providers.oauth2.TokenResult
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.*
import java.io.IOException
import java.net.URL
import java.util.Base64

/** Covers legacy token renewal with only the token-service boundary replaced. */
class TokenMigrationRenewalOfflineTest {
    private val redirect = "msauth://synthetic-client/callback"
    private val account = mock<MicrosoftStsAccount>()
    private val request = MicrosoftStsTokenRequest()
    private lateinit var strategy: MicrosoftStsOAuth2Strategy
    private lateinit var config: MicrosoftStsOAuth2Configuration

    @Test
    fun renewalUsesV2DefaultResourceScopeAndPreferredCacheEnvironment() {
        val response = response()
        withStrategy(TokenResult(response)) {
            val result = TokenCacheItemMigrationAdapter.renewToken(redirect, item())

            assertNotNull(result)
            assertSame(account, result!!.key)
            assertEquals("synthetic-renewed-rt", result.value.refreshToken)
            assertEquals("preferred.example.test", result.value.environment)
            assertEquals("synthetic-client", result.value.clientId)
            assertEquals("synthetic-uid.synthetic-utid", result.value.homeAccountId)
            assertEquals("https://login.example.test/common", config.authorityUrl.toString())
            assertEquals("synthetic-client", request.clientId)
            assertEquals("synthetic-legacy-rt", request.refreshToken)
            assertEquals(redirect, request.redirectUri)
            assertEquals("2", request.idTokenVersion)
            assertEquals(
                "https://resource.example.test/.default " + BaseController.getDelimitedDefaultScopeString(),
                request.scope
            )
            assertNotNull(request.correlationId)
            assertEquals("synthetic-client", response.clientId)
            verify(strategy).createAccount(response)
        }
    }

    @Test
    fun renewalWithoutResourceRequestsOnlyDefaultScopes() {
        withStrategy(TokenResult(response())) {
            assertNotNull(TokenCacheItemMigrationAdapter.renewToken(redirect, item().apply { resource = null }))

            assertEquals(BaseController.getDelimitedDefaultScopeString(), request.scope)
        }
    }

    @Test
    fun serviceRejectionDoesNotConstructOrReturnAnAccount() {
        val error = TokenErrorResponse().apply {
            statusCode = 400
            this.error = "invalid_grant"
            errorDescription = "synthetic rejected refresh token"
        }
        withStrategy(TokenResult(null, error)) {
            assertNull(TokenCacheItemMigrationAdapter.renewToken(redirect, item()))

            verify(strategy, never()).createAccount(any())
        }
    }

    @Test
    fun unsuccessfulResponseWithoutErrorPayloadDoesNotProducePartialMigration() {
        withStrategy(TokenResult(null, null)) {
            assertNull(TokenCacheItemMigrationAdapter.renewToken(redirect, item()))

            verify(strategy, never()).createAccount(any())
        }
    }

    @Test
    fun transportFailureReturnsNoRenewedToken() {
        withStrategy(TokenResult(response()), IOException("synthetic offline failure")) {
            assertNull(TokenCacheItemMigrationAdapter.renewToken(redirect, item()))

            verify(strategy, never()).createAccount(any())
        }
    }

    @Test
    fun missingRedirectSkipsRenewalWithoutConstructingNetworkStrategy() {
        Mockito.mockConstruction(MicrosoftStsOAuth2Strategy::class.java).use { strategies ->
            assertNull(TokenCacheItemMigrationAdapter.renewToken(null, item()))
            assertNull(TokenCacheItemMigrationAdapter.renewToken("", item()))

            assertTrue(strategies.constructed().isEmpty())
        }
    }

    @Test
    fun malformedAuthorityIsNotSentToTokenService() {
        Mockito.mockConstruction(MicrosoftStsOAuth2Strategy::class.java).use { strategies ->
            assertNull(TokenCacheItemMigrationAdapter.renewToken(
                redirect, item().apply { authority = "not a URL" }
            ))

            assertTrue(strategies.constructed().isEmpty())
        }
    }

    @Test
    fun migrationDoesNotInspectTokensWhenCloudDiscoveryFailed() {
        val cacheItem = mock<ADALTokenCacheItem>()
        Mockito.mockStatic(AdalMigrationAdapter::class.java).use { discovery ->
            discovery.`when`<Boolean> { AdalMigrationAdapter.loadCloudDiscoveryMetadata() }.thenReturn(false)

            assertTrue(TokenCacheItemMigrationAdapter.migrateTokens(
                mapOf("synthetic-client" to redirect), listOf(cacheItem)
            ).isEmpty())

            verifyNoInteractions(cacheItem)
        }
    }

    @Test
    fun migrationWithNoRegisteredRedirectsCompletesWithoutRequestingTokens() {
        Mockito.mockStatic(AdalMigrationAdapter::class.java).use { discovery ->
            discovery.`when`<Boolean> { AdalMigrationAdapter.loadCloudDiscoveryMetadata() }.thenReturn(true)

            assertTrue(TokenCacheItemMigrationAdapter.migrateTokens(
                emptyMap(), listOf(item(), item().apply { refreshToken = "synthetic-other-rt" })
            ).isEmpty())
        }
    }

    @Test
    fun migrationWithNoCacheItemsCompletesWithoutSubmittingRenewals() {
        Mockito.mockStatic(AdalMigrationAdapter::class.java).use { discovery ->
            discovery.`when`<Boolean> { AdalMigrationAdapter.loadCloudDiscoveryMetadata() }.thenReturn(true)

            assertTrue(TokenCacheItemMigrationAdapter.migrateTokens(
                mapOf("synthetic-client" to redirect), emptyList()
            ).isEmpty())
        }
    }

    private fun item() = ADALTokenCacheItem().apply {
        authority = "https://login.example.test/common"
        clientId = "synthetic-client"
        resource = "https://resource.example.test"
        refreshToken = "synthetic-legacy-rt"
    }

    private fun response() = MicrosoftStsTokenResponse().apply {
        refreshToken = "synthetic-renewed-rt"
        clientInfo = Base64.getUrlEncoder().withoutPadding().encodeToString(
            """{"uid":"synthetic-uid","utid":"synthetic-utid"}""".toByteArray()
        )
    }

    private fun withStrategy(result: TokenResult, failure: IOException? = null, assertions: () -> Unit) {
        Mockito.mockStatic(AzureActiveDirectory::class.java).use { clouds ->
            val cloud = mock<AzureActiveDirectoryCloud>()
            whenever(cloud.preferredCacheHostName).thenReturn("preferred.example.test")
            clouds.`when`<AzureActiveDirectoryCloud> {
                AzureActiveDirectory.getAzureActiveDirectoryCloud(any<URL>())
            }.thenReturn(cloud)
            Mockito.mockConstruction(MicrosoftStsOAuth2Strategy::class.java) { constructed, context ->
                strategy = constructed
                config = context.arguments()[0] as MicrosoftStsOAuth2Configuration
                whenever(constructed.createRefreshTokenRequest(any())).thenReturn(request)
                whenever(constructed.requestToken(any())).thenAnswer {
                    if (failure != null) throw failure
                    result
                }
                whenever(constructed.createAccount(any<MicrosoftStsTokenResponse>())).thenReturn(account)
            }.use { assertions() }
        }
    }
}
