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

package com.microsoft.identity.common.components

import android.content.Context
import com.microsoft.identity.common.internal.cache.MigrationCounts
import com.microsoft.identity.common.internal.cache.CommittedLegacyPreferences
import com.microsoft.identity.common.internal.cache.RotatingAppPrivateStorage
import com.microsoft.identity.common.internal.cache.RotatingStorageDatabase
import com.microsoft.identity.common.internal.util.SharedPrefStringNameValueStorage
import com.microsoft.identity.common.internal.util.SharedPreferenceLongStorage
import com.microsoft.identity.common.java.cache.IMultiTypeNameValueStorage
import com.microsoft.identity.common.java.crypto.StorageEncryptionManager
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationControl
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationErrorCode
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.java.interfaces.INameValueStorage
import com.microsoft.identity.common.java.interfaces.ITransactionalStorageSupplier
import java.io.File

/**
 * Explicit Broker APP-PRIVATE opt-in; constructing this supplier does not import or activate.
 *
 * [rotating] must implement [StorageKeyRotationControl] for the `broker_app_private` registry.
 * All users of a given preference file must use this supplier before enabling the flight.
 * AccountManager and cross-app/backup ciphertext are not eligible. Once imported, stores remain
 * in a private no-backup SQLite database even with the flight disabled; old-binary rollback is
 * unsupported. The original XML is atomically retired only after SQL import commits, leaving
 * a backup-domain marker that rejects missing/mismatched database recovery rather than reviving
 * old secrets. Never restore the database independently of its key registry.
 *
 * Unencrypted stores retain their SharedPreferences representation, but commit synchronously
 * and reject same-name encrypted access to prevent an unfenced second writer during cutover.
 * The existing [AndroidStorageSupplier] and its non-Broker consumers are unchanged.
 * The transactional marker bypasses Broker's process-local account/credential cache, preserving
 * cross-process database authority and propagating load failures to callers.
 * Methods perform blocking disk IO and must be called on a worker thread.
 */
