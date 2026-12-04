// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.crypto

import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.opentelemetry.CryptoFactoryName
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.*
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.spec.SecretKeySpec

/** Covers cipher wrappers with real CBC/GCM data and provider-boundary failures. */
class BasicCipherOperationTest {
    private val factory = mock<ICryptoFactory>()
    private val encryptor = BasicEncryptor(factory)
    private val decryptor = BasicDecryptor(factory)
    private val key = SecretKeySpec(ByteArray(16) { (it + 1).toByte() }, "AES")
    private val iv = ByteArray(16) { (it + 3).toByte() }
    private val data = "synthetic authentication cache payload".toByteArray(Charsets.UTF_8)

    @Before
    fun setUp() {
        whenever(factory.getCipher(any())).thenAnswer { Cipher.getInstance(it.getArgument<String>(0)) }
        whenever(factory.telemetryClassName).thenReturn(CryptoFactoryName.values().first())
    }

    @Test
    fun cbcRoundTripsEmptyTextAndBinaryPayloadsWithoutChangingInputs() {
        for (plaintext in listOf(byteArrayOf(), data, ByteArray(256) { it.toByte() })) {
            val original = plaintext.copyOf()
            val originalIv = iv.copyOf()
            val encrypted = encryptor.encryptWithIv(key, "AES/CBC/PKCS5Padding", iv, plaintext)
            assertFalse(plaintext.contentEquals(encrypted))
            assertArrayEquals(plaintext, decryptor.decryptWithIv(key, "AES/CBC/PKCS5Padding", iv, encrypted))
            assertArrayEquals(original, plaintext)
            assertArrayEquals(originalIv, iv)
        }
    }

    @Test
    fun algorithmsWithoutIvAcceptBothNullAndEmptyIv() {
        val block = ByteArray(16) { it.toByte() }
        for (noIv in listOf(null, byteArrayOf())) {
            val encrypted = encryptor.encryptWithIv(key, "AES/ECB/NoPadding", noIv, block)
            assertArrayEquals(block, decryptor.decryptWithIv(key, "AES/ECB/NoPadding", noIv, encrypted))
        }
    }

    @Test
    fun gcmRoundTripsWithOptionalAdditionalAuthenticatedDataAndTagLengthsInBytes() {
        val nonce = iv.copyOf(12)
        for (aad in listOf(null, byteArrayOf(), "synthetic-associated-data".toByteArray())) {
            for (tagLength in listOf(12, 16)) {
                val encrypted = encryptor.encryptWithGcm(key, "AES/GCM/NoPadding", nonce, data, tagLength, aad)
                assertEquals(data.size + tagLength, encrypted.size)
                assertArrayEquals(data,
                    decryptor.decryptWithGcm(key, "AES/GCM/NoPadding", nonce, encrypted, tagLength, aad))
            }
        }
    }

    @Test
    fun gcmRejectsChangedAssociatedDataAndTamperedAuthenticationTag() {
        val nonce = iv.copyOf(12)
        val aad = "synthetic-associated-data".toByteArray()
        val encrypted = encryptor.encryptWithGcm(key, "AES/GCM/NoPadding", nonce, data, 16, aad)
        assertCode(ClientException.BAD_PADDING) {
            decryptor.decryptWithGcm(key, "AES/GCM/NoPadding", nonce, encrypted, 16, "different".toByteArray())
        }
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
        assertCode(ClientException.BAD_PADDING) {
            decryptor.decryptWithGcm(key, "AES/GCM/NoPadding", nonce, encrypted, 16, aad)
        }
    }

    @Test
    fun cbcRejectsTruncatedBlocksAndDeterministicallyCorruptedPadding() {
        val encrypted = encryptor.encryptWithIv(key, "AES/CBC/PKCS5Padding", iv, ByteArray(16))
        assertCode(ClientException.INVALID_BLOCK_SIZE) {
            decryptor.decryptWithIv(key, "AES/CBC/PKCS5Padding", iv, encrypted.copyOf(encrypted.size - 1))
        }
        encrypted[15] = (encrypted[15].toInt() xor 1).toByte()
        assertCode(ClientException.BAD_PADDING) {
            decryptor.decryptWithIv(key, "AES/CBC/PKCS5Padding", iv, encrypted)
        }
    }

