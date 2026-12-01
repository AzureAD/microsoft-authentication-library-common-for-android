// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.adal.internal.cache

import com.microsoft.identity.common.java.adal.ADALUserInfo
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.*
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.*
import java.util.Date

/** Validates legacy cache conversion without dropping refresh-token or account context. */
class ADALTokenCacheItemConversionTest {
    @Test
    fun mrrtConversionRemovesResourceAndAccessTokenWithoutMutatingOriginal() {
        val original = item()
        val converted = ADALTokenCacheItem.getAsMRRTTokenCacheItem(original)
        assertNotSame(original, converted)
        assertNull(converted.resource)
        assertNull(converted.accessToken)
        assertEquals("synthetic-resource", original.resource)
        assertEquals("synthetic-access-token", original.accessToken)
        assertEquals(original.clientId, converted.clientId)
        assertSharedContext(original, converted)
    }

    @Test
    fun familyConversionRemovesAppSpecificFieldsAndRetainsFamilyRefreshTokenContext() {
        val original = item()
        val converted = ADALTokenCacheItem.getAsFRTTokenCacheItem(original)
        assertNull(converted.resource)
        assertNull(converted.accessToken)
        assertNull(converted.clientId)
        assertEquals("synthetic-client", original.clientId)
        assertSharedContext(original, converted)
    }

    @Test
    fun copiedTokenDatesAreIndependentFromOriginalAndCallerMutations() {
        val original = item()
        val copy = ADALTokenCacheItem(original)
        val expires = copy.expiresOn
        expires.time = 0
        val extended = copy.extendedExpiresOn
        extended.time = 0
        assertEquals(Date(10000), original.expiresOn)
        assertEquals(Date(10000), copy.expiresOn)
        assertEquals(Date(20000), original.extendedExpiresOn)
        assertEquals(Date(20000), copy.extendedExpiresOn)
        val replacement = Date(30000)
        copy.expiresOn = replacement
        replacement.time = 0
        assertEquals(Date(30000), copy.expiresOn)
        assertEquals(Date(10000), original.expiresOn)
    }

    @Test
    fun responseConversionPreservesIssuerAccountAndExtendedExpiration() {
        val strategy = mock<AzureActiveDirectoryOAuth2Strategy>()
        val request = mock<AzureActiveDirectoryAuthorizationRequest>()
        val response = AzureActiveDirectoryTokenResponse().apply {
            idToken = "synthetic-id-token"
            speRing = "synthetic-ring"
        }
        val account = mock<AzureActiveDirectoryAccount>()
        val access = mock<AzureActiveDirectoryAccessToken>()
        val refresh = mock<AzureActiveDirectoryRefreshToken>()
        whenever(strategy.getIssuerCacheIdentifier(request)).thenReturn("https://login.example.test/tenant")
        whenever(strategy.createAccount(response)).thenReturn(account)
        whenever(strategy.getAccessTokenFromResponse(response)).thenReturn(access)
        whenever(strategy.getRefreshTokenFromResponse(response)).thenReturn(refresh)
        whenever(request.scope).thenReturn("synthetic-resource")
        whenever(request.clientId).thenReturn("synthetic-client")
        whenever(account.userId).thenReturn("synthetic-user")
        whenever(account.displayableId).thenReturn("user@example.test")
        whenever(account.realm).thenReturn("synthetic-tenant")
        whenever(access.accessToken).thenReturn("synthetic-at")
        whenever(access.expiresOn).thenReturn(Date(10000))
        whenever(access.extendedExpiresOn).thenReturn(Date(20000))
        whenever(refresh.refreshToken).thenReturn("synthetic-rt")
        whenever(refresh.familyId).thenReturn("1")
        val result = ADALTokenCacheItem(strategy, request, response)
        assertEquals("https://login.example.test/tenant", result.authority)
        assertEquals("synthetic-resource", result.resource)
        assertEquals("synthetic-client", result.clientId)
        assertEquals("synthetic-at", result.accessToken)
        assertEquals("synthetic-rt", result.refreshToken)
        assertEquals("synthetic-id-token", result.rawIdToken)
        assertEquals("synthetic-user", result.userInfo.userId)
        assertEquals("user@example.test", result.userInfo.displayableId)
        assertEquals("synthetic-tenant", result.tenantId)
        assertEquals(Date(10000), result.expiresOn)
        assertEquals(Date(20000), result.extendedExpiresOn)
        assertTrue(result.isMultiResourceRefreshToken)
        assertEquals("1", result.familyClientId)
        assertEquals("synthetic-ring", result.speRing)
        verify(account).environment = "https://login.example.test/tenant"
    }

    @Test
    fun conversionPropagatesAccountParsingFailureInsteadOfCreatingPartialItem() {
        val strategy = mock<AzureActiveDirectoryOAuth2Strategy>()
        val request = mock<AzureActiveDirectoryAuthorizationRequest>()
        val response = AzureActiveDirectoryTokenResponse()
        val failure = IllegalArgumentException("synthetic malformed account")
        whenever(strategy.createAccount(response)).thenThrow(failure)
        assertSame(failure, assertThrows(IllegalArgumentException::class.java) {
            ADALTokenCacheItem(strategy, request, response)
        })
        verify(strategy, never()).getAccessTokenFromResponse(any())
    }

    private fun item() = ADALTokenCacheItem().apply {
        authority = "https://login.example.test/tenant"
        resource = "synthetic-resource"
        clientId = "synthetic-client"
        accessToken = "synthetic-access-token"
        refreshToken = "synthetic-refresh-token"
        rawIdToken = "synthetic-id-token"
        userInfo = ADALUserInfo("synthetic-user", "Synthetic", "User", "example.test", "user@example.test")
        expiresOn = Date(10000)
        extendedExpiresOn = Date(20000)
        isMultiResourceRefreshToken = true
        tenantId = "synthetic-tenant"
        familyClientId = "1"
        speRing = "synthetic-ring"
    }

    private fun assertSharedContext(original: ADALTokenCacheItem, converted: ADALTokenCacheItem) {
        assertEquals(original.authority, converted.authority)
        assertEquals(original.refreshToken, converted.refreshToken)
        assertEquals(original.rawIdToken, converted.rawIdToken)
        assertSame(original.userInfo, converted.userInfo)
        assertEquals(original.expiresOn, converted.expiresOn)
        assertEquals(original.extendedExpiresOn, converted.extendedExpiresOn)
        assertEquals(original.isMultiResourceRefreshToken, converted.isMultiResourceRefreshToken)
        assertEquals(original.tenantId, converted.tenantId)
        assertEquals(original.familyClientId, converted.familyClientId)
        assertEquals(original.speRing, converted.speRing)
    }
}
