// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.migration

import com.microsoft.identity.common.java.util.ported.InMemoryStorage
import com.microsoft.identity.common.migration.IMultiTypeNameValueStorageReencrypter.IStringDecrypter
import com.microsoft.identity.common.migration.IMultiTypeNameValueStorageReencrypter.IStringEncrypter
import com.microsoft.identity.common.migration.IMultiTypeNameValueStorageReencrypter.ReencryptionParams
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.*
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Covers migration persistence and the supported destructive/abort error policies. */
class DefaultStorageReencrypterContractTest {
    private val reencrypter = DefaultMultiTypeNameValueStorageReencrypter()
    private val storage = InMemoryStorage<String>()
    private val encrypt = IStringEncrypter { "new:$it" }
    private val decrypt = IStringDecrypter { it.removePrefix("old:") }

    @Test
    fun allEntriesAreDecryptedBeforeAnyReplacementIsEncrypted() {
        storage.put("first", "old:first-value")
        storage.put("second", "old:second-value")
        val events = mutableListOf<String>()
        val result = reencrypter.reencrypt(storage,
            { events.add("encrypt"); "new:$it" },
            { events.add("decrypt"); it.removePrefix("old:") },
            ReencryptionParams(false, false, false))

        assertEquals(listOf("decrypt", "decrypt", "encrypt", "encrypt"), events)
        assertEquals(mapOf("first" to "new:first-value", "second" to "new:second-value"), storage.all)
        assertEquals(2, result.countOfTotalRecords)
        assertEquals(0, result.countOfFailedRecords)
        assertTrue(result.failures.isEmpty())
    }

    @Test
    fun emptyStoreCompletesWithoutInvokingEitherCryptoBoundary() {
        val encrypter = mock<IStringEncrypter>()
        val decrypter = mock<IStringDecrypter>()

        val result = reencrypter.reencrypt(storage, encrypter, decrypter,
            ReencryptionParams(false, false, false))

        assertEquals(0, result.countOfTotalRecords)
        assertEquals(0, result.countOfFailedRecords)
        assertTrue(storage.all.isEmpty())
        verifyNoInteractions(encrypter, decrypter)
    }

    @Test
    fun decryptFailureCanPreserveUnreadableCiphertextWhileMigratingOtherEntries() {
        storage.put("bad", "unreadable")
        storage.put("good", "old:readable")
        val seen = mutableListOf<String>()
        val result = reencrypter.reencrypt(storage,
            { seen.add(it); "new:$it" },
            { if (it == "unreadable") throw IOException("synthetic corrupt data") else it.removePrefix("old:") },
            ReencryptionParams(false, false, false))

        assertEquals(mapOf("bad" to "unreadable", "good" to "new:readable"), storage.all)
        assertEquals(listOf("readable"), seen)
        assertEquals(2, result.countOfTotalRecords)
        assertEquals(1, result.countOfFailedRecords)
        assertEquals(mapOf("IOException::synthetic corrupt data" to 1), result.failures)
    }

    @Test
    fun decryptFailureCanEraseOnlyTheDamagedEntry() {
        storage.put("bad", "unreadable")
        storage.put("good", "old:readable")

        val result = reencrypter.reencrypt(storage, encrypt,
            { if (it == "unreadable") throw IOException("synthetic corrupt data") else it.removePrefix("old:") },
            ReencryptionParams(false, true, false))

        assertEquals(mapOf("good" to "new:readable"), storage.all)
        assertEquals(1, result.countOfFailedRecords)
    }

    @Test
    fun encryptFailureCanEraseOnlyTheFailedEntryWithoutWritingItsPlaintext() {
        storage.put("bad", "old:unencodable")
        storage.put("good", "old:readable")

        val result = reencrypter.reencrypt(storage,
            { if (it == "unencodable") throw IOException("synthetic encryption failure") else "new:$it" },
            decrypt, ReencryptionParams(false, true, false))

        assertEquals(mapOf("good" to "new:readable"), storage.all)
        assertEquals(1, result.countOfFailedRecords)
    }

    @Test
    fun abortDuringDecryptionDoesNotWriteAnyReplacement() {
        storage.put("first", "old:first-value")
        storage.put("second", "old:second-value")
        val before = storage.all.toMap()
        val encrypter = mock<IStringEncrypter>()

        val result = reencrypter.reencrypt(storage, encrypter,
            { throw IOException("synthetic decryption failure") },
            ReencryptionParams(true, false, false))

        assertEquals(before, storage.all)
        assertEquals(1, result.countOfFailedRecords)
        verifyNoInteractions(encrypter)
    }

    @Test
    fun abortDuringEncryptionLeavesAllOriginalCiphertextsIntact() {
        storage.put("first", "old:first-value")
        storage.put("second", "old:second-value")
        val before = storage.all.toMap()

        val result = reencrypter.reencrypt(storage,
            { throw IOException("synthetic encryption failure") },
            decrypt, ReencryptionParams(true, false, false))

        assertEquals(before, storage.all)
        assertEquals(1, result.countOfFailedRecords)
    }

    @Test
    fun eraseAllOnDecryptionErrorClearsStoreWithoutInvokingEncryption() {
        storage.put("first", "old:first-value")
        storage.put("second", "old:second-value")
        val encrypter = mock<IStringEncrypter>()

        val result = reencrypter.reencrypt(storage, encrypter,
            { throw IOException("synthetic decryption failure") },
            ReencryptionParams(false, false, true))

        assertTrue(storage.all.isEmpty())
        assertEquals(2, result.countOfTotalRecords)
        assertEquals(1, result.countOfFailedRecords)
        verifyNoInteractions(encrypter)
    }

    @Test
    fun eraseAllOnEncryptionErrorClearsOriginalAndDecryptedEntries() {
        storage.put("first", "old:first-value")
        storage.put("second", "old:second-value")

        val result = reencrypter.reencrypt(storage,
            { throw IOException("synthetic encryption failure") },
            decrypt, ReencryptionParams(false, false, true))

        assertTrue(storage.all.isEmpty())
        assertEquals(2, result.countOfTotalRecords)
        assertEquals(1, result.countOfFailedRecords)
    }

    @Test
    fun repeatedFailuresAreCountedPerRecordAndGroupedByTypeAndMessage() {
        storage.put("first", "bad")
        storage.put("second", "bad")
        storage.put("third", "different")

        val result = reencrypter.reencrypt(storage, encrypt,
            { if (it == "bad") throw IOException("synthetic unreadable") else throw IllegalArgumentException("synthetic invalid") },
            ReencryptionParams(false, true, false))

        assertTrue(storage.all.isEmpty())
        assertEquals(3, result.countOfFailedRecords)
        assertEquals(mapOf(
            "IOException::synthetic unreadable" to 2,
            "IllegalArgumentException::synthetic invalid" to 1
        ), result.failures)
    }

    @Test
    fun asynchronousCompletionObservesPersistedReencryptedEntries() {
        storage.put("key", "old:value")
        val completion = CompletableFuture<IMigrationOperationResult>()

        reencrypter.reencryptAsync(storage, encrypt, decrypt,
            ReencryptionParams(false, false, false)) { completion.complete(it) }

        val result = completion.get(5, TimeUnit.SECONDS)
        assertEquals(mapOf("key" to "new:value"), storage.all)
        assertEquals(1, result.countOfTotalRecords)
        assertEquals(0, result.countOfFailedRecords)
    }
}
