// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.util

import android.os.Build
import com.microsoft.identity.common.java.exception.ClientException
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.security.*
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.spec.AlgorithmParameterSpec
import java.security.spec.RSAKeyGenParameterSpec
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.NoSuchPaddingException
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec
import java.security.spec.MGF1ParameterSpec

/** Exercises keystore operations while replacing only unavailable Android provider factories. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class AndroidKeyStoreUtilOperationTest {
    private val store = mock<KeyStore>()
    private lateinit var stores: MockedStatic<KeyStore>
    private lateinit var pair: KeyPair
    private val alias = "synthetic-store-operation"

    @Before
    fun setUp() {
        pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        stores = Mockito.mockStatic(KeyStore::class.java)
        stores.`when`<KeyStore> { KeyStore.getInstance("AndroidKeyStore") }.thenReturn(store)
    }

    @After
    fun tearDown() {
        stores.close()
    }

    @Test
    fun absentAliasDoesNotReadPrivateKeyOrCertificate() {
        assertNull(AndroidKeyStoreUtil.readKey(alias))
        verify(store).load(null as KeyStore.LoadStoreParameter?)
        verify(store, never()).getKey(any(), anyOrNull())
        verify(store, never()).getCertificate(any())
    }

    @Test
    fun missingPrivateKeyDoesNotAttemptCertificateRead() {
        whenever(store.containsAlias(alias)).thenReturn(true)
        assertNull(AndroidKeyStoreUtil.readKey(alias))
        verify(store).getKey(alias, null)
        verify(store, never()).getCertificate(any())
    }

    @Test
    fun missingCertificateReturnsNoPairWithoutDeletingPrivateKey() {
        whenever(store.containsAlias(alias)).thenReturn(true)
        whenever(store.getKey(alias, null)).thenReturn(pair.private)
        assertNull(AndroidKeyStoreUtil.readKey(alias))
        verify(store, never()).deleteEntry(any())
    }

    @Test
    fun loadedPairUsesCertificatePublicKeyAndReadsPrivateKeyFirst() {
        val certificate = mock<Certificate>()
        whenever(certificate.publicKey).thenReturn(pair.public)
        whenever(store.containsAlias(alias)).thenReturn(true)
        whenever(store.getKey(alias, null)).thenReturn(pair.private)
        whenever(store.getCertificate(alias)).thenReturn(certificate)
        val result = AndroidKeyStoreUtil.readKey(alias)!!
        assertSame(pair.private, result.private)
        assertSame(pair.public, result.public)
        inOrder(store) {
            verify(store).getKey(alias, null)
            verify(store).getCertificate(alias)
        }
    }

    @Test
    fun aliasProbeReflectsPresenceAndNeverReadsKeyMaterial() {
        whenever(store.containsAlias(alias)).thenReturn(true, false)
        assertTrue(AndroidKeyStoreUtil.canLoadKey(alias))
        assertFalse(AndroidKeyStoreUtil.canLoadKey(alias))
        verify(store, never()).getKey(any(), anyOrNull())
    }

    @Test
    fun aliasProbeTreatsCheckedProviderLoadFailuresAsUnavailable() {
        for (failure in loadFailures().keys) {
            Mockito.reset(store)
            doThrow(failure).whenever(store).load(null as KeyStore.LoadStoreParameter?)
            assertFalse(failure.javaClass.name, AndroidKeyStoreUtil.canLoadKey(alias))
        }
    }

    @Test
    fun unavailableStoreFactoryFailsProbeAndPreservesCauseForReadAndDelete() {
        val failure = KeyStoreException("synthetic unavailable store")
        stores.`when`<KeyStore> { KeyStore.getInstance("AndroidKeyStore") }.thenThrow(failure)
        assertFalse(AndroidKeyStoreUtil.canLoadKey(alias))
        assertFailure(ClientException.ANDROID_KEYSTORE_UNAVAILABLE, failure) {
            AndroidKeyStoreUtil.readKey(alias)
        }
        assertFailure(ClientException.ANDROID_KEYSTORE_UNAVAILABLE, failure) {
            AndroidKeyStoreUtil.deleteKey(alias)
        }
        verifyNoInteractions(store)
    }

    @Test
    fun readPreservesProviderLoadFailureCauseAndDomainError() {
        for ((failure, errorCode) in loadFailures()) {
            Mockito.reset(store)
            doThrow(failure).whenever(store).load(null as KeyStore.LoadStoreParameter?)
            assertFailure(errorCode, failure) { AndroidKeyStoreUtil.readKey(alias) }
        }
    }

    @Test
    fun readClassifiesUnrecoverablePrivateKeyWithoutReadingCertificate() {
        val failure = UnrecoverableKeyException("synthetic missing private key")
        whenever(store.containsAlias(alias)).thenReturn(true)
        whenever(store.getKey(alias, null)).thenThrow(failure)
        assertFailure(ClientException.INVALID_KEY_MISSING, failure) { AndroidKeyStoreUtil.readKey(alias) }
        verify(store, never()).getCertificate(any())
    }

    @Test
    fun readClassifiesRuntimeProviderResetAndUnexpectedFailure() {
        val failures = listOf(
            IllegalStateException("synthetic reset") to ClientException.ANDROID_KEYSTORE_UNAVAILABLE,
            AssertionError("synthetic provider failure") to ClientException.UNKNOWN_CRYPTO_ERROR
        )
        for ((failure, errorCode) in failures) {
            Mockito.reset(store)
            whenever(store.containsAlias(alias)).thenThrow(failure)
            assertFailure(errorCode, failure) { AndroidKeyStoreUtil.readKey(alias) }
        }
    }

    @Test
    fun deleteLoadsStoreAndDeletesOnlyRequestedAlias() {
        AndroidKeyStoreUtil.deleteKey(alias)
        inOrder(store) {
            verify(store).load(null as KeyStore.LoadStoreParameter?)
            verify(store).deleteEntry(alias)
        }
        verify(store, never()).getKey(any(), anyOrNull())
    }

    @Test
    fun deletePreservesProviderLoadFailuresAndDoesNotDeleteAfterFailure() {
        for ((failure, errorCode) in loadFailures()) {
            Mockito.reset(store)
            doThrow(failure).whenever(store).load(null as KeyStore.LoadStoreParameter?)
            assertFailure(errorCode, failure) { AndroidKeyStoreUtil.deleteKey(alias) }
            verify(store, never()).deleteEntry(any())
        }
    }

    @Test
    fun deleteReportsEntryDeletionFailureAndUnexpectedProviderFailure() {
        for ((failure, errorCode) in listOf(
            KeyStoreException("synthetic deletion failure") to ClientException.ANDROID_KEYSTORE_UNAVAILABLE,
            ProviderException("synthetic provider failure") to ClientException.UNKNOWN_CRYPTO_ERROR
        )) {
            Mockito.reset(store)
            doThrow(failure).whenever(store).deleteEntry(alias)
            assertFailure(errorCode, failure) { AndroidKeyStoreUtil.deleteKey(alias) }
        }
    }

    @Test
    fun keyGenerationInitializesRequestedSpecAndRestoresLocale() {
        val generator = mock<KeyPairGenerator>()
        val spec = RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4)
        val originalLocale = Locale.getDefault()
        Mockito.mockStatic(KeyPairGenerator::class.java).use { generators ->
            generators.`when`<KeyPairGenerator> {
                KeyPairGenerator.getInstance("RSA", "AndroidKeyStore")
            }.thenReturn(generator)
            whenever(generator.generateKeyPair()).thenAnswer {
                Locale.setDefault(Locale.JAPAN)
                pair
            }
            try {
                assertSame(pair, AndroidKeyStoreUtil.generateKeyPair("RSA", spec))
                verify(generator).initialize(same(spec))
                assertEquals(originalLocale, Locale.getDefault())
            } finally {
                Locale.setDefault(originalLocale)
            }
        }
    }

    @Test
    fun keyGenerationMapsFactoryFailuresAndPreservesCause() {
        Mockito.mockStatic(KeyPairGenerator::class.java).use { generators ->
            for ((failure, code) in listOf(
                NoSuchAlgorithmException("synthetic algorithm") to ClientException.NO_SUCH_ALGORITHM,
                NoSuchProviderException("synthetic provider") to ClientException.NO_SUCH_PROVIDER,
                IllegalStateException("synthetic locked store") to ClientException.ANDROID_KEYSTORE_UNAVAILABLE,
                ProviderException("synthetic provider failure") to ClientException.UNKNOWN_CRYPTO_ERROR
            )) {
                generators.`when`<KeyPairGenerator> {
                    KeyPairGenerator.getInstance("RSA", "AndroidKeyStore")
                }.thenThrow(failure)
                assertFailure(code, failure) {
                    AndroidKeyStoreUtil.generateKeyPair("RSA", RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4))
                }
            }
        }
    }

    @Test
    fun invalidGenerationSpecPreservesCauseAndRestoresLocale() {
        val generator = mock<KeyPairGenerator>()
        val failure = InvalidAlgorithmParameterException("synthetic invalid spec")
        val locale = Locale.getDefault()
        Mockito.mockStatic(KeyPairGenerator::class.java).use { generators ->
            generators.`when`<KeyPairGenerator> {
                KeyPairGenerator.getInstance("RSA", "AndroidKeyStore")
            }.thenReturn(generator)
            doAnswer {
                Locale.setDefault(Locale.FRANCE)
                throw failure
            }.whenever(generator).initialize(any<AlgorithmParameterSpec>())
            try {
                assertFailure(ClientException.INVALID_ALG_PARAMETER, failure) {
                    AndroidKeyStoreUtil.generateKeyPair("RSA", RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4))
                }
                assertEquals(locale, Locale.getDefault())
                verify(generator, never()).generateKeyPair()
            } finally {
                Locale.setDefault(locale)
            }
        }
    }

    @Test
    fun rsaWrappingRoundTripsSecretWithDefaultAndExplicitOaepParameters() {
        val key = SecretKeySpec(ByteArray(16) { it.toByte() }, "AES")
        val configurations = listOf(
            "RSA/ECB/PKCS1Padding" to null,
            "RSA/ECB/OAEPPadding" to OAEPParameterSpec(
                "SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT
            )
        )
        for ((algorithm, spec) in configurations) {
            val wrapped = AndroidKeyStoreUtil.wrap(key, pair, algorithm, spec)
            assertFalse(key.encoded.contentEquals(wrapped))
            val restored = AndroidKeyStoreUtil.unwrap(wrapped, "AES", pair, algorithm, spec)
            assertArrayEquals(key.encoded, restored.encoded)
            assertEquals("AES", restored.algorithm)
        }
    }

    @Test
    fun wrappingPreservesUnsupportedAlgorithmAndPaddingErrors() {
        val key = SecretKeySpec(ByteArray(16), "AES")
        Mockito.mockStatic(Cipher::class.java).use { ciphers ->
            for ((failure, code) in listOf(
                NoSuchAlgorithmException("synthetic algorithm") to ClientException.NO_SUCH_ALGORITHM,
                NoSuchPaddingException("synthetic padding") to ClientException.NO_SUCH_PADDING
            )) {
                ciphers.`when`<Cipher> { Cipher.getInstance("synthetic") }.thenThrow(failure)
                assertFailure(code, failure) { AndroidKeyStoreUtil.wrap(key, pair, "synthetic", null) }
                assertFailure(code, failure) {
                    AndroidKeyStoreUtil.unwrap(byteArrayOf(1), "AES", pair, "synthetic", null)
                }
            }
        }
    }

    @Test
    fun wrappingClassifiesInvalidKeyBlockSizeAndProviderErrors() {
        val key = SecretKeySpec(ByteArray(16), "AES")
        val cipher = mock<Cipher>()
        Mockito.mockStatic(Cipher::class.java).use { ciphers ->
            ciphers.`when`<Cipher> { Cipher.getInstance("synthetic") }.thenReturn(cipher)
            for ((failure, code) in listOf(
                InvalidKeyException("synthetic invalid key") to ClientException.INVALID_KEY,
                IllegalBlockSizeException("synthetic block size") to ClientException.INVALID_BLOCK_SIZE,
                ProviderException("synthetic provider") to ClientException.UNKNOWN_CRYPTO_ERROR
            )) {
                Mockito.reset(cipher)
                whenever(cipher.wrap(key)).thenThrow(failure)
                assertFailure(code, failure) { AndroidKeyStoreUtil.wrap(key, pair, "synthetic", null) }
            }
        }
    }

    @Test
    fun unwrapClassifiesMissingKeyInvalidKeyAndUnexpectedProviderErrors() {
        val cipher = mock<Cipher>()
        val bytes = byteArrayOf(1)
        Mockito.mockStatic(Cipher::class.java).use { ciphers ->
            ciphers.`when`<Cipher> { Cipher.getInstance("synthetic") }.thenReturn(cipher)
            for ((failure, code) in listOf(
                IllegalArgumentException("synthetic removed key") to ClientException.ANDROID_KEYSTORE_UNAVAILABLE,
                InvalidKeyException("synthetic invalid key") to ClientException.INVALID_KEY,
                ProviderException("synthetic provider") to ClientException.UNKNOWN_CRYPTO_ERROR
            )) {
                Mockito.reset(cipher)
                whenever(cipher.unwrap(bytes, "AES", Cipher.SECRET_KEY)).thenThrow(failure)
                assertFailure(code, failure) {
                    AndroidKeyStoreUtil.unwrap(bytes, "AES", pair, "synthetic", null)
                }
            }
        }
    }

    private fun loadFailures(): Map<Throwable, String> = linkedMapOf(
        CertificateException("synthetic certificate") to ClientException.CERTIFICATE_LOAD_FAILURE,
        NoSuchAlgorithmException("synthetic algorithm") to ClientException.NO_SUCH_ALGORITHM,
        IOException("synthetic I/O") to ClientException.IO_ERROR
    )

    private fun assertFailure(code: String, cause: Throwable, operation: () -> Unit) {
        val error = assertThrows(ClientException::class.java) { operation() }
        assertEquals(code, error.errorCode)
        assertSame(cause, error.cause)
        assertEquals(cause.message, error.message)
    }
}
