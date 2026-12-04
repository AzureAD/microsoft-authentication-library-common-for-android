// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.cache

import com.microsoft.identity.common.java.dto.AccountRecord
import com.microsoft.identity.common.java.dto.AccessTokenRecord
import com.microsoft.identity.common.java.dto.IdTokenRecord
import com.microsoft.identity.common.java.dto.RefreshTokenRecord
import com.microsoft.identity.common.java.authscheme.BearerAuthenticationSchemeInternal
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.*

private typealias AccountRoutingCache = BrokerOAuth2TokenCache<
    MicrosoftStsOAuth2Strategy, MicrosoftStsAuthorizationRequest, MicrosoftStsTokenResponse,
    MicrosoftStsAccount, MicrosoftStsRefreshToken>

private typealias RoutingAppCache = MsalOAuth2TokenCache<
    MicrosoftStsOAuth2Strategy, MicrosoftStsAuthorizationRequest, MicrosoftStsTokenResponse,
    MicrosoftStsAccount, MicrosoftStsRefreshToken>

private typealias RoutingFamilyCache = MicrosoftFamilyOAuth2TokenCache<
    MicrosoftStsOAuth2Strategy, MicrosoftStsAuthorizationRequest, MicrosoftStsTokenResponse,
    MicrosoftStsAccount, MicrosoftStsRefreshToken>

/** Covers account-reader routing across app partitions, environments and the shared family cache. */
class BrokerOAuth2TokenCacheAccountRoutingTest {
    private val components = mock<IPlatformComponents>()
    private val metadataCache = mock<IBrokerApplicationMetadataCache>()
    private val family = mock<RoutingFamilyCache>()
    private val app = mock<RoutingAppCache>()
    private val otherApp = mock<RoutingAppCache>()
    private val metadata = mutableListOf<BrokerApplicationMetadata>()
    private val partitions = mutableMapOf<Int, RoutingAppCache>()
    private val client = "synthetic-client"
    private val environment = "login.example.test"
    private val uid = 101
    private val account = AccountRecord().apply {
        homeAccountId = "synthetic-home"
        localAccountId = "synthetic-local"
        this.environment = "login.example.test"
        realm = "synthetic-tenant"
    }
    private val record = CacheRecord.builder().account(account).build()

    @Before
    fun setUp() {
        partitions[uid] = app
        whenever(metadataCache.all).thenAnswer { metadata.toList() }
        whenever(metadataCache.allClientIds).thenAnswer { metadata.map { it.clientId }.toSet() }
        whenever(metadataCache.getMetadata(any(), any(), any())).thenAnswer { call ->
            metadata.firstOrNull {
                it.clientId == call.getArgument<String>(0) &&
                    it.environment == call.getArgument<String>(1) &&
                    it.uid == call.getArgument<Int>(2)
            }
        }
    }

    @Test
    fun environmentScopedReadersUseTheAppPartitionWhenMetadataMatches() {
        register()
        val cache = cache()
        whenever(app.getAccount(environment, client, account.homeAccountId, account.realm)).thenReturn(account)
        whenever(app.getAccountByLocalAccountId(environment, client, account.localAccountId)).thenReturn(account)
        whenever(app.getAccountByHomeAccountId(environment, client, account.homeAccountId)).thenReturn(account)
        whenever(app.getAccountWithAggregatedAccountDataByLocalAccountId(
            environment, client, account.localAccountId
        )).thenReturn(record)
        assertSame(account, cache.getAccount(environment, client, account.homeAccountId, account.realm))
        assertSame(account, cache.getAccountByLocalAccountId(environment, client, account.localAccountId))
        assertSame(account, cache.getAccountByHomeAccountId(environment, client, account.homeAccountId))
        assertSame(record, cache.getAccountWithAggregatedAccountDataByLocalAccountId(
            environment, client, account.localAccountId
        ))
        verifyNoInteractions(family)
    }

    @Test
    fun authorizedReadersFallBackToFamilyWhenEnvironmentMetadataIsAbsent() {
        val cache = cache()
        whenever(family.getAccount(environment, client, account.homeAccountId, account.realm)).thenReturn(account)
        whenever(family.getAccountByLocalAccountId(environment, client, account.localAccountId)).thenReturn(account)
        whenever(family.getAccountByHomeAccountId(environment, client, account.homeAccountId)).thenReturn(account)
        whenever(family.getAccountWithAggregatedAccountDataByLocalAccountId(
            environment, client, account.localAccountId
        )).thenReturn(record)
        assertSame(account, cache.getAccount(environment, client, account.homeAccountId, account.realm))
        assertSame(account, cache.getAccountByLocalAccountId(environment, client, account.localAccountId))
        assertSame(account, cache.getAccountByHomeAccountId(environment, client, account.homeAccountId))
        assertSame(record, cache.getAccountWithAggregatedAccountDataByLocalAccountId(
            environment, client, account.localAccountId
        ))
        verifyNoInteractions(app)
    }

