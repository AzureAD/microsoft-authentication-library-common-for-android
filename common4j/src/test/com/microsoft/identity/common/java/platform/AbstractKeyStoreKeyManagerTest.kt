// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.platform

import com.microsoft.identity.common.java.crypto.SecureHardwareState
import com.microsoft.identity.common.java.exception.ClientException
import com.nimbusds.jose.jwk.RSAKey
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.*
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.NoSuchAlgorithmException
import java.security.PrivateKey
import java.security.UnrecoverableEntryException
import java.security.cert.Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Date

class AbstractKeyStoreKeyManagerTest {
    private val keyStore = mock<KeyStore>()
    private val protection = KeyStore.PasswordProtection("synthetic-password".toCharArray())
    private val manager = object : AbstractKeyStoreKeyManager<KeyStore.Entry>(keyStore, "test-alias", protection) {
        override fun storeAsymmetricKey(privateKey: PrivateKey, chain: Array<Certificate>) =
            throw UnsupportedOperationException("Not used by these tests")

        override fun getSecureHardwareState(): SecureHardwareState =
            throw UnsupportedOperationException("Not used by these tests")
    }
    private lateinit var entry: KeyStore.PrivateKeyEntry

    @Before
    fun setUp() {
        val certificate = mock<Certificate>()
        whenever(certificate.type).thenReturn("X.509")
        whenever(certificate.publicKey).thenReturn(pair.public)
        entry = KeyStore.PrivateKeyEntry(pair.private, arrayOf(certificate))
        whenever(keyStore.getEntry("test-alias", protection)).thenReturn(entry)
    }

    @Test
    fun rsaThumbprintMatchesPublicJwkAndDoesNotExposePrivateMaterial() {
        val jwk = RSAKey.Builder(pair.public as RSAPublicKey).build()
        val thumbprint = jwk.computeThumbprint().toString().toByteArray(Charsets.UTF_8)
        assertArrayEquals(thumbprint, manager.thumbprint)
        assertTrue(manager.hasThumbprint(thumbprint))
        assertFalse(manager.hasThumbprint("another-key".toByteArray()))
        assertFalse(AbstractKeyStoreKeyManager.getRsaKeyForKeyPair(pair).isPrivate)
    }

    @Test
    fun keyPairExtractionPreservesMatchingPublicAndPrivateKeys() {
        val extracted = AbstractKeyStoreKeyManager.getKeyPairForEntry(entry)
        assertSame(pair.private, extracted.private)
        assertSame(pair.public, extracted.public)
    }

    @Test
    fun nonRsaKeyIsRejectedRatherThanConvertedToRsa() {
        val ec = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        assertThrows(UnsupportedOperationException::class.java) {
            AbstractKeyStoreKeyManager.getRsaKeyForKeyPair(ec)
        }
    }

    @Test
    fun existenceReflectsAliasPresenceAndKeystoreFailure() {
        whenever(keyStore.containsAlias("test-alias")).thenReturn(true, false)
        assertTrue(manager.exists())
        assertFalse(manager.exists())
        whenever(keyStore.containsAlias("test-alias")).thenThrow(KeyStoreException("Unavailable"))
        assertFalse(manager.exists())
    }

    @Test
    fun clearingReportsDeletionFailureWithoutClaimingSuccess() {
        assertTrue(manager.clear())
        verify(keyStore).deleteEntry("test-alias")
        doThrow(KeyStoreException("Unavailable")).whenever(keyStore).deleteEntry("test-alias")
        assertFalse(manager.clear())
    }

    @Test
    fun creationDateIsReturnedAndKeystoreFailurePreservesCause() {
        val date = Date(1234)
        whenever(keyStore.getCreationDate("test-alias")).thenReturn(date)
        assertEquals(date, manager.creationDate)
        val cause = KeyStoreException("Unavailable")
        whenever(keyStore.getCreationDate("test-alias")).thenThrow(cause)
        val error = assertThrows(ClientException::class.java) { manager.creationDate }
        assertEquals(ClientException.KEYSTORE_NOT_INITIALIZED, error.errorCode)
        assertSame(cause, error.cause)
    }

    @Test
    fun retrievingEntryUsesAliasSpecificProtection() {
        assertSame(entry, manager.entry)
        verify(keyStore).getEntry("test-alias", protection)
    }

    @Test
    fun certificateChainIsReturnedWithoutSubstitution() {
        val chain = entry.certificateChain
        whenever(keyStore.getCertificateChain("test-alias")).thenReturn(chain)
        assertSame(chain, manager.certificateChain)
    }

    @Test
    fun certificateLookupFailureMapsToClientError() {
        val cause = KeyStoreException("Unavailable")
        whenever(keyStore.getCertificateChain("test-alias")).thenThrow(cause)
        val error = assertThrows(ClientException::class.java) { manager.certificateChain }
        assertEquals(ClientException.KEYSTORE_NOT_INITIALIZED, error.errorCode)
        assertSame(cause, error.cause)
    }

    @Test
    fun thumbprintLookupFailuresMapErrorCodeAndFailMatchingClosed() {
        for ((cause, code) in listOf(
            KeyStoreException("Unavailable") to ClientException.KEYSTORE_NOT_INITIALIZED,
            NoSuchAlgorithmException("Unsupported") to ClientException.NO_SUCH_ALGORITHM,
            UnrecoverableEntryException("Bad protection") to ClientException.INVALID_PROTECTION_PARAMS
        )) {
            whenever(keyStore.getEntry("test-alias", protection)).thenThrow(cause)
            val error = assertThrows(ClientException::class.java) { manager.thumbprint }
            assertEquals(code, error.errorCode)
            assertSame(cause, error.cause)
            assertFalse(manager.hasThumbprint(byteArrayOf(1)))
            reset(keyStore)
        }
    }

    @Test
    fun unsupportedEntryTypeCannotProduceMisleadingThumbprint() {
        whenever(keyStore.getEntry("test-alias", protection)).thenReturn(mock<KeyStore.TrustedCertificateEntry>())
        assertThrows(UnsupportedOperationException::class.java) { manager.thumbprint }
    }

    @Test
    fun importingKeyIsExplicitlyUnsupported() {
        assertThrows(UnsupportedOperationException::class.java) {
            manager.importKey("{}".toByteArray(), "RSA")
        }
    }

    companion object {
        private val pair: KeyPair = KeyPairGenerator.getInstance("RSA")
            .apply { initialize(2048) }.generateKeyPair()
    }
}
