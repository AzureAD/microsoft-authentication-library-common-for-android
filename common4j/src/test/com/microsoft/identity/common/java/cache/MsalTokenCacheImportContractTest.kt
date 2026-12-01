// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.cache

import com.microsoft.identity.common.java.dto.*
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.providers.microsoft.MicrosoftAccount
import com.microsoft.identity.common.java.providers.microsoft.MicrosoftRefreshToken
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.*
import com.microsoft.identity.common.java.util.ported.InMemoryStorage
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.*

/** Covers account readers, import validation, and refresh-token replacement against real storage. */
class MsalTokenCacheImportContractTest {
    private val backing = SharedPreferencesAccountCredentialCache(
        CacheKeyValueDelegate(), InMemoryStorage<String>()
    )
    private val adapter = mock<IAccountCredentialAdapter<
        MicrosoftStsOAuth2Strategy, MicrosoftStsAuthorizationRequest, MicrosoftStsTokenResponse,
        MicrosoftAccount, MicrosoftRefreshToken>>()
    private val cache = MsalOAuth2TokenCache(mock<IPlatformComponents>(), backing, adapter)
    private val account = account("home.tenant", "tenant", "User@Example.test")
    private val id = idToken()
    private val refresh = refreshToken("synthetic-client")

    @Test
    fun usernameLookupMatchesCaseInsensitivelyAcrossTenantsWithoutIncludingOtherUsers() {
        val guest = account("guest.tenant", "guest", "user@example.test")
        val other = account("other.tenant", "other", "other@example.test")
        listOf(account, guest, other).forEach {
            backing.saveAccount(it)
            backing.saveCredential(idToken(it.homeAccountId, it.realm))
        }

        assertEquals(setOf(account, guest), cache.getAccountsByUsername(
            "login.example.test", "synthetic-client", "USER@example.test"
        ).toSet())
        assertTrue(cache.getAccountsByUsername(null, "synthetic-client", "missing@example.test").isEmpty())
    }

    @Test
    fun homeAccountLookupRespectsEnvironmentAndCallingClient() {
        backing.saveAccount(account)
        backing.saveCredential(id)

        assertEquals(account, cache.getAccountByHomeAccountId(
            "login.example.test", "synthetic-client", account.homeAccountId
        ))
        assertNull(cache.getAccountByHomeAccountId("other.example.test", "synthetic-client", account.homeAccountId))
        assertNull(cache.getAccountByHomeAccountId(null, "other-client", account.homeAccountId))
        assertNull(cache.getAccountByHomeAccountId(null, "synthetic-client", "missing-home"))
    }

    @Test
    fun allClientIdsAreDistinctAcrossCredentialTypes() {
        backing.saveCredential(id)
        backing.saveCredential(refresh)
        backing.saveCredential(refreshToken("other-client"))

        assertEquals(setOf("synthetic-client", "other-client"), cache.allClientIds)
    }

    @Test
    fun familyReplacementRemovesRefreshTokensAcrossClientsButKeepsOtherAccountsAndEnvironments() {
        val otherClient = refreshToken("other-client")
        val otherAccount = refreshToken("synthetic-client", "other.tenant")
        val otherEnvironment = refreshToken("synthetic-client").apply { environment = "other.example.test" }
        listOf(refresh, otherClient, otherAccount, otherEnvironment, id).forEach(backing::saveCredential)

        cache.removeRefreshTokenIfNeeded(account, refreshToken("synthetic-client").apply { familyId = "1" })

        assertEquals(setOf(otherAccount, otherEnvironment, id), backing.credentials.toSet())
    }

    @Test
    fun multiResourceReplacementIsScopedToCurrentClientAndAccount() {
        val otherClient = refreshToken("other-client")
        val otherAccount = refreshToken("synthetic-client", "other.tenant")
        listOf(refresh, otherClient, otherAccount, id).forEach(backing::saveCredential)

        cache.removeRefreshTokenIfNeeded(account, refresh)

        assertEquals(setOf(otherClient, otherAccount, id), backing.credentials.toSet())
    }

    @Test
    fun nonMultiResourceAccountDoesNotEvictOrdinaryRefreshTokens() {
        backing.saveCredential(refresh)
        account.authorityType = "B2C"

        cache.removeRefreshTokenIfNeeded(account, refresh)

        assertEquals(listOf(refresh), backing.credentials)
    }

    @Test
    fun validDirectImportStoresAccountAndV2IdToken() {
        val result = cache.save(account, id)

        assertEquals(account, result.account)
        assertEquals(id, result.idToken)
        assertNull(result.v1IdToken)
        assertEquals(listOf(account), backing.accounts)
        assertEquals(listOf(id), backing.credentials)
    }