    @Test
    fun unauthorizedUnknownAppCannotFallBackToSharedFamilyReaders() {
        val cache = cache(authorized = false)
        assertNull(cache.getAccount(environment, client, account.homeAccountId, account.realm))
        assertNull(cache.getAccountByLocalAccountId(environment, client, account.localAccountId))
        assertNull(cache.getAccountByHomeAccountId(environment, client, account.homeAccountId))
        assertNull(cache.getAccountWithAggregatedAccountDataByLocalAccountId(
            environment, client, account.localAccountId
        ))
        assertTrue(cache.getAccountsWithAggregatedAccountData(environment, client).isEmpty())
        assertTrue(cache.getAccountsWithAggregatedAccountData(environment, client, account.homeAccountId).isEmpty())
        verifyNoInteractions(family, app)
    }

    @Test
    fun unauthorizedFamilyMetadataDoesNotExposeSharedAccountData() {
        register(familyId = "1")
        val cache = cache(authorized = false)
        assertNull(cache.getAccountByHomeAccountId(environment, client, account.homeAccountId))
        assertNull(cache.getAccountByLocalAccountId(environment, client, account.localAccountId))
        assertTrue(cache.getAccounts(environment, client).isEmpty())
        assertTrue(cache.getAccountsWithAggregatedAccountData(environment, client).isEmpty())
        verifyNoInteractions(family, app)
    }

    @Test
    fun crossEnvironmentReadersContinueFromEmptyFamilyCacheIntoTheCallingUidPartition() {
        register(familyId = "1")
        register(env = "other.example.test")
        val cache = cache()
        whenever(app.getAccount(null, client, account.homeAccountId, account.realm)).thenReturn(account)
        whenever(app.getAccountByHomeAccountId(null, client, account.homeAccountId)).thenReturn(account)
        whenever(app.getAccountByLocalAccountId(null, client, account.localAccountId)).thenReturn(account)
        whenever(app.getAccountWithAggregatedAccountDataByLocalAccountId(
            null, client, account.localAccountId
        )).thenReturn(record)
        assertSame(account, cache.getAccount(null, client, account.homeAccountId, account.realm))
        assertSame(account, cache.getAccountByHomeAccountId(null, client, account.homeAccountId))
        assertSame(account, cache.getAccountByLocalAccountId(null, client, account.localAccountId))
        assertSame(record, cache.getAccountWithAggregatedAccountDataByLocalAccountId(
            null, client, account.localAccountId
        ))
        verify(family).getAccount(null, client, account.homeAccountId, account.realm)
        verify(family).getAccountByLocalAccountId(null, client, account.localAccountId)
    }

    @Test
    fun crossEnvironmentLookupStopsAtFirstMatchingCache() {
        register(familyId = "1")
        register(env = "other.example.test")
        whenever(family.getAccountByHomeAccountId(null, client, account.homeAccountId)).thenReturn(account)
        assertSame(account, cache().getAccountByHomeAccountId(null, client, account.homeAccountId))
        verifyNoInteractions(app)
    }

    @Test
    fun metadataForAnotherClientIsNotEnumerated() {
        register(clientId = "unrelated-client")
        val cache = cache()
        assertNull(cache.getAccountByLocalAccountId(null, client, account.localAccountId))
        assertTrue(cache.getAccounts(null, client).isEmpty())
        assertTrue(cache.getAccountsWithAggregatedAccountData(null, client).isEmpty())
        verifyNoInteractions(app, family)
    }

    @Test
    fun unauthorizedCrossEnvironmentEnumerationRetainsOwnAppAccounts() {
        register(familyId = "1")
        register(env = "other.example.test")
        whenever(app.getAccounts(null, client)).thenReturn(listOf(account))
        assertEquals(listOf(account), cache(authorized = false).getAccounts(null, client))
        verifyNoInteractions(family)
    }

    @Test
    fun multipleNonFamilyMetadataEntriesDoNotDuplicateTheUidPartition() {
        register()
        register(env = "other.example.test")
        whenever(app.getAccounts(null, client)).thenReturn(listOf(account))
        assertEquals(listOf(account), cache().getAccounts(null, client))
        verify(app, times(1)).getAccounts(null, client)
    }