class RotatingAndroidStorageSupplier internal constructor(
    context: Context,
    private val legacy: StorageEncryptionManager,
    private val rotating: StorageEncryptionManager,
    private val enabled: () -> Boolean,
    private val directorySync: (File) -> Unit
) : ITransactionalStorageSupplier {
    /** Production construction always uses the real directory durability barrier. */
    constructor(
        context: Context,
        legacy: StorageEncryptionManager,
        rotating: StorageEncryptionManager,
        enabled: () -> Boolean
    ) : this(context, legacy, rotating, enabled, CommittedLegacyPreferences::syncDirectory)

    private val context = context.applicationContext
    private val control = rotating as? StorageKeyRotationControl
        ?: throw IllegalArgumentException("Rotating storage requires key rotation control.")
    private val database = RotatingStorageDatabase(this.context)

    override fun <T> getUnencryptedNameValueStore(storeName: String, clazz: Class<T>): INameValueStorage<T> =
        typed(getUnencryptedFileStore(storeName), clazz)

    override fun <T> getEncryptedNameValueStore(storeName: String, clazz: Class<T>): INameValueStorage<T> =
        typed(getEncryptedFileStore(storeName), clazz)

    override fun getUnencryptedFileStore(storeName: String): IMultiTypeNameValueStorage =
        store(storeName, false)

    override fun getEncryptedFileStore(storeName: String): IMultiTypeNameValueStorage =
        store(storeName, true)

    /**
     * Re-encrypts at most [maxRecords] records from the authoritative imported-store inventory.
     * Every CAS checks ciphertext, revision and clear-incarnation, so stale migration cannot
     * restore deleted or replaced data. Crypto is outside SQLite transactions, but a shared
     * per-record key lease spans revalidation, crypto and commit. Calls advance a durable
     * wrapping cursor even if a candidate fails, preventing first-page starvation. [shouldYield]
     * is checked outside key leases before each record. Record crypto failures are counted;
     * storage, inventory and registry failures propagate. No per-record values are logged.
     */
    @JvmOverloads
    fun migrateBatch(maxRecords: Int, shouldYield: () -> Boolean = { false }): MigrationCounts {
        require(maxRecords > 0) { "Migration batch size must be positive." }
        val imports = control.withKeyUsage { verifySourceInventory(requireRetired = false) }
        for (name in imports.keys) {
            if (shouldYield()) return MigrationCounts(0, 0, 0)
            store(name, true).ensureReady()
        }
        var scanned = 0
        var migrated = 0
        var conflicts = 0
        var failed = 0
        while (scanned < maxRecords && !shouldYield()) {
            val record = control.withKeyUsage { database.captureBatch(1).firstOrNull() } ?: break
            scanned++
            control.withEncryptionKeyUsage {
                if (!database.stillCurrent(record)) {
                    conflicts++
                    return@withEncryptionKeyUsage
                }
                val current = control.currentGeneration() ?: return@withEncryptionKeyUsage
                if (record.ciphertext.isEmpty()) return@withEncryptionKeyUsage
                val replacement = try {
                    val ciphertext = record.ciphertext.toByteArray(Charsets.UTF_8)
                    if (control.ciphertextGeneration(ciphertext) == current) return@withEncryptionKeyUsage
                    val plaintext = rotating.decrypt(ciphertext)
                    try {
                        String(rotating.encrypt(plaintext), Charsets.UTF_8)
                    } finally {
                        plaintext.fill(0)
                    }
                } catch (failure: ClientException) {
                    if (failure.errorCode !in recordCryptoErrors) throw failure
                    failed++
                    return@withEncryptionKeyUsage
                }
                if (database.compareAndSet(record, replacement)) migrated++ else conflicts++
            }
        }
        return MigrationCounts(scanned, migrated, conflicts, failed)
    }

    /**
     * Returns generations derived from actual ciphertext in ALL imported stores, including
     * unopened stores. Errors/corruption propagate, never masquerading as an empty inventory.
     * The nullable return fits combined maintenance scans; this complete local scanner does
     * not itself return null. Retirement must combine this with account-store references
     * inside the registry's exclusive retirement fence, not reuse an earlier snapshot.
     */
    fun referencedGenerations(): Set<Long>? = control.withKeyUsage {
        verifySourceInventory(requireRetired = true)
        val result = mutableSetOf<Long>()
        database.forEachCiphertext { raw ->
            if (raw.isNotEmpty()) {
                control.ciphertextGeneration(raw.toByteArray(Charsets.UTF_8))?.let(result::add)
            }
        }
        result
    }

    private fun verifySourceInventory(requireRetired: Boolean): Map<String, String> {
        val markers = CommittedLegacyPreferences.retiredStores(context)
        val imports = database.importedStores(requireExisting = markers.isNotEmpty())
        check(markers.all { (name, token) -> imports[name] == token }) {
            "Retired source inventory has no matching imported database."
        }
        if (requireRetired) {
            check(imports.all { (name, token) ->
                markers[name] == token && database.sourceRetired(name)
            }) { "Source retirement inventory is incomplete." }
        }
        return imports
    }

    private fun store(name: String, encrypted: Boolean): RotatingAppPrivateStorage =
        RotatingAppPrivateStorage(
            context, name, encrypted, legacy, rotating, control, enabled, database, directorySync)

    @Suppress("UNCHECKED_CAST")
    private fun <T> typed(store: IMultiTypeNameValueStorage, clazz: Class<T>): INameValueStorage<T> =
        when (clazz) {
            String::class.java -> SharedPrefStringNameValueStorage(store) as INameValueStorage<T>
            Long::class.java, java.lang.Long::class.java ->
                SharedPreferenceLongStorage(store) as INameValueStorage<T>
            else -> throw UnsupportedOperationException("Only Long and String are natively supported as types")
        }

    private companion object {
        val recordCryptoErrors = setOf(
            ClientException.DATA_MALFORMED, ClientException.BAD_PADDING, ClientException.HMAC_MISMATCH,
            ClientException.INVALID_ALG_PARAMETER, ClientException.INVALID_BLOCK_SIZE,
            ClientException.INVALID_KEY, ClientException.NO_SUCH_ALGORITHM, ClientException.NO_SUCH_PADDING,
            ClientException.UNEXPECTED_HMAC_LENGTH, ClientException.UNKNOWN_CRYPTO_ERROR,
            ErrorStrings.DECRYPTION_FAILED, StorageKeyRotationErrorCode.GENERATION_MISSING,
            StorageKeyRotationErrorCode.EXPIRED
        )
    }
}
