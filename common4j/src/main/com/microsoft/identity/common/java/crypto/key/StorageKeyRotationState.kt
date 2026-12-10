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

import java.util.Collections

/**
 * Immutable metadata for planning storage-key activation. Contains no key material.
 *
 * This is not a registry implementation: planned states have no effect until committed by a
 * durable, cross-process compare-and-set against [revision]. The storage adapter must verify the
 * candidate's persisted key material before committing activation. An in-memory revision check
 * alone does not provide synchronization, crash safety or protection from stale cached state.
 *
 * No age-based deletion operation is provided. Retirement needs a separate proof covering durable
 * ciphertext, recovery paths, readers and pending writes.
 *
 * @property revision Revision of this snapshot; every changed snapshot increments it.
 * @property activeGeneration The sole generation eligible for encryption, or null before activation.
 * @property lastObservedAtEpochMillis Persisted high-water mark for wall-clock observations, or null
 * if there has been no observation. This is not a trusted source of elapsed time.
 * @param retainedKeys Metadata for all retained keys, including decrypt-only keys.
 */
class StorageKeyRotationState(
    val revision: Long = 0,
    val activeGeneration: Long? = null,
    val lastObservedAtEpochMillis: Long? = null,
    retainedKeys: Collection<KeyMetadata> = emptyList()
) {
    /**
     * Metadata for one immutable key generation.
     *
     * Generation numbers are never reused. Creation time belongs to the underlying key, not the
     * wrapping key, metadata file or first process that observed it. Null preserves unknown age.
     *
     * @property generation Positive identifier, independent of the eventual ciphertext encoding.
     * @property createdAtEpochMillis Verified creation time, or null for unknown-age legacy keys.
     */
    data class KeyMetadata(val generation: Long, val createdAtEpochMillis: Long?) {
        init {
            require(generation > 0) { "Key generation must be positive." }
            require(createdAtEpochMillis == null || createdAtEpochMillis >= 0) {
                "Key creation time must not be negative."
            }
        }
    }

    /** Defensive, unmodifiable copy of the metadata needed to locate retained decryption keys. */
    val keys: Map<Long, KeyMetadata> =
        Collections.unmodifiableMap(retainedKeys.associateBy { it.generation })

    init {
        require(revision >= 0) { "State revision must not be negative." }
        require(lastObservedAtEpochMillis == null || lastObservedAtEpochMillis >= 0) {
            "Observed time must not be negative."
        }
        require(keys.size == retainedKeys.size) { "Key generations must be unique." }
        require(activeGeneration == null || keys.containsKey(activeGeneration)) {
            "Active key generation must be retained."
        }
    }

    /**
     * Plans activation of a freshly prepared generation, retaining every previous key for reads.
     *
     * The candidate must be below the recommended rotation age. Failed validation leaves this
     * snapshot unchanged. The caller must persist and verify the actual key, then atomically commit
     * the returned snapshot only if the durable revision still equals [expectedRevision].
     *
     * @throws IllegalStateException If the revision is stale or exhausted, or the candidate is not
     * eligible. These failures must not be converted into fallback encryption with an expired key.
     * @throws IllegalArgumentException If the generation is reused/out of order or time is negative.
     */
    fun planActivation(
        expectedRevision: Long,
        candidate: KeyMetadata,
        nowEpochMillis: Long,
        policy: StorageKeyRotationPolicy
    ): StorageKeyRotationState {
        check(revision == expectedRevision) { "Key rotation state revision changed." }
        require(nowEpochMillis >= 0) { "Current time must not be negative." }
        require(candidate.generation > (keys.keys.maxOrNull() ?: 0)) {
            "New key generation must exceed all retained generations."
        }
        val planned = StorageKeyRotationState(
            revision = nextRevision(),
            activeGeneration = candidate.generation,
            lastObservedAtEpochMillis = maxOf(nowEpochMillis, lastObservedAtEpochMillis ?: 0),
            retainedKeys = keys.values + candidate
        )
        check(policy.evaluate(planned, candidate.generation, nowEpochMillis) ==
            StorageKeyRotationPolicy.Decision.CURRENT) {
            "Candidate key is not eligible for activation."
        }
        return planned
    }

    /**
     * Plans a monotonic time observation without changing key ages or active status.
     *
     * Older observations cannot lower the high-water mark. The caller must commit a changed snapshot
     * with the same cross-process compare-and-set as activation; otherwise it is not durable evidence.
     *
     * @throws IllegalArgumentException If time is negative.
     * @throws IllegalStateException If the revision is stale or exhausted.
     */
    fun planTimeObservation(expectedRevision: Long, nowEpochMillis: Long): StorageKeyRotationState {
        check(revision == expectedRevision) { "Key rotation state revision changed." }
        require(nowEpochMillis >= 0) { "Current time must not be negative." }
        if (lastObservedAtEpochMillis != null && nowEpochMillis <= lastObservedAtEpochMillis) {
            return this
        }
        return StorageKeyRotationState(
            revision = nextRevision(),
            activeGeneration = activeGeneration,
            lastObservedAtEpochMillis = nowEpochMillis,
            retainedKeys = keys.values
        )
    }

    private fun nextRevision(): Long {
        check(revision < Long.MAX_VALUE) { "Key rotation state revision exhausted." }
        return revision + 1
    }
}
