// Copyright (c) Microsoft Corporation.
// All rights reserved.
//
// This code is licensed under the MIT License.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files(the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and / or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions :
//
// The above copyright notice and this permission notice shall be included in
// all copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
// THE SOFTWARE.
package com.microsoft.identity.common.crypto

import com.microsoft.identity.common.java.crypto.StorageEncryptionManager
import com.microsoft.identity.common.java.crypto.VersionedStorageEncryptionManager
import com.microsoft.identity.common.java.crypto.key.AES256SecretKeyGenerator
import com.microsoft.identity.common.java.crypto.key.FileStorageKeyRegistryCoordinator
import com.microsoft.identity.common.java.crypto.key.ISecretKeyProvider
import com.microsoft.identity.common.java.crypto.key.StorageKeyCatalog
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationErrorCode
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationPolicy
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationState
import com.microsoft.identity.common.java.exception.ClientException
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.util.UUID

/**
 * AtomicFile recovery and real RSA wrapping tests with an injected software wrapping key and
 * directory-sync operation. Robolectric cannot open directory file descriptors for real fsync.
 * These tests do not establish device Keystore availability or physical power-loss durability.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AndroidStorageKeyRegistryBackendTest {
    private val directory = File("build/storage-key-registry-tests/${UUID.randomUUID()}")
    private val coordinator = FileStorageKeyRegistryCoordinator.forDirectory(directory)
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private var now = 1000L
    private var synchronizeDirectory: (File) -> Unit = {}
    private val backend get() = AndroidStorageKeyRegistryBackend(
        directory,
        "test.package",
        directorySynchronizer = { synchronizeDirectory(it) },
        wrappingKeyLoader = { pair }
    )
    private val legacy = object : StorageEncryptionManager() {
        private val provider = object : ISecretKeyProvider {
            override val alias = "legacy-test"
            override val keyTypeIdentifier = "U001"
            override val cipherTransformation = "AES/CBC/PKCS5Padding"
            override val key = AES256SecretKeyGenerator.generateRandomKey()
        }
        override fun getKeyProviderForEncryption() = provider
        override fun getKeyProviderForDecryption(cipherText: ByteArray) = listOf(provider)
    }
    private val manager get() = VersionedStorageEncryptionManager(
        legacy, backend, coordinator, { true }, { now }, StorageKeyRotationPolicy(100, 300)
    )

    @After
    fun cleanUp() {
        directory.deleteRecursively()
        File(directory.parentFile, directory.name + ".initialized").delete()
    }

    @Test
    fun persistedWrappedKeysAndCatalogRoundtripAcrossRecreationAndRotation() {
        val plaintext = "persisted credential".toByteArray()
        val first = manager.encrypt(plaintext)
        val keyBytes = File(directory, "key-1").readBytes()
        assertFalse(keyBytes.contentEquals(backend.readKey(1).encoded))
        now = 1100
        assertTrue(manager.rotateIfDue())
        val second = manager.encrypt(plaintext)
        assertArrayEquals(plaintext, manager.decrypt(first))
        assertArrayEquals(plaintext, manager.decrypt(second))
        assertArrayEquals(keyBytes, File(directory, "key-1").readBytes())
        assertEquals(2L, manager.currentGeneration())
    }

    @Test
    fun interruptedAtomicCatalogWriteRestoresBackupWithoutReplacingAnyKey() {
        val ciphertext = manager.encrypt("credential".toByteArray())
        val catalog = File(directory, "catalog")
        val original = catalog.readBytes()
        File(directory, "catalog.bak").writeBytes(original)
        catalog.writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(1L, manager.currentGeneration())
        assertArrayEquals(original, catalog.readBytes())
        assertArrayEquals("credential".toByteArray(), manager.decrypt(ciphertext))
    }

    @Test
    fun missingOrCorruptCatalogFailsWithoutInitializingOverExistingMaterial() {
        manager.encrypt("credential".toByteArray())
        val catalog = File(directory, "catalog")
        val keyBytes = File(directory, "key-1").readBytes()
        catalog.writeBytes(byteArrayOf(1))
        assertThrows(ClientException::class.java) { manager.encrypt("new".toByteArray()) }
        assertArrayEquals(byteArrayOf(1), catalog.readBytes())
        assertTrue(catalog.delete())
        assertThrows(ClientException::class.java) { manager.rotateIfDue() }
        assertFalse(catalog.exists())
        assertArrayEquals(keyBytes, File(directory, "key-1").readBytes())
    }

    @Test
    fun missingOrCorruptWrappedKeyIsNeverRegenerated() {
        val encrypted = manager.encrypt("credential".toByteArray())
        val file = File(directory, "key-1")
        val original = file.readBytes()
        file.writeBytes(ByteBuffer.wrap(original.copyOf()).putInt(8, Int.MAX_VALUE).array())
        val corrupt = file.readBytes()
        assertThrows(ClientException::class.java) { manager.decrypt(encrypted) }
        assertThrows(ClientException::class.java) { manager.encrypt("new".toByteArray()) }
        assertArrayEquals(corrupt, file.readBytes())
        assertTrue(file.delete())
        assertThrows(ClientException::class.java) { manager.decrypt(encrypted) }
        assertThrows(ClientException::class.java) { manager.rotateIfDue() }
        assertFalse(file.exists())
        assertFalse(File(directory, "key-2").exists())
    }

    @Test
    fun reservedButUnactivatedKeySurvivesRestartWithoutIdentifierReuse() {
        coordinator.catalog {
            val catalog = backend.readCatalog()
            backend.writeCatalog(catalog.copy(reservedThrough = 1))
        }
        coordinator.preparation { backend.prepareKey(1) }
        assertNull(manager.currentGeneration())
        manager.prepareForEncryption()
        assertEquals(2L, manager.currentGeneration())
        assertTrue(File(directory, "key-1").exists())
        assertTrue(File(directory, "key-2").exists())
    }

    @Test
    fun interruptedFirstRegistryInitializationFailsClosedInsteadOfResettingHistory() {
        File(directory, "initialized").writeBytes(byteArrayOf(1))
        assertThrows(ClientException::class.java) { manager.rotateIfDue() }
        assertFalse(File(directory, "catalog").exists())
    }

    @Test
    fun losingEntireRegistryDirectoryCannotResetGenerationHistory() {
        manager.encrypt("credential".toByteArray())
        assertTrue(directory.deleteRecursively())
        assertTrue(directory.mkdirs())
        assertThrows(ClientException::class.java) { manager.prepareForEncryption() }
        assertFalse(File(directory, "catalog").exists())
        assertFalse(File(directory, "key-1").exists())
    }

    @Test
    fun catalogRejectsMissingKeyAndFutureTimestampBeforeEncryption() {
        manager.encrypt("credential".toByteArray())
        coordinator.catalog {
            backend.writeCatalog(
                StorageKeyCatalog(
                    StorageKeyRotationState(
                        1, 1, 1000, listOf(StorageKeyRotationState.KeyMetadata(1, 1001))
                    ), 1
                )
            )
        }
        assertThrows(ClientException::class.java) { manager.encrypt("new".toByteArray()) }
    }

    @Test
    fun wrappedKeyDirectorySyncFailureBlocksActivationAndRetryBurnsReservedGeneration() {
        val firstKey = File(directory, "key-1")
        val failure = IOException("Injected directory sync failure")
        synchronizeDirectory = {
            if (firstKey.exists()) throw failure
        }

        val error = assertThrows(ClientException::class.java) {
            manager.encrypt("credential".toByteArray())
        }
        assertEquals(StorageKeyRotationErrorCode.REGISTRY_FAILURE, error.errorCode)
        assertTrue(firstKey.exists())
        val unactivatedKey = firstKey.readBytes()

        synchronizeDirectory = {}
        assertNull(manager.currentGeneration())
        val ciphertext = manager.encrypt("credential".toByteArray())
        assertEquals(2L, manager.ciphertextGeneration(ciphertext))
        assertArrayEquals("credential".toByteArray(), manager.decrypt(ciphertext))
        assertArrayEquals(unactivatedKey, firstKey.readBytes())
    }

    @Test
    fun catalogDirectorySyncFailurePropagatesAndRetryKeepsCommittedReservation() {
        val original = coordinator.catalog { backend.readCatalog() }
        val failure = IOException("Injected directory sync failure")
        synchronizeDirectory = { throw failure }

        assertSame(failure, assertThrows(IOException::class.java) {
            coordinator.catalog {
                backend.writeCatalog(original.copy(reservedThrough = 1))
            }
        })
        assertEquals(StorageKeyRotationErrorCode.REGISTRY_FAILURE,
            assertThrows(ClientException::class.java) {
                manager.encrypt("credential".toByteArray())
            }.errorCode)
        assertFalse(File(directory, "key-1").exists())

        synchronizeDirectory = {}
        assertEquals(1L, coordinator.catalog { backend.readCatalog().reservedThrough })
        val ciphertext = manager.encrypt("credential".toByteArray())
        assertEquals(2L, manager.ciphertextGeneration(ciphertext))
        assertArrayEquals("credential".toByteArray(), manager.decrypt(ciphertext))
        assertFalse(File(directory, "key-1").exists())
    }
}
