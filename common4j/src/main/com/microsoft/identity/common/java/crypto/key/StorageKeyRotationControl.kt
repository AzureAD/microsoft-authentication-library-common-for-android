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
package com.microsoft.identity.common.java.crypto.key

import com.microsoft.identity.common.java.exception.ClientException

/**
 * App-private storage rotation. Never attach this contract to AccountManager storage.
 * All methods are blocking; callers must use a worker thread.
 */
interface StorageKeyRotationControl {
    /** Whether a generation has been durably activated, independent of flight state. */
    val isActivated: Boolean

    /** Prepares and activates a replacement if due. Call outside a usage transaction. */
    @Throws(ClientException::class)
    fun rotateIfDue(): Boolean

    /**
     * Prepares initial activation or a mandatory hard-expiry replacement before entering a writing
     * usage lease. Does not perform the recommended annual rotation. Never call under a lease.
     * Encryption still rechecks eligibility inside the lease and can fail if time advances.
     */
    @Throws(ClientException::class)
    fun prepareForEncryption()

    /** Returns the active generation, or null before activation. */
    @Throws(ClientException::class)
    fun currentGeneration(): Long?

    /** Captures aggregate metadata only. Emit telemetry after this method releases its locks. */
    @Throws(ClientException::class)
    fun diagnostics(): StorageKeyRotationDiagnostics

    /** Returns null for legacy data; malformed versioned data throws rather than falling back. */
    @Throws(ClientException::class)
    fun ciphertextGeneration(ciphertext: ByteArray): Long?

    /**
     * Pins retained keys across raw read/decrypt or encrypt/durable commit. Nested calls are safe.
     * The block must complete synchronously on this thread. Rotation cannot upgrade this lease.
     */
    @Throws(ClientException::class)
    fun <T> withKeyUsage(block: () -> T): T

    /**
     * Prepares first activation/mandatory replacement before taking a shared usage lease, then
     * revalidates eligibility before invoking [block]. Preparation may retry, but an invoked block
     * is NEVER replayed. Clock expiry inside the block fails encryption; retry after release.
     * Nested use validates only and cannot upgrade an enclosing shared/exclusive transaction.
     */
    @Throws(ClientException::class)
    fun <T> withEncryptionKeyUsage(block: () -> T): T

    /** Fences one-time storage cutover. Nested reads are safe; shared-to-exclusive upgrades fail. */
    @Throws(ClientException::class)
    fun <T> withExclusiveKeyUsage(block: () -> T): T

    /**
     * Runs an authoritative durable-storage scan under an exclusive usage fence, then retires
     * nonactive, unreferenced keys. A null result or scan exception retains all keys.
     */
    @Throws(ClientException::class)
    fun retireUnreferenced(scan: () -> Set<Long>?): Int
}

/** Aggregate diagnostics without identifiers or key material; null age means unproven clock/age. */
data class StorageKeyRotationDiagnostics(
    val activeKeyAgeMillis: Long?,
    val retainedKeyCount: Int,
    val recommendedRotationDue: Boolean
)

/** Bounded error categories suitable for summary telemetry; never emit exception messages. */
object StorageKeyRotationErrorCode {
    /** A nested writing transaction needs activation before acquiring its usage lease. */
    const val ACTIVATION_REQUIRED = "storage_key_activation_required"
    /** Mandatory replacement failed or encryption attempted with an expired key. */
    const val EXPIRED = "storage_key_expired"
    /** Key age cannot be established from persisted metadata. */
    const val UNKNOWN_CREATION_TIME = "storage_key_unknown_creation_time"
    /** Wall clock is invalid or below the persisted high-water mark. */
    const val CLOCK_INVALID = "storage_key_clock_invalid"
    /** Ciphertext references a generation not retained in the registry or absent on disk. */
    const val GENERATION_MISSING = "storage_key_generation_missing"
    /** Registry, wrapping, coordination or durability operation failed. */
    const val REGISTRY_FAILURE = "storage_key_registry_failure"
}
