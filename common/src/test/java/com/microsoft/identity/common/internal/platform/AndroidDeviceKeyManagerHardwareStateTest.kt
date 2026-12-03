// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.platform

import android.os.Build
import android.security.keystore.KeyInfo
import com.microsoft.identity.common.java.crypto.SecureHardwareState
import com.microsoft.identity.common.java.exception.ClientException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyFactory
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.NoSuchAlgorithmException
import java.security.PrivateKey
import java.security.Security
import java.security.UnrecoverableEntryException
import java.security.spec.InvalidKeySpecException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.SecretKeySpec

/** Validates hardware-state classification without requiring an Android keystore provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class AndroidDeviceKeyManagerHardwareStateTest {
    private val store = mock<KeyStore>()
    private val provider = Security.getProviders().first()
    private val alias = "synthetic-hardware-key"
    private val manager = AndroidDeviceKeyManager<KeyStore.Entry>(store, alias)

    @Test
    fun privateKeyMetadataDistinguishesHardwareAndSoftwareKeys() {
        val key = mock<PrivateKey>()
        val entry = mock<KeyStore.PrivateKeyEntry>()
        val factory = mock<KeyFactory>()
        val info = mock<KeyInfo>()
        whenever(key.algorithm).thenReturn("RSA")
        whenever(entry.privateKey).thenReturn(key)
        whenever(store.getEntry(alias, null)).thenReturn(entry)
        whenever(store.provider).thenReturn(provider)
        whenever(factory.getKeySpec(key, KeyInfo::class.java)).thenReturn(info)
        whenever(info.isInsideSecureHardware).thenReturn(true, false)
        Mockito.mockStatic(KeyFactory::class.java).use { factories ->
            factories.`when`<KeyFactory> { KeyFactory.getInstance("RSA", provider) }.thenReturn(factory)
            assertEquals(SecureHardwareState.TRUE_UNATTESTED, manager.secureHardwareState)
            assertEquals(SecureHardwareState.FALSE, manager.secureHardwareState)
            verify(factory, times(2)).getKeySpec(key, KeyInfo::class.java)
        }
    }

    @Test
    fun secretKeyMetadataDistinguishesHardwareAndSoftwareKeys() {
        val key = SecretKeySpec(ByteArray(16), "AES")
        val factory = mock<SecretKeyFactory>()
        val info = mock<KeyInfo>()
        whenever(store.getEntry(alias, null)).thenReturn(KeyStore.SecretKeyEntry(key))
        whenever(store.provider).thenReturn(provider)
        whenever(factory.getKeySpec(key, KeyInfo::class.java)).thenReturn(info)
        whenever(info.isInsideSecureHardware).thenReturn(true, false)
        Mockito.mockStatic(SecretKeyFactory::class.java).use { factories ->
            factories.`when`<SecretKeyFactory> { SecretKeyFactory.getInstance("AES", provider) }.thenReturn(factory)
            assertEquals(SecureHardwareState.TRUE_UNATTESTED, manager.secureHardwareState)
            assertEquals(SecureHardwareState.FALSE, manager.secureHardwareState)
        }
    }

    @Test
    fun privateKeyMetadataFailureIsUnknownRatherThanSoftwareBacked() {
        val key = mock<PrivateKey>()
        val entry = mock<KeyStore.PrivateKeyEntry>()
        val factory = mock<KeyFactory>()
        whenever(key.algorithm).thenReturn("RSA")
        whenever(entry.privateKey).thenReturn(key)
        whenever(store.getEntry(alias, null)).thenReturn(entry)
        whenever(store.provider).thenReturn(provider)
        Mockito.mockStatic(KeyFactory::class.java).use { factories ->
            factories.`when`<KeyFactory> { KeyFactory.getInstance("RSA", provider) }
                .thenThrow(NoSuchAlgorithmException("synthetic unavailable provider"))
            assertEquals(SecureHardwareState.UNKNOWN_QUERY_ERROR, manager.secureHardwareState)
            factories.`when`<KeyFactory> { KeyFactory.getInstance("RSA", provider) }.thenReturn(factory)
            whenever(factory.getKeySpec(key, KeyInfo::class.java))
                .thenThrow(InvalidKeySpecException("synthetic unsupported metadata"))
            assertEquals(SecureHardwareState.UNKNOWN_QUERY_ERROR, manager.secureHardwareState)
        }
    }

    @Test
    fun secretKeyMetadataFailureIsUnknownRatherThanSoftwareBacked() {
        val key = SecretKeySpec(ByteArray(16), "AES")
        val factory = mock<SecretKeyFactory>()
        whenever(store.getEntry(alias, null)).thenReturn(KeyStore.SecretKeyEntry(key))
        whenever(store.provider).thenReturn(provider)
        Mockito.mockStatic(SecretKeyFactory::class.java).use { factories ->
            factories.`when`<SecretKeyFactory> { SecretKeyFactory.getInstance("AES", provider) }
                .thenThrow(NoSuchAlgorithmException("synthetic unavailable provider"))
            assertEquals(SecureHardwareState.UNKNOWN_QUERY_ERROR, manager.secureHardwareState)
            factories.`when`<SecretKeyFactory> { SecretKeyFactory.getInstance("AES", provider) }.thenReturn(factory)
            whenever(factory.getKeySpec(key, KeyInfo::class.java))
                .thenThrow(InvalidKeySpecException("synthetic unsupported metadata"))
            assertEquals(SecureHardwareState.UNKNOWN_QUERY_ERROR, manager.secureHardwareState)
        }
    }

    @Test
    fun unreadableEntriesPreserveDomainErrorAndOriginalCause() {
        for ((failure, code) in listOf(
            KeyStoreException("synthetic unloaded store") to ClientException.KEYSTORE_NOT_INITIALIZED,
            NoSuchAlgorithmException("synthetic protection algorithm") to ClientException.NO_SUCH_ALGORITHM,
            UnrecoverableEntryException("synthetic protection failure") to ClientException.INVALID_PROTECTION_PARAMS
        )) {
            Mockito.reset(store)
            whenever(store.getEntry(alias, null)).thenThrow(failure)
            val error = assertThrows(ClientException::class.java) { manager.secureHardwareState }
            assertEquals(code, error.errorCode)
            assertSame(failure, error.cause)
        }
    }

    @Test
    fun unsupportedEntryTypeReportsAnExplicitDomainError() {
        whenever(store.getEntry(alias, null)).thenReturn(mock<KeyStore.TrustedCertificateEntry>())
        val error = assertThrows(ClientException::class.java) { manager.secureHardwareState }
        assertEquals(ClientException.UNKNOWN_ERROR, error.errorCode)
        assertTrue(error.message!!.contains("Cannot handle entries of type"))
    }
}
