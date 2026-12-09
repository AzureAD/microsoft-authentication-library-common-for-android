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
package com.microsoft.identity.common.java.crypto

import com.microsoft.identity.common.java.crypto.key.AES256SecretKeyGenerator
import com.microsoft.identity.common.java.crypto.key.FileStorageKeyRegistryCoordinator
import com.microsoft.identity.common.java.crypto.key.ISecretKeyProvider
import com.microsoft.identity.common.java.crypto.key.StorageKeyCatalog
import com.microsoft.identity.common.java.crypto.key.StorageKeyRegistryBackend
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationPolicy
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationErrorCode
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationState
import com.microsoft.identity.common.java.exception.ClientException
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.SecretKey

/** Real E1 crypto and real JVM/file fences with a fake durable backend, not Android durability proof. */
class VersionedStorageEncryptionManagerTest {
    private val directory = File("build/storage-key-registry-tests/${UUID.randomUUID()}")
    private val coordinator = FileStorageKeyRegistryCoordinator.forDirectory(directory)
    private val backend = FakeBackend()
    private val legacy = LegacyManager()
    private val workers = Executors.newFixedThreadPool(3)
    @Volatile private var now = 1000L
    @Volatile private var enabled = true
    private val plaintext = "credential".toByteArray()
    private val manager get() = VersionedStorageEncryptionManager(
        legacy, backend, coordinator, { enabled }, { now }, StorageKeyRotationPolicy(100, 300)
    )

