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

import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationPolicy.Decision
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationState.KeyMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Boundary and clock-behavior tests without real clocks, sleeps or key material. */
class StorageKeyRotationPolicyTest {
    private val policy = StorageKeyRotationPolicy()
    private val createdAt = 1_700_000_000_000L
    private val year = TimeUnit.DAYS.toMillis(365)

    @Test
    fun recommendsRotationAtOneYearAndBlocksEncryptionAtThreeYears() {
        val state = state()
        val cases = listOf(
            0L to Decision.CURRENT,
            year - 1 to Decision.CURRENT,
            year to Decision.ROTATION_RECOMMENDED,
            3 * year - 1 to Decision.ROTATION_RECOMMENDED,
            3 * year to Decision.EXPIRED,
            4 * year to Decision.EXPIRED
        )

        for ((age, expected) in cases) {
            val actual = policy.evaluate(state, 1, createdAt + age)
            assertEquals("Age in milliseconds: $age", expected, actual)
            assertEquals(age < 3 * year, actual.permitsEncryption)
        }
    }

    @Test
    fun expiryWinsWhenRecommendedAndMaximumLifetimesCoincide() {
        val policy = StorageKeyRotationPolicy(year, year)

        assertEquals(Decision.CURRENT, policy.evaluate(state(), 1, createdAt + year - 1))
        assertEquals(Decision.EXPIRED, policy.evaluate(state(), 1, createdAt + year))
    }

    @Test
    fun unknownLegacyAgeDoesNotBecomeFreshWhenFirstObserved() {
        val state = state(created = null)
            .planTimeObservation(0, createdAt)
            .planTimeObservation(1, createdAt + year)

        val decision = policy.evaluate(state, 1, createdAt + year)

        assertEquals(Decision.UNKNOWN_CREATION_TIME, decision)
        assertFalse(decision.permitsEncryption)
        assertEquals(null, state.keys.getValue(1).createdAtEpochMillis)
    }

    @Test
    fun futureCreationTimeBlocksEncryptionWithoutTreatingNegativeAgeAsFresh() {
        val decision = policy.evaluate(state(), 1, createdAt - 1)

        assertEquals(Decision.CLOCK_ROLLBACK, decision)
        assertFalse(decision.permitsEncryption)
    }

    @Test
    fun clockRollbackBelowMaximumAgeBlocksRatherThanFreezingAge() {
        val state = state().planTimeObservation(0, createdAt + year)

        val decision = policy.evaluate(state, 1, createdAt + year - 1)

        assertEquals(Decision.CLOCK_ROLLBACK, decision)
        assertFalse(decision.permitsEncryption)
    }

    @Test
    fun observedExpiryCannotBeUndoneByClockRollbackOrSnapshotReconstruction() {
        val observed = state().planTimeObservation(0, createdAt + 3 * year)
        val reconstructed = StorageKeyRotationState(
            revision = observed.revision,
            activeGeneration = observed.activeGeneration,
            lastObservedAtEpochMillis = observed.lastObservedAtEpochMillis,
            retainedKeys = observed.keys.values
        )

        assertEquals(Decision.EXPIRED, policy.evaluate(reconstructed, 1, createdAt))
        assertEquals(Decision.EXPIRED, policy.evaluate(reconstructed, 1, 0))
        assertEquals(setOf(1L), reconstructed.keys.keys)
    }

    @Test
    fun supersededKeysNeverRegainEncryptionEligibilityRegardlessOfAge() {
        val state = StorageKeyRotationState(
            activeGeneration = 2,
            retainedKeys = listOf(KeyMetadata(1, createdAt), KeyMetadata(2, createdAt))
        )

        for (now in listOf(createdAt, createdAt + 4 * year)) {
            val decision = policy.evaluate(state, 1, now)
            assertEquals(Decision.DECRYPT_ONLY, decision)
            assertFalse(decision.permitsEncryption)
        }
        assertEquals(setOf(1L, 2L), state.keys.keys)
    }

    @Test
    fun extendedOfflineGapStillRequiresReplacementAtNextEvaluation() {
        assertEquals(Decision.EXPIRED, policy.evaluate(state(), 1, createdAt + 10 * year))
    }

    @Test
    fun largeEpochValuesDoNotOverflowIntoAnEligibleAge() {
        assertEquals(Decision.EXPIRED, policy.evaluate(state(created = 0), 1, Long.MAX_VALUE))
        assertEquals(
            Decision.CURRENT,
            policy.evaluate(state(created = Long.MAX_VALUE - 1), 1, Long.MAX_VALUE)
        )
    }

    @Test
    fun absentGenerationAndInvalidTimeAreNotTreatedAsEligible() {
        assertThrows(IllegalArgumentException::class.java) {
            policy.evaluate(state(), 2, createdAt)
        }
        assertThrows(IllegalArgumentException::class.java) {
            policy.evaluate(state(), 1, -1)
        }
    }

    @Test
    fun invalidLifetimeConfigurationIsRejected() {
        for ((recommended, maximum) in listOf(
            0L to 1L,
            -1L to 1L,
            2L to 1L,
            year to 3 * year + 1,
            year to Long.MAX_VALUE
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                StorageKeyRotationPolicy(recommended, maximum)
            }
        }
    }

    private fun state(created: Long? = createdAt) = StorageKeyRotationState(
        activeGeneration = 1,
        retainedKeys = listOf(KeyMetadata(1, created))
    )
}
