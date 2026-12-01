// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.adal.internal.tokensharing

import com.microsoft.identity.common.adal.tokensharing.SSOStateSerializer
import com.microsoft.identity.common.java.cache.CacheRecord
import com.microsoft.identity.common.java.cache.MsalOAuth2TokenCache
import com.microsoft.identity.common.java.dto.AccountRecord
import com.microsoft.identity.common.java.dto.IdTokenRecord
import com.microsoft.identity.common.java.dto.RefreshTokenRecord
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ServiceException
import com.microsoft.identity.common.java.providers.microsoft.MicrosoftAccount
import com.microsoft.identity.common.java.providers.microsoft.MicrosoftRefreshToken
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationRequest
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsOAuth2Strategy
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsTokenResponse
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
import com.nimbusds.jwt.JWTParser
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TokenShareUtilityExportTest {
    private val cache = mock<MsalOAuth2TokenCache<
        MicrosoftStsOAuth2Strategy, MicrosoftStsAuthorizationRequest, MicrosoftStsTokenResponse,
        MicrosoftAccount, MicrosoftRefreshToken>>()
    private val utility = TokenShareUtility("client", "msauth://test/redirect", cache)
    private val account = AccountRecord().apply {
        localAccountId = "local-id"
        homeAccountId = "home-oid.tenant-id"
        username = "user@example.test"
    }
    private val refresh = RefreshTokenRecord().apply {
        clientId = "client"
        familyId = "1"
        environment = "login.microsoftonline.com"
        secret = "synthetic-frt"
    }
    private val id = IdTokenRecord().apply {
        homeAccountId = "home-oid.tenant-id"
        authority = "https://login.microsoftonline.com/guest-tenant"
        secret = jwt()
    }

    @Before
    fun setUp() {
        whenever(cache.getAccountByLocalAccountId(null, "client", "identifier")).thenReturn(account)
        configureRecord()
    }

    @Test
    fun msaExportReturnsRawRefreshSecretAndOriginalRecordMetadata() {
        val result = utility.getMsaFamilyRefreshTokenWithMetadata("identifier")
        assertEquals("synthetic-frt", result.refreshToken)
        assertEquals(ITokenShareResultInternal.TokenShareExportFormatInternal.RAW, result.format)
        assertSame(account, result.cacheRecord.account)
        assertEquals("synthetic-frt", utility.getMsaFamilyRefreshToken("identifier"))
        verify(cache, never()).getAccountsByUsername(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun usernameFallbackUsesFirstMatchingTenantProfile() {
        whenever(cache.getAccountByLocalAccountId(null, "client", "identifier")).thenReturn(null)
        whenever(cache.getAccountsByUsername(null, "client", "identifier"))
            .thenReturn(listOf(account, AccountRecord().apply { localAccountId = "different-profile" }))
        assertEquals("synthetic-frt", utility.getMsaFamilyRefreshToken("identifier"))
        verify(cache).load(eq("client"), isNull(), isNull(), isNull(), eq(account), any())
    }

    @Test
    fun unrecognizedIdentifierFailsWithoutLoadingCredentials() {
        whenever(cache.getAccountByLocalAccountId(null, "client", "identifier")).thenReturn(null)
        whenever(cache.getAccountsByUsername(null, "client", "identifier")).thenReturn(emptyList())
        val error = assertThrows(ClientException::class.java) {
            utility.getMsaFamilyRefreshToken("identifier")
        }
        assertEquals(ClientException.TOKEN_CACHE_ITEM_NOT_FOUND, error.errorCode)
        verify(cache, never()).load(any(), anyOrNull(), anyOrNull(), anyOrNull(), any(), any())
    }

    @Test
    fun incompleteTokenRecordCannotBeExportedInEitherFormat() {
        val incomplete = listOf(
            CacheRecord.builder().account(account).idToken(id).build(),
            CacheRecord.builder().account(account).refreshToken(refresh).build()
        )
        for (record in incomplete) {
            whenever(cache.load(eq("client"), isNull(), isNull(), isNull(), eq(account), any()))
                .thenReturn(record)
            for (export in listOf<() -> Any>(
                { utility.getMsaFamilyRefreshToken("identifier") },
                { utility.getOrgIdFamilyRefreshToken("identifier") }
            )) {
                assertEquals(
                    ClientException.TOKEN_CACHE_ITEM_NOT_FOUND,
                    assertThrows(ClientException::class.java) { export() }.errorCode
                )
            }
        }
    }

    @Test
    fun organizationExportRemapsV2ClaimsToLegacyV1WithoutChangingInputToken() {
        val originalIdToken = id.secret
        val result = utility.getOrgIdFamilyRefreshTokenWithMetadata("identifier")
        assertEquals(
            ITokenShareResultInternal.TokenShareExportFormatInternal.SSO_STATE_SERIALIZER_BLOB,
            result.format
        )
        val exported = SSOStateSerializer.deserialize(result.refreshToken)
        val claims = JWTParser.parse(exported.rawIdToken).jwtClaimsSet
        assertEquals("1", claims.getStringClaim("ver"))
        assertEquals("user@example.test", claims.getStringClaim("upn"))
        assertNull(claims.getClaim("preferred_username"))
        assertEquals("home-oid", claims.getStringClaim("oid"))
        assertEquals("custom-value", claims.getStringClaim("custom"))
        assertEquals("synthetic-frt", exported.refreshToken)
        assertEquals("1", exported.familyClientId)
        assertEquals("https://login.windows.net/common", exported.authority)
        assertEquals(originalIdToken, id.secret)
        assertSame(account, result.cacheRecord.account)
    }

    @Test
    fun homeTenantExportUsesCloudSpecificCommonEndpointForEverySupportedAlias() {
        val aliases = mapOf(
            "login.microsoftonline.com" to "https://login.windows.net/common",
            "login.windows.net" to "https://login.windows.net/common",
            "login.microsoft.com" to "https://login.windows.net/common",
            "sts.windows.net" to "https://login.windows.net/common",
            "login.chinacloudapi.cn" to "https://login.partner.microsoftonline.cn/common",
            "login.partner.microsoftonline.cn" to "https://login.partner.microsoftonline.cn/common",
            "login.usgovcloudapi.net" to "https://login.microsoftonline.us/common",
            "login.microsoftonline.us" to "https://login.microsoftonline.us/common",
            "login.microsoftonline.de" to "https://login.microsoftonline.de/common"
        )
        for ((environment, endpoint) in aliases) {
            refresh.environment = environment
            val exported = SSOStateSerializer.deserialize(utility.getOrgIdFamilyRefreshToken("identifier"))
            assertEquals(environment, endpoint, exported.authority)
        }
    }

    @Test
    fun guestTenantExportPreservesTenantAuthorityInsteadOfSwitchingToCommon() {
        id.homeAccountId = "different-user.home-tenant"
        val exported = SSOStateSerializer.deserialize(utility.getOrgIdFamilyRefreshToken("identifier"))
        assertEquals(id.authority, exported.authority)
    }

    @Test
    fun missingOidDoesNotClassifyTokenAsHomeTenant() {
        id.secret = jwt(oid = null)
        val exported = SSOStateSerializer.deserialize(utility.getOrgIdFamilyRefreshToken("identifier"))
        assertEquals(id.authority, exported.authority)
    }

    @Test
    fun unrecognizedHomeCloudFailsRatherThanExportingWrongAuthority() {
        refresh.environment = "unknown.example.test"
        assertThrows(ClientException::class.java) { utility.getOrgIdFamilyRefreshToken("identifier") }
    }

    @Test
    fun malformedIdTokenFailsRatherThanExportingInvalidLegacyIdentity() {
        id.secret = "not-a-jwt"
        assertThrows(ServiceException::class.java) { utility.getOrgIdFamilyRefreshToken("identifier") }
    }

    @Test
    fun serializerRejectsUnsupportedVersionAndMissingTokenList() {
        val unsupported = assertThrows(ClientException::class.java) {
            SSOStateSerializer.deserialize("""{"version":2,"tokenCacheItems":[]}""")
        }
        assertEquals(ClientException.TOKEN_SHARING_DESERIALIZATION_ERROR, unsupported.errorCode)
        val empty = assertThrows(ClientException::class.java) {
            SSOStateSerializer.deserialize("""{"version":1,"tokenCacheItems":[]}""")
        }
        assertEquals(ClientException.TOKEN_CACHE_ITEM_NOT_FOUND, empty.errorCode)
    }

    @Test
    fun serializerRejectsMalformedJsonAndIncompleteTokenItems() {
        for (blob in listOf(
            "not-json",
            """{"tokenCacheItems":[]}""",
            """{"version":1,"tokenCacheItems":[{}]}"""
        )) {
            assertEquals(
                ClientException.TOKEN_SHARING_DESERIALIZATION_ERROR,
                assertThrows(ClientException::class.java) { SSOStateSerializer.deserialize(blob) }.errorCode
            )
        }
    }

    private fun configureRecord() {
        val record = CacheRecord.builder().account(account).idToken(id).refreshToken(refresh).build()
        whenever(cache.load(eq("client"), isNull(), isNull(), isNull(), eq(account), any())).thenReturn(record)
    }

    private fun jwt(oid: String? = "home-oid"): String = PlainJWT(JWTClaimsSet.Builder()
        .claim("ver", "2.0")
        .claim("oid", oid)
        .claim("tid", "tenant-id")
        .claim("preferred_username", "user@example.test")
        .claim("custom", "custom-value")
        .build()).serialize()
}
