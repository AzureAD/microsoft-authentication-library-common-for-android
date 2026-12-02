// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.storage

import com.microsoft.identity.common.java.crypto.IKeyAccessor
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.interfaces.INameValueStorage
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.*

class EncryptedNameValueStorageTest {
    private val raw = mock<INameValueStorage<String>>()
    private val crypto = mock<IKeyAccessor>()
    private val storage = EncryptedNameValueStorage(raw, crypto, IGenericTypeStringAdapter.LongStringAdapter)

    @Test
    fun writesAdaptedValueOnlyAfterEncryption() {
        whenever(crypto.encrypt(any())).thenAnswer {
            assertEquals("42", String(it.getArgument<ByteArray>(0), Charsets.UTF_8))
            "ciphertext".toByteArray(Charsets.UTF_8)
        }
        storage.put("count", 42L)
        verify(raw).put("count", "ciphertext")
        verify(raw, never()).put("count", "42")
    }

    @Test
    fun nullValueIsPersistedWithoutEncryption() {
        storage.put("count", null)
        verify(raw).put("count", null)
        verifyNoInteractions(crypto)
    }

    @Test
    fun encryptionFailureNeverPersistsPlaintext() {
        whenever(crypto.encrypt(any())).thenThrow(ClientException("encryption-failed", "Synthetic failure"))
        storage.put("count", 42L)
        verify(raw).put("count", null)
        verify(raw, never()).put("count", "42")
    }

    @Test
    fun readsDecryptBeforeAdaptingToRequestedType() {
        whenever(raw.get("count")).thenReturn("ciphertext")
        whenever(crypto.decrypt(any())).thenAnswer {
            assertEquals("ciphertext", String(it.getArgument<ByteArray>(0), Charsets.UTF_8))
            "9223372036854775807".toByteArray(Charsets.UTF_8)
        }
        assertEquals(Long.MAX_VALUE, storage.get("count"))
    }

    @Test
    fun missingOrEmptyEntriesAreRemovedWithoutDecrypting() {
        whenever(raw.get("missing")).thenReturn(null)
        whenever(raw.get("empty")).thenReturn("")
        assertNull(storage.get("missing"))
        assertNull(storage.get("empty"))
        verify(raw).remove("missing")
        verify(raw).remove("empty")
        verifyNoInteractions(crypto)
    }

    @Test
    fun decryptionFailureReturnsNoValueWithoutDeletingRecoverableData() {
        whenever(raw.get("count")).thenReturn("ciphertext")
        whenever(crypto.decrypt(any())).thenThrow(ClientException("key-unavailable", "Synthetic failure"))
        assertNull(storage.get("count"))
        verify(raw, never()).remove(any())
    }

    @Test
    fun bulkReadsOmitUndecryptableEntriesAndKeepValidTypedValues() {
        whenever(raw.getAll()).thenReturn(mapOf("valid" to "good", "broken" to "bad", "empty" to ""))
        whenever(raw.get("valid")).thenReturn("good")
        whenever(raw.get("broken")).thenReturn("bad")
        whenever(raw.get("empty")).thenReturn("")
        whenever(crypto.decrypt(any())).thenAnswer {
            if (String(it.getArgument<ByteArray>(0), Charsets.UTF_8) == "bad") {
                throw ClientException("bad-ciphertext", "Synthetic failure")
            }
            "17".toByteArray(Charsets.UTF_8)
        }
        assertEquals(mapOf("valid" to 17L), storage.getAll())
        verify(raw).remove("empty")
        verify(raw, never()).remove("broken")
    }

    @Test
    fun keyFilterReturnsOnlyMatchingDecryptedEntries() {
        whenever(raw.getAll()).thenReturn(mapOf("selected:one" to "a", "other" to "b"))
        whenever(raw.get(any())).thenReturn("encrypted")
        whenever(crypto.decrypt(any())).thenReturn("7".toByteArray(Charsets.UTF_8))
        val entries = storage.getAllFilteredByKey { it.startsWith("selected:") }.asSequence().toList()
        assertEquals(1, entries.size)
        assertEquals("selected:one", entries.single().key)
        assertEquals(7L, entries.single().value)
    }

    @Test
    fun removingAndClearingNeverReadOrDecryptValues() {
        storage.remove("count")
        storage.clear()
        verify(raw).remove("count")
        verify(raw).clear()
        verifyNoInteractions(crypto)
    }
}
