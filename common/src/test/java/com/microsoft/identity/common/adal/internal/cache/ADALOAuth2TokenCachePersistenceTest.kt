// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.adal.internal.cache

import android.os.Build
import com.google.gson.JsonParser
import com.microsoft.identity.common.adal.internal.AuthenticationSettings
import com.microsoft.identity.common.components.InMemoryStorageSupplier
import com.microsoft.identity.common.java.adal.cache.CacheKey
import com.microsoft.identity.common.java.cache.IShareSingleSignOnState
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.providers.microsoft.MicrosoftAccount
import com.microsoft.identity.common.java.providers.microsoft.MicrosoftRefreshToken
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

/** Covers legacy persistence and best-effort synchronization into shared SSO caches. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class ADALOAuth2TokenCachePersistenceTest {
    private val supplier = InMemoryStorageSupplier()
    private val storage = supplier.getEncryptedNameValueStore(
        "com.microsoft.aad.adal.cache", String::class.java
    )
    private val components = mock<IPlatformComponents>()
    private val strategy = mock<AzureActiveDirectoryOAuth2Strategy>()
    private val request = mock<AzureActiveDirectoryAuthorizationRequest>()
    private val response = AzureActiveDirectoryTokenResponse().apply {
        idToken = "synthetic-id-token"
        speRing = "synthetic-ring"
    }
    private val account = mock<AzureActiveDirectoryAccount>()
    private val access = mock<AzureActiveDirectoryAccessToken>()
    private val refresh = mock<AzureActiveDirectoryRefreshToken>()
    private val firstSso = mock<IShareSingleSignOnState<MicrosoftAccount, MicrosoftRefreshToken>>()
    private val secondSso = mock<IShareSingleSignOnState<MicrosoftAccount, MicrosoftRefreshToken>>()
    private val issuer = "https://login.example.test/synthetic-tenant"
    private val resource = "https://resource.example.test"
    private val clientId = "synthetic-client"
    private var originalIgnoreSetting = false

    @Before
    fun setUp() {
        originalIgnoreSetting = AuthenticationSettings.INSTANCE.shouldIgnoreKeyLoaderNotFoundError()
        AuthenticationSettings.INSTANCE.setIgnoreKeyProviderNotFoundError(false)
        whenever(components.storageSupplier).thenReturn(supplier)
        whenever(strategy.getIssuerCacheIdentifier(request)).thenReturn(issuer)
        whenever(strategy.createAccount(response)).thenReturn(account)
        whenever(strategy.getAccessTokenFromResponse(response)).thenReturn(access)
        whenever(strategy.getRefreshTokenFromResponse(response)).thenReturn(refresh)
        whenever(account.cacheIdentifiers).thenReturn(listOf("synthetic-user", "user@example.test"))
        whenever(account.userId).thenReturn("synthetic-user")
        whenever(account.displayableId).thenReturn("user@example.test")
        whenever(account.realm).thenReturn("synthetic-tenant")
        whenever(request.scope).thenReturn(resource)
        whenever(request.clientId).thenReturn(clientId)
        whenever(access.accessToken).thenReturn("synthetic-at")
        whenever(access.expiresOn).thenReturn(Date(10000))
        whenever(access.extendedExpiresOn).thenReturn(Date(20000))
        whenever(refresh.refreshToken).thenReturn("synthetic-rt")
        whenever(refresh.familyId).thenReturn("1")
    }

    @After
    fun tearDown() {
        AuthenticationSettings.INSTANCE.setIgnoreKeyProviderNotFoundError(originalIgnoreSetting)
    }

    @Test
    fun savePersistsResourceMultiResourceAndFamilyEntriesForEveryIdentifierAndLegacySingleUser() {
        val cache = ADALOAuth2TokenCache(components, listOf(firstSso, secondSso))

        assertNull(cache.save(strategy, request, response))

        val users = listOf("synthetic-user", "user@example.test", null)
        val expectedKeys = users.flatMap { user ->
            listOf(
                CacheKey.createCacheKeyForRTEntry(issuer, resource, clientId, user),
                CacheKey.createCacheKeyForMRRT(issuer, clientId, user),
                CacheKey.createCacheKeyForFRT(issuer, "1", user)
            )
        }.toSet()
        assertEquals(expectedKeys, storage.all.keys)
        users.forEach { user ->
            val resourceEntry = json(CacheKey.createCacheKeyForRTEntry(issuer, resource, clientId, user))
            assertEquals("synthetic-at", resourceEntry["mAccessToken"].asString)
            assertEquals(resource, resourceEntry["mResource"].asString)
            val mrrt = json(CacheKey.createCacheKeyForMRRT(issuer, clientId, user))
            assertFalse(mrrt.has("mAccessToken"))
            assertFalse(mrrt.has("mResource"))
            assertEquals(clientId, mrrt["mClientId"].asString)
            val family = json(CacheKey.createCacheKeyForFRT(issuer, "1", user))
            assertFalse(family.has("mAccessToken"))
            assertFalse(family.has("mResource"))
            assertFalse(family.has("mClientId"))
            assertEquals("synthetic-rt", family["mRefreshtoken"].asString)
        }
        verify(account).environment = "login.example.test"
        verify(refresh).environment = "login.example.test"
        verify(firstSso).setSingleSignOnState(account, refresh)
        verify(secondSso).setSingleSignOnState(account, refresh)
    }

    @Test
    fun responseWithoutFamilyIdDoesNotCreateFamilyCacheEntries() {
        whenever(refresh.familyId).thenReturn(null)

        ADALOAuth2TokenCache(components).save(strategy, request, response)

        assertEquals(6, storage.all.size)
        assertTrue(storage.all.keys.none { it.contains("foci") })
        assertTrue(storage.all.values.all {
            JsonParser.parseString(it).asJsonObject["mRefreshtoken"].asString == "synthetic-rt"
        })
    }

    @Test
    fun accountWithoutAliasesStillGetsLegacySingleUserEntry() {
        whenever(account.cacheIdentifiers).thenReturn(emptyList())
        whenever(refresh.familyId).thenReturn(null)

        ADALOAuth2TokenCache(components).save(strategy, request, response)

        assertEquals(setOf(
            CacheKey.createCacheKeyForRTEntry(issuer, resource, clientId, null),
            CacheKey.createCacheKeyForMRRT(issuer, clientId, null)
        ), storage.all.keys)
    }

    @Test
    fun sharedCacheClientFailureDoesNotDiscardAdalEntriesOrPreventRemainingSsoCaches() {
        whenever(firstSso.setSingleSignOnState(account, refresh))
            .thenThrow(ClientException("synthetic-sync-failure"))

        ADALOAuth2TokenCache(components, listOf(firstSso, secondSso)).save(strategy, request, response)

        assertEquals(9, storage.all.size)
        verify(secondSso).setSingleSignOnState(account, refresh)
    }

    @Test
    fun keyLoaderFailurePropagatesByDefaultAfterLegacyEntriesHaveBeenPersisted() {
        val failure = IllegalStateException("synthetic unavailable key loader")
        whenever(firstSso.setSingleSignOnState(account, refresh)).thenThrow(failure)

        val actual = assertThrows(IllegalStateException::class.java) {
            ADALOAuth2TokenCache(components, listOf(firstSso, secondSso)).save(strategy, request, response)
        }

        assertSame(failure, actual)
        assertEquals(9, storage.all.size)
        verifyNoInteractions(secondSso)
    }

    @Test
    fun explicitKeyLoaderFailureSuppressionContinuesToOtherSharedCaches() {
        AuthenticationSettings.INSTANCE.setIgnoreKeyProviderNotFoundError(true)
        whenever(firstSso.setSingleSignOnState(account, refresh))
            .thenThrow(IllegalStateException("synthetic unavailable key loader"))

        ADALOAuth2TokenCache(components, listOf(firstSso, secondSso)).save(strategy, request, response)

        assertEquals(9, storage.all.size)
        verify(secondSso).setSingleSignOnState(account, refresh)
    }

    @Test
    fun invalidTokenResponseDoesNotWritePartialAdalOrSharedCacheState() {
        val failure = IllegalArgumentException("synthetic malformed account")
        whenever(strategy.createAccount(response)).thenThrow(failure)

        assertSame(failure, assertThrows(IllegalArgumentException::class.java) {
            ADALOAuth2TokenCache(components, listOf(firstSso)).save(strategy, request, response)
        })

        assertTrue(storage.all.isEmpty())
        verifyNoInteractions(firstSso)
    }

    private fun json(key: String) = JsonParser.parseString(storage.get(key)).asJsonObject
}
