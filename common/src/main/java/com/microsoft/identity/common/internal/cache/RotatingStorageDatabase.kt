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

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import java.io.File
import java.util.UUID

/**
 * One app-private inventory for every store routed through the rotating supplier.
 * Callers acquire the registry usage fence before entering this class. Crypto never runs in its
 * transactions. The no-backup database must not be restored independently of its key registry.
 */
internal class RotatingStorageDatabase(context: Context) {
    private val file = File(context.noBackupFilesDir, "broker_app_private_storage.sqlite")

    internal data class Record(
        val rowId: Long,
        val store: String,
        val key: String,
        val incarnation: String,
        val revision: String,
        val ciphertext: String
    )

    fun claim(store: String, encrypted: Boolean): Boolean = database { db ->
        transaction(db) {
            db.rawQuery("SELECT encrypted, imported FROM stores WHERE name=?", arrayOf(store)).use {
                if (it.moveToFirst()) {
                    check((it.getInt(0) == 1) == encrypted) { "Conflicting storage encryption modes." }
                    return@transaction it.getInt(1) == 1
                }
            }
            db.insertOrThrow("stores", null, ContentValues().apply {
                put("name", store)
                put("encrypted", if (encrypted) 1 else 0)
                put("imported", 0)
                put("incarnation", UUID.randomUUID().toString())
            })
            false
        }
    }

    fun importLegacy(store: String, readCommittedLegacy: () -> Map<String, String>) = database { db ->
        transaction(db) {
            if (isImported(db, store)) return@transaction
            // Read only after rechecking the durable marker. A retry must never replay old XML.
            val entries = readCommittedLegacy()
            check(countRows(db, store) == 0L) { "Unimported storage contains records." }
            entries.forEach { (key, ciphertext) -> put(db, store, key, ciphertext) }
            db.execSQL("UPDATE stores SET imported=1,source_token=? WHERE name=?",
                arrayOf(UUID.randomUUID().toString(), store))
        }
    }

    fun sourceToken(store: String): String? {
        if (!file.exists()) return null
        return database { db ->
            db.rawQuery("SELECT source_token FROM stores WHERE name=? AND imported=1", arrayOf(store))
                .use { if (it.moveToFirst()) checkNotNull(it.getString(0)) else null }
        }
    }

    fun importedStores(requireExisting: Boolean): Map<String, String> {
        check(!requireExisting || file.exists()) { "Imported storage database is unavailable." }
        return database { db ->
            val result = linkedMapOf<String, String>()
            db.rawQuery("SELECT name,source_token FROM stores WHERE imported=1", null).use {
                while (it.moveToNext()) {
                    result[it.getString(0)] = checkNotNull(it.getString(1)) {
                        "Missing source retirement token."
                    }
                }
            }
            result
        }
    }

    fun sourceRetired(store: String): Boolean = database { db ->
        db.rawQuery("SELECT source_retired FROM stores WHERE name=? AND imported=1", arrayOf(store))
            .use { it.moveToFirst() && it.getInt(0) == 1 }
    }

    fun markSourceRetired(store: String, token: String) = database { db ->
        val changed = db.update("stores", ContentValues().apply { put("source_retired", 1) },
            "name=? AND source_token=? AND imported=1", arrayOf(store, token))
        check(changed == 1) { "Source retirement acknowledgement failed." }
    }

    fun read(store: String, key: String): String? = database { db ->
        db.rawQuery("SELECT ciphertext FROM records WHERE store=? AND name=?", arrayOf(store, key))
            .use { if (it.moveToFirst()) it.getString(0) else null }
    }

    fun readAll(store: String): Map<String, String> = database { db ->
        val result = linkedMapOf<String, String>()
        db.rawQuery("SELECT name, ciphertext FROM records WHERE store=?", arrayOf(store)).use {
            while (it.moveToNext()) result[it.getString(0)] = it.getString(1)
        }
        result
    }

    fun put(store: String, key: String, ciphertext: String) = database { db ->
        transaction(db) { put(db, store, key, ciphertext) }
    }

    fun remove(store: String, key: String) = database { db ->
        db.delete("records", "store=? AND name=?", arrayOf(store, key))
        Unit
    }

    fun clear(store: String) = database { db ->
        transaction(db) {
            db.delete("records", "store=?", arrayOf(store))
            db.execSQL("UPDATE stores SET incarnation=? WHERE name=?",
                arrayOf(UUID.randomUUID().toString(), store))
        }
    }

    fun contains(store: String, key: String): Boolean = database { db ->
        db.rawQuery("SELECT 1 FROM records WHERE store=? AND name=?", arrayOf(store, key))
            .use { it.moveToFirst() }
    }

    /** A persistent, wrapping cursor prevents current-generation rows from starving older rows. */
    fun captureBatch(maxRecords: Int): List<Record> = database { db ->
        transaction(db) {
            val after = db.rawQuery("SELECT position FROM migration WHERE id=1", null).use {
                check(it.moveToFirst()) { "Missing migration cursor." }
                it.getLong(0)
            }
            val result = mutableListOf<Record>()
            db.rawQuery(
                "SELECT r.rowid,r.store,r.name,s.incarnation,r.revision,r.ciphertext " +
                    "FROM records r JOIN stores s ON s.name=r.store " +
                    "WHERE s.imported=1 AND r.rowid>? ORDER BY r.rowid LIMIT ?",
                arrayOf(after.toString(), maxRecords.toString())
            ).use {
                while (it.moveToNext()) {
                    result.add(Record(it.getLong(0), it.getString(1), it.getString(2),
                        it.getString(3), it.getString(4), it.getString(5)))
                }
            }
            val next = if (result.size < maxRecords) 0 else result.last().rowId
            db.execSQL("UPDATE migration SET position=? WHERE id=1", arrayOf(next))
            result
        }
    }