    @Test
    fun missingUidPartitionIsSkippedDuringCrossEnvironmentReads() {
        register()
        partitions.clear()
        val cache = cache()
        assertTrue(cache.getAccounts(null, client).isEmpty())
        assertNull(cache.getAccountByHomeAccountId(null, client, account.homeAccountId))
        assertTrue(cache.getAccountsWithAggregatedAccountData(null, client).isEmpty())
        verifyNoInteractions(app, family)
    }

    @Test
    fun aggregateReadersPreserveFamilyAndAppTenantRecordsAcrossEnvironments() {
        register(familyId = "1")
        register(env = "other.example.test")
        val otherRecord = CacheRecord.builder().account(AccountRecord().apply { realm = "other-tenant" }).build()
        whenever(family.getAccountsWithAggregatedAccountData(null, client)).thenReturn(listOf(record))
        whenever(app.getAccountsWithAggregatedAccountData(null, client)).thenReturn(listOf(otherRecord))
        whenever(family.getAccountsWithAggregatedAccountData(null, client, account.homeAccountId))
            .thenReturn(listOf(record))
        whenever(app.getAccountsWithAggregatedAccountData(null, client, account.homeAccountId))
            .thenReturn(listOf(otherRecord))
        val cache = cache()
        assertEquals(listOf(record, otherRecord), cache.getAccountsWithAggregatedAccountData(null, client))
        assertEquals(listOf(record, otherRecord),
            cache.getAccountsWithAggregatedAccountData(null, client, account.homeAccountId))
    }

    @Test
    fun environmentScopedAggregateReadersUseAppMetadata() {
        register()
        whenever(app.getAccountsWithAggregatedAccountData(environment, client)).thenReturn(listOf(record))
        whenever(app.getAccountsWithAggregatedAccountData(environment, client, account.homeAccountId))
            .thenReturn(listOf(record))
        val cache = cache()
        assertEquals(listOf(record), cache.getAccountsWithAggregatedAccountData(environment, client))
        assertEquals(listOf(record),
            cache.getAccountsWithAggregatedAccountData(environment, client, account.homeAccountId))
        verifyNoInteractions(family)
    }

    @Test
    fun authorizedAggregateReadersFallBackToFamilyForUnknownEnvironment() {
        whenever(family.getAccountsWithAggregatedAccountData(environment, client)).thenReturn(listOf(record))
        whenever(family.getAccountsWithAggregatedAccountData(environment, client, account.homeAccountId))
            .thenReturn(listOf(record))
        val cache = cache()
        assertEquals(listOf(record), cache.getAccountsWithAggregatedAccountData(environment, client))
        assertEquals(listOf(record),
            cache.getAccountsWithAggregatedAccountData(environment, client, account.homeAccountId))
    }

    @Test
    fun tenantAndIdTokenQueriesUseOnlyAccountEnvironmentPartition() {
        register()
        val idToken = IdTokenRecord().apply { secret = "synthetic-id-token" }
        whenever(app.getAllTenantAccountsForAccountByClientId(client, account)).thenReturn(listOf(account))
        whenever(app.getIdTokensForAccountRecord(client, account)).thenReturn(listOf(idToken))
        val cache = cache()
        assertEquals(listOf(account), cache.getAllTenantAccountsForAccountByClientId(client, account))
        assertEquals(listOf(idToken), cache.getIdTokensForAccountRecord(client, account))
        verifyNoInteractions(family)
    }

    @Test
    fun tenantAndIdTokenQueriesReturnEmptyWithoutMatchingMetadata() {
        val cache = cache(authorized = false)
        assertTrue(cache.getAllTenantAccountsForAccountByClientId(client, account).isEmpty())
        assertTrue(cache.getIdTokensForAccountRecord(client, account).isEmpty())
        verifyNoInteractions(family, app)
    }

    @Test
    fun deviceAccountEnumerationDeduplicatesAcrossUidAndFamilyStores() {
        register()
        register(uid = 202, clientId = "other-client")
        partitions[202] = otherApp
        val appCredentials = mock<IAccountCredentialCache>()
        val otherCredentials = mock<IAccountCredentialCache>()
        val familyCredentials = mock<IAccountCredentialCache>()
        whenever(app.accountCredentialCache).thenReturn(appCredentials)
        whenever(otherApp.accountCredentialCache).thenReturn(otherCredentials)
        whenever(family.accountCredentialCache).thenReturn(familyCredentials)
        whenever(appCredentials.accounts).thenReturn(listOf(account))
        whenever(otherCredentials.accounts).thenReturn(listOf(account))
        whenever(familyCredentials.accounts).thenReturn(listOf(account))
        assertEquals(listOf(account), cache().accounts)
    }

