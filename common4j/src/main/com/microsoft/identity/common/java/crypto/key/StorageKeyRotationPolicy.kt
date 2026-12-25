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

import java.util.concurrent.TimeUnit

/**
 * Evaluates storage-key encryption eligibility without loading, generating or deleting keys.
 *
 * This opt-in policy does not schedule rotation or authorize a storage commit. The caller must
 * evaluate the current, coordinated state before encryption and durably retain time observations.
 * A persisted high-water mark detects observed clock rollback; it is not a trusted clock and cannot
 * detect clock changes that occurred entirely while the application was stopped.
 *
 * Defaults use conservative fixed-day durations (365 and 1095 days), not calendar-year arithmetic.
 *
 * @param recommendedLifetimeMillis Age at which replacement should be scheduled.
 * @param maximumLifetimeMillis Age at which the key must stop encrypting new data. May shorten, but
 * must not exceed, the 1095-day ceiling.
 */
class StorageKeyRotationPolicy(
    private val recommendedLifetimeMillis: Long = TimeUnit.DAYS.toMillis(365),
    private val maximumLifetimeMillis: Long = MAXIMUM_LIFETIME_MILLIS
) {
    init {
        require(recommendedLifetimeMillis > 0) { "Recommended key lifetime must be positive." }
        require(maximumLifetimeMillis >= recommendedLifetimeMillis) {
            "Maximum key lifetime must not be shorter than the recommended lifetime."
        }
        require(maximumLifetimeMillis <= MAXIMUM_LIFETIME_MILLIS) {
            "Maximum key lifetime must not exceed 1095 days."
        }
    }

    /**
     * An encryption decision, never a decryption or key-deletion decision.
     *
     * @property permitsEncryption Whether age and active status permit encryption. Other key,
     * storage and concurrency checks are still required.
     */
    enum class Decision(val permitsEncryption: Boolean) {
        /** The active key has not reached the recommended rotation age. */
        CURRENT(true),

        /** Schedule replacement; the active key can still encrypt below the maximum age. */
        ROTATION_RECOMMENDED(true),

        /** An eligible replacement is required before encryption; retain this key for reads. */
        EXPIRED(false),

        /** The key has been superseded and is only eligible for decryption. */
        DECRYPT_ONLY(false),

        /** No verified creation timestamp exists; do not assign a new age to the existing key. */
        UNKNOWN_CREATION_TIME(false),

        /** Time moved backwards or predates key creation; encryption eligibility is unproven. */
        CLOCK_ROLLBACK(false)
    }

    /**
     * Checks a retained key against the active generation and the latest observed time.
     *
     * All times are non-negative epoch milliseconds. Expiry is inclusive. Once the persisted
     * high-water mark proves expiry, rolling the wall clock back cannot make that key eligible.
     * A rollback below the ceiling also blocks encryption rather than freezing the key's age.
     *
     * @throws IllegalArgumentException If a timestamp is negative or the generation is absent.
     */
    fun evaluate(
        state: StorageKeyRotationState,
        generation: Long,
        nowEpochMillis: Long
    ): Decision {
        require(nowEpochMillis >= 0) { "Current time must not be negative." }
        val key = requireNotNull(state.keys[generation]) { "Key generation is not retained." }
        if (generation != state.activeGeneration) {
            return Decision.DECRYPT_ONLY
        }
        val createdAt = key.createdAtEpochMillis ?: return Decision.UNKNOWN_CREATION_TIME
        val observedAt = maxOf(nowEpochMillis, state.lastObservedAtEpochMillis ?: createdAt)
        // Compare by subtraction only after ordering, avoiding overflow near Long.MAX_VALUE.
        if (observedAt >= createdAt && observedAt - createdAt >= maximumLifetimeMillis) {
            return Decision.EXPIRED
        }
        if (nowEpochMillis < createdAt || nowEpochMillis < observedAt) {
            return Decision.CLOCK_ROLLBACK
        }
        return if (nowEpochMillis - createdAt >= recommendedLifetimeMillis) {
            Decision.ROTATION_RECOMMENDED
        } else {
            Decision.CURRENT
        }
    }

    private companion object {
        val MAXIMUM_LIFETIME_MILLIS: Long = TimeUnit.DAYS.toMillis(1095)
    }
}
