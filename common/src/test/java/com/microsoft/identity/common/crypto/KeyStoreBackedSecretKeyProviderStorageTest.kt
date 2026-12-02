// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.crypto

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.microsoft.identity.common.crypto.wrappedsecretkey.WrappedSecretKey
import com.microsoft.identity.common.internal.util.AndroidKeyStoreUtil
import com.microsoft.identity.common.java.exception.ClientException
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.runner.RunWith
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.AlgorithmParameterSpec
import java.util.UUID
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class KeyStoreBackedSecretKeyProviderStorageTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()
    private lateinit var keyStore: MockedStatic<AndroidKeyStoreUtil>
    private lateinit var provider: KeyStoreBackedSecretKeyProvider
    private lateinit var context: Context
    private lateinit var keyFile: File
    private val alias = "test-key"
    private val fileName = UUID.randomUUID().toString()
    private val pair: KeyPair by lazy {
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    }

    @Before
    fun setUp() {
        context = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
            override fun getDir(name: String, mode: Int) = temporaryFolder.root
        }
        keyFile = File(temporaryFolder.root, fileName)
        keyStore = Mockito.mockStatic(AndroidKeyStoreUtil::class.java)
        keyStore.`when`<KeyPair?> { AndroidKeyStoreUtil.readKey(alias) }.thenAnswer { pair }
        keyStore.`when`<Boolean> { AndroidKeyStoreUtil.canLoadKey(alias) }.thenReturn(true)
        keyStore.`when`<List<String>> { AndroidKeyStoreUtil.getKeyPairEncryptionPaddings(any()) }
            .thenReturn(listOf("PKCS1Padding"))
        keyStore.`when`<ByteArray> {
            AndroidKeyStoreUtil.wrap(any(), any(), any(), anyOrNull())
        }.thenCallRealMethod()
        keyStore.`when`<SecretKey> {
            AndroidKeyStoreUtil.unwrap(any(), any(), any(), any(), anyOrNull())
        }.thenCallRealMethod()
        provider = KeyStoreBackedSecretKeyProvider(context, alias, fileName)
        provider.clearKeyFromCache()
    }

    @After
    fun tearDown() {
        provider.clearKeyFromCache()
        keyStore.close()
    }

    @Test
    fun generatedSecretIsWrappedOnDiskAndSurvivesProviderRecreation() {
        val original = provider.key
        assertTrue(keyFile.exists())
        assertFalse(keyFile.readBytes().contentEquals(original.encoded))
        provider.clearKeyFromCache()
        val reopened = KeyStoreBackedSecretKeyProvider(context, alias, fileName)
        assertArrayEquals(original.encoded, reopened.key.encoded)
        keyStore.verify({ AndroidKeyStoreUtil.generateKeyPair(any(), any()) }, never())
    }

    @Test
    fun cachedKeyIsReusedWithoutUnwrappingAgain() {
        val original = provider.key
        assertSame(original, provider.key)
        keyStore.verify({ AndroidKeyStoreUtil.readKey(alias) }, times(2))
        keyStore.verify({ AndroidKeyStoreUtil.unwrap(any(), any(), any(), any(), anyOrNull()) }, never())
    }

    @Test
    fun missingWrappedKeyFileInvalidatesCachedSecret() {
        val original = provider.key
        assertTrue(keyFile.delete())
        assertNull(provider.keyFromCache)
        val replacement = provider.key
        assertFalse(original.encoded.contentEquals(replacement.encoded))
    }

    @Test
    fun unavailableKeystoreKeyInvalidatesMemoryCache() {
        provider.key
        keyStore.`when`<Boolean> { AndroidKeyStoreUtil.canLoadKey(alias) }.thenReturn(false)
        assertNull(provider.keyFromCache)
    }

    @Test
    fun emptyFileIsRemovedWithoutDeletingSharedKeystoreKey() {
        keyFile.writeBytes(byteArrayOf())
        assertNull(provider.readSecretKeyFromStorage())
        assertFalse(keyFile.exists())
        keyStore.verify({ AndroidKeyStoreUtil.deleteKey(alias) }, never())
    }

    @Test
    fun missingFileDoesNotDeleteSharedKeystoreKey() {
        assertNull(provider.readSecretKeyFromStorage())
        keyStore.verify({ AndroidKeyStoreUtil.deleteKey(alias) }, never())
    }

    @Test
    fun orphanedWrappedFileIsRemovedWhenKeystoreKeyDisappears() {
        provider.key
        keyStore.`when`<KeyPair?> { AndroidKeyStoreUtil.readKey(alias) }.thenReturn(null)
        assertNull(provider.readSecretKeyFromStorage())
        assertFalse(keyFile.exists())
        assertNull(provider.keyFromCache)
        keyStore.verify { AndroidKeyStoreUtil.deleteKey(alias) }
    }

    @Test
    fun storageDeletionClearsFileKeystoreAndMemory() {
        provider.key
        provider.deleteSecretKeyFromStorage()
        assertFalse(keyFile.exists())
        assertNull(provider.keyFromCache)
        keyStore.verify { AndroidKeyStoreUtil.deleteKey(alias) }
    }

    @Test
    fun unwrappingFailureTriggersWipeAndPreservesFailure() {
        keyFile.writeBytes("not-a-wrapped-key".toByteArray())
        val failure = ClientException(ClientException.INVALID_KEY, "Corrupted wrapped key")
        keyStore.`when`<SecretKey> {
            AndroidKeyStoreUtil.unwrap(any(), any(), any(), any(), anyOrNull())
        }.thenThrow(failure)
        assertSame(failure, assertThrows(ClientException::class.java) {
            provider.readSecretKeyFromStorage()
        })
        assertFalse(keyFile.exists())
        keyStore.verify { AndroidKeyStoreUtil.deleteKey(alias) }
    }

    @Test
    fun unreadableKeystoreTriggersWipeAndRetainsOriginalException() {
        provider.key
        val failure = ClientException("keystore-unavailable", "Synthetic failure")
        keyStore.`when`<KeyPair?> { AndroidKeyStoreUtil.readKey(alias) }.thenThrow(failure)
        assertSame(failure, assertThrows(ClientException::class.java) {
            provider.readSecretKeyFromStorage()
        })
        assertFalse(keyFile.exists())
        keyStore.verify { AndroidKeyStoreUtil.deleteKey(alias) }
    }

    @Test
    fun unexpectedRuntimeFailureDoesNotDestroyRecoverableKeyMaterial() {
        provider.key
        val saved = keyFile.readBytes()
        val failure = IllegalStateException("Transient platform failure")
        keyStore.`when`<KeyPair?> { AndroidKeyStoreUtil.readKey(alias) }.thenThrow(failure)
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            provider.readSecretKeyFromStorage()
        })
        assertArrayEquals(saved, keyFile.readBytes())
        keyStore.verify({ AndroidKeyStoreUtil.deleteKey(alias) }, never())
    }

    @Test
    fun incompatibleWrappingPaddingFailsWithoutWritingSecret() {
        keyStore.`when`<List<String>> { AndroidKeyStoreUtil.getKeyPairEncryptionPaddings(any()) }
            .thenReturn(listOf("UnsupportedPadding"))
        val exception = assertThrows(ClientException::class.java) { provider.generateNewSecretKey() }
        assertEquals(ClientException.UNKNOWN_CRYPTO_ERROR, exception.errorCode)
        assertFalse(keyFile.exists())
    }

    @Test
    fun unsupportedStoredCipherFailsAndWipesUnusableData() {
        keyFile.writeBytes(WrappedSecretKey(
            wrappedKeyData = byteArrayOf(1, 2, 3),
            algorithm = "AES",
            cipherTransformation = "UnsupportedCipher"
        ).serialize())
        val exception = assertThrows(ClientException::class.java) { provider.readSecretKeyFromStorage() }
        assertEquals(ClientException.UNKNOWN_CRYPTO_ERROR, exception.errorCode)
        assertFalse(keyFile.exists())
        keyStore.verify { AndroidKeyStoreUtil.deleteKey(alias) }
    }

    @Test
    fun firstUseGeneratesKeystorePairThenPersistsSecret() {
        keyStore.`when`<KeyPair?> { AndroidKeyStoreUtil.readKey(alias) }.thenReturn(null)
        keyStore.`when`<KeyPair> {
            AndroidKeyStoreUtil.generateKeyPair(any(), any<AlgorithmParameterSpec>())
        }.thenAnswer { pair }
        val generated = provider.key
        assertEquals("AES", generated.algorithm)
        assertEquals(32, generated.encoded.size)
        assertTrue(keyFile.exists())
        keyStore.verify { AndroidKeyStoreUtil.generateKeyPair(any(), any<AlgorithmParameterSpec>()) }
    }

    @Test
    fun keyGenerationFallsBackAfterPlatformRejectsPreferredSpec() {
        keyStore.`when`<KeyPair?> { AndroidKeyStoreUtil.readKey(alias) }.thenReturn(null)
        keyStore.`when`<KeyPair> {
            AndroidKeyStoreUtil.generateKeyPair(any(), any<AlgorithmParameterSpec>())
        }.thenThrow(ClientException("unsupported-spec", "Synthetic failure"))
            .thenAnswer { pair }
        assertEquals(32, provider.key.encoded.size)
        keyStore.verify(
            { AndroidKeyStoreUtil.generateKeyPair(any(), any<AlgorithmParameterSpec>()) }, times(2)
        )
    }

    @Test
    fun exhaustingGenerationSpecsReportsLastFailureWithoutSavingSecret() {
        val failure = ClientException("unsupported-spec", "Synthetic failure")
        keyStore.`when`<KeyPair?> { AndroidKeyStoreUtil.readKey(alias) }.thenReturn(null)
        keyStore.`when`<KeyPair> {
            AndroidKeyStoreUtil.generateKeyPair(any(), any<AlgorithmParameterSpec>())
        }.thenThrow(failure)
        val exception = assertThrows(ClientException::class.java) { provider.key }
        assertEquals(ClientException.UNKNOWN_CRYPTO_ERROR, exception.errorCode)
        assertSame(failure, exception.cause)
        assertFalse(keyFile.exists())
        assertNull(provider.keyFromCache)
    }
}