    @Test
    fun unauthorizedDeviceEnumerationExcludesFamilyButKeepsUidAccounts() {
        register()
        register(clientId = "family-client", familyId = "1")
        val credentials = mock<IAccountCredentialCache>()
        whenever(app.accountCredentialCache).thenReturn(credentials)
        whenever(credentials.accounts).thenReturn(listOf(account))
        assertEquals(listOf(account), cache(authorized = false).accounts)
        verifyNoInteractions(family)
    }

    @Test
    fun aggregateTokenLoadPreservesAppAndMamPartitionFilters() {
        register()
        val scheme = BearerAuthenticationSchemeInternal()
        whenever(app.loadWithAggregatedAccountData(
            client, "synthetic-app-id", "synthetic-mam-id", "User.Read", account, scheme
        )).thenReturn(listOf(record))
        assertEquals(listOf(record), cache().loadWithAggregatedAccountData(
            client, "synthetic-app-id", "synthetic-mam-id", "User.Read", account, scheme))
        verifyNoInteractions(family)
    }

    @Test
    fun knownFamilyAggregateLoadUsesFamilyAggregation() {
        register(familyId = "1")
        val scheme = BearerAuthenticationSchemeInternal()
        whenever(family.loadByFamilyIdWithAggregatedAccountData(client, "User.Read", account, scheme))
            .thenReturn(listOf(record))
        assertEquals(listOf(record), cache().loadWithAggregatedAccountData(
            client, "synthetic-app-id", null, "User.Read", account, scheme))
        verify(family, never()).loadByFamilyId(anyOrNull(), anyOrNull(), any(), anyOrNull())
        verifyNoInteractions(app)
    }

    @Test
    fun unknownAppFamilyFallbackLoadsOnlyASparsePrimaryRecord() {
        val scheme = BearerAuthenticationSchemeInternal()
        whenever(family.loadByFamilyId(client, "User.Read", account, scheme)).thenReturn(record)
        assertEquals(listOf(record), cache().loadWithAggregatedAccountData(
            client, "synthetic-app-id", null, "User.Read", account, scheme))
        verify(family, never()).loadByFamilyIdWithAggregatedAccountData(anyOrNull(), anyOrNull(), any(), anyOrNull())
    }

    @Test
    fun unauthorizedAggregateLoadReturnsAccountWithoutReadingSharedRefreshTokens() {
        val scheme = BearerAuthenticationSchemeInternal()
        for (hasFamilyMetadata in listOf(false, true)) {
            metadata.clear()
            if (hasFamilyMetadata) register(familyId = "1")
            val result = cache(authorized = false).loadWithAggregatedAccountData(
                client, "synthetic-app-id", null, "User.Read", account, scheme).single()
            assertSame(account, result.account)
            assertNull(result.refreshToken)
            assertNull(result.accessToken)
            assertNull(result.idToken)
        }
        verifyNoInteractions(family, app)
    }

    @Test
    fun aggregateSaveRoutesNonFamilyResponseToUidAndUpdatesApplicationMetadata() {
        val strategy = mock<MicrosoftStsOAuth2Strategy>()
        val request = mock<MicrosoftStsAuthorizationRequest>()
        val response = MicrosoftStsTokenResponse()
        val saved = tokenRecord(null)
        whenever(app.saveAndLoadAggregatedAccountData(strategy, request, response)).thenReturn(listOf(saved))
        assertEquals(listOf(saved), cache().saveAndLoadAggregatedAccountData(strategy, request, response))
        assertMetadata(null)
        verifyNoInteractions(family)
    }

    @Test
    fun aggregateSaveRoutesAuthorizedFamilyResponseToFamilyCache() {
        val strategy = mock<MicrosoftStsOAuth2Strategy>()
        val request = mock<MicrosoftStsAuthorizationRequest>()
        val response = MicrosoftStsTokenResponse().apply { familyId = "1" }
        val saved = tokenRecord("1")
        whenever(family.saveAndLoadAggregatedAccountData(strategy, request, response)).thenReturn(listOf(saved, record))
        assertEquals(listOf(saved, record), cache().saveAndLoadAggregatedAccountData(strategy, request, response))
        assertMetadata("1")
        verifyNoInteractions(app)
    }

    @Test
    fun unauthorizedFamilySaveDoesNotAggregateOtherTenantRecords() {
        val strategy = mock<MicrosoftStsOAuth2Strategy>()
        val request = mock<MicrosoftStsAuthorizationRequest>()
        val response = MicrosoftStsTokenResponse().apply { familyId = "1" }
        val saved = tokenRecord("1")
        whenever(family.save(strategy, request, response)).thenReturn(saved)
        assertEquals(listOf(saved), cache(authorized = false)
            .saveAndLoadAggregatedAccountData(strategy, request, response))
        verify(family, never()).saveAndLoadAggregatedAccountData(any(), any(), any())
        assertMetadata("1")
    }

