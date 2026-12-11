// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.adal.cache

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

/** Protects the persisted ADAL RT/MRRT/FRT key format and lookup normalization. */
class CacheKeyCompatibilityContractTest {
    @Test
    fun regularRefreshTokenKeyNormalizesIdentifiersButPreservesResourceCase() {
        assertEquals("https://login.example.test/tenant\$Resource.API\$client-id\$n\$user@example.test",
            CacheKey.createCacheKeyForRTEntry("HTTPS://LOGIN.EXAMPLE.TEST/TENANT/",
                "Resource.API", "CLIENT-ID", "USER@EXAMPLE.TEST"))
    }

    @Test
    fun multiResourceAndFamilyKeysHaveDistinctPersistentFormats() {
        assertEquals("https://login.example.test/tenant\$null\$client-id\$y\$user",
            CacheKey.createCacheKeyForMRRT("https://login.example.test/tenant", "CLIENT-ID", "USER"))
        assertEquals("https://login.example.test/tenant\$null\$null\$y\$user\$foci-family",
            CacheKey.createCacheKeyForFRT("https://login.example.test/tenant", "FAMILY", "USER"))
        assertNotEquals(
            CacheKey.createCacheKeyForRTEntry("https://login.example.test", "resource", "client", "user"),
            CacheKey.createCacheKeyForMRRT("https://login.example.test", "client", "user"))
    }

    @Test
    fun normalizationIsStableUnderTurkishDefaultLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("https://identity.test\$Resource.I\$client-i\$n\$identity",
                CacheKey.createCacheKeyForRTEntry("HTTPS://IDENTITY.TEST/", "Resource.I", "CLIENT-I", "IDENTITY"))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun missingAndEmptyOptionalUsersProduceSameLookupKey() {
        assertEquals(
            CacheKey.createCacheKeyForMRRT("https://login.example.test", "client", null),
            CacheKey.createCacheKeyForMRRT("https://login.example.test/", "client", ""))
    }

    @Test
    fun incompleteKeysAreRejectedBeforeTheyCanEnterPersistentStorage() {
        val missingAuthority = assertThrows(IllegalArgumentException::class.java) {
            CacheKey.createCacheKey(null, "resource", "client", false, null, null)
        }
        assertEquals("authority", missingAuthority.message)
        val missingClient = assertThrows(IllegalArgumentException::class.java) {
            CacheKey.createCacheKey("https://login.example.test", "resource", null, false, null, null)
        }
        assertTrue(requireNotNull(missingClient.message).contains("clientId"))
        val missingResource = assertThrows(IllegalArgumentException::class.java) {
            CacheKey.createCacheKey("https://login.example.test", null, "client", false, null, null)
        }
        assertEquals("resource", missingResource.message)
    }
}
