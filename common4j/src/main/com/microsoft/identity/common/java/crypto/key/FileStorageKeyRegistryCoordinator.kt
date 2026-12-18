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
package com.microsoft.identity.common.java.crypto.key

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.withLock

/**
 * Process and JVM coordination for a canonical registry directory.
 *
 * JVM readers share one OS read lock (not overlapping FileLocks). Different processes acquire
 * shared locks on the same permanent inode. Locks are held until synchronous work actually
 * completes; no timeout releases a lease while a native operation is still running.
 */
class FileStorageKeyRegistryCoordinator private constructor(private val directory: File) :
    StorageKeyRegistryCoordinator {
    private val usage = ReentrantReadWriteLock(true)
    private val catalogMutex = ReentrantLock(true)
    private val preparationMutex = ReentrantLock(true)
    private val readersMutex = Any()
    private var readers = 0
    private var readerFile: RandomAccessFile? = null
    private var readerLock: FileLock? = null

    override val hasUsage: Boolean
        get() = usage.readHoldCount != 0 || usage.isWriteLockedByCurrentThread

    override fun <T> shared(block: () -> T): T {
        if (hasUsage) return block()
        return usage.readLock().withLock {
            synchronized(readersMutex) {
                if (readers == 0) {
                    val file = RandomAccessFile(File(directory, "usage.lock"), "rw")
                    try {
                        readerLock = file.channel.lock(0, Long.MAX_VALUE, true)
                        readerFile = file
                    } catch (e: Throwable) {
                        file.close()
                        throw e
                    }
                }
                readers++
            }
            try {
                block()
            } finally {
                synchronized(readersMutex) {
                    readers--
                    if (readers == 0) {
                        try {
                            readerLock?.release()
                        } finally {
                            readerLock = null
                            readerFile?.close()
                            readerFile = null
                        }
                    }
                }
            }
        }
    }

    override fun <T> exclusive(block: () -> T): T {
        if (usage.isWriteLockedByCurrentThread) return block()
        check(usage.readHoldCount == 0) { "Cannot upgrade a storage usage lease." }
        return usage.writeLock().withLock { fileLock("usage.lock", block) }
    }

    override fun <T> catalog(block: () -> T): T =
        mutexFileLock(catalogMutex, "catalog.lock", block)

    override fun <T> preparation(block: () -> T): T =
        mutexFileLock(preparationMutex, "preparation.lock", block)

    private fun <T> mutexFileLock(mutex: ReentrantLock, name: String, block: () -> T): T =
        mutex.withLock {
            if (mutex.holdCount > 1) block() else fileLock(name, block)
        }

    private fun <T> fileLock(name: String, block: () -> T): T =
        RandomAccessFile(File(directory, name), "rw").use { file ->
            val lock = file.channel.lock()
            try {
                block()
            } finally {
                lock.release()
            }
        }

    companion object {
        // Never evict: separate JVM coordinators for a live path would overlap OS locks.
        private val instances = ConcurrentHashMap<String, FileStorageKeyRegistryCoordinator>()

        /** Returns the sole JVM coordinator for this canonical directory, creating it if needed. */
        @JvmStatic
        fun forDirectory(directory: File): FileStorageKeyRegistryCoordinator {
            val canonical = directory.canonicalFile
            check(canonical.isDirectory || canonical.mkdirs()) { "Registry directory unavailable." }
            return instances.computeIfAbsent(canonical.path) {
                FileStorageKeyRegistryCoordinator(canonical)
            }
        }
    }
}
