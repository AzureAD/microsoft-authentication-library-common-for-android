// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.crypto

import com.microsoft.identity.common.java.crypto.key.ISecretKeyProvider
import com.microsoft.identity.common.java.crypto.key.KeyUtil
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ErrorStrings
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.*
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import java.util.Base64

/** Verifies storage encryption error taxonomy and authenticated decryption failures. */
class StorageEncryptionFailureContractTest {
    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    private val plaintext = "synthetic storage value".toByteArray()

    @Test
    fun missingCipherAlgorithmIsMappedAndPreservesItsCause() {
        val manager = manager(provider(transformation = "SyntheticMissingCipher"))

        val error = assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }

        assertEquals(ClientException.NO_SUCH_ALGORITHM, error.errorCode)
        assertTrue(error.cause is java.security.NoSuchAlgorithmException)
    }

    @Test
    fun invalidAesKeyLengthIsMappedDuringEncryption() {
        val manager = manager(provider(secret = SecretKeySpec(ByteArray(5), "AES")))

        val error = assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }

        assertEquals(ClientException.INVALID_KEY, error.errorCode)
        assertTrue(error.cause is java.security.InvalidKeyException)
    }

    @Test
    fun invalidInitializationVectorIsMappedDuringEncryption() {
        val manager = manager(provider(), iv = ByteArray(3))

        val error = assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }

        assertEquals(ClientException.INVALID_ALG_PARAMETER, error.errorCode)
        assertTrue(error.cause is java.security.InvalidAlgorithmParameterException)
    }

    @Test
    fun unalignedPlaintextWithNoPaddingIsMappedToInvalidBlockSize() {
        val manager = manager(provider(transformation = "AES/CBC/NoPadding"))

        val error = assertThrows(ClientException::class.java) { manager.encrypt(byteArrayOf(1)) }

        assertEquals(ClientException.INVALID_BLOCK_SIZE, error.errorCode)
    }

    @Test
    fun domainKeyLoadingFailureIsPreservedByEncryption() {
        val failure = ClientException("synthetic_key_failure", "unavailable")
        val provider = provider()
        whenever(provider.key).thenThrow(failure)

        val actual = assertThrows(ClientException::class.java) { manager(provider).encrypt(plaintext) }

        assertSame(failure, actual)
    }

    @Test
    fun unexpectedKeyProviderFailureIsWrappedWithOriginalCause() {
        val failure = IllegalStateException("synthetic provider failure")
        val provider = provider()
        whenever(provider.key).thenThrow(failure)

        val actual = assertThrows(ClientException::class.java) { manager(provider).encrypt(plaintext) }

        assertEquals(ClientException.UNKNOWN_CRYPTO_ERROR, actual.errorCode)
        assertSame(failure, actual.cause)
    }

    @Test
    fun unsupportedCipherDuringDecryptionRetainsItsDomainError() {
        val encrypted = manager(provider()).encrypt(plaintext)
        val manager = manager(provider(transformation = "SyntheticMissingCipher"))

        val error = assertThrows(ClientException::class.java) { manager.decrypt(encrypted) }

        assertEquals(ClientException.NO_SUCH_ALGORITHM, error.errorCode)
    }

    @Test
    fun authenticatedButUnalignedCiphertextIsMappedToInvalidBlockSize() {
        val manager = manager(provider())
        val blob = Base64.getDecoder().decode(manager.encrypt(plaintext).toString(Charsets.UTF_8).substring(3))
        val truncated = blob.copyOfRange(0, 4) + blob.copyOfRange(5, blob.size)

        val error = assertThrows(ClientException::class.java) { manager.decrypt(authenticate(truncated)) }

        assertEquals(ClientException.INVALID_BLOCK_SIZE, error.errorCode)
    }

    @Test
    fun authenticatedCiphertextWithInvalidPaddingIsMappedToBadPadding() {
        val manager = manager(provider())
        val blob = Base64.getDecoder().decode(manager.encrypt(ByteArray(16)).toString(Charsets.UTF_8).substring(3))
        // Alter the previous CBC block so the final padding byte becomes 17 instead of 16.
        blob[4 + 15] = (blob[4 + 15].toInt() xor 1).toByte()

        val error = assertThrows(ClientException::class.java) { manager.decrypt(authenticate(blob)) }

        assertEquals(ClientException.BAD_PADDING, error.errorCode)
    }

    @Test
    fun decryptionRejectsTamperedAuthenticationTagBeforeReturningPlaintext() {
        val manager = manager(provider())
        val blob = Base64.getDecoder().decode(manager.encrypt(plaintext).toString(Charsets.UTF_8).substring(3))
        blob[blob.lastIndex] = (blob.last().toInt() xor 1).toByte()
        val tampered = ("cE1" + Base64.getEncoder().encodeToString(blob)).toByteArray()

        val error = assertThrows(ClientException::class.java) { manager.decrypt(tampered) }

        assertEquals(ClientException.HMAC_MISMATCH, error.errorCode)
    }

    @Test
    fun allFailedDecryptionCandidatesAreIncludedInTheAggregateFailure() {
        val encrypted = manager(provider()).encrypt(plaintext)
        val first = provider()
        val second = provider()
        val firstFailure = ClientException("first_key_unavailable", "synthetic")
        val secondFailure = ClientException("second_key_unavailable", "synthetic")
        whenever(first.key).thenThrow(firstFailure)
        whenever(second.key).thenThrow(secondFailure)

        val error = assertThrows(ClientException::class.java) {
            manager(first, listOf(first, second)).decrypt(encrypted)
        }

        assertEquals(ErrorStrings.DECRYPTION_FAILED, error.errorCode)
        assertEquals(listOf(firstFailure, secondFailure), error.suppressedException)
    }

    @Test
    fun successfulFirstCandidateDoesNotLoadLaterKeys() {
        val first = provider()
        val second = mock<ISecretKeyProvider>()
        val manager = manager(first, listOf(first, second))
        val encrypted = manager.encrypt(plaintext)

        assertArrayEquals(plaintext, manager.decrypt(encrypted))
        verifyNoInteractions(second)
    }

    private fun provider(
        secret: SecretKey = key,
        transformation: String = "AES/CBC/PKCS5Padding"
    ): ISecretKeyProvider = mock<ISecretKeyProvider>().also {
        whenever(it.key).thenReturn(secret)
        whenever(it.keyTypeIdentifier).thenReturn("TEST")
        whenever(it.alias).thenReturn("synthetic-key")
        whenever(it.cipherTransformation).thenReturn(transformation)
    }

    private fun manager(
        encryption: ISecretKeyProvider,
        decryption: List<ISecretKeyProvider> = listOf(encryption),
        iv: ByteArray = ByteArray(16)
    ): StorageEncryptionManager = object : StorageEncryptionManager(IVGenerator { iv.copyOf() }) {
        override fun getKeyProviderForEncryption() = encryption
        override fun getKeyProviderForDecryption(cipherText: ByteArray) = decryption
    }

    private fun authenticate(blob: ByteArray): ByteArray {
        val mac = Mac.getInstance(KeyUtil.HMAC_ALGORITHM)
        mac.init(KeyUtil.getHMacKey(key))
        mac.update(blob, 0, blob.size - 32)
        mac.doFinal().copyInto(blob, blob.size - 32)
        return ("cE1" + Base64.getEncoder().encodeToString(blob)).toByteArray()
    }
}