    @Test
    fun validV1DirectImportUsesLegacyIdTokenSlot() {
        id.credentialType = CredentialType.V1IdToken.name

        val result = cache.save(account, id)

        assertEquals(id, result.v1IdToken)
        assertNull(result.idToken)
        assertEquals(listOf(id), backing.credentials)
    }

    @Test
    fun fourArtifactImportRejectsMalformedAccountBeforeWritingCredentials() {
        account.username = null

        assertThrows(ClientException::class.java) {
            cache.save(account, id, accessToken(), refresh)
        }

        assertTrue(backing.accounts.isEmpty())
        assertTrue(backing.credentials.isEmpty())
    }

    @Test
    fun fourArtifactImportRejectsEachMalformedCredentialBeforeWritingAccount() {
        val access = accessToken()
        val invalidId = idToken().apply { secret = null }
        val invalidAccess = accessToken().apply { target = null }
        val invalidRefresh = refreshToken("synthetic-client").apply { secret = null }

        listOf<() -> Unit>(
            { cache.save(account, invalidId, access, refresh) },
            { cache.save(account, id, invalidAccess, refresh) },
            { cache.save(account, id, access, invalidRefresh) }
        ).forEach { save ->
            assertThrows(ClientException::class.java, save)
            assertTrue(backing.accounts.isEmpty())
            assertTrue(backing.credentials.isEmpty())
        }
    }

    @Test
    fun ssoImportPersistsConvertedArtifactsAndReplacesOnlyMatchingFamilyTokens() {
        val sourceAccount = mock<MicrosoftAccount>()
        val sourceRefresh = mock<MicrosoftRefreshToken>()
        refresh.familyId = "1"
        val other = refreshToken("other-client")
        val unrelated = refreshToken("other-client", "other.tenant")
        backing.saveCredential(other)
        backing.saveCredential(unrelated)
        whenever(adapter.asAccount(sourceAccount)).thenReturn(account)
        whenever(adapter.asRefreshToken(sourceRefresh)).thenReturn(refresh)
        whenever(adapter.asIdToken(sourceAccount, sourceRefresh)).thenReturn(id)

        cache.setSingleSignOnState(sourceAccount, sourceRefresh)

        assertEquals(listOf(account), backing.accounts)
        assertEquals(setOf(refresh, unrelated, id), backing.credentials.toSet())
    }

    @Test
    fun malformedSsoImportDoesNotReplaceAnyPreviouslyPersistedToken() {
        val sourceAccount = mock<MicrosoftAccount>()
        val sourceRefresh = mock<MicrosoftRefreshToken>()
        val previous = refreshToken("other-client")
        backing.saveCredential(previous)
        id.secret = null
        refresh.secret = null
        whenever(adapter.asAccount(sourceAccount)).thenReturn(account)
        whenever(adapter.asRefreshToken(sourceRefresh)).thenReturn(refresh)
        whenever(adapter.asIdToken(sourceAccount, sourceRefresh)).thenReturn(id)

        val failure = assertThrows(ClientException::class.java) {
            cache.setSingleSignOnState(sourceAccount, sourceRefresh)
        }

        assertTrue(failure.message.orEmpty().contains("(RT)"))
        assertTrue(failure.message.orEmpty().contains("(ID)"))
        assertEquals(listOf(previous), backing.credentials)
        assertTrue(backing.accounts.isEmpty())
    }

    private fun account(home: String, tenant: String, name: String) = AccountRecord().apply {
        homeAccountId = home
        environment = "login.example.test"
        realm = tenant
        localAccountId = "local-$home"
        username = name
        authorityType = MicrosoftAccount.AUTHORITY_TYPE_MS_STS
    }

    private fun idToken(home: String = "home.tenant", tenant: String = "tenant") = IdTokenRecord().apply {
        homeAccountId = home
        environment = "login.example.test"
        realm = tenant
        clientId = "synthetic-client"
        credentialType = CredentialType.IdToken.name
        secret = "synthetic-id-token"
    }

    private fun refreshToken(client: String, home: String = "home.tenant") = RefreshTokenRecord().apply {
        homeAccountId = home
        environment = "login.example.test"
        clientId = client
        credentialType = CredentialType.RefreshToken.name
        secret = "synthetic-refresh-token"
    }

    private fun accessToken() = AccessTokenRecord().apply {
        homeAccountId = "home.tenant"
        environment = "login.example.test"
        clientId = "synthetic-client"
        realm = "tenant"
        credentialType = CredentialType.AccessToken.name
        secret = "synthetic-access-token"
        target = "User.Read"
        cachedAt = "1000"
        expiresOn = "2000"
    }
}
