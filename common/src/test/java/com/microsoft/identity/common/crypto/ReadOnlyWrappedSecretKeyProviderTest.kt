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

import com.microsoft.identity.common.crypto.wrappedsecretkey.WrappedSecretKey
import com.microsoft.identity.common.crypto.wrappedsecretkey.WrappedSecretKeyBinaryStreamSerializer
import com.microsoft.identity.common.java.crypto.key.AES256SecretKeyGenerator
import com.microsoft.identity.common.java.exception.ClientException
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.util.UUID
import javax.crypto.Cipher

/** Software wrapping validates non-destructive reads, not Android Keystore behavior. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ReadOnlyWrappedSecretKeyProviderTest {
    private val directory = File("build/read-only-key-tests/${UUID.randomUUID()}").apply { mkdirs() }
    private val file = File(directory, "brokerks")
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val key = AES256SecretKeyGenerator.generateRandomKey()
    private val reader get() = ReadOnlyWrappedSecretKeyProvider(file, "BrokerKey", "A001") { pair }

    @After
    fun cleanUp() {
        directory.deleteRecursively()
    }

    @Test
    fun legacyAndMetadataWrappedKeysReadWithoutChangingOriginalBytes() {
        val cipher = Cipher.getInstance(CipherSpec.pkcs1CipherSpec.transformation)
        cipher.init(Cipher.WRAP_MODE, pair.public)
        val wrapped = cipher.wrap(key)
        val metadata = WrappedSecretKeyBinaryStreamSerializer().serialize(
            WrappedSecretKey(wrapped, "AES", CipherSpec.pkcs1CipherSpec.transformation)
        )
        for (original in listOf(wrapped, metadata)) {
            file.writeBytes(original)
            assertArrayEquals(key.encoded, reader.key.encoded)
            assertArrayEquals(original, file.readBytes())
        }
    }

    @Test
    fun metadataOaepIsReadableIndependentlyOfCurrentFlights() {
        val transformation = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.WRAP_MODE, pair.public, CipherSpec.oaepCipherSpec.algorithmParameterSpec)
        val original = WrappedSecretKeyBinaryStreamSerializer().serialize(
            WrappedSecretKey(cipher.wrap(key), "AES", CipherSpec.oaepCipherSpec.transformation)
        )
        file.writeBytes(original)
        assertArrayEquals(key.encoded, reader.key.encoded)
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun missingEmptyMalformedAndUnwrapFailuresNeverDeleteOrCreateMaterial() {
        assertThrows(ClientException::class.java) { reader.key }
        assertFalse(file.exists())
        val malformedHeader = ByteBuffer.allocate(12).putInt(0x00FF3CAB).putInt(1)
            .putInt(Int.MAX_VALUE).array()
        for (original in listOf(byteArrayOf(), byteArrayOf(1, 2, 3), malformedHeader)) {
            file.writeBytes(original)
            assertThrows(ClientException::class.java) { reader.key }
            assertArrayEquals(original, file.readBytes())
        }
        val cipher = Cipher.getInstance(CipherSpec.pkcs1CipherSpec.transformation)
        cipher.init(Cipher.WRAP_MODE, pair.public)
        val original = cipher.wrap(key)
        file.writeBytes(original)
        val unavailable = ReadOnlyWrappedSecretKeyProvider(file, "BrokerKey", "A001") {
            throw IOException("Untrusted provider metadata")
        }
        val error = assertThrows(ClientException::class.java) { unavailable.key }
        assertFalse(error.message.orEmpty().contains("Untrusted"))
        assertArrayEquals(original, file.readBytes())
        assertArrayEquals(key.encoded, reader.key.encoded)
    }
}