    @Test
    fun invalidAesKeyIsClassifiedConsistentlyAcrossAllOperations() {
        val invalidKey = SecretKeySpec(byteArrayOf(1), "AES")
        assertCode(ClientException.INVALID_KEY) {
            encryptor.encryptWithIv(invalidKey, "AES/CBC/PKCS5Padding", iv, data)
        }
        assertCode(ClientException.INVALID_KEY) {
            decryptor.decryptWithIv(invalidKey, "AES/CBC/PKCS5Padding", iv, data)
        }
        assertCode(ClientException.INVALID_KEY) {
            encryptor.encryptWithGcm(invalidKey, "AES/GCM/NoPadding", iv, data, 16, null)
        }
        assertCode(ClientException.INVALID_KEY) {
            decryptor.decryptWithGcm(invalidKey, "AES/GCM/NoPadding", iv, data, 16, null)
        }
    }

    @Test
    fun invalidIvAndGcmTagLengthPreserveParameterErrorClassification() {
        assertCode(ClientException.INVALID_ALG_PARAMETER) {
            encryptor.encryptWithIv(key, "AES/CBC/PKCS5Padding", byteArrayOf(1), data)
        }
        assertCode(ClientException.INVALID_ALG_PARAMETER) {
            decryptor.decryptWithIv(key, "AES/CBC/PKCS5Padding", byteArrayOf(1), data)
        }
        assertCode(ClientException.INVALID_ALG_PARAMETER) {
            encryptor.encryptWithGcm(key, "AES/GCM/NoPadding", iv, data, 7, null)
        }
        assertCode(ClientException.INVALID_ALG_PARAMETER) {
            decryptor.decryptWithGcm(key, "AES/GCM/NoPadding", iv, data, 7, null)
        }
    }

    @Test
    fun factoryFailureIsNotReplacedByCipherOrTelemetryErrors() {
        val failure = ClientException("synthetic_factory_failure", "synthetic provider")
        doThrow(failure).whenever(factory).getCipher("synthetic")
        val operations = listOf<() -> Unit>(
            { encryptor.encryptWithIv(key, "synthetic", iv, data) },
            { decryptor.decryptWithIv(key, "synthetic", iv, data) },
            { encryptor.encryptWithGcm(key, "synthetic", iv, data, 16, null) },
            { decryptor.decryptWithGcm(key, "synthetic", iv, data, 16, null) }
        )
        for (operation in operations) {
            assertSame(failure, assertThrows(ClientException::class.java) { operation() })
        }
    }

    @Test
    fun providerFinalizationFailuresRetainOriginalCausesInBothModes() {
        val cipher = mock<Cipher>()
        doReturn(cipher).whenever(factory).getCipher("synthetic")
        for ((failure, code) in listOf(
            BadPaddingException("synthetic padding") to ClientException.BAD_PADDING,
            IllegalBlockSizeException("synthetic block") to ClientException.INVALID_BLOCK_SIZE
        )) {
            doThrow(failure).whenever(cipher).doFinal(data)
            val operations = listOf<() -> Unit>(
                { encryptor.encryptWithIv(key, "synthetic", iv, data) },
                { decryptor.decryptWithIv(key, "synthetic", iv, data) },
                { encryptor.encryptWithGcm(key, "synthetic", iv, data, 16, null) },
                { decryptor.decryptWithGcm(key, "synthetic", iv, data, 16, null) }
            )
            for (operation in operations) {
                val error = assertThrows(ClientException::class.java) { operation() }
                assertEquals(code, error.errorCode)
                assertSame(failure, error.cause)
            }
        }
    }

    private fun assertCode(code: String, operation: () -> Unit) {
        val error = assertThrows(ClientException::class.java) { operation() }
        assertEquals(code, error.errorCode)
        assertNotNull(error.cause)
    }
}