    @Test
    fun failedAggregateSaveDoesNotInsertApplicationMetadata() {
        val strategy = mock<MicrosoftStsOAuth2Strategy>()
        val request = mock<MicrosoftStsAuthorizationRequest>()
        val response = MicrosoftStsTokenResponse()
        val failure = ClientException("synthetic_cache_failure", "synthetic failure")
        whenever(app.saveAndLoadAggregatedAccountData(strategy, request, response)).thenThrow(failure)
        assertSame(failure, assertThrows(ClientException::class.java) {
            cache().saveAndLoadAggregatedAccountData(strategy, request, response)
        })
        verify(metadataCache, never()).insert(any())
    }

    @Test
    fun accountRecordSaveCanSkipAggregationWithoutReadingOtherAccounts() {
        val saved = tokenRecord(null)
        whenever(app.save(account, saved.idToken, saved.accessToken, saved.refreshToken)).thenReturn(saved)
        val result = cache().saveAndLoadAggregatedAccountData(
            account, saved.idToken, saved.accessToken, saved.refreshToken, null,
            BearerAuthenticationSchemeInternal(), true)
        assertEquals(listOf(saved), result)
        verify(app, never()).loadWithAggregatedAccountData(
            any(), any(), anyOrNull(), anyOrNull(), any(), any())
        assertMetadata(null)
    }

    @Test
    fun accountRecordSaveLoadsAggregatedTenantDataWhenRequested() {
        register()
        val saved = tokenRecord(null)
        val scheme = BearerAuthenticationSchemeInternal()
        whenever(app.save(account, saved.idToken, saved.accessToken, saved.refreshToken)).thenReturn(saved)
        whenever(app.loadWithAggregatedAccountData(
            client, "synthetic-app-id", null, "User.Read", account, scheme
        )).thenReturn(listOf(saved, record))
        assertEquals(listOf(saved, record), cache().saveAndLoadAggregatedAccountData(
            account, saved.idToken, saved.accessToken, saved.refreshToken, null, scheme, false))
    }

    @Test
    fun unauthorizedAccountRecordFamilySaveReturnsOnlyJustSavedRecord() {
        register(familyId = "1")
        val saved = tokenRecord("1")
        whenever(family.save(account, saved.idToken, saved.accessToken, saved.refreshToken)).thenReturn(saved)
        assertEquals(listOf(saved), cache(authorized = false).saveAndLoadAggregatedAccountData(
            account, saved.idToken, saved.accessToken, saved.refreshToken, "1",
            BearerAuthenticationSchemeInternal(), false))
        verify(family, never()).loadWithAggregatedAccountData(
            any(), any(), anyOrNull(), anyOrNull(), any(), any())
    }

    private fun tokenRecord(familyId: String?): ICacheRecord = CacheRecord.builder().account(account)
        .accessToken(AccessTokenRecord().apply {
            clientId = client
            this.environment = this@BrokerOAuth2TokenCacheAccountRoutingTest.environment
            target = "User.Read"
            applicationIdentifier = "synthetic-app-id"
        }).idToken(IdTokenRecord())
        .refreshToken(RefreshTokenRecord().apply {
            clientId = client
            this.environment = this@BrokerOAuth2TokenCacheAccountRoutingTest.environment
            this.familyId = familyId
            secret = "synthetic-refresh-token"
        }).build()

    private fun assertMetadata(familyId: String?) {
        val captured = argumentCaptor<BrokerApplicationMetadata>()
        verify(metadataCache).insert(captured.capture())
        assertEquals(client, captured.firstValue.clientId)
        assertEquals(environment, captured.firstValue.environment)
        assertEquals(uid, captured.firstValue.uid)
        assertEquals(familyId, captured.firstValue.foci)
    }

    private fun cache(authorized: Boolean = true): AccountRoutingCache = AccountRoutingCache(
        components, uid, metadataCache,
        BrokerOAuth2TokenCache.ProcessUidCacheFactory { _, processUid -> partitions[processUid] },
        family, authorized
    )

    private fun register(
        uid: Int = this.uid,
        env: String = environment,
        clientId: String = client,
        familyId: String? = null
    ) {
        metadata.add(BrokerApplicationMetadata().apply {
            this.uid = uid
            environment = env
            this.clientId = clientId
            foci = familyId
        })
    }
}
