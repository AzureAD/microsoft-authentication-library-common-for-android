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

package com.microsoft.identity.common.java.cache

import com.microsoft.identity.common.components.InMemoryStorageSupplier
import com.microsoft.identity.common.java.dto.AccountRecord
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.interfaces.INameValueStorage
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.interfaces.IStorageSupplier
import com.microsoft.identity.common.java.interfaces.ITransactionalStorageSupplier
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.UUID

/** Uses existing storage fixtures to exercise only the opt-in cache-selection contract. */
class BrokerOAuth2TokenCacheTransactionalStorageTest {
    private val storeName = "transactional-cache-${UUID.randomUUID()}"
    private var memoryEnabled = true

    @Before
    fun setUp() {
        val provider = mock<IFlightsProvider>()
        whenever(provider.isFlightEnabled(CommonFlight.USE_IN_MEMORY_CACHE_FOR_ACCOUNTS_AND_CREDENTIALS))
            .thenAnswer { memoryEnabled }
        val manager = mock<IFlightsManager>()
        whenever(manager.getFlightsProvider(any())).thenReturn(provider)
        CommonFlightsManager.initializeCommonFlightsManager(manager)
    }

    @After
    fun tearDown() = CommonFlightsManager.resetFlightsManager()

    @Test
    fun transactionalSupplierBypassesAnExistingStoreNameOnlyMemoryEntry() {
        val originalComponents = components(InMemoryStorageSupplier())
        val original = cache(originalComponents)
        original.saveAccount(account("original"))
        assertTrue(original is SharedPreferencesAccountCredentialCacheWithMemoryCache)
        val transactionalComponents = components(TransactionalSupplier())
        val transactional = cache(transactionalComponents)
        assertTrue(transactional is SharedPreferencesAccountCredentialCache)
        assertNotSame(original, transactional)
        assertTrue(transactional.accounts.isEmpty())
        transactional.saveAccount(account("transactional"))
        assertEquals("original", original.accounts.single().username)
        assertEquals("transactional", transactional.accounts.single().username)
        assertSame(original, cache(originalComponents))
        assertNotSame(transactional, cache(transactionalComponents))
    }

    @Test
    fun defaultSupplierPreservesFlightControlledSelectionAndMemoryReuse() {
        val components = components(InMemoryStorageSupplier())
        val memory = cache(components)
        assertTrue(memory is SharedPreferencesAccountCredentialCacheWithMemoryCache)
        assertSame(memory, cache(components))
        // Wait for the existing fixture's asynchronous loader before ending this test.
        assertTrue(memory.accounts.isEmpty())
        memoryEnabled = false
        val durable = cache(components)
        assertTrue(durable is SharedPreferencesAccountCredentialCache)
        assertNotSame(durable, cache(components))
        memoryEnabled = true
        assertSame(memory, cache(components))
    }

    @Test
    fun transactionalSuppliersWithTheSameStoreNameStayIsolatedAndObserveLatestStorage() {
        val firstComponents = components(TransactionalSupplier())
        val secondComponents = components(TransactionalSupplier())
        val first = cache(firstComponents)
        val second = cache(secondComponents)
        first.saveAccount(account("first"))
        second.saveAccount(account("second"))
        assertEquals("first", first.accounts.single().username)
        assertEquals("second", second.accounts.single().username)
        val anotherFirst = cache(firstComponents)
        anotherFirst.saveAccount(account("updated"))
        assertEquals("updated", first.accounts.single().username)
        assertEquals("second", second.accounts.single().username)
    }

    @Test
    fun transactionalLoadErrorsReachTheCallerInsteadOfBecomingAnEmptyMemorySnapshot() {
        val storage = mock<INameValueStorage<String>>()
        val supplier = mock<ITransactionalStorageSupplier>()
        whenever(supplier.getEncryptedNameValueStore(storeName, String::class.java)).thenReturn(storage)
        val failure = ClientException(ClientException.DATA_MALFORMED, "Synthetic storage failure.")
        whenever(storage.getAllFilteredByKey(any())).thenAnswer { throw failure }
        whenever(storage.get(any())).thenAnswer { throw failure }
        val cache = cache(components(supplier))
        assertSame(failure, assertThrows(ClientException::class.java) { cache.accounts })
        assertSame(failure, assertThrows(ClientException::class.java) { cache.getAccount("synthetic-key") })
    }

    private fun cache(components: IPlatformComponents): IAccountCredentialCache =
        BrokerOAuth2TokenCache.getCacheToBeUsed(components, storeName)

    private fun components(supplier: IStorageSupplier): IPlatformComponents =
        mock<IPlatformComponents>().also { whenever(it.storageSupplier).thenReturn(supplier) }

    private fun account(username: String) = AccountRecord().apply {
        homeAccountId = "synthetic-home"
        environment = "login.example.test"
        realm = "synthetic-realm"
        localAccountId = "synthetic-local"
        authorityType = "MSSTS"
        this.username = username
    }

    private class TransactionalSupplier(delegate: IStorageSupplier = InMemoryStorageSupplier()) :
        ITransactionalStorageSupplier, IStorageSupplier by delegate
}
