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
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

/** Tests metadata plans only, not key persistence or cross-process compare-and-set. */
class StorageKeyRotationStateTest {
    private val policy = StorageKeyRotationPolicy(100, 300)
    private val originalKey = KeyMetadata(1, 1000)

    @Test
    fun activationPlanRetainsOldKeysAndDoesNotMutateTheCurrentSnapshot() {
        val original = initialState()
        val first = original.planActivation(0, KeyMetadata(2, 1100), 1100, policy)
        val second = first.planActivation(1, KeyMetadata(3, 1500), 1500, policy)

        assertEquals(1L, original.activeGeneration)
        assertEquals(setOf(1L), original.keys.keys)
        assertEquals(3L, second.activeGeneration)
        assertEquals(2L, second.revision)
        assertEquals(setOf(1L, 2L, 3L), second.keys.keys)
        assertEquals(originalKey, second.keys[1])
        assertEquals(Decision.DECRYPT_ONLY, policy.evaluate(second, 1, 1500))
        assertEquals(Decision.DECRYPT_ONLY, policy.evaluate(second, 2, 1500))
        assertEquals(Decision.CURRENT, policy.evaluate(second, 3, 1500))
    }

    @Test
    fun firstActivationRecordsCreationAndObservationWithoutAnExistingKey() {
        val empty = StorageKeyRotationState()
        val planned = empty.planActivation(0, originalKey, 1000, policy)

        assertEquals(null, empty.activeGeneration)
        assertEquals(1L, planned.activeGeneration)
        assertEquals(1000L, planned.lastObservedAtEpochMillis)
        assertEquals(originalKey, planned.keys[1])
    }

    @Test
    fun staleRevisionCannotPlanActivationAgainstALaterSnapshot() {
        val newer = initialState().planTimeObservation(0, 1100)

        assertThrows(IllegalStateException::class.java) {
            newer.planActivation(0, KeyMetadata(2, 1100), 1100, policy)
        }
        assertEquals(1L, newer.activeGeneration)
        assertEquals(setOf(1L), newer.keys.keys)
    }

    @Test
    fun reusedOrOutOfOrderGenerationCannotOverwriteRetainedMetadata() {
        val state = initialState().planActivation(0, KeyMetadata(3, 1100), 1100, policy)

        for (generation in listOf(1L, 2L, 3L)) {
            assertThrows(IllegalArgumentException::class.java) {
                state.planActivation(1, KeyMetadata(generation, 1100), 1100, policy)
            }
        }
        assertEquals(originalKey, state.keys[1])
        assertEquals(setOf(1L, 3L), state.keys.keys)
    }

    @Test
    fun unknownFutureRecommendedAndExpiredCandidatesLeaveOriginalStateUnchanged() {
        val state = initialState()

        for (creationTime in listOf(null, 1101L, 1000L, 800L)) {
            assertThrows(IllegalStateException::class.java) {
                state.planActivation(0, KeyMetadata(2, creationTime), 1100, policy)
            }
        }
        assertEquals(0L, state.revision)
        assertEquals(1L, state.activeGeneration)
        assertEquals(mapOf(1L to originalKey), state.keys)
    }

    @Test
    fun activationCannotResetTheObservedClockToBypassRollback() {
        val state = initialState().planTimeObservation(0, 1200)

        assertThrows(IllegalStateException::class.java) {
            state.planActivation(1, KeyMetadata(2, 1100), 1100, policy)
        }
        assertEquals(1200L, state.lastObservedAtEpochMillis)
        assertEquals(1L, state.activeGeneration)
    }

    @Test
    fun observationNeverLowersHighWaterMarkOrChangesKeyCreationTime() {
        val original = initialState()
        val observed = original.planTimeObservation(0, 1400)

        assertEquals(1L, observed.revision)
        assertEquals(1400L, observed.lastObservedAtEpochMillis)
        assertSame(observed, observed.planTimeObservation(1, 1100))
        assertSame(observed, observed.planTimeObservation(1, 1400))
        assertEquals(original.keys, observed.keys)
        assertEquals(Decision.EXPIRED, policy.evaluate(observed, 1, 1100))
    }

    @Test
    fun staleTimeObservationIsRejectedEvenWhenItWouldNotAdvanceTheClock() {
        val state = initialState().planTimeObservation(0, 1100)

        assertThrows(IllegalStateException::class.java) {
            state.planTimeObservation(0, 1000)
        }
    }

    @Test
    fun callersCannotMutateRetainedKeysThroughInputOrExposedMap() {
        val input = mutableListOf(originalKey)
        val state = StorageKeyRotationState(activeGeneration = 1, retainedKeys = input)
        input.clear()

        assertEquals(mapOf(1L to originalKey), state.keys)
        assertThrows(UnsupportedOperationException::class.java) {
            (state.keys as MutableMap<Long, KeyMetadata>).clear()
        }
    }

    @Test
    fun malformedSnapshotsDoNotSilentlyChooseOrDropKeys() {
        assertThrows(IllegalArgumentException::class.java) {
            StorageKeyRotationState(activeGeneration = 2, retainedKeys = listOf(originalKey))
        }
        assertThrows(IllegalArgumentException::class.java) {
            StorageKeyRotationState(retainedKeys = listOf(originalKey, KeyMetadata(1, 2000)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            StorageKeyRotationState(revision = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            StorageKeyRotationState(lastObservedAtEpochMillis = -1)
        }
    }

    @Test
    fun invalidKeyMetadataAndObservationAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { KeyMetadata(0, 1000) }
        assertThrows(IllegalArgumentException::class.java) { KeyMetadata(1, -1) }
        assertThrows(IllegalArgumentException::class.java) {
            initialState().planTimeObservation(0, -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            initialState().planActivation(0, KeyMetadata(2, 0), -1, policy)
        }
    }

    @Test
    fun exhaustedRevisionCannotWrapAndPermitAStaleStateToMatch() {
        val state = StorageKeyRotationState(
            revision = Long.MAX_VALUE,
            activeGeneration = 1,
            retainedKeys = listOf(originalKey)
        )

        assertThrows(IllegalStateException::class.java) {
            state.planActivation(Long.MAX_VALUE, KeyMetadata(2, 1100), 1100, policy)
        }
        assertThrows(IllegalStateException::class.java) {
            state.planTimeObservation(Long.MAX_VALUE, 1100)
        }
    }

    private fun initialState() = StorageKeyRotationState(
        activeGeneration = 1,
        retainedKeys = listOf(originalKey)
    )
}
