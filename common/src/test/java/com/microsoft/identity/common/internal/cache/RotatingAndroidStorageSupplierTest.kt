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

package com.microsoft.identity.common.internal.cache

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.microsoft.identity.common.components.RotatingAndroidStorageSupplier
import com.microsoft.identity.common.java.cache.CacheKeyValueDelegate
import com.microsoft.identity.common.java.cache.SharedPreferencesAccountCredentialCacheWithMemoryCache
import com.microsoft.identity.common.java.crypto.StorageEncryptionManager
import com.microsoft.identity.common.java.crypto.key.AES256SecretKeyGenerator
import com.microsoft.identity.common.java.crypto.key.ISecretKeyProvider
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationControl
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationDiagnostics
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationErrorCode
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.dto.AccountRecord
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.crypto.SecretKey
import kotlin.concurrent.read
import kotlin.concurrent.write

/** Real SQLite and legacy E1 crypto; same-process tests do not prove Android multi-process fencing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RotatingAndroidStorageSupplierTest {
    private lateinit var context: Context
    private val storageDirectory = File(File("build", "rs"), UUID.randomUUID().toString()).absoluteFile
    private val name = "rotation-test-${UUID.randomUUID()}"
    private val legacy = LegacyManager()
    private var enabled = false
    private val rotating = TestRotatingManager(legacy) { enabled }
    private var directorySyncFailure: IOException? = null
    // ShadowLinux cannot open directories on the JVM host. Only this test constructor replaces
    // the directory barrier; real SQLite, AtomicFile and file-descriptor syncing remain enabled.
    private val supplier get() = RotatingAndroidStorageSupplier(
        context, legacy, rotating, { enabled }, { directorySyncFailure?.let { throw it } })
    private val database get() = RotatingStorageDatabase(context)
    private val dbFile get() = File(context.noBackupFilesDir, "broker_app_private_storage.sqlite")
    private val xmlFile get() = File(File(context.applicationInfo.dataDir, "shared_prefs"), "$name.xml")

    @Before
    fun setUp() {
        check(storageDirectory.isDirectory || storageDirectory.mkdirs())
        // Robolectric embeds the full method name in its data path. sqlite4java's Windows WAL
        // path limit is lower than Java's; keep only the native database fixture under build/rs.
        context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = storageDirectory
        }
        if (File.separatorChar == '\\') {
            check(dbFile.absolutePath.length + "-journal".length < 240) {
                "Native SQLite test fixture requires a shorter checkout path."
            }
        }
        dbFile.delete()
    }

    @After
    fun tearDown() {
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        xmlFile.parentFile?.listFiles()?.filter { it.name.startsWith(name) }?.forEach { it.delete() }
        dbFile.delete()
        storageDirectory.deleteRecursively()
    }

    @Test
    fun constructionAndDisabledOperationsPreserveLegacyFormatWithoutActivation() {
        val store = supplier.getEncryptedFileStore(name)
        assertFalse(dbFile.exists())
        assertFalse(rotating.isActivated)
        store.putString("a", "legacy")
        val raw = context.getSharedPreferences(name, Context.MODE_PRIVATE).getString("a", null)!!
        assertEquals("legacy", String(legacy.decrypt(raw.toByteArray()), Charsets.UTF_8))
        assertNull(database.read(name, "a"))
        assertFalse(rotating.isActivated)
        assertEquals("legacy", store.getString("a"))
    }

    @Test
    fun rawImportIsExactAndOldWrappersReopenTheSameAuthoritativeDatabase() {
        val before = supplier.getEncryptedFileStore(name)
        before.putString("a", "original")
        val raw = context.getSharedPreferences(name, Context.MODE_PRIVATE).getString("a", null)
        enabled = true
        assertEquals("original", supplier.getEncryptedFileStore(name).getString("a"))
        assertEquals(raw, database.read(name, "a"))
        before.putString("a", "new")
        enabled = false
        val reopened = supplier.getEncryptedFileStore(name)
        assertEquals("new", reopened.getString("a"))
        assertEquals(database.sourceToken(name), CommittedLegacyPreferences.readMarker(context, name))
        assertFalse(xmlFile.readText().contains(raw!!))
        reopened.remove("a")
        assertNull(before.getString("a"))
    }

    @Test
    fun activationBetweenPreparationAndSharedLeaseImportsBeforeWriting() {
        val store = supplier.getEncryptedFileStore(name)
        store.putString("a", "legacy")
        val oldRaw = context.getSharedPreferences(name, Context.MODE_PRIVATE).getString("a", null)
        rotating.beforeUsage = {
            enabled = true
            rotating.generation = 1L
        }
        store.putString("a", "versioned")
        assertTrue(database.claim(name, true))
        assertEquals("versioned", store.getString("a"))
        assertEquals(database.sourceToken(name), CommittedLegacyPreferences.readMarker(context, name))
        assertFalse(xmlFile.readText().contains(oldRaw!!))
        assertEquals(setOf(1L), supplier.referencedGenerations())
    }

    @Test
    fun importReadsCommittedXmlRatherThanStaleProcessPreferenceCache() {
        val before = supplier.getEncryptedFileStore(name)
        before.putString("a", "stale")
        val committed = String(legacy.encrypt("committed".toByteArray()), Charsets.UTF_8)
        writeXml("<map><string name=\"a\">$committed</string></map>")
        enabled = true
        assertEquals("committed", before.getString("a"))
        assertEquals(committed, database.read(name, "a"))
    }

    @Test
    fun importPreservesEmptyStringsAndXmlEntitiesExactly() {
        writeXml("<map><string name=\"empty\"></string><string name=\"a\">  &amp;&lt;\n  </string></map>")
        enabled = true
        supplier.getEncryptedFileStore(name).contains("a")
        assertEquals("", database.read(name, "empty"))
        assertEquals("  &<\n  ", database.read(name, "a"))
    }

    @Test
    fun authoritativeBackupIsImportedAfterInterruptedLegacyCommit() {
        writeXml("<map><string name=\"a\">new-uncommitted</string></map>")
        File(xmlFile.path + ".bak").writeText("<map><string name=\"a\">committed</string></map>")
        enabled = true
        supplier.getEncryptedFileStore(name).contains("a")
        assertEquals("committed", database.read(name, "a"))
    }

    @Test
    fun malformedOrUnsupportedImportNeverMarksSuccessOrPartiallyCopiesRecords() {
        for (invalid in listOf(
            "<map><string name=\"a\">valid</string><int name=\"b\" value=\"1\"/></map>",
            "<map><string name=\"a\">unfinished",
            "<map><string name=\"a\">one</string><string name=\"a\">two</string></map>",
            "<!DOCTYPE map [<!ENTITY x \"unexpected\">]><map/>"
        )) {
            writeXml(invalid)
            val originalSource = xmlFile.readBytes()
            enabled = true
            assertThrows(Exception::class.java) { supplier.getEncryptedFileStore(name).contains("a") }
            assertFalse(database.claim(name, true))
            assertTrue(database.readAll(name).isEmpty())
            assertArrayEquals(originalSource, xmlFile.readBytes())
        }
        writeXml("<map><string name=\"a\">repaired</string></map>")
        assertTrue(supplier.getEncryptedFileStore(name).contains("a"))
        assertTrue(database.claim(name, true))
        assertEquals("repaired", database.read(name, "a"))
    }

    @Test
    fun failedEncryptionNeverDeletesOrChangesExistingRecordInEitherBackend() {
        val store = supplier.getEncryptedFileStore(name)
        store.putString("a", "original")
        legacy.failEncryption = true
        assertThrows(ClientException::class.java) { store.putString("a", "failed") }
        assertEquals("original", store.getString("a"))
        legacy.failEncryption = false
        enabled = true
        store.putString("a", "versioned")
        val original = database.read(name, "a")
        rotating.failEncryption = true
        assertThrows(ClientException::class.java) { store.putString("a", "failed") }
        assertEquals(original, database.read(name, "a"))
        assertEquals("versioned", store.getString("a"))
    }

    @Test
    fun preparedMigrationRejectsPutDeleteRecreateAndClearRecreateIncludingSamePlaintext() {
        enabled = true
        val store = supplier.getEncryptedFileStore(name)
        val mutations = listOf<() -> Unit>(
            { store.putString("a", "newer") },
            { store.remove("a") },
            { store.remove("a"); store.putString("a", "original") },
            { store.clear(); store.putString("a", "original") },
            {
                val identicalCiphertext = database.read(name, "a")!!
                database.remove(name, "a")
                database.put(name, "a", identicalCiphertext)
            }
        )
        for (mutate in mutations) {
            store.putString("a", "original")
            val captured = database.captureBatch(100).single()
            mutate()
            val expected = database.read(name, "a")
            assertFalse(database.compareAndSet(captured, "must-never-be-written"))
            assertEquals(expected, database.read(name, "a"))
        }
    }

    @Test
    fun migrationRoundTripsLegacyAndMultipleGenerationsWithBoundedProgress() {
        val instance = supplier
        val store = instance.getEncryptedFileStore(name)
        store.putString("legacy", "first")
        enabled = true
        store.putString("one", "second")
        rotating.generation = 2L
        store.putString("two", "third")
        assertEquals(setOf(1L, 2L), instance.referencedGenerations())
        var migrated = 0
        repeat(5) {
            val counts = instance.migrateBatch(1)
            assertTrue(counts.scanned <= 1)
            migrated += counts.migrated
        }
        assertEquals(2, migrated)
        assertEquals(mapOf("legacy" to "first", "one" to "second", "two" to "third"), store.all)
        assertEquals(setOf(2L), supplier.referencedGenerations())
    }

    @Test
    fun migrationRaceWithDeleteRecreateIsCountedWithoutOverwritingTheNewRecord() {
        enabled = true
        val instance = supplier
        val store = instance.getEncryptedFileStore(name)
        store.putString("a", "original")
        rotating.generation = 2L
        val replacement = String(rotating.encrypt("replacement".toByteArray()), Charsets.UTF_8)
        rotating.beforeEncrypt = {
            database.remove(name, "a")
            database.put(name, "a", replacement)
        }
        assertEquals(MigrationCounts(1, 0, 1), instance.migrateBatch(10))
        assertEquals("replacement", store.getString("a"))
    }

    @Test
    fun failedCandidateDoesNotStarveLaterRecordsOnTheNextBoundedBatch() {
        enabled = true
        val instance = supplier
        val store = instance.getEncryptedFileStore(name)
        store.putString("bad", "first")
        database.put(name, "bad", "g-broken")
        store.putString("good", "second")
        rotating.generation = 2L
        assertEquals(MigrationCounts(1, 0, 0, 1), instance.migrateBatch(1))
        assertEquals(MigrationCounts(1, 1, 0), instance.migrateBatch(1))
        assertEquals("second", store.getString("good"))
    }

    @Test
    fun authoritativeScanIncludesStoresUnopenedByTheNewSupplier() {
        enabled = true
        supplier.getEncryptedFileStore(name).putString("a", "one")
        rotating.generation = 2L
        val other = "$name-other"
        supplier.getEncryptedFileStore(other).putString("b", "two")
        assertEquals(setOf(1L, 2L), supplier.referencedGenerations())
        supplier.getEncryptedFileStore(other).clear()
        assertEquals(setOf(1L), supplier.referencedGenerations())
    }

    @Test
    fun unknownGenerationAndMalformedCiphertextFailInsteadOfReturningMissingOrEmpty() {
        enabled = true
        val store = supplier.getEncryptedFileStore(name)
        store.putString("a", "original")
        val raw = database.read(name, "a")!!
        database.put(name, "a", raw.replaceFirst("g1|", "g99|"))
        assertThrows(ClientException::class.java) { store.getString("a") }
        assertThrows(ClientException::class.java) { store.all }
        assertThrows(ClientException::class.java) { store.getAllFilteredByKey { true } }
        assertEquals(MigrationCounts(1, 0, 0, 1), supplier.migrateBatch(10))
        assertThrows(ClientException::class.java) { supplier.referencedGenerations() }
        database.put(name, "a", "g-broken")
        assertThrows(ClientException::class.java) { supplier.referencedGenerations() }
    }

    @Test
    fun corruptDatabaseIsNotDeletedOrReportedAsAnEmptyScan() {
        enabled = true
        supplier.getEncryptedFileStore(name).putString("a", "original")
        val broken = "this is not SQLite".toByteArray()
        dbFile.writeBytes(broken)
        assertThrows(Exception::class.java) { supplier.referencedGenerations() }
        assertArrayEquals(broken, dbFile.readBytes())
    }

    @Test
    fun staleUnencryptedWrapperCannotWriteTheSameNameAsAnEncryptedStore() {
        val plain = supplier.getUnencryptedFileStore(name)
        enabled = true
        val encrypted = supplier.getEncryptedFileStore(name)
        encrypted.putString("a", "secret")
        assertThrows(IllegalStateException::class.java) { plain.putString("a", "plaintext") }
        assertEquals("secret", encrypted.getString("a"))
    }

    @Test
    fun typedLongAndUnencryptedStoresKeepTheirRepresentations() {
        val plain = supplier.getUnencryptedNameValueStore(name, Long::class.javaObjectType)
        plain.put("number", 42L)
        assertEquals("42", context.getSharedPreferences(name, Context.MODE_PRIVATE).getString("number", null))
        assertEquals(42L, plain.get("number")?.toLong())
        enabled = true
        plain.put("number", 43L)
        assertFalse(database.claim(name, false))
        assertEquals(43L, plain.get("number")?.toLong())
    }

    @Test
    fun yieldStopsBetweenRecordsWithoutAdvancingPastUnprocessedRows() {
        enabled = true
        val instance = supplier
        val store = instance.getEncryptedFileStore(name)
        store.putString("a", "one")
        store.putString("b", "two")
        rotating.generation = 2L
        var foregroundArrived = false
        rotating.beforeEncrypt = { foregroundArrived = true }
        assertEquals(MigrationCounts(1, 1, 0), instance.migrateBatch(10) { foregroundArrived })
        assertEquals(MigrationCounts(1, 1, 0), instance.migrateBatch(10))
        assertEquals(setOf(2L), instance.referencedGenerations())
    }

    @Test
    fun restoredSourceMarkerRejectsMissingDatabaseEvenWithFlightDisabled() {
        enabled = true
        supplier.getEncryptedFileStore(name).putString("a", "secret")
        val marker = CommittedLegacyPreferences.readMarker(context, name)
        assertNotNull(marker)
        assertTrue(dbFile.delete())
        enabled = false
        assertThrows(IllegalStateException::class.java) {
            supplier.getEncryptedFileStore(name).getString("a")
        }
        assertThrows(IllegalStateException::class.java) { supplier.referencedGenerations() }
        assertThrows(IllegalStateException::class.java) { supplier.migrateBatch(10) }
        assertEquals(marker, CommittedLegacyPreferences.readMarker(context, name))
        assertFalse(dbFile.exists())
    }

    @Test
    fun restoredMarkerCannotBindToAnUnrelatedRecreatedDatabase() {
        enabled = true
        supplier.getEncryptedFileStore(name).putString("a", "secret")
        val marker = CommittedLegacyPreferences.readMarker(context, name)
        assertTrue(dbFile.delete())
        database.claim(name, true)
        database.importLegacy(name) { emptyMap() }
        assertNotEquals(marker, database.sourceToken(name))
        assertThrows(IllegalStateException::class.java) {
            supplier.getEncryptedFileStore(name).putString("a", "replacement")
        }
        assertNull(database.read(name, "a"))
        assertEquals(marker, CommittedLegacyPreferences.readMarker(context, name))
    }

    @Test
    fun crashAfterSqlImportFinishesSourceRetirementBeforeAnyNewWrite() {
        val store = supplier.getEncryptedFileStore(name)
        store.putString("a", "original")
        val source = xmlFile.readBytes()
        database.importLegacy(name) { CommittedLegacyPreferences.read(context, name) }
        val original = database.read(name, "a")
        assertArrayEquals(source, xmlFile.readBytes())
        assertNull(CommittedLegacyPreferences.readMarker(context, name))
        assertFalse(database.sourceRetired(name))
        store.putString("a", "replacement")
        assertTrue(database.sourceRetired(name))
        assertEquals(database.sourceToken(name), CommittedLegacyPreferences.readMarker(context, name))
        assertFalse(xmlFile.readText().contains(original!!))
        assertEquals("replacement", store.getString("a"))
    }

    @Test
    fun failedMarkerDurabilityCommitBlocksWritesUntilRecoveryAcknowledgesIt() {
        val store = supplier.getEncryptedFileStore(name)
        store.putString("a", "original")
        val original = context.getSharedPreferences(name, Context.MODE_PRIVATE).getString("a", null)
        enabled = true
        directorySyncFailure = IOException("Injected directory sync failure.")
        repeat(2) {
            assertSame(directorySyncFailure,
                assertThrows(IOException::class.java) { store.putString("a", "must-not-commit") })
            assertEquals(original, database.read(name, "a"))
            assertFalse(database.sourceRetired(name))
        }
        assertThrows(IllegalStateException::class.java) { supplier.referencedGenerations() }
        directorySyncFailure = null
        supplier.getEncryptedFileStore(name).putString("a", "recovered")
        assertTrue(database.sourceRetired(name))
        assertEquals("recovered", store.getString("a"))
    }

    @Test
    fun registryFailureDuringRecordCryptoPropagatesRatherThanBecomingAFailedRecord() {
        enabled = true
        val instance = supplier
        instance.getEncryptedFileStore(name).putString("a", "original")
        rotating.generation = 2L
        rotating.beforeEncrypt = {
            throw ClientException(StorageKeyRotationErrorCode.REGISTRY_FAILURE, "Injected registry failure.")
        }
        assertThrows(ClientException::class.java) { instance.migrateBatch(10) }
    }

    @Test
    fun unavailableReplacementBlocksWriteLeasesButDoesNotPreventReading() {
        enabled = true
        val instance = supplier
        val store = instance.getEncryptedFileStore(name)
        store.putString("a", "original")
        val leaseCalls = rotating.encryptionLeaseCalls
        rotating.failPreparation = true
        assertEquals("original", store.getString("a"))
        assertEquals(mapOf("a" to "original"), store.all)
        assertEquals(leaseCalls, rotating.encryptionLeaseCalls)
        assertThrows(ClientException::class.java) { store.putString("a", "must-not-commit") }
        assertThrows(ClientException::class.java) { instance.migrateBatch(1) }
        assertEquals(leaseCalls + 2, rotating.encryptionLeaseCalls)
        assertEquals("original", store.getString("a"))
    }

    @Test
    fun expiryInsideTheWriteBlockIsNotAutomaticallyRetried() {
        enabled = true
        val store = supplier.getEncryptedFileStore(name)
        store.putString("a", "original")
        val original = database.read(name, "a")
        val leaseCalls = rotating.encryptionLeaseCalls
        var invocations = 0
        rotating.beforeEncrypt = {
            invocations++
            throw ClientException(StorageKeyRotationErrorCode.EXPIRED, "Injected expiry within lease.")
        }
        val failure = assertThrows(ClientException::class.java) { store.putString("a", "replacement") }
        assertEquals(StorageKeyRotationErrorCode.EXPIRED, failure.errorCode)
        assertEquals(1, invocations)
        assertEquals(leaseCalls + 1, rotating.encryptionLeaseCalls)
        assertEquals(original, database.read(name, "a"))
        store.putString("a", "retried-later")
        assertEquals("retried-later", store.getString("a"))
    }

    @Test
    fun failedDurableWriteDoesNotPublishFreshAccountToExistingMemoryCache() {
        enabled = true
        val delegate = CacheKeyValueDelegate()
        val cache = SharedPreferencesAccountCredentialCacheWithMemoryCache(
            delegate, supplier.getEncryptedNameValueStore(name, String::class.java))
        val account = AccountRecord().apply {
            homeAccountId = "synthetic-home"
            environment = "login.example.test"
            realm = "synthetic-realm"
            localAccountId = "synthetic-local"
            username = "original"
            authorityType = "MSSTS"
        }
        cache.saveAccount(account)
        val key = delegate.generateCacheKey(account)
        val original = database.read(name, key)
        account.username = "must-not-be-published"
        rotating.failEncryption = true
        assertThrows(ClientException::class.java) { cache.saveAccount(account) }
        assertEquals("original", cache.getAccount(key)?.username)
        assertEquals(original, database.read(name, key))
    }

    private fun writeXml(xml: String) {
        check(xmlFile.parentFile?.mkdirs() == true || xmlFile.parentFile?.isDirectory == true)
        xmlFile.writeText("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>$xml")
    }

    private class LegacyManager : StorageEncryptionManager() {
        var failEncryption = false
        private val provider = object : ISecretKeyProvider {
            override val alias = "test-legacy"
            override val key: SecretKey = AES256SecretKeyGenerator.generateRandomKey()
            override val keyTypeIdentifier = "U001"
            override val cipherTransformation = "AES/CBC/PKCS5Padding"
        }
        override fun getKeyProviderForEncryption() = provider
        override fun getKeyProviderForDecryption(cipherText: ByteArray) = listOf(provider)
        override fun encrypt(plaintext: ByteArray): ByteArray {
            if (failEncryption) throw ClientException(ClientException.INVALID_KEY, "Injected encryption failure.")
            return super.encrypt(plaintext)
        }
    }

    /** Test-only generation framing around real E1 crypto; no claim to test production wire crypto. */
    private class TestRotatingManager(
        private val legacy: LegacyManager,
        private val enabled: () -> Boolean
    ) : StorageEncryptionManager(), StorageKeyRotationControl {
        private val fence = ReentrantReadWriteLock()
        var generation: Long? = null
        var failEncryption = false
        var failPreparation = false
        var encryptionLeaseCalls = 0
        var beforeEncrypt: (() -> Unit)? = null
        var beforeUsage: (() -> Unit)? = null
        override val isActivated get() = generation != null
        override fun currentGeneration() = generation
        override fun diagnostics() = StorageKeyRotationDiagnostics(
            activeKeyAgeMillis = null,
            retainedKeyCount = generation?.toInt() ?: 0,
            recommendedRotationDue = false
        )
        override fun prepareForEncryption() {
            if (failPreparation) {
                throw ClientException(StorageKeyRotationErrorCode.EXPIRED, "Injected renewal failure.")
            }
            if (generation == null && enabled()) withExclusiveKeyUsage { generation = 1L }
        }
        override fun rotateIfDue() = false
        override fun <T> withKeyUsage(block: () -> T): T {
            beforeUsage?.also { beforeUsage = null }?.invoke()
            return fence.read(block)
        }
        private class LeaseResult<T>(val value: T)
        override fun <T> withEncryptionKeyUsage(block: () -> T): T {
            encryptionLeaseCalls++
            while (true) {
                prepareForEncryption()
                val result = withKeyUsage {
                    if (generation == null && enabled()) null else LeaseResult(block())
                }
                if (result != null) return result.value
            }
        }
        override fun <T> withExclusiveKeyUsage(block: () -> T): T {
            check(fence.readHoldCount == 0) { "Cannot upgrade shared lease." }
            return fence.write(block)
        }
        override fun retireUnreferenced(scan: () -> Set<Long>?) = withExclusiveKeyUsage {
            scan()
            0
        }
        override fun ciphertextGeneration(ciphertext: ByteArray): Long? {
            val raw = String(ciphertext, Charsets.UTF_8)
            if (!raw.startsWith("g")) return null
            val found = raw.substringAfter("g").substringBefore("|").toLongOrNull()
                ?: throw ClientException(ClientException.DATA_MALFORMED, "Malformed test generation.")
            if (found !in 1L..(generation ?: 0L)) {
                throw ClientException(StorageKeyRotationErrorCode.GENERATION_MISSING, "Unknown generation.")
            }
            return found
        }
        override fun encrypt(plaintext: ByteArray): ByteArray {
            if (failEncryption) throw ClientException(ClientException.INVALID_KEY, "Injected encryption failure.")
            beforeEncrypt?.also { beforeEncrypt = null }?.invoke()
            val value = legacy.encrypt(plaintext)
            return generation?.let { "g$it|".toByteArray() + value } ?: value
        }
        override fun decrypt(cipherText: ByteArray): ByteArray {
            val found = ciphertextGeneration(cipherText)
            check(found == null || found in 1L..(generation ?: 0L)) { "Unknown generation." }
            val raw = String(cipherText, Charsets.UTF_8)
            return legacy.decrypt(if (found == null) cipherText else raw.substringAfter("|").toByteArray())
        }
        override fun getKeyProviderForEncryption() = legacy.getKeyProviderForEncryption()
        override fun getKeyProviderForDecryption(cipherText: ByteArray) =
            legacy.getKeyProviderForDecryption(cipherText)
    }
}
