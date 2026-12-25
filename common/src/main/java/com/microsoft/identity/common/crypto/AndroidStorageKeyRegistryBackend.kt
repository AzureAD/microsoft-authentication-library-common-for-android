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
package com.microsoft.identity.common.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import com.microsoft.identity.common.crypto.wrappedsecretkey.WrappedSecretKey
import com.microsoft.identity.common.crypto.wrappedsecretkey.WrappedSecretKeyBinaryStreamSerializer
import com.microsoft.identity.common.java.crypto.key.AES256SecretKeyGenerator
import com.microsoft.identity.common.java.crypto.key.StorageKeyCatalog
import com.microsoft.identity.common.java.crypto.key.StorageKeyRegistryBackend
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationState
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationErrorCode
import com.microsoft.identity.common.java.exception.ClientException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/**
 * AtomicFile catalog and immutable RSA-OAEP-wrapped AES-256 files.
 *
 * Callers own catalog/preparation locks. No key-provider recovery APIs are used: AndroidKeyStoreUtil
 * load/generate/wrap methods currently serialize globally and log raw provider exceptions. This
 * strict backend uses their JCA contracts without those unsafe logging/recovery side effects.
 * Existing wrapped-key binary serialization is used directly, independent of serializer flights.
 * The internal directory-sync seam supports tests; file-stream fd.sync is always performed.
 */
