// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.platform

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import androidx.test.core.app.ApplicationProvider
import com.microsoft.identity.common.java.crypto.SecureHardwareState
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.flighting.IFlightsManager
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
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.ProviderException
import java.security.spec.AlgorithmParameterSpec
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class AndroidDevicePopManagerGenerationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val keyStore = mock<KeyStore>()
    private val generator = mock<KeyPairGenerator>()
    private val flights = mock<IFlightsProvider>()
    private lateinit var keyStores: MockedStatic<KeyStore>
    private lateinit var generators: MockedStatic<KeyPairGenerator>
    private lateinit var manager: AndroidDevicePopManager
    private lateinit var pair: KeyPair
    private val alias = "synthetic-pop-key"
    private val specs = mutableListOf<KeyGenParameterSpec>()
    private lateinit var originalLocale: Locale

    @Before
    fun setUp() {
        pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        originalLocale = Locale.getDefault()
        val flightManager = mock<IFlightsManager>()
        whenever(flightManager.getFlightsProvider(any())).thenReturn(flights)
        CommonFlightsManager.initializeCommonFlightsManager(flightManager)
        keyStores = Mockito.mockStatic(KeyStore::class.java)
        keyStores.`when`<KeyStore> { KeyStore.getInstance("AndroidKeyStore") }.thenReturn(keyStore)
        generators = Mockito.mockStatic(KeyPairGenerator::class.java)
        generators.`when`<KeyPairGenerator> {
            KeyPairGenerator.getInstance("RSA", "AndroidKeyStore")
        }.thenReturn(generator)
        doAnswer {
            specs.add(it.getArgument<AlgorithmParameterSpec>(0) as KeyGenParameterSpec)
            null
        }.whenever(generator).initialize(any<AlgorithmParameterSpec>())
        whenever(generator.generateKeyPair()).thenReturn(pair)
        manager = AndroidDevicePopManager(context, alias)
    }

    @After
    fun tearDown() {
        generators.close()
        keyStores.close()
        Locale.setDefault(originalLocale)
        CommonFlightsManager.resetFlightsManager()
    }

    @Test
    fun generationConfiguresAliasSizeAndStrongboxWithoutExplicitKeyStoreInsertion() {
        assertSame(pair, manager.generateNewRsaKeyPair(2048))
        val spec = specs.single()
        assertEquals(alias, spec.keystoreAlias)
        assertEquals(2048, spec.keySize)
        assertTrue(spec.isStrongBoxBacked)
        assertTrue(spec.purposes and KeyProperties.PURPOSE_SIGN != 0)
        assertTrue(spec.purposes and KeyProperties.PURPOSE_VERIFY != 0)
        assertTrue(spec.purposes and KeyProperties.PURPOSE_WRAP_KEY != 0)
        verify(keyStore, never()).setKeyEntry(any(), any(), anyOrNull(), any())
    }

    @Test
    fun signingOnlyFlightExcludesEncryptionDecryptionAndWrappingPurposes() {
        whenever(flights.isFlightEnabled(
            CommonFlight.DISABLE_UNNECESSARY_CRYPTO_PURPOSES_FROM_DEVICE_POP_MANAGER
        )).thenReturn(true)
        manager.generateNewRsaKeyPair(2048)
        val spec = specs.single()
        assertEquals(KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY, spec.purposes)
        assertTrue(spec.encryptionPaddings.isEmpty())
    }

    @Test
    fun legacyPurposeConfigurationRetainsRequiredRsaEncryptionPaddings() {
        manager.generateNewRsaKeyPair(2048)
        assertEquals(
            setOf(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP, KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1),
            specs.single().encryptionPaddings.toSet()
        )
    }

    @Test
    fun strongboxRejectionRetriesWithoutHardwareIsolation() {
        whenever(generator.generateKeyPair())
            .thenThrow(StrongBoxUnavailableException("synthetic strongbox rejection")).thenReturn(pair)
        assertSame(pair, manager.generateNewRsaKeyPair(2048))
        assertEquals(listOf(true, false), specs.map { it.isStrongBoxBacked })
        verify(keyStore, never()).deleteEntry(any())
    }

    @Test
    fun secureImportRejectionRetriesWithoutWrapPurpose() {
        whenever(generator.generateKeyPair())
            .thenThrow(SecureKeyImportUnavailableException()).thenReturn(pair)
        assertSame(pair, manager.generateNewRsaKeyPair(2048))
        assertEquals(2, specs.size)
        assertTrue(specs[0].purposes and KeyProperties.PURPOSE_WRAP_KEY != 0)
        assertEquals(0, specs[1].purposes and KeyProperties.PURPOSE_WRAP_KEY)
    }

    @Test
    fun nestedStrongboxImportFailureDisablesBothUnsupportedOptions() {
        whenever(generator.generateKeyPair()).thenThrow(
            SecureKeyImportUnavailableException(StrongBoxUnavailableException("synthetic nested rejection"))
        ).thenReturn(pair)
        assertSame(pair, manager.generateNewRsaKeyPair(2048))
        assertFalse(specs.last().isStrongBoxBacked)
        assertEquals(0, specs.last().purposes and KeyProperties.PURPOSE_WRAP_KEY)
    }

    @Test
    fun attestationFailureRetriesAndEventuallyReturnsValidPair() {
        whenever(generator.generateKeyPair()).thenThrow(
            ProviderException(AndroidDevicePopManager.FAILED_TO_GENERATE_ATTESTATION_CERTIFICATE_CHAIN)
        ).thenReturn(pair)
        assertSame(pair, manager.generateNewRsaKeyPair(2048))
        verify(generator, times(2)).generateKeyPair()
        verify(keyStore, never()).deleteEntry(any())
    }

    @Test
    fun unknownProviderFailureDeletesIncompleteAliasAndPreservesCause() {
        val failure = ProviderException("synthetic unrecoverable failure")
        whenever(generator.generateKeyPair()).thenThrow(failure)
        assertSame(failure, assertThrows(ProviderException::class.java) {
            manager.generateNewRsaKeyPair(2048)
        })
        verify(keyStore).deleteEntry(alias)
    }

    @Test
    fun repeatedUnsupportedStrongboxFailureStopsRatherThanLoopingForever() {
        val failure = StrongBoxUnavailableException("synthetic repeated rejection")
        whenever(generator.generateKeyPair()).thenThrow(failure)
        assertSame(failure, assertThrows(StrongBoxUnavailableException::class.java) {
            manager.generateNewRsaKeyPair(2048)
        })
        verify(generator, times(2)).generateKeyPair()
        verify(keyStore).deleteEntry(alias)
    }

    @Test
    fun repeatedlyUndersizedRsaKeysAreRejectedAfterFourAttempts() {
        assertThrows(UnsupportedOperationException::class.java) { manager.generateNewRsaKeyPair(4096) }
        verify(generator, times(4)).generateKeyPair()
        verify(keyStore).deleteEntry(alias)
    }

    @Test
    fun localeIsRestoredAfterKeyGenerationFailure() {
        val locale = Locale("th", "TH")
        Locale.setDefault(locale)
        whenever(generator.generateKeyPair()).thenThrow(ProviderException("synthetic failure"))
        assertThrows(ProviderException::class.java) { manager.generateNewRsaKeyPair(2048) }
        assertEquals(locale, Locale.getDefault())
    }

    @Test
    fun invalidatedShrKeyTriggersAliasCleanup() {
        manager.performCleanupIfMintShrFails(
            IllegalStateException("synthetic signing failure", KeyPermanentlyInvalidatedException())
        )
        verify(keyStore).deleteEntry(alias)
    }

    @Test
    fun transientShrFailureDoesNotDeleteUsableKey() {
        manager.performCleanupIfMintShrFails(IllegalStateException("synthetic transient failure"))
        verify(keyStore, never()).deleteEntry(any())
    }

    @Test
    fun absentPlatformKeyFactoryReportsUnknownHardwareState() {
        assertEquals(SecureHardwareState.UNKNOWN_QUERY_ERROR, manager.getSecureHardwareState(pair))
    }

    private class SecureKeyImportUnavailableException(cause: Throwable? = null) :
        ProviderException("synthetic secure import rejection", cause)
}
