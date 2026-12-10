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
import com.microsoft.identity.common.java.crypto.StorageEncryptionManager
import com.microsoft.identity.common.java.crypto.VersionedStorageEncryptionManager
import com.microsoft.identity.common.java.crypto.key.FileStorageKeyRegistryCoordinator
import java.io.File
import java.security.MessageDigest

/**
 * Durable rotation for app-private stores only; never use for shared AccountManager ciphertext.
 *
 * The namespace must be stable for the lifetime of the associated stores. All ciphertext and
 * recovery files using this namespace must participate in usage leases and the retirement scan.
 * The registry lives in no-backup storage; restoring ciphertext without its registry fails closed.
 */
class AndroidRotatingStorageEncryptionManager private constructor(
    directory: File,
    packageName: String,
    legacyManager: StorageEncryptionManager,
    enabled: () -> Boolean
) : VersionedStorageEncryptionManager(
    legacyManager,
    AndroidStorageKeyRegistryBackend(directory, packageName),
    FileStorageKeyRegistryCoordinator.forDirectory(directory),
    enabled
) {
    /** Creates a manager sharing the canonical-path coordinator with all equivalent instances. */
    constructor(
        context: Context,
        namespace: String,
        legacyManager: StorageEncryptionManager,
        enabled: () -> Boolean
    ) : this(directory(context, namespace), context.packageName, legacyManager, enabled)

    private companion object {
        fun directory(context: Context, namespace: String): File {
            require(namespace.isNotBlank()) { "Storage namespace is required." }
            val digest = MessageDigest.getInstance("SHA-256").digest(namespace.toByteArray(Charsets.UTF_8))
            val name = digest.joinToString("") { "%02x".format(it.toInt() and 255) }
            return File(context.noBackupFilesDir, "storage-key-registry-$name").canonicalFile
        }
    }
}
