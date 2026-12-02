// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.crypto

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.security.KeyPairGeneratorSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.core.app.ApplicationProvider
import com.microsoft.identity.common.internal.util.AndroidKeyStoreUtil
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.flighting.IFlightsManager
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.AlgorithmParameterSpec
import java.util.UUID
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class AndroidWrappedKeyProviderStorageTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val alias = "synthetic-wrapping-key"
    private val fileName = UUID.randomUUID().toString()
    private val flights = mock<IFlightsProvider>()
    private lateinit var keyStore: MockedStatic<AndroidKeyStoreUtil>
    private lateinit var provider: AndroidWrappedKeyProvider
    private lateinit var context: Context
    private lateinit var file: File
    private val pair: KeyPair by lazy {
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    }

    @Before
    fun setUp() {
        context = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
            override fun getDir(name: String, mode: Int) = directory.root
        }
        file = File(directory.root, fileName)
        val manager = mock<IFlightsManager>()
        whenever(manager.getFlightsProvider(any())).thenReturn(flights)
        CommonFlightsManager.initializeCommonFlightsManager(manager)
        AndroidWrappedKeyProvider.sSkipKeyInvalidationCheck = false
        keyStore = Mockito.mockStatic(AndroidKeyStoreUtil::class.java)
        keyStore.`when`<KeyPair?> { AndroidKeyStoreUtil.readKey(alias) }.thenAnswer { pair }
        keyStore.`when`<Boolean> { AndroidKeyStoreUtil.canLoadKey(alias) }.thenReturn(true)
        keyStore.`when`<ByteArray> {
            AndroidKeyStoreUtil.wrap(any(), any(), any(), anyOrNull())
        }.thenCallRealMethod()
        keyStore.`when`<SecretKey> {
            AndroidKeyStoreUtil.unwrap(any(), any(), any(), any(), anyOrNull())
        }.thenCallRealMethod()
        provider = AndroidWrappedKeyProvider(alias, fileName, context)
        provider.clearKeyFromCache()
    }

    @After
    fun tearDown() {
        provider.clearKeyFromCache()
        keyStore.close()
        AndroidWrappedKeyProvider.sSkipKeyInvalidationCheck = false
        CommonFlightsManager.resetFlightsManager()
    }

    @Test
    fun generatedSecretIsWrappedOnDiskAndSurvivesProcessCacheEviction() {
        val key = provider.key
        assertEquals(32, key.encoded.size)
        assertFalse(file.readBytes().contentEquals(key.encoded))
        provider.clearKeyFromCache()
        assertArrayEquals(key.encoded, AndroidWrappedKeyProvider(alias, fileName, context).key.encoded)
        keyStore.verify({ AndroidKeyStoreUtil.generateKeyPair(any(), any()) }, never())
    }

    @Test
    fun cachedSecretAvoidsRepeatedUnwrap() {
        val key = provider.key
        assertSame(key, provider.key)
        keyStore.verify({ AndroidKeyStoreUtil.unwrap(any(), any(), any(), any(), anyOrNull()) }, never())
    }

    @Test
    fun deletedWrappedFileInvalidatesMemoryAndGeneratesDifferentSecret() {
        val old = provider.key
        assertTrue(file.delete())
        assertNull(provider.keyFromCache)
        assertFalse(old.encoded.contentEquals(provider.key.encoded))
    }

    @Test
    fun missingKeystoreKeyInvalidatesMemoryCache() {
        provider.key
        keyStore.`when`<Boolean> { AndroidKeyStoreUtil.canLoadKey(alias) }.thenReturn(false)
        assertNull(provider.keyFromCache)
    }

    @Test
    fun explicitInvalidationSkipReusesMemoryWithoutKeystoreOrFileChecks() {
        val key = provider.key
        assertTrue(file.delete())
        keyStore.clearInvocations()
        AndroidWrappedKeyProvider.sSkipKeyInvalidationCheck = true
        assertSame(key, provider.key)
        keyStore.verifyNoInteractions()
    }

    @Test
    fun missingWrappedFileDoesNotDeleteSharedAsymmetricKey() {
        assertNull(provider.readSecretKeyFromStorage())
        assertFalse(file.exists())
        keyStore.verify({ AndroidKeyStoreUtil.deleteKey(alias) }, never())
    }

    @Test
    fun orphanedWrappedFileIsRemovedWhenAsymmetricKeyIsMissing() {
        provider.key
        keyStore.`when`<KeyPair?> { AndroidKeyStoreUtil.readKey(alias) }.thenReturn(null)
        assertNull(provider.readSecretKeyFromStorage())
        assertFalse(file.exists())
        assertNull(provider.keyFromCache)
        keyStore.verify { AndroidKeyStoreUtil.deleteKey(alias) }
    }

    @Test
    fun explicitDeletionRemovesBothStorageLayersAndMemoryCache() {
        provider.key
        provider.deleteSecretKeyFromStorage()
        assertFalse(file.exists())
        assertNull(provider.keyFromCache)
        keyStore.verify { AndroidKeyStoreUtil.deleteKey(alias) }
    }

    @Test
    fun invalidWrappedKeyIsWipedAndOriginalFailurePropagates() {
        file.writeBytes(byteArrayOf(1, 2, 3))
        val failure = ClientException(ClientException.INVALID_KEY, "synthetic invalid key")
        keyStore.`when`<SecretKey> {
            AndroidKeyStoreUtil.unwrap(any(), any(), any(), any(), anyOrNull())
        }.thenThrow(failure)
        assertSame(failure, assertThrows(ClientException::class.java) { provider.readSecretKeyFromStorage() })
        assertFalse(file.exists())
        keyStore.verify { AndroidKeyStoreUtil.deleteKey(alias) }
    }

    @Test
    fun runtimeReadFailureDoesNotDestroyRecoverableMaterial() {
        provider.key
        val original = file.readBytes()
        val failure = IllegalStateException("synthetic transient failure")
        keyStore.`when`<KeyPair?> { AndroidKeyStoreUtil.readKey(alias) }.thenThrow(failure)
        assertSame(failure, assertThrows(IllegalStateException::class.java) { provider.readSecretKeyFromStorage() })
        assertArrayEquals(original, file.readBytes())
        keyStore.verify({ AndroidKeyStoreUtil.deleteKey(alias) }, never())
    }

    @Test
    fun legacyGenerationIsUsedWhenModernSpecFlightsAreDisabled() {
        val specs = generateWithFailures(0)
        assertTrue(specs.single() is KeyPairGeneratorSpec)
        assertEquals(alias, (specs.single() as KeyPairGeneratorSpec).keystoreAlias)
    }

    @Test
    fun wrapPurposeFlightProducesRsaWrappingSpec() {
        whenever(flights.isFlightEnabled(
            CommonFlight.ENABLE_NEW_KEY_GEN_SPEC_FOR_WRAP_WITH_PURPOSE_WRAP_KEY
        )).thenReturn(true)
        val spec = generateWithFailures(0).single() as KeyGenParameterSpec
        assertEquals(alias, spec.keystoreAlias)
        assertEquals(2048, spec.keySize)
        assertTrue(spec.purposes and KeyProperties.PURPOSE_WRAP_KEY != 0)
    }

    @Test
    fun unsupportedWrapPurposeFallsBackToEncryptionAndDecryption() {
        whenever(flights.isFlightEnabled(
            CommonFlight.ENABLE_NEW_KEY_GEN_SPEC_FOR_WRAP_WITH_PURPOSE_WRAP_KEY
        )).thenReturn(true)
        val specs = generateWithFailures(1)
        assertEquals(2, specs.size)
        assertTrue((specs[0] as KeyGenParameterSpec).purposes and KeyProperties.PURPOSE_WRAP_KEY != 0)
        val fallback = specs[1] as KeyGenParameterSpec
        assertEquals(KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT, fallback.purposes)
    }

    @Test
    fun rejectedModernSpecsFallBackToLegacyWithoutLosingGeneratedSecret() {
        whenever(flights.isFlightEnabled(
            CommonFlight.ENABLE_NEW_KEY_GEN_SPEC_FOR_WRAP_WITH_PURPOSE_WRAP_KEY
        )).thenReturn(true)
        val specs = generateWithFailures(2)
        assertEquals(3, specs.size)
        assertTrue(specs.last() is KeyPairGeneratorSpec)
        assertTrue(file.exists())
    }

    @Test
    fun generationFailureDoesNotPersistAnUnusableSecret() {
        keyStore.`when`<KeyPair?> { AndroidKeyStoreUtil.readKey(alias) }.thenReturn(null)
        val failure = ClientException("synthetic_keygen_failure", "synthetic generation failure")
        keyStore.`when`<KeyPair> { AndroidKeyStoreUtil.generateKeyPair(any(), any()) }.thenThrow(failure)
        assertThrows(ClientException::class.java) { provider.key }
        assertFalse(file.exists())
        assertNull(provider.keyFromCache)
    }

    private fun generateWithFailures(failures: Int): List<AlgorithmParameterSpec> {
        keyStore.`when`<KeyPair?> { AndroidKeyStoreUtil.readKey(alias) }.thenReturn(null)
        val specs = mutableListOf<AlgorithmParameterSpec>()
        keyStore.`when`<KeyPair> {
            AndroidKeyStoreUtil.generateKeyPair(any(), any<AlgorithmParameterSpec>())
        }.thenAnswer {
            specs.add(it.getArgument(1))
            if (specs.size <= failures) throw ClientException("unsupported_spec", "synthetic rejection")
            pair
        }
        assertEquals(32, provider.key.encoded.size)
        return specs
    }
}
