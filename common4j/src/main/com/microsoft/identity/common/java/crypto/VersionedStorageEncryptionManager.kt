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

import com.microsoft.identity.common.java.base64.Base64Flags
import com.microsoft.identity.common.java.base64.Base64Util
import com.microsoft.identity.common.java.crypto.key.ISecretKeyProvider
import com.microsoft.identity.common.java.crypto.key.StorageKeyCatalog
import com.microsoft.identity.common.java.crypto.key.StorageKeyRegistryBackend
import com.microsoft.identity.common.java.crypto.key.StorageKeyRegistryCoordinator
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationControl
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationDiagnostics
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationErrorCode
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationPolicy
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationState
import com.microsoft.identity.common.java.exception.ClientException
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * E1 AES-CBC/HMAC storage encryption with durable, authenticated R001..RZZZ generations.
 * The legacy manager is read-only after activation. Flight rollback never rolls back the format.
 *
 * [backend] and [coordinator] must describe the same registry. Preparations run outside the catalog
 * mutex and usage fence; only activation is exclusive. A caller-held usage transaction cannot
 * rotate: if the clock crosses hard expiry inside it, encryption fails closed and must be retried
 * in a new transaction. Decryption remains available regardless of clock or flight.
 */
open class VersionedStorageEncryptionManager(
    private val legacyManager: StorageEncryptionManager,
    private val backend: StorageKeyRegistryBackend,
    private val coordinator: StorageKeyRegistryCoordinator,
    private val enabled: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val policy: StorageKeyRotationPolicy = StorageKeyRotationPolicy()
) : StorageEncryptionManager(), StorageKeyRotationControl {

    override val isActivated: Boolean
        get() = currentGeneration() != null

    override fun currentGeneration(): Long? = guarded {
        coordinator.catalog { backend.readCatalog().state.activeGeneration }
    }

    override fun diagnostics(): StorageKeyRotationDiagnostics = guarded {
        coordinator.catalog {
            val state = backend.readCatalog().state
            val active = state.activeGeneration
            val created = active?.let { state.keys[it]?.createdAtEpochMillis }
            val now = clock()
            val valid = now > 0 && created != null && now >= created &&
                now >= (state.lastObservedAtEpochMillis ?: created)
            val age = if (valid) now - requireNotNull(created) else null
            val due = if (valid) {
                val decision = policy.evaluate(state, requireNotNull(active), now)
                decision == StorageKeyRotationPolicy.Decision.ROTATION_RECOMMENDED ||
                    decision == StorageKeyRotationPolicy.Decision.EXPIRED
            } else false
            StorageKeyRotationDiagnostics(age, state.keys.size, due)
        }
    }

    override fun ciphertextGeneration(ciphertext: ByteArray): Long? = guarded {
        parse(ciphertext)?.second?.also { generation ->
            coordinator.catalog {
                if (generation !in backend.readCatalog().state.keys) {
                    fail("Storage key is not retained.", StorageKeyRotationErrorCode.GENERATION_MISSING)
                }
            }
        }
    }

    override fun <T> withKeyUsage(block: () -> T): T {
        // Reads must remain possible with an invalid clock, expired key or unavailable Keystore.
        // Writing storage transactions must instead use withEncryptionKeyUsage.
        return guarded { coordinator.shared(block) }
    }

    override fun <T> withExclusiveKeyUsage(block: () -> T): T =
        guarded { coordinator.exclusive(block) }

    override fun <T> withEncryptionKeyUsage(block: () -> T): T =
        guarded { encryptionLease(block) }

    private fun <T> encryptionLease(block: () -> T): T {
        if (coordinator.hasUsage) {
            selectEncryptionGeneration()
            return coordinator.shared(block)
        }
        while (true) {
            ensureWritable()
            val result = coordinator.shared {
                try {
                    selectEncryptionGeneration()
                } catch (e: ClientException) {
                    if (e.errorCode == StorageKeyRotationErrorCode.EXPIRED ||
                        e.errorCode == StorageKeyRotationErrorCode.ACTIVATION_REQUIRED) {
                        return@shared LeaseResult.Retry
                    }
                    throw e
                }
                // Deliberately outside the catch: no exception from the block can trigger replay.
                LeaseResult.Value(block())
            }
            if (result is LeaseResult.Value) return result.value
        }
    }

    override fun prepareForEncryption() = guarded { ensureWritable() }

    @Throws(ClientException::class)
    override fun encrypt(plaintext: ByteArray): ByteArray = guarded {
        if (!coordinator.hasUsage) ensureWritable()
        coordinator.shared { super.encrypt(plaintext) }
    }

    @Throws(ClientException::class)
    override fun decrypt(cipherText: ByteArray): ByteArray = guarded {
        coordinator.shared {
            val parsed = parse(cipherText)
            if (parsed?.second == null) {
                legacyManager.decrypt(cipherText)
            } else {
                // Bypass the base multi-key fallback, which logs aliases and key fingerprints.
                decryptWithSecretKey(parsed.first, provider(requireNotNull(parsed.second)))
            }
        }
    }

    override fun getKeyProviderForEncryption(): ISecretKeyProvider = guarded {
        val generation = selectEncryptionGeneration()
        if (generation == null) legacyManager.getKeyProviderForEncryption() else provider(generation)
    }

    private fun selectEncryptionGeneration(): Long? = coordinator.catalog {
        val catalog = backend.readCatalog()
        val active = catalog.state.activeGeneration
        if (active == null) {
            if (enabled()) {
                fail("Storage key activation required.", StorageKeyRotationErrorCode.ACTIVATION_REQUIRED)
            }
            return@catalog null
        }
        val now = checkedTime(catalog.state)
        val observed = catalog.state.planTimeObservation(catalog.state.revision, now)
        if (observed !== catalog.state) backend.writeCatalog(catalog.copy(state = observed))
        when (policy.evaluate(observed, active, now)) {
            StorageKeyRotationPolicy.Decision.EXPIRED ->
                fail("Storage key replacement required.", StorageKeyRotationErrorCode.EXPIRED)
            StorageKeyRotationPolicy.Decision.UNKNOWN_CREATION_TIME ->
                fail("Storage key age is unknown.", StorageKeyRotationErrorCode.UNKNOWN_CREATION_TIME)
            StorageKeyRotationPolicy.Decision.CLOCK_ROLLBACK ->
                fail("Storage key clock is invalid.", StorageKeyRotationErrorCode.CLOCK_INVALID)
            StorageKeyRotationPolicy.Decision.DECRYPT_ONLY -> fail("Storage key is not active.")
            else -> Unit
        }
        active
    }

    override fun getKeyProviderForDecryption(cipherText: ByteArray): List<ISecretKeyProvider> =
        guarded {
            val generation = ciphertextGeneration(cipherText)
            if (generation == null) legacyManager.getKeyProviderForDecryption(cipherText)
            else listOf(provider(generation))
        }

    override fun rotateIfDue(): Boolean = guarded { rotate(recommended = true) }

    private fun ensureWritable() {
        rotate(recommended = false)
    }

    private fun rotate(recommended: Boolean): Boolean {
        if (coordinator.hasUsage) fail("Rotation cannot upgrade a storage usage lease.")
        val reservation = coordinator.catalog {
            val catalog = backend.readCatalog()
            if (catalog.state.activeGeneration == null && !enabled()) return@catalog null
            val now = checkedTime(catalog.state)
            val observed = catalog.state.planTimeObservation(catalog.state.revision, now)
            val updated = catalog.copy(state = observed)
            if (observed !== catalog.state) backend.writeCatalog(updated)
            val active = observed.activeGeneration
            val decision = active?.let { policy.evaluate(observed, it, now) }
            if (decision == StorageKeyRotationPolicy.Decision.UNKNOWN_CREATION_TIME) {
                fail("Storage key age is unknown.", StorageKeyRotationErrorCode.UNKNOWN_CREATION_TIME)
            }
            if (decision == StorageKeyRotationPolicy.Decision.CURRENT ||
                (!recommended && decision == StorageKeyRotationPolicy.Decision.ROTATION_RECOMMENDED) ||
                (recommended && !enabled() && decision?.permitsEncryption == true)) {
                return@catalog null
            }
            if (catalog.reservedThrough == StorageKeyCatalog.MAX_GENERATION) {
                fail("Storage key generation space exhausted.")
            }
            val generation = catalog.reservedThrough + 1
            backend.writeCatalog(updated.copy(reservedThrough = generation))
            Reservation(generation, now, active, decision == StorageKeyRotationPolicy.Decision.EXPIRED)
        } ?: return false

        // A missing/unusable active key is not permission to mint replacement material.
        // Validate only when replacing, avoiding a second Keystore unwrap on every ordinary write.
        val stillCurrent = coordinator.shared {
            val active = coordinator.catalog { backend.readCatalog().state.activeGeneration }
            if (active != reservation.previous) false else {
                if (active != null) backend.readKey(active)
                true
            }
        }
        if (!stillCurrent) return false
        try {
            coordinator.preparation { backend.prepareKey(reservation.generation) }
            // Reread from durable storage, not the generator's in-memory key.
            backend.readKey(reservation.generation)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (reservation.mandatory) {
                fail("Mandatory storage key replacement failed.", StorageKeyRotationErrorCode.EXPIRED)
            }
            throw e
        }
        return coordinator.exclusive {
            coordinator.catalog {
                val catalog = backend.readCatalog()
                if (catalog.state.activeGeneration != reservation.previous) return@catalog false
                val now = checkedTime(catalog.state)
                val activated = catalog.state.planActivation(
                    catalog.state.revision,
                    StorageKeyRotationState.KeyMetadata(reservation.generation, reservation.created),
                    now,
                    policy
                )
                backend.writeCatalog(catalog.copy(state = activated))
                val verified = backend.readCatalog()
                if (verified.state.activeGeneration != reservation.generation) {
                    fail("Storage key activation verification failed.")
                }
                true
            }
        }
    }

    override fun retireUnreferenced(scan: () -> Set<Long>?): Int = guarded {
        coordinator.exclusive {
            val referenced = try {
                scan()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: return@exclusive 0
            val retired = coordinator.catalog {
                val catalog = backend.readCatalog()
                val removed = catalog.state.keys.keys.filter {
                    it != catalog.state.activeGeneration && it !in referenced
                }
                if (removed.isEmpty()) return@catalog emptyList<Long>()
                if (catalog.state.revision == Long.MAX_VALUE) fail("Storage key revision exhausted.")
                val retained = StorageKeyRotationState(
                    catalog.state.revision + 1,
                    catalog.state.activeGeneration,
                    catalog.state.lastObservedAtEpochMillis,
                    catalog.state.keys.values.filter { it.generation !in removed }
                )
                // Unlist first. A failed delete leaves an unreachable file, never a dangling key.
                backend.writeCatalog(catalog.copy(state = retained))
                removed
            }
            var deleted = 0
            retired.forEach {
                try {
                    backend.deleteKey(it)
                    deleted++
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Catalog remains committed; identifiers are never reused.
                }
            }
            deleted
        }
    }

    private fun provider(generation: Long): ISecretKeyProvider {
        coordinator.catalog {
            if (generation !in backend.readCatalog().state.keys) {
                fail("Storage key is not retained.", StorageKeyRotationErrorCode.GENERATION_MISSING)
            }
        }
        val loaded = backend.readKey(generation)
        return object : ISecretKeyProvider {
            override val alias = "rotating-storage"
            override val keyTypeIdentifier =
                "R" + generation.toString(36).uppercase(Locale.ROOT).padStart(3, '0')
            override val cipherTransformation = "AES/CBC/PKCS5Padding"
            override val key = loaded
        }
    }

    private fun checkedTime(state: StorageKeyRotationState): Long {
        val now = clock()
        if (now <= 0 || now < (state.lastObservedAtEpochMillis ?: 0)) {
            fail("Storage key clock is invalid.", StorageKeyRotationErrorCode.CLOCK_INVALID)
        }
        return now
    }

    private fun parse(ciphertext: ByteArray): Pair<ByteArray, Long?>? {
        if (ciphertext.size < 3 || ciphertext[0] != 'c'.code.toByte() ||
            ciphertext[1] != 'E'.code.toByte() || ciphertext[2] != '1'.code.toByte()) {
            return null
        }
        try {
            val encoded = ciphertext.copyOfRange(3, ciphertext.size)
            val decoded = Base64Util.decode(encoded, Base64Flags.DEFAULT)
            if (decoded.size < 68 || (decoded.size - 52) % 16 != 0 ||
                !Base64Util.encode(decoded, Base64Flags.NO_WRAP).contentEquals(encoded)) {
                malformed()
            }
            val identifier = String(decoded, 0, 4, Charsets.US_ASCII)
            if (!identifier.all { it in 'A'..'Z' || it in '0'..'9' }) malformed()
            if (identifier[0] != 'R') return decoded to null
            val generation = identifier.substring(1).toLong(36)
            if (generation !in 1..StorageKeyCatalog.MAX_GENERATION) malformed()
            return decoded to generation
        } catch (_: IllegalArgumentException) {
            malformed()
        }
    }

    private fun malformed(): Nothing =
        throw ClientException(ClientException.DATA_MALFORMED, "Malformed storage ciphertext.")

    private fun fail(
        message: String,
        code: String = StorageKeyRotationErrorCode.REGISTRY_FAILURE
    ): Nothing = throw ClientException(code, message)

    private data class Reservation(
        val generation: Long,
        val created: Long,
        val previous: Long?,
        val mandatory: Boolean
    )

    private sealed class LeaseResult<out T> {
        data class Value<T>(val value: T) : LeaseResult<T>()
        object Retry : LeaseResult<Nothing>()
    }

    private fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ClientException) {
        // Do not propagate provider-specific paths, aliases or nested raw crypto exceptions.
        throw ClientException(e.errorCode, "Storage key operation failed.")
    } catch (_: Exception) {
        fail("Storage key operation failed.")
    }
}