    fun compareAndSet(record: Record, replacement: String): Boolean = database { db ->
        transaction(db) {
            val values = ContentValues().apply {
                put("ciphertext", replacement)
                put("revision", UUID.randomUUID().toString())
            }
            db.update("records", values,
                "store=? AND name=? AND revision=? AND ciphertext=? AND " +
                    "EXISTS (SELECT 1 FROM stores WHERE name=? AND incarnation=? AND imported=1)",
                arrayOf(record.store, record.key, record.revision, record.ciphertext,
                    record.store, record.incarnation)) == 1
        }
    }

    /** Revalidates a captured candidate after acquiring its per-record key lease. */
    fun stillCurrent(record: Record): Boolean = database { db ->
        db.rawQuery(
            "SELECT 1 FROM records r JOIN stores s ON s.name=r.store " +
                "WHERE r.store=? AND r.name=? AND r.revision=? AND r.ciphertext=? " +
                "AND s.incarnation=? AND s.imported=1",
            arrayOf(record.store, record.key, record.revision, record.ciphertext, record.incarnation)
        ).use { it.moveToFirst() }
    }

    /** Visits actual ciphertext, including stores never opened by this supplier instance. */
    fun forEachCiphertext(visit: (String) -> Unit) = database { db ->
        db.rawQuery("SELECT r.ciphertext,s.imported,s.encrypted FROM records r " +
            "LEFT JOIN stores s ON r.store=s.name", null).use {
            while (it.moveToNext()) {
                check(!it.isNull(1) && it.getInt(1) == 1 && it.getInt(2) == 1) {
                    "Invalid rotating storage inventory."
                }
                visit(it.getString(0))
            }
        }
    }

    private fun put(db: SQLiteDatabase, store: String, key: String, ciphertext: String) {
        db.insertWithOnConflict("records", null, ContentValues().apply {
            put("store", store)
            put("name", key)
            put("revision", UUID.randomUUID().toString())
            put("ciphertext", ciphertext)
        }, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) { "Storage write failed." } }
    }

    private fun countRows(db: SQLiteDatabase, store: String): Long =
        db.rawQuery("SELECT count(*) FROM records WHERE store=?", arrayOf(store)).use {
            check(it.moveToFirst())
            it.getLong(0)
        }

    private fun isImported(db: SQLiteDatabase, store: String): Boolean =
        db.rawQuery("SELECT imported FROM stores WHERE name=?", arrayOf(store)).use {
            check(it.moveToFirst()) { "Missing storage inventory." }
            it.getInt(0) == 1
        }

    private fun <T> database(block: (SQLiteDatabase) -> T): T {
        // Android's default corruption handler deletes the database. Never use it for this cache.
        return SQLiteDatabase.openDatabase(file.absolutePath, null,
            SQLiteDatabase.CREATE_IF_NECESSARY, {
                throw SQLiteDatabaseCorruptException("Rotating storage database is corrupt.")
            }).use { db ->
            // Import must survive power loss before retiring the backup-domain source.
            db.execSQL("PRAGMA synchronous=FULL")
            db.rawQuery("PRAGMA synchronous", null).use {
                check(it.moveToFirst() && it.getInt(0) == 2) { "Full SQLite durability is required." }
            }
            transaction(db) {
                if (db.version == 0) {
                    db.execSQL("CREATE TABLE stores (name TEXT PRIMARY KEY NOT NULL," +
                        "encrypted INTEGER NOT NULL, imported INTEGER NOT NULL," +
                        "incarnation TEXT NOT NULL,source_token TEXT," +
                        "source_retired INTEGER NOT NULL DEFAULT 0)")
                    db.execSQL("CREATE TABLE records (store TEXT NOT NULL,name TEXT NOT NULL," +
                        "revision TEXT NOT NULL,ciphertext TEXT NOT NULL,PRIMARY KEY(store,name))")
                    db.execSQL("CREATE TABLE migration (id INTEGER PRIMARY KEY,position INTEGER NOT NULL)")
                    db.execSQL("INSERT INTO migration VALUES(1,0)")
                    db.version = 3
                }
                if (db.version == 1) {
                    db.execSQL("ALTER TABLE stores ADD COLUMN source_token TEXT")
                    db.execSQL("UPDATE stores SET source_token=incarnation WHERE imported=1")
                    db.version = 2
                }
                if (db.version == 2) {
                    db.execSQL("ALTER TABLE stores ADD COLUMN source_retired INTEGER NOT NULL DEFAULT 0")
                    db.version = 3
                }
                check(db.version == 3) { "Unsupported rotating storage schema." }
            }
            block(db)
        }
    }

    private fun <T> transaction(db: SQLiteDatabase, block: () -> T): T {
        db.beginTransaction()
        try {
            return block().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }
}