    @After
    fun cleanUp() {
        workers.shutdownNow()
        assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS))
        directory.deleteRecursively()
    }

    @Test
    fun encryptedRoundtripSurvivesRotationAndManagerRestartWithLegacyReader() {
        val oldLegacy = legacy.encrypt(plaintext)
        val first = manager.encrypt(plaintext)
        now = 1100
        assertTrue(manager.rotateIfDue())
        val second = manager.encrypt(plaintext)
        assertEquals(1L, manager.ciphertextGeneration(first))
        assertEquals(2L, manager.ciphertextGeneration(second))
        for (ciphertext in listOf(oldLegacy, first, second)) {
            assertArrayEquals(plaintext, manager.decrypt(ciphertext))
        }
        assertEquals(setOf(1L, 2L), backend.catalog.state.keys.keys)
    }

    @Test
    fun disabledFlightNeverRollsActivatedWritesOrReadsBackToLegacy() {
        enabled = false
        assertNull(manager.ciphertextGeneration(manager.encrypt(plaintext)))
        enabled = true
        val ciphertext = manager.encrypt(plaintext)
        enabled = false
        now = 1100
        assertFalse(manager.rotateIfDue())
        assertEquals(1L, manager.ciphertextGeneration(manager.encrypt(plaintext)))
        assertArrayEquals(plaintext, manager.decrypt(ciphertext))
        now = 1300
        assertEquals(2L, manager.ciphertextGeneration(manager.encrypt(plaintext)))
    }

    @Test
    fun recommendedRotationIsBackgroundOnlyButHardExpiryIsMandatory() {
        manager.encrypt(plaintext)
        now = 1100
        assertEquals(1L, manager.ciphertextGeneration(manager.encrypt(plaintext)))
        now = 1300
        backend.failPreparation = true
        assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }
        assertEquals(1L, manager.currentGeneration())
        backend.failPreparation = false
        assertEquals(3L, manager.ciphertextGeneration(manager.encrypt(plaintext)))
    }

    @Test
    fun invalidClockCannotManufactureNewAgeButDoesNotBlockReads() {
        val encrypted = manager.encrypt(plaintext)
        now = 1050
        manager.encrypt(plaintext)
        now = 1049
        assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }
        assertThrows(ClientException::class.java) { manager.rotateIfDue() }
        assertArrayEquals(plaintext, manager.withKeyUsage { manager.decrypt(encrypted) })
        assertEquals(1, backend.prepared.get())
        now = 0
        assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }
    }

    @Test
    fun malformedTamperedAndUnknownGenerationNeverFallBackOrCreateKeys() {
        val encrypted = manager.encrypt(plaintext)
        val payload = Base64.getDecoder().decode(String(encrypted, Charsets.UTF_8).substring(3))
        val tampered = payload.copyOf().apply { this[5] = (this[5].toInt() xor 1).toByte() }
        val unknown = payload.copyOf().apply { this[3] = '2'.code.toByte() }
        val zero = payload.copyOf().apply { this[3] = '0'.code.toByte() }
        for (bad in listOf(
            "cE1!".toByteArray(), "cE1".toByteArray(), "cE1AAAA".toByteArray(),
            encode(tampered), encode(unknown), encode(zero)
        )) {
            assertThrows(ClientException::class.java) { manager.decrypt(bad) }
        }
        assertEquals(0, legacy.decryptions.get())
        assertEquals(1, backend.prepared.get())
        assertArrayEquals(plaintext, manager.decrypt(plaintext))
    }

    @Test
    fun authenticatedIdentifierCannotBeChangedToAnotherRetainedGeneration() {
        val old = manager.encrypt(plaintext)
        now = 1100
        manager.rotateIfDue()
        val payload = Base64.getDecoder().decode(String(old, Charsets.UTF_8).substring(3))
        payload[3] = '2'.code.toByte()
        assertThrows(ClientException::class.java) { manager.decrypt(encode(payload)) }
        assertEquals(0, legacy.decryptions.get())
    }

    @Test
    fun failedReadbackAndFailedActivationNeverPublishCandidateOrReuseIdentifier() {
        backend.failRead = true
        assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }
        assertNull(manager.currentGeneration())
        backend.failRead = false
        backend.failActivation = true
        assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }
        assertNull(manager.currentGeneration())
        backend.failActivation = false
        assertEquals(3L, manager.ciphertextGeneration(manager.encrypt(plaintext)))
        assertEquals(setOf(1L, 2L, 3L), backend.keys.keys)
    }

    @Test
    fun missingOrCorruptMaterialNeverTriggersRecreationEvenAtHardExpiry() {
        val ciphertext = manager.encrypt(plaintext)
        backend.keys.clear()
        now = 1300
        assertThrows(ClientException::class.java) { manager.decrypt(ciphertext) }
        assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }
        assertEquals(1, backend.prepared.get())
        backend.failCatalogRead = true
        assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }
        assertEquals(1, backend.prepared.get())
    }

    @Test
    fun incompleteOrFailedRetirementScanRetainsAllAndDeleteFailureKeepsActive() {
        manager.encrypt(plaintext)
        now = 1100
        manager.rotateIfDue()
        assertEquals(0, manager.retireUnreferenced { null })
        assertEquals(0, manager.retireUnreferenced { throw IOException() })
        assertEquals(setOf(1L, 2L), backend.catalog.state.keys.keys)
        backend.failDelete = true
        assertEquals(0, manager.retireUnreferenced { emptySet() })
        assertEquals(setOf(2L), backend.catalog.state.keys.keys)
        assertEquals(setOf(1L, 2L), backend.keys.keys)
        assertEquals(2L, manager.currentGeneration())
        now = 1200
        manager.rotateIfDue()
        assertEquals(3L, manager.currentGeneration())
    }

    @Test
    fun sharedReadTransactionsAreConcurrentAndExclusiveFenceAllowsNestedReads() {
        val encrypted = manager.encrypt(plaintext)
        val bothReading = CountDownLatch(2)
        val tasks = (1..2).map {
            workers.submit {
                manager.withKeyUsage {
                    bothReading.countDown()
                    await(bothReading)
                    assertArrayEquals(plaintext, manager.withKeyUsage { manager.decrypt(encrypted) })
                }
            }
        }
        tasks.forEach { it.get(10, TimeUnit.SECONDS) }
        manager.withExclusiveKeyUsage {
            assertArrayEquals(plaintext, manager.withKeyUsage { manager.decrypt(encrypted) })
            assertEquals(0, manager.retireUnreferenced { setOf(1L) })
        }
        manager.withKeyUsage {
            assertThrows(ClientException::class.java) { manager.withExclusiveKeyUsage {} }
        }
    }

    @Test
    fun sharedWriterMustPrepareBeforeLeaseAndCannotEncryptAfterCrossingHardExpiry() {
        assertThrows(ClientException::class.java) {
            manager.withKeyUsage { manager.encrypt(plaintext) }
        }
        manager.prepareForEncryption()
        manager.withKeyUsage {
            assertEquals(1L, manager.ciphertextGeneration(manager.encrypt(plaintext)))
            now = 1300
            assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }
        }
        manager.prepareForEncryption()
        manager.withKeyUsage {
            assertEquals(2L, manager.ciphertextGeneration(manager.encrypt(plaintext)))
        }
    }

    @Test
    fun concurrentActivationPublishesOnlyOneWinnerAndKeepsItsKeyAfterRestart() {
        val firstVerified = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        backend.afterRead = { generation ->
            if (generation == 1L) {
                firstVerified.countDown()
                await(releaseFirst)
            }
        }
        val first = workers.submit<Boolean> { manager.rotateIfDue() }
        await(firstVerified)
        try {
            assertTrue(manager.rotateIfDue())
            assertEquals(2L, manager.currentGeneration())
        } finally {
            releaseFirst.countDown()
        }
        assertFalse(first.get(10, TimeUnit.SECONDS))
        assertArrayEquals(plaintext, manager.decrypt(manager.encrypt(plaintext)))
        assertEquals(setOf(2L), backend.catalog.state.keys.keys)
    }

    @Test
    fun slowPreparationDoesNotBlockExistingReadersAndActivationWaitsForTheirLease() {
        val old = manager.encrypt(plaintext)
        now = 1100
        val preparing = CountDownLatch(1)
        val releasePreparation = CountDownLatch(1)
        backend.onPrepare = {
            preparing.countDown()
            await(releasePreparation)
        }
        val rotation = workers.submit<Boolean> { manager.rotateIfDue() }
        await(preparing)
        try {
            manager.withKeyUsage {
                assertArrayEquals(plaintext, manager.decrypt(old))
                releasePreparation.countDown()
                assertEquals(1L, manager.currentGeneration())
            }
        } finally {
            releasePreparation.countDown()
        }
        assertTrue(rotation.get(10, TimeUnit.SECONDS))
    }

    @Test
    fun retirementScansAfterWriterCommitsAndProtectsReferencedOldGeneration() {
        manager.encrypt(plaintext)
        now = 1100
        manager.rotateIfDue()
        val leaseHeld = CountDownLatch(1)
        val finishCommit = CountDownLatch(1)
        val referenced = ConcurrentHashMap.newKeySet<Long>()
        val writer = workers.submit {
            manager.withKeyUsage {
                leaseHeld.countDown()
                await(finishCommit)
                referenced.add(1L)
            }
        }
        await(leaseHeld)
        val retirement = workers.submit<Int> {
            manager.retireUnreferenced {
                assertTrue(referenced.contains(1L))
                referenced.toSet()
            }
        }
        finishCommit.countDown()
        writer.get(10, TimeUnit.SECONDS)
        assertEquals(0, retirement.get(10, TimeUnit.SECONDS))
        assertEquals(setOf(1L, 2L), backend.catalog.state.keys.keys)
        assertEquals(1, manager.retireUnreferenced { emptySet() })
    }

    @Test
    fun exhaustedGenerationSpaceNeverWrapsOrReusesIdentifiers() {
        backend.catalog = StorageKeyCatalog(StorageKeyRotationState(), StorageKeyCatalog.MAX_GENERATION)
        assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }
        assertEquals(0, backend.prepared.get())
    }

    @Test
    fun diagnosticsAreAggregateAndInvalidClockOrUnknownAgeHaveStableErrors() {
        assertNull(manager.diagnostics().activeKeyAgeMillis)
        manager.encrypt(plaintext)
        now = 1100
        val diagnostics = manager.diagnostics()
        assertEquals(100L, diagnostics.activeKeyAgeMillis)
        assertEquals(1, diagnostics.retainedKeyCount)
        assertTrue(diagnostics.recommendedRotationDue)
        now = 999
        assertNull(manager.diagnostics().activeKeyAgeMillis)
        assertEquals(StorageKeyRotationErrorCode.CLOCK_INVALID,
            assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }.errorCode)
        now = 1300
        backend.failPreparation = true
        assertEquals(StorageKeyRotationErrorCode.EXPIRED,
            assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }.errorCode)
        backend.failPreparation = false
        backend.catalog = StorageKeyCatalog(StorageKeyRotationState(
            1, 1, now, listOf(StorageKeyRotationState.KeyMetadata(1, null))
        ), 2)
        assertEquals(StorageKeyRotationErrorCode.UNKNOWN_CREATION_TIME,
            assertThrows(ClientException::class.java) { manager.encrypt(plaintext) }.errorCode)
    }

    @Test
    fun encryptionLeaseActivatesBeforeSharedUsageAndReadsNeverRequireRenewal() {
        val encrypted = manager.withEncryptionKeyUsage { manager.encrypt(plaintext) }
        assertEquals(1L, manager.ciphertextGeneration(encrypted))
        now = 1300
        backend.failPreparation = true
        assertThrows(ClientException::class.java) {
            manager.withEncryptionKeyUsage { fail("Block must not run without an eligible key.") }
        }
        assertArrayEquals(plaintext, manager.withKeyUsage { manager.decrypt(encrypted) })
        backend.failPreparation = false
        manager.withEncryptionKeyUsage {
            assertEquals(3L, manager.ciphertextGeneration(manager.encrypt(plaintext)))
        }
    }

    @Test
    fun encryptionLeaseRevalidatesAfterAcquisitionAndRetriesOnlyBeforeBlockStarts() {
        manager.encrypt(plaintext)
        val observations = AtomicInteger()
        val advancingClock = VersionedStorageEncryptionManager(
            legacy, backend, coordinator, { true },
            { if (observations.incrementAndGet() == 1) 1000L else 1300L },
            StorageKeyRotationPolicy(100, 300)
        )
        val invocations = AtomicInteger()
        advancingClock.withEncryptionKeyUsage {
            invocations.incrementAndGet()
            assertEquals(2L, advancingClock.ciphertextGeneration(advancingClock.encrypt(plaintext)))
        }
        assertEquals(1, invocations.get())
    }

    @Test
    fun encryptionLeaseNeverReplaysABlockWhenClockExpiresAfterItStarts() {
        val invocations = AtomicInteger()
        val error = assertThrows(ClientException::class.java) {
            manager.withEncryptionKeyUsage {
                invocations.incrementAndGet()
                now = 1300
                manager.encrypt(plaintext)
            }
        }
        assertEquals(StorageKeyRotationErrorCode.EXPIRED, error.errorCode)
        assertEquals(1, invocations.get())
        assertEquals(1L, manager.currentGeneration())
        manager.withEncryptionKeyUsage {
            assertEquals(2L, manager.ciphertextGeneration(manager.encrypt(plaintext)))
        }
    }

    @Test
    fun nestedEncryptionLeaseCannotUpgradeForInitialActivation() {
        manager.withKeyUsage {
            val error = assertThrows(ClientException::class.java) {
                manager.withEncryptionKeyUsage { fail("Nested block must not run.") }
            }
            assertEquals(StorageKeyRotationErrorCode.ACTIVATION_REQUIRED, error.errorCode)
        }
        assertEquals(0, backend.prepared.get())
    }

    private fun encode(payload: ByteArray) =
        ("cE1" + Base64.getEncoder().encodeToString(payload)).toByteArray(Charsets.UTF_8)

    private fun await(latch: CountDownLatch) = check(latch.await(10, TimeUnit.SECONDS))

    private class FakeBackend : StorageKeyRegistryBackend {
        var catalog = StorageKeyCatalog(StorageKeyRotationState(), 0)
        val keys = ConcurrentHashMap<Long, SecretKey>()
        val prepared = AtomicInteger()
        var failPreparation = false
        var failRead = false
        var failActivation = false
        var failCatalogRead = false
        var failDelete = false
        var onPrepare: () -> Unit = {}
        var afterRead: (Long) -> Unit = {}

        override fun readCatalog(): StorageKeyCatalog {
            if (failCatalogRead) throw IOException()
            return catalog
        }

        override fun writeCatalog(catalog: StorageKeyCatalog) {
            if (failActivation && catalog.state.activeGeneration != this.catalog.state.activeGeneration) {
                throw IOException()
            }
            this.catalog = catalog
        }

        override fun prepareKey(generation: Long) {
            prepared.incrementAndGet()
            if (failPreparation) throw IOException()
            check(keys.putIfAbsent(generation, AES256SecretKeyGenerator.generateRandomKey()) == null)
            onPrepare()
        }

        override fun readKey(generation: Long): SecretKey {
            if (failRead) throw IOException()
            val key = keys[generation] ?: throw IOException()
            afterRead(generation)
            return key
        }

        override fun deleteKey(generation: Long) {
            if (failDelete) throw IOException()
            keys.remove(generation)
        }
    }

    private class LegacyManager : StorageEncryptionManager() {
        val decryptions = AtomicInteger()
        private val provider = object : ISecretKeyProvider {
            override val alias = "legacy-test"
            override val keyTypeIdentifier = "U001"
            override val cipherTransformation = "AES/CBC/PKCS5Padding"
            override val key = AES256SecretKeyGenerator.generateRandomKey()
        }

        override fun getKeyProviderForEncryption() = provider
        override fun getKeyProviderForDecryption(cipherText: ByteArray) = listOf(provider)
        override fun decrypt(cipherText: ByteArray): ByteArray {
            decryptions.incrementAndGet()
            return super.decrypt(cipherText)
        }
    }
}
