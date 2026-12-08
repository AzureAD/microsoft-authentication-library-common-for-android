// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.crypto

import com.microsoft.identity.common.java.exception.ClientException
import org.junit.Assert.*
import org.junit.Test
import java.security.NoSuchAlgorithmException
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.NoSuchPaddingException
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Verifies usable crypto primitives with default and explicitly selected providers. */
class ProviderFactoryOperationTest {
    @Test
    fun rsaSignaturesVerifyWithReconstructedPublicKeysForBothProviderModes() {
        val defaultGenerator = ProviderFactory.getKeyPairGenerator("RSA", null)
        for (provider in listOf(null, defaultGenerator.provider)) {
            val generator = ProviderFactory.getKeyPairGenerator("RSA", provider)
            generator.initialize(2048)
            val keys = generator.generateKeyPair()
            val defaultFactory = ProviderFactory.getKeyFactory("RSA", null)
            val factory = ProviderFactory.getKeyFactory("RSA",
                if (provider == null) null else defaultFactory.provider)
            val reconstructed = factory.generatePublic(X509EncodedKeySpec(keys.public.encoded))
            val defaultSignature = ProviderFactory.getSignature("SHA256withRSA", null)
            val signature = ProviderFactory.getSignature("SHA256withRSA",
                if (provider == null) null else defaultSignature.provider)
            val data = "synthetic authentication challenge".toByteArray(Charsets.UTF_8)
            signature.initSign(keys.private)
            signature.update(data)
            val signed = signature.sign()
            signature.initVerify(reconstructed)
            signature.update(data)
            assertTrue(signature.verify(signed))
            signature.initVerify(reconstructed)
            signature.update("different challenge".toByteArray(Charsets.UTF_8))
            assertFalse(signature.verify(signed))
        }
    }

    @Test
    fun authenticatedEncryptionRoundTripsForBothProviderModes() {
        val defaultCipher = ProviderFactory.getCipher("AES/GCM/NoPadding", null)
        for (provider in listOf(null, defaultCipher.provider)) {
            val cipher = ProviderFactory.getCipher("AES/GCM/NoPadding", provider)
            val key = SecretKeySpec(ByteArray(16) { (it + 1).toByte() }, "AES")
            val parameters = GCMParameterSpec(128, ByteArray(12) { it.toByte() })
            val data = byteArrayOf(0, -1, 42, 127)
            cipher.init(Cipher.ENCRYPT_MODE, key, parameters)
            val encrypted = cipher.doFinal(data)
            cipher.init(Cipher.DECRYPT_MODE, key, parameters)
            assertArrayEquals(data, cipher.doFinal(encrypted))
        }
    }

    @Test
    fun macAndDigestAreStableAcrossProviderSelection() {
        val data = "synthetic payload".toByteArray(Charsets.UTF_8)
        val mac = ProviderFactory.getMac("HmacSHA256", null)
        val pinnedMac = ProviderFactory.getMac("HmacSHA256", mac.provider)
        val key = SecretKeySpec(ByteArray(32) { 13 }, "HmacSHA256")
        mac.init(key)
        pinnedMac.init(key)
        assertArrayEquals(mac.doFinal(data), pinnedMac.doFinal(data))
        val digest = ProviderFactory.getMessageDigest("SHA-256", null)
        val pinnedDigest = ProviderFactory.getMessageDigest("SHA-256", digest.provider)
        assertArrayEquals(digest.digest(data), pinnedDigest.digest(data))
    }

    @Test
    fun unknownAlgorithmsRetainTheirCausesAcrossAllPrimitiveTypes() {
        val operations: List<() -> Any> = listOf(
            { ProviderFactory.getSignature("synthetic-absent", null) },
            { ProviderFactory.getCipher("synthetic-absent", null) },
            { ProviderFactory.getMac("synthetic-absent", null) },
            { ProviderFactory.getKeyPairGenerator("synthetic-absent", null) },
            { ProviderFactory.getKeyFactory("synthetic-absent", null) },
            { ProviderFactory.getMessageDigest("synthetic-absent", null) }
        )
        for (operation in operations) {
            val failure = assertThrows(ClientException::class.java) { operation() }
            assertEquals(ClientException.NO_SUCH_ALGORITHM, failure.errorCode)
            assertTrue(failure.cause is NoSuchAlgorithmException)
        }
    }

    @Test
    fun unsupportedPaddingIsDistinctFromAnUnknownAlgorithm() {
        val provider = ProviderFactory.getCipher("AES/GCM/NoPadding", null).provider
        val failure = assertThrows(ClientException::class.java) {
            ProviderFactory.getCipher("AES/ECB/SyntheticPadding", provider)
        }
        assertEquals(ClientException.NO_SUCH_PADDING, failure.errorCode)
        assertTrue(failure.cause is NoSuchPaddingException)
    }
}