internal class AndroidStorageKeyRegistryBackend(
    private val directory: File,
    packageName: String,
    private val directorySynchronizer: (File) -> Unit = ::fsyncStorageKeyRegistryDirectory,
    private val wrappingKeyLoader: ((Boolean) -> KeyPair)? = null
) : StorageKeyRegistryBackend {
    private val serializer = WrappedSecretKeyBinaryStreamSerializer()
    private val keyTemplate = serializer.serialize(
        WrappedSecretKey(ByteArray(256), "AES", WRAP_TRANSFORMATION)
    )
    private val catalogFile = File(directory, "catalog")
    private val initialized = File(directory, "initialized")
    // Outside the registry directory so losing that directory cannot masquerade as first use.
    private val initializationAnchor = File(directory.parentFile, directory.name + ".initialized")
    private val wrappingIntent = File(directory, "wrapping-intent")
    private val alias = "com.microsoft.identity.storage.rotation." +
        MessageDigest.getInstance("SHA-256")
            .digest("$packageName:${directory.canonicalPath}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    override fun readCatalog(): StorageKeyCatalog {
        if (!exists(catalogFile)) {
            check(!initializationAnchor.exists() && !initialized.exists() && !wrappingIntent.exists() &&
                directory.listFiles()?.none { it.name.startsWith("key-") } == true) {
                "Storage registry is missing."
            }
            createMarker(initializationAnchor)
            createMarker(initialized)
            writeCatalog(StorageKeyCatalog(StorageKeyRotationState(), 0))
        }
        val bytes = readAtomic(catalogFile, MAX_CATALOG_BYTES)
        check(bytes.size >= 32) { "Storage registry is truncated." }
        val body = bytes.copyOfRange(0, bytes.size - 32)
        check(MessageDigest.isEqual(
            MessageDigest.getInstance("SHA-256").digest(body),
            bytes.copyOfRange(bytes.size - 32, bytes.size)
        )) { "Storage registry integrity check failed." }
        val input = DataInputStream(ByteArrayInputStream(body))
        val catalog = input.use {
            check(it.readInt() == CATALOG_MAGIC) { "Unknown storage registry format." }
            val reserved = it.readLong()
            val revision = it.readLong()
            val active = it.readLong().let { value -> if (value == 0L) null else value }
            val observed = it.readLong().let { value -> if (value == -1L) null else value }
            val count = it.readInt()
            check(count in 0..StorageKeyCatalog.MAX_GENERATION.toInt())
            val keys = (0 until count).map { _ ->
                StorageKeyRotationState.KeyMetadata(it.readLong(), it.readLong())
            }
            check(it.read() == -1) { "Trailing registry data." }
            StorageKeyCatalog(StorageKeyRotationState(revision, active, observed, keys), reserved)
        }
        check(catalog.state.activeGeneration == catalog.state.keys.keys.maxOrNull() &&
            catalog.state.keys.values.all {
            val created = it.createdAtEpochMillis
            created != null && created > 0 &&
                created <= (catalog.state.lastObservedAtEpochMillis ?: -1)
        }) { "Storage registry key is missing or invalid." }
        catalog.state.keys.keys.forEach { requireKeyFile(it) }
        // Also complete durability after a previous process failed between rename and fsync.
        syncDirectory()
        return catalog
    }

    override fun writeCatalog(catalog: StorageKeyCatalog) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use {
            it.writeInt(CATALOG_MAGIC)
            it.writeLong(catalog.reservedThrough)
            it.writeLong(catalog.state.revision)
            it.writeLong(catalog.state.activeGeneration ?: 0)
            it.writeLong(catalog.state.lastObservedAtEpochMillis ?: -1)
            it.writeInt(catalog.state.keys.size)
            catalog.state.keys.toSortedMap().values.forEach { key ->
                it.writeLong(key.generation)
                it.writeLong(requireNotNull(key.createdAtEpochMillis))
            }
        }
        val body = bytes.toByteArray()
        writeAtomic(catalogFile, body + MessageDigest.getInstance("SHA-256").digest(body))
    }

    override fun prepareKey(generation: Long) {
        val file = keyFile(generation)
        check(!exists(file) && !File(file.path + ".new").exists()) { "Key generation already exists." }
        val pair = wrappingPair(allowCreate = true)
        val key = AES256SecretKeyGenerator.generateRandomKey()
        val cipher = Cipher.getInstance(WRAP_TRANSFORMATION)
        cipher.init(Cipher.WRAP_MODE, pair.public, oaep())
        val wrapped = WrappedSecretKey(cipher.wrap(key), "AES", WRAP_TRANSFORMATION)
        val serialized = serializer.serialize(wrapped)
        writeAtomic(file, serialized)
        val verified = readKey(generation)
        val expectedBytes = key.encoded
        val verifiedBytes = verified.encoded
        try {
            check(MessageDigest.isEqual(expectedBytes, verifiedBytes)) { "Key verification failed." }
        } finally {
            expectedBytes.fill(0)
            verifiedBytes.fill(0)
        }
    }

    override fun readKey(generation: Long): SecretKey {
        requireKeyFile(generation)
        val bytes = readAtomic(keyFile(generation), MAX_KEY_BYTES)
        // The shared deserializer trusts length fields. Validate our fixed schema before it
        // allocates metadata buffers or logs algorithm names from an untrusted file.
        check(bytes.size == keyTemplate.size &&
            (0 until bytes.size - 256).all { bytes[it] == keyTemplate[it] }) {
            "Invalid wrapped storage key header."
        }
        val wrapped = serializer.deserialize(bytes)
        check(wrapped.algorithm == "AES" && wrapped.cipherTransformation == WRAP_TRANSFORMATION &&
            wrapped.wrappedKeyData.size == 256 && serializer.serialize(wrapped).contentEquals(bytes)) {
            "Invalid wrapped storage key."
        }
        val cipher = Cipher.getInstance(WRAP_TRANSFORMATION)
        cipher.init(Cipher.UNWRAP_MODE, wrappingPair(allowCreate = false).private, oaep())
        val key = cipher.unwrap(wrapped.wrappedKeyData, "AES", Cipher.SECRET_KEY) as SecretKey
        check(key.encoded?.size == 32) { "Invalid storage key size." }
        return key
    }

    override fun deleteKey(generation: Long) {
        val file = keyFile(generation)
        for (candidate in listOf(file, File(file.path + ".bak"), File(file.path + ".new"))) {
            check(!candidate.exists() || candidate.delete()) { "Storage key cleanup failed." }
        }
        syncDirectory()
    }

    private fun wrappingPair(allowCreate: Boolean): KeyPair {
        wrappingKeyLoader?.let { return it(allowCreate) }
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (store.containsAlias(alias)) {
            check(wrappingIntent.exists()) { "Storage wrapping initialization history is missing." }
            val privateKey = store.getKey(alias, null) as? PrivateKey
                ?: error("Storage wrapping key is unavailable.")
            val publicKey = store.getCertificate(alias)?.publicKey
                ?: error("Storage wrapping certificate is unavailable.")
            return KeyPair(publicKey, privateKey)
        }
        check(allowCreate && !wrappingIntent.exists() &&
            directory.listFiles()?.none { it.name.startsWith("key-") } == true) {
            "Storage wrapping key is missing."
        }
        // Persist intent BEFORE generation. An ambiguous/crashed generation is never overwritten.
        createMarker(wrappingIntent)
        val spec = KeyGenParameterSpec.Builder(
            alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setKeySize(2048)
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .build()
        KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").apply {
            initialize(spec)
        }.generateKeyPair()
        return wrappingPair(allowCreate = false)
    }

    private fun keyFile(generation: Long): File {
        require(generation in 1..StorageKeyCatalog.MAX_GENERATION)
        return File(directory, "key-$generation")
    }

    private fun requireKeyFile(generation: Long) {
        if (!exists(keyFile(generation))) {
            throw ClientException(
                StorageKeyRotationErrorCode.GENERATION_MISSING, "Storage key generation is missing."
            )
        }
    }

    private fun createMarker(file: File) {
        check(file.createNewFile()) { "Storage initialization already started." }
        FileOutputStream(file).use { it.write(1); it.fd.sync() }
        syncDirectory(requireNotNull(file.parentFile))
    }

    private fun exists(file: File): Boolean = file.exists() || File(file.path + ".bak").exists()

    private fun readAtomic(file: File, limit: Int): ByteArray =
        AtomicFile(file).openRead().use {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                check(bytes.size() + count <= limit) { "Storage registry file is too large." }
                bytes.write(buffer, 0, count)
            }
            bytes.toByteArray()
        }

    private fun writeAtomic(file: File, bytes: ByteArray) {
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (e: Throwable) {
            atomic.failWrite(stream)
            throw e
        }
        syncDirectory()
        check(readAtomic(file, bytes.size).contentEquals(bytes)) { "Storage commit verification failed." }
    }

    private fun syncDirectory(target: File = directory) = directorySynchronizer(target)

    private fun oaep() =
        OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)

    private companion object {
        const val CATALOG_MAGIC = 0x524B3031
        const val MAX_CATALOG_BYTES = 1024 * 1024
        const val MAX_KEY_BYTES = 4096
        const val WRAP_TRANSFORMATION = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
    }
}

private fun fsyncStorageKeyRegistryDirectory(directory: File) {
    val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
    try {
        Os.fsync(descriptor)
    } finally {
        Os.close(descriptor)
    }
}
