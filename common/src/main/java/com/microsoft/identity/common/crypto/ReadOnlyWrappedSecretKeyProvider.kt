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

import android.content.Context
import com.microsoft.identity.common.crypto.wrappedsecretkey.AbstractWrappedSecretKeySerializer
import com.microsoft.identity.common.crypto.wrappedsecretkey.WrappedSecretKey
import com.microsoft.identity.common.crypto.wrappedsecretkey.WrappedSecretKeyBinaryStreamSerializer
import com.microsoft.identity.common.crypto.wrappedsecretkey.WrappedSecretKeyLegacySerializer
import com.microsoft.identity.common.java.crypto.key.ISecretKeyProvider
import com.microsoft.identity.common.java.crypto.key.StorageKeyRotationErrorCode
import com.microsoft.identity.common.java.exception.ClientException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.KeyStore
import java.security.PrivateKey
import java.util.concurrent.CancellationException
import javax.crypto.Cipher
import javax.crypto.SecretKey

/**
 * Non-destructive reader for legacy wrapped keys, including brokerks/BrokerKey.
 *
 * Use only in a rotating manager's legacy DECRYPTION path. Ordinary legacy writers and
 * AccountManager retain their existing provider. This reader never generates keys, clears caches,
 * deletes files/aliases or rewrites formats. Failed reads leave the original bytes untouched.
 * Legacy RSA-PKCS1 is supported solely for reading previously wrapped keys.
 */
class ReadOnlyWrappedSecretKeyProvider internal constructor(
    private val keyFile: File,
    override val alias: String,
    override val keyTypeIdentifier: String,
    private val keyPairLoader: () -> KeyPair
) : ISecretKeyProvider {
    /** Reads the same package-private location used by the legacy Android wrapped-key providers. */
    @JvmOverloads
    constructor(
        context: Context,
        alias: String,
        filePath: String,
        keyTypeIdentifier: String = "A001"
    ) : this(
        File(context.getDir(context.packageName, Context.MODE_PRIVATE), filePath),
        alias,
        keyTypeIdentifier,
        { loadExistingPair(alias) }
    ) {
        require(File(filePath).name == filePath) { "A wrapped key filename is required." }
    }

    override val cipherTransformation = "AES/CBC/PKCS5Padding"

    override val key: SecretKey
        get() = try {
            val wrapped = deserialize(readExistingFile())
            val isOaep = wrapped.cipherTransformation.equals(
                CipherSpec.oaepCipherSpec.transformation, ignoreCase = true
            ) || wrapped.cipherTransformation.equals(OAEP_ECB, ignoreCase = true)
            check(wrapped.algorithm == "AES" && (isOaep ||
                wrapped.cipherTransformation == CipherSpec.pkcs1CipherSpec.transformation)) {
                "Unsupported legacy wrapping format."
            }
            val cipher = Cipher.getInstance(
                if (isOaep) OAEP_ECB else CipherSpec.pkcs1CipherSpec.transformation
            )
            val pair = keyPairLoader()
            if (isOaep) {
                cipher.init(Cipher.UNWRAP_MODE, pair.private, CipherSpec.oaepCipherSpec.algorithmParameterSpec)
            } else {
                cipher.init(Cipher.UNWRAP_MODE, pair.private)
            }
            val result = cipher.unwrap(wrapped.wrappedKeyData, "AES", Cipher.SECRET_KEY) as SecretKey
            check(result.encoded?.size in listOf(16, 24, 32)) { "Invalid legacy AES key." }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw ClientException(
                StorageKeyRotationErrorCode.REGISTRY_FAILURE, "Legacy storage key read failed."
            )
        }

    private fun readExistingFile(): ByteArray = keyFile.inputStream().use {
        val result = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (true) {
            val count = it.read(buffer)
            if (count < 0) break
            check(result.size() + count <= MAX_FILE_BYTES) { "Legacy wrapped key is too large." }
            result.write(buffer, 0, count)
        }
        check(result.size() > 0) { "Legacy wrapped key is empty." }
        result.toByteArray()
    }

    private fun deserialize(bytes: ByteArray): WrappedSecretKey {
        if (bytes.size < 4 || ByteBuffer.wrap(bytes).int !=
            AbstractWrappedSecretKeySerializer.METADATA_FORMAT_MAGIC_BYTES) {
            return WrappedSecretKeyLegacySerializer().deserialize(bytes)
        }
        check(bytes.size >= 12) { "Truncated legacy wrapped key metadata." }
        val header = ByteBuffer.wrap(bytes)
        header.int
        check(header.int == WrappedSecretKeyBinaryStreamSerializer.ID)
        val length = header.int
        check(length > 0 && length <= bytes.size - 12)
        DataInputStream(ByteArrayInputStream(bytes, 12, length)).use {
            val algorithm = it.readUTF()
            val transformation = it.readUTF()
            val keyLength = it.readInt()
            check(it.read() == -1 && algorithm == "AES" &&
                keyLength == bytes.size - 12 - length && keyLength > 0)
            check(transformation == CipherSpec.pkcs1CipherSpec.transformation ||
                transformation.equals(CipherSpec.oaepCipherSpec.transformation, ignoreCase = true) ||
                transformation.equals(OAEP_ECB, ignoreCase = true))
        }
        // Validate lengths and allowlisted strings before the shared serializer allocates/logs.
        return WrappedSecretKeyBinaryStreamSerializer().deserialize(bytes)
    }

    private companion object {
        const val MAX_FILE_BYTES = 4096
        const val OAEP_ECB = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"

        fun loadExistingPair(alias: String): KeyPair {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            check(store.containsAlias(alias)) { "Legacy wrapping key is missing." }
            val privateKey = store.getKey(alias, null) as? PrivateKey
                ?: error("Legacy wrapping key is unavailable.")
            val publicKey = store.getCertificate(alias)?.publicKey
                ?: error("Legacy wrapping certificate is unavailable.")
            return KeyPair(publicKey, privateKey)
        }
    }
}
