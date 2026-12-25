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
import android.content.SharedPreferences
import com.microsoft.identity.common.java.cache.IMultiTypeNameValueStorage
import com.microsoft.identity.common.java.crypto.StorageEncryptionManager
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationControl
import com.microsoft.identity.common.java.util.ported.Predicate
import java.io.File

/** Batch totals; [failed] counts crypto record failures, not storage/inventory failures. */
data class MigrationCounts(val scanned: Int, val migrated: Int, val conflicts: Int, val failed: Int = 0)

/**
 * Synchronous legacy writes precede an exclusive, atomic raw import. Every operation rechecks the
 * durable import marker while holding the same registry fence used by key retirement. Instances
 * constructed before cutover therefore cannot write the legacy file afterward.
 */
internal class RotatingAppPrivateStorage(
    private val context: Context,
    private val name: String,
    private val encrypted: Boolean,
    private val legacy: StorageEncryptionManager,
    private val rotating: StorageEncryptionManager,
    private val control: StorageKeyRotationControl,
    private val enabled: () -> Boolean,
    private val database: RotatingStorageDatabase,
    private val directorySync: (File) -> Unit
) : IMultiTypeNameValueStorage {
    init {
        require(name.isNotEmpty() && name != "." && name != ".." &&
            !name.contains('/') && !name.contains('\\') && !name.contains('\u0000')) {
            "Invalid storage name."
        }
    }

    override fun putString(key: String, value: String?) {
        if (value == null) {
            remove(key)
            return
        }
        access(writing = true) { imported ->
            val ciphertext = if (!encrypted || value.isEmpty()) value else {
                val manager = if (imported) rotating else legacy
                val plaintext = value.toByteArray(Charsets.UTF_8)
                try {
                    String(manager.encrypt(plaintext), Charsets.UTF_8)
                } finally {
                    plaintext.fill(0)
                }
            }
            if (imported) database.put(name, key, ciphertext)
            else commit(preferences().edit().putString(key, ciphertext))
        }
    }

    override fun getString(key: String): String? = access { imported ->
        val raw = if (imported) database.read(name, key) else preferences().getString(key, null)
        if (raw.isNullOrEmpty()) null else decrypt(raw, imported)
    }

    override fun putLong(key: String, value: Long) = putString(key, value.toString())

    override fun getLong(key: String): Long = getString(key)?.toLong() ?: 0L

    override fun getAll(): MutableMap<String, String> = access { imported ->
        rawValues(imported).mapValuesTo(linkedMapOf()) { (_, raw) -> decrypt(raw, imported) }
    }

    override fun getAllFilteredByKey(keyFilter: Predicate<String>): MutableIterator<MutableMap.MutableEntry<String, String>> =
        access { imported ->
            // Return materialized plaintext, not a lazy iterator that outlives the key lease.
            rawValues(imported).filterKeys { keyFilter.test(it) }
                .mapValuesTo(linkedMapOf()) { (_, raw) -> decrypt(raw, imported) }
                .entries.iterator()
        }

    override fun contains(key: String): Boolean = access { imported ->
        if (imported) database.contains(name, key) else preferences().contains(key)
    }

    override fun clear() = access(writing = true) { imported ->
        if (imported) database.clear(name) else commit(preferences().edit().clear())
    }

    override fun remove(key: String) = access(writing = true) { imported ->
        if (imported) database.remove(name, key) else commit(preferences().edit().remove(key))
    }

    private fun rawValues(imported: Boolean): Map<String, String> {
        if (imported) return database.readAll(name)
        return preferences().all.mapValues { (_, value) ->
            check(value is String) { "Unsupported legacy storage value." }
            value
        }
    }

    private fun decrypt(raw: String, imported: Boolean): String {
        if (!encrypted || raw.isEmpty()) return raw
        val plaintext = (if (imported) rotating else legacy).decrypt(raw.toByteArray(Charsets.UTF_8))
        return try {
            String(plaintext, Charsets.UTF_8)
        } finally {
            plaintext.fill(0)
        }
    }

    private fun preferences(): SharedPreferences =
        context.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun commit(editor: SharedPreferences.Editor) {
        check(editor.commit()) { "Legacy storage commit failed." }
    }

    private class Completed<T>(val value: T)

    internal fun ensureReady() = access { Unit }

    private fun <T> withStorageUsage(writing: Boolean, block: () -> T): T =
        if (writing && encrypted) control.withEncryptionKeyUsage(block) else control.withKeyUsage(block)

    private fun <T> access(writing: Boolean = false, block: (Boolean) -> T): T {
        while (true) {
            val completed = withStorageUsage(writing) {
                val marker = CommittedLegacyPreferences.readMarker(context, name)
                if (marker != null) {
                    check(encrypted && database.sourceToken(name) == marker) {
                        "Retired source has no matching imported database."
                    }
                    return@withStorageUsage if (database.sourceRetired(name)) Completed(block(true)) else null
                }
                val imported = database.claim(name, encrypted)
                if (imported || (encrypted && (enabled() || control.isActivated))) null
                else Completed(block(imported))
            }
            if (completed != null) return completed.value
            // Never upgrade a shared lease. A concurrent importer is rechecked inside the fence.
            control.withExclusiveKeyUsage {
                val marker = CommittedLegacyPreferences.readMarker(context, name)
                if (marker != null) {
                    check(database.sourceToken(name) == marker) {
                        "Retired source has no matching imported database."
                    }
                } else {
                    database.importLegacy(name) { CommittedLegacyPreferences.read(context, name) }
                }
                val token = checkNotNull(database.sourceToken(name)) { "SQL import was not committed." }
                // No new ciphertext is written until the backup-domain source is retired and
                // fsynced. SQL records remain authoritative if marker commit needs recovery.
                CommittedLegacyPreferences.retire(context, name, token, directorySync)
                database.markSourceRetired(name, token)
            }
        }
    }
}
