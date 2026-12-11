// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.util

import com.microsoft.identity.common.java.cache.IMultiTypeNameValueStorage
import com.microsoft.identity.common.java.util.ported.Predicate
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.*
import java.util.NoSuchElementException

/** Covers typed numeric persistence and lazy filtering of mixed-type preference entries. */
class LongStorageIterationContractTest {
    private val backing = mock<IMultiTypeNameValueStorage>()
    private val storage = SharedPreferenceLongStorage(backing)

    @Test
    fun allValuesIncludeSignedLimitsAndSkipNonLongEntries() {
        whenever(backing.all).thenReturn(linkedMapOf(
            "zero" to "0", "min" to Long.MIN_VALUE.toString(), "max" to Long.MAX_VALUE.toString(),
            "text" to "synthetic", "overflow" to "9223372036854775808", "decimal" to "1.5"))
        assertEquals(mapOf("zero" to 0L, "min" to Long.MIN_VALUE, "max" to Long.MAX_VALUE), storage.all)
    }

    @Test
    fun filteredIteratorSkipsInvalidEntriesAndHasNextDoesNotConsumeCachedValue() {
        val filter = Predicate<String> { it.startsWith("keep") }
        val values = linkedMapOf("keep-invalid" to "text", "keep-first" to "5", "keep-last" to "-7",
            "keep-trailing" to "not-a-number")
        whenever(backing.getAllFilteredByKey(filter)).thenReturn(values.entries.iterator())
        val iterator = storage.getAllFilteredByKey(filter)
        assertTrue(iterator.hasNext())
        assertTrue(iterator.hasNext())
        assertEquals("keep-first" to 5L, iterator.next().let { it.key to it.value })
        assertEquals("keep-last" to -7L, iterator.next().let { it.key to it.value })
        assertFalse(iterator.hasNext())
        assertFalse(iterator.hasNext())
        assertThrows(NoSuchElementException::class.java) { iterator.next() }
        verify(backing).getAllFilteredByKey(filter)
    }

    @Test
    fun iteratorWithNoNumericEntriesIsImmediatelyExhausted() {
        whenever(backing.getAllFilteredByKey(any())).thenAnswer {
            mapOf("invalid" to "synthetic").entries.iterator()
        }
        val iterator = storage.getAllFilteredByKey { true }
        assertFalse(iterator.hasNext())
        assertThrows(NoSuchElementException::class.java) { iterator.next() }
    }

    @Test
    fun iteratorDisallowsRemovalWithoutMutatingBackingStore() {
        whenever(backing.getAllFilteredByKey(any())).thenAnswer { emptyMap<String, String>().entries.iterator() }
        val iterator = storage.getAllFilteredByKey { true }
        assertThrows(UnsupportedOperationException::class.java) { iterator.remove() }
        verify(backing, never()).remove(any())
    }

    @Test
    fun nullWriteRemovesValueWhileLongWriteUsesTypedStorage() {
        storage.put("counter", 42L)
        storage.put("counter", null)
        inOrder(backing) {
            verify(backing).putLong("counter", 42L)
            verify(backing).putString("counter", null)
        }
    }
}
