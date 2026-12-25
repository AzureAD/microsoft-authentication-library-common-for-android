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

import javax.crypto.SecretKey

/**
 * Durable catalog including a never-decreasing reservation counter. Abandoned preparations burn
 * their identifier: neither a crash nor retirement permits an identifier to be reused.
 */
data class StorageKeyCatalog(val state: StorageKeyRotationState, val reservedThrough: Long) {
    init {
        require(reservedThrough in 0..MAX_GENERATION)
        require(state.keys.keys.all { it <= reservedThrough })
        require(state.activeGeneration != null || state.keys.isEmpty())
    }

    companion object {
        /** Largest identifier representable by R001..RZZZ. */
        const val MAX_GENERATION = 46655L
    }
}

/**
 * Platform durability boundary. Implementations must not recover load errors by generating keys.
 * Catalog operations run under [StorageKeyRegistryCoordinator.catalog]; immutable key I/O does not.
 */
interface StorageKeyRegistryBackend {
    /** Reads durable metadata, initializing only a genuinely new registry. */
    fun readCatalog(): StorageKeyCatalog

    /** Atomically persists metadata and reports any write/durability error. */
    fun writeCatalog(catalog: StorageKeyCatalog)

    /** Generates, wraps and durably writes a reserved, never-used generation. */
    fun prepareKey(generation: Long)

    /** Rereads and unwraps existing material only. Missing or corrupt data must fail. */
    fun readKey(generation: Long): SecretKey

    /** Deletes only an already-unlisted generation; failures may leave an unreachable orphan. */
    fun deleteKey(generation: Long)
}

/**
 * Shared across every manager targeting the same canonical registry. Production implementations
 * coordinate both threads and processes. Lock order is usage, then catalog; preparation has its
 * own lock and must never acquire usage while holding it.
 */
interface StorageKeyRegistryCoordinator {
    /** True when this thread already holds a shared or exclusive usage lease. */
    val hasUsage: Boolean

    /** Short, reentrant catalog transaction. */
    fun <T> catalog(block: () -> T): T

    /** Concurrent, reentrant shared usage lease. */
    fun <T> shared(block: () -> T): T

    /** Exclusive activation/retirement fence; upgrading a shared lease is forbidden. */
    fun <T> exclusive(block: () -> T): T

    /** Serializes wrapping-alias initialization without blocking normal readers. */
    fun <T> preparation(block: () -> T): T
}
