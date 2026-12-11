//  Copyright (c) Microsoft Corporation.
//  All rights reserved.
//
//  This code is licensed under the MIT License.
//
//  Permission is hereby granted, free of charge, to any person obtaining a copy
//  of this software and associated documentation files(the "Software"), to deal
//  in the Software without restriction, including without limitation the rights
//  to use, copy, modify, merge, publish, distribute, sublicense, and / or sell
//  copies of the Software, and to permit persons to whom the Software is
//  furnished to do so, subject to the following conditions :
//
//  The above copyright notice and this permission notice shall be included in
//  all copies or substantial portions of the Software.
//
//  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
//  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
//  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
//  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
//  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
//  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
//  THE SOFTWARE.
package com.microsoft.identity.common.internal.activebrokerdiscovery

import android.content.Context
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.microsoft.identity.common.adal.internal.AuthenticationSettings
import com.microsoft.identity.common.components.AndroidStorageSupplier
import com.microsoft.identity.common.crypto.AndroidAuthSdkStorageEncryptionManager
import com.microsoft.identity.common.crypto.MockData
import com.microsoft.identity.common.exception.BrokerCommunicationException
import com.microsoft.identity.common.internal.broker.BrokerData
import com.microsoft.identity.common.internal.broker.BrokerData.Companion.prodCompanyPortal
import com.microsoft.identity.common.internal.broker.BrokerData.Companion.prodMicrosoftAuthenticator
import com.microsoft.identity.common.internal.broker.ipc.AbstractIpcStrategyWithServiceValidation
import com.microsoft.identity.common.internal.broker.ipc.BrokerOperationBundle
import com.microsoft.identity.common.internal.broker.ipc.IIpcStrategy
import com.microsoft.identity.common.internal.cache.ClientActiveBrokerCache
import com.microsoft.identity.common.internal.cache.SharedPreferencesFileManager
import com.microsoft.identity.common.java.crypto.StorageEncryptionManager
import com.microsoft.identity.common.java.crypto.key.AES256SecretKeyGenerator
import com.microsoft.identity.common.java.crypto.key.ISecretKeyProvider
import com.microsoft.identity.common.java.crypto.key.PredefinedKeyProvider
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ClientException.ONLY_SUPPORTS_ACCOUNT_MANAGER_ERROR_CODE
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightConfig
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.opentelemetry.BrokerDiscoveryTelemetryConstants
import com.microsoft.identity.common.java.opentelemetry.DefaultOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.IOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import com.microsoft.identity.common.java.opentelemetry.SpanName
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.StatusCode
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class BrokerDiscoveryClientTests {

    companion object {
        /**
         * Mirrors ClientActiveBrokerCache.BROKER_METADATA_CACHE_STORE_ON_BROKER_SDK_SIDE_STORAGE_NAME
         * (which is private). Centralized here to reduce drift if the production name changes.
         */
        private const val BROKER_SDK_CACHE_FILE_NAME = "BROKER_METADATA_CACHE_STORE_ON_BROKER_SDK_SIDE"
    }

    /**
     * Happy scenario.
     * - First time querying (nothing in the cache).
     * - AuthApp and CP are installed. Both app supports the new election mechanism
     *      (Account Manager shall not be used).
     * - AuthApp is the active broker.
     **/
    @Test
    fun testQueryFromBroker(){
        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                throw IllegalStateException()
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    if (bundle.targetBrokerAppPackageName == prodMicrosoftAuthenticator.packageName ||
                            bundle.targetBrokerAppPackageName == prodCompanyPortal.packageName) {
                        val returnBundle = Bundle()
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY,
                            prodMicrosoftAuthenticator.packageName
                        )
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY,
                            prodMicrosoftAuthenticator.signingCertificateThumbprint
                        )
                        return returnBundle
                    }

                    throw IllegalStateException()
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return true
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled =  {
                it == prodMicrosoftAuthenticator || it == prodCompanyPortal
            },
            isValidBroker = { true }
        )

        Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBroker())
    }

    /**
     * The brokers don't support the new election mechanism.
     * Account Manager is used instead.
     * */
    @Test
    fun testQueryFromLegacyBroker(){
        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                return@BrokerDiscoveryClient prodCompanyPortal
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    throw BrokerCommunicationException(
                        BrokerCommunicationException.Category.OPERATION_NOT_SUPPORTED_ON_SERVER_SIDE,
                        IIpcStrategy.Type.CONTENT_PROVIDER,
                        null,
                        null
                    )
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return true
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled =  {
                it == prodMicrosoftAuthenticator || it == prodCompanyPortal
            },
            isValidBroker = { true }
        )

        Assert.assertEquals(prodCompanyPortal, client.getActiveBroker())
    }

    /**
     * If we get an ONLY_SUPPORTS_ACCOUNT_MANAGER_ERROR_CODE error.
     * AccountManager shall be used (but not cached).
     **/
    @Test
    fun testQuery_V0ProtocolErrorReturned(){
        val cache = InMemoryActiveBrokerCache()
        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                return@BrokerDiscoveryClient prodCompanyPortal
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    throw ClientException(ONLY_SUPPORTS_ACCOUNT_MANAGER_ERROR_CODE)
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return true
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled =  {
                it == prodMicrosoftAuthenticator || it == prodCompanyPortal
            },
            isValidBroker = { true }
        )
        Assert.assertEquals(prodCompanyPortal, client.getActiveBroker())
        Assert.assertTrue(cache.shouldUseAccountManager())
        Assert.assertNull(cache.getCachedActiveBroker())
    }

    /**
     * If we ping the broker that doesn't support the new broker election logic,
     * an error shall be returned. AccountManager shall be used (but not cached).
     **/
    @Test
    fun testQuery_UnsupportedBrokerErrorReturned(){
        val cache = InMemoryActiveBrokerCache()
        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                return@BrokerDiscoveryClient prodMicrosoftAuthenticator
            },
            ipcStrategy = object : AbstractIpcStrategyWithServiceValidation() {
                override fun communicateToBrokerAfterValidation(bundle: BrokerOperationBundle): Bundle? {
                    throw IllegalStateException()
                }

                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return false
                }

                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled =  {
                it == prodMicrosoftAuthenticator || it == prodCompanyPortal
            },
            isValidBroker = { true }
        )

        Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBroker())
        Assert.assertTrue(cache.shouldUseAccountManager())
        Assert.assertNull(cache.getCachedActiveBroker())
    }
    
    /**
     * No Broker is installed.
     **/
    @Test
    fun testQuery_NoBrokerInstalled(){
        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                return@BrokerDiscoveryClient null
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    throw IllegalStateException()
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return true
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled =  {
                return@BrokerDiscoveryClient false
            },
            isValidBroker = { true }
        )

        Assert.assertNull(client.getActiveBroker())
    }

    /**
     * Test relying on cached value
     * */
    @Test
    fun testCache() {
        val cache = InMemoryActiveBrokerCache()
        cache.setCachedActiveBroker(prodMicrosoftAuthenticator)

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                throw IllegalStateException()
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    throw IllegalStateException()
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return true
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled =  {
                it == prodMicrosoftAuthenticator || it == prodCompanyPortal
            },
            isValidBroker = { true }
        )

        Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBroker())
    }

    /**
     * There is already a cached active broker, but all the apps have been uninstalled.
     **/
    @Test
    fun testCache_AppUninstalled() {
        val cache = InMemoryActiveBrokerCache()
        cache.setCachedActiveBroker(prodMicrosoftAuthenticator)

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                return@BrokerDiscoveryClient null
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    throw IllegalStateException()
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return true
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled =  {
                return@BrokerDiscoveryClient false
            },
            isValidBroker = { true }
        )

        Assert.assertNull(client.getActiveBroker())
        Assert.assertNull(cache.getCachedActiveBroker())
    }

    /**
     * There is no a cached active broker, but the installed app is a malicious app (signed by unknown key)
     **/
    @Test
    fun test_ReplacedByMaliciousApp() {
        val cache = InMemoryActiveBrokerCache()

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                return@BrokerDiscoveryClient null
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    throw IllegalStateException()
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return true
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled =  { it == prodMicrosoftAuthenticator },
            isValidBroker = { false }
        )

        Assert.assertNull(client.getActiveBroker())
        Assert.assertNull(cache.getCachedActiveBroker())
    }

    /**
     * There is already a cached active broker, but the installed app is a malicious app (signed by unknown key)
     **/
    @Test
    fun testCache_ReplacedByMaliciousApp() {
        val cache = InMemoryActiveBrokerCache()
        cache.setCachedActiveBroker(prodMicrosoftAuthenticator)

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                return@BrokerDiscoveryClient null
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    throw IllegalStateException()
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return true
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled =  { it == prodMicrosoftAuthenticator },
            isValidBroker = { false }
        )

        Assert.assertNull(client.getActiveBroker())
        Assert.assertNull(cache.getCachedActiveBroker())
    }

    /**
     * There is already a cached active broker, but it no longer supports the IPC strategy.
     * The cache should be invalidated and discovery should continue with other broker candidates.
     **/
    @Test
    fun testCache_CachedBrokerNoLongerSupportsIpc() {
        val cache = InMemoryActiveBrokerCache()
        cache.setCachedActiveBroker(prodMicrosoftAuthenticator)

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                throw IllegalStateException("AccountManager should not be used when another broker supports IPC.")
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    if (bundle.targetBrokerAppPackageName == prodCompanyPortal.packageName) {
                        val returnBundle = Bundle()
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY,
                            prodCompanyPortal.packageName
                        )
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY,
                            prodCompanyPortal.signingCertificateThumbprint
                        )
                        return returnBundle
                    }

                    throw IllegalStateException("Unsupported broker should not be used as the cached active broker.")
                }

                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return targetedBrokerPackageName == prodCompanyPortal.packageName
                }

                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled = { brokerData ->
                brokerData == prodMicrosoftAuthenticator || brokerData == prodCompanyPortal
            },
            isValidBroker = { true }
        )

        Assert.assertEquals(prodCompanyPortal, client.getActiveBroker())
        Assert.assertEquals(prodCompanyPortal, cache.getCachedActiveBroker())
    }

    /**
     * Authenticator is cached as active broker.
     * If queried, the actual active broker is Company Portal.
     * We're forcing to skip cache in this test.
     **/
    @Test
    fun testSkipCache() {
        val cache = InMemoryActiveBrokerCache()
        cache.setCachedActiveBroker(prodMicrosoftAuthenticator)

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                throw IllegalStateException()
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    if (bundle.targetBrokerAppPackageName == prodMicrosoftAuthenticator.packageName ||
                        bundle.targetBrokerAppPackageName == prodCompanyPortal.packageName) {
                        val returnBundle = Bundle()
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY,
                            prodCompanyPortal.packageName
                        )
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY,
                            prodCompanyPortal.signingCertificateThumbprint
                        )
                        return returnBundle
                    }

                    throw IllegalStateException()
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return true
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled =  {
                it == prodMicrosoftAuthenticator || it == prodCompanyPortal
            },
            isValidBroker = { true }
        )

        Assert.assertEquals(prodCompanyPortal, client.getActiveBroker(shouldSkipCache = true))
        Assert.assertEquals(prodCompanyPortal, cache.getCachedActiveBroker())
    }

    /**
     * Create 3 clients. Try to make requests from multiple coroutines (same thread).
     * Only 1 IPC call should be made. The rest should read from cache.
     **/
    @Test
    fun testRaceCondition_MultiCoroutines(){
        val queriedAuthenticator = AtomicBoolean(false)
        val queriedCompanyPortal = AtomicBoolean(false)
        val cache = InMemoryActiveBrokerCache()

        val countDownLatch = CountDownLatch(3)

        val client1 = getClientForConcurrencyTest(queriedAuthenticator, queriedCompanyPortal, cache)
        val client2 = getClientForConcurrencyTest(queriedAuthenticator, queriedCompanyPortal, cache)
        val client3 = getClientForConcurrencyTest(queriedAuthenticator, queriedCompanyPortal, cache)


        // Coroutine (Same thread, multiple coroutines)
        runBlocking {
            launch {
                Assert.assertEquals(prodCompanyPortal, client1.getActiveBroker())
                Assert.assertEquals(prodCompanyPortal, client2.getActiveBroker())
                Assert.assertEquals(prodCompanyPortal, client3.getActiveBroker())
                countDownLatch.countDown()
            }
            launch {
                Assert.assertEquals(prodCompanyPortal, client2.getActiveBroker())
                Assert.assertEquals(prodCompanyPortal, client3.getActiveBroker())
                Assert.assertEquals(prodCompanyPortal, client1.getActiveBroker())
                countDownLatch.countDown()
            }
            launch {
                Assert.assertEquals(prodCompanyPortal, client3.getActiveBroker())
                Assert.assertEquals(prodCompanyPortal, client1.getActiveBroker())
                Assert.assertEquals(prodCompanyPortal, client2.getActiveBroker())
                countDownLatch.countDown()
            }
        }

        countDownLatch.await()
    }

    /**
     * Create 3 clients. Try to make requests from multiple threads.
     * Only 1 IPC call should be made. The rest should read from cache.
     **/
    @Test
    fun testRaceCondition_MultiThread(){
        val queriedAuthenticator = AtomicBoolean(false)
        val queriedCompanyPortal = AtomicBoolean(false)
        val cache = InMemoryActiveBrokerCache()

        val countDownLatch = CountDownLatch(3)

        val client1 = getClientForConcurrencyTest(queriedAuthenticator, queriedCompanyPortal, cache)
        val client2 = getClientForConcurrencyTest(queriedAuthenticator, queriedCompanyPortal, cache)
        val client3 = getClientForConcurrencyTest(queriedAuthenticator, queriedCompanyPortal, cache)

        Thread().run {
            Assert.assertEquals(prodCompanyPortal, client1.getActiveBroker())
            Assert.assertEquals(prodCompanyPortal, client2.getActiveBroker())
            Assert.assertEquals(prodCompanyPortal, client3.getActiveBroker())
            countDownLatch.countDown()
        }
        Thread().run {
            Assert.assertEquals(prodCompanyPortal, client2.getActiveBroker())
            Assert.assertEquals(prodCompanyPortal, client3.getActiveBroker())
            Assert.assertEquals(prodCompanyPortal, client1.getActiveBroker())
            countDownLatch.countDown()
        }
        Thread().run {
            Assert.assertEquals(prodCompanyPortal, client3.getActiveBroker())
            Assert.assertEquals(prodCompanyPortal, client1.getActiveBroker())
            Assert.assertEquals(prodCompanyPortal, client2.getActiveBroker())
            countDownLatch.countDown()
        }

        countDownLatch.await()
    }

    // Returns a client which will throw an error if
    // AuthApp/CP is queried via IPC more than once - each.
    private fun getClientForConcurrencyTest(queriedAuthenticator: AtomicBoolean,
                                            queriedCompanyPortal: AtomicBoolean,
                                            cache: InMemoryActiveBrokerCache) : BrokerDiscoveryClient {
        return BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                throw IllegalStateException("Result shouldn't be obtained from AccountManager")
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    if (bundle.targetBrokerAppPackageName == prodMicrosoftAuthenticator.packageName) {
                        if (!queriedAuthenticator.compareAndSet(false,true)) {
                            throw IllegalStateException("AuthApp shouldn't be invoked more than once.")
                        }

                        val returnBundle = Bundle()
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY,
                            prodCompanyPortal.packageName
                        )
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY,
                            prodCompanyPortal.signingCertificateThumbprint
                        )
                        return returnBundle
                    }

                    if (bundle.targetBrokerAppPackageName == prodCompanyPortal.packageName) {
                        if (!queriedCompanyPortal.compareAndSet(false, true)) {
                            throw IllegalStateException("CP shouldn't be invoked more than once.")
                        }

                        // Let's say if this guy throws an error.
                        throw UnsupportedOperationException("CP error.")
                    }

                    throw UnsupportedOperationException("Unknown broker app.")
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return true
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled =  {
                it == prodMicrosoftAuthenticator || it == prodCompanyPortal
            },
            isValidBroker = { true }
        )
    }

    /**
     * Test if authapp does not support broker discovery, but cp does.
     * */
    @Test
    fun testOneAppDoesNotSupportNewBrokerDiscovery() {
        val cache = InMemoryActiveBrokerCache()

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                throw IllegalStateException()
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    if (bundle.targetBrokerAppPackageName == prodCompanyPortal.packageName) {
                        val returnBundle = Bundle()
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY,
                            prodCompanyPortal.packageName
                        )
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY,
                            prodCompanyPortal.signingCertificateThumbprint
                        )
                        return returnBundle
                    }

                    throw BrokerCommunicationException(
                        BrokerCommunicationException.Category.OPERATION_NOT_SUPPORTED_ON_SERVER_SIDE,
                        IIpcStrategy.Type.CONTENT_PROVIDER,
                        null,
                        null
                    )
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return prodMicrosoftAuthenticator.packageName == targetedBrokerPackageName
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled =  {
                it == prodMicrosoftAuthenticator || it == prodCompanyPortal
            },
            isValidBroker = { true }
        )

        Assert.assertEquals(prodCompanyPortal, client.getActiveBroker())
        Assert.assertFalse(cache.shouldUseAccountManager())
    }

    /**
     * Making 2 calls, the first one when the broker is not installed.
     * Then make a request after the broker is installed.
     * */
    @Test
    fun testBrokerAppRecentlyInstalled(){
        val cache = InMemoryActiveBrokerCache()
        var installedBrokerApp: BrokerData? = null

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                return@BrokerDiscoveryClient installedBrokerApp
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    installedBrokerApp?.let {
                        if (bundle.targetBrokerAppPackageName == it.packageName) {
                            val returnBundle = Bundle()
                            returnBundle.putString(
                                BrokerDiscoveryClient.ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY,
                                it.packageName
                            )
                            returnBundle.putString(
                                BrokerDiscoveryClient.ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY,
                                it.signingCertificateThumbprint
                            )
                            return returnBundle
                        }
                    }

                    throw IllegalStateException()
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return true
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled =  {
                return@BrokerDiscoveryClient installedBrokerApp != null
            },
            isValidBroker = { true }
        )

        // First call, no broker installed.
        Assert.assertNull(client.getActiveBroker())

        // Then install Authenticator!
        installedBrokerApp = prodMicrosoftAuthenticator

        // Second call, Authenticator is installed.
        Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBroker())
    }

    /**
     * Test that the value is read from in memory cache, not going through the discovery flow or even the storage.
     * For this test, we'll persist a value in storage. After the first read, the storage should never be accessed again.
     **/
    @Test
    fun testReadFromInMemoryCache_WithValueInStorage() {
        val cache = object : InMemoryActiveBrokerCache() {
            var readCount = 0
            override fun getCachedActiveBroker(): BrokerData? {
                readCount++
                return super.getCachedActiveBroker()
            }
        }
        cache.setCachedActiveBroker(prodMicrosoftAuthenticator)

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                throw IllegalStateException("getActiveBrokerFromAccountManager should not be called when reading from cache")
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    throw IllegalStateException("communicateToBroker should not be called when reading from cache")
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return targetedBrokerPackageName == prodMicrosoftAuthenticator.packageName
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled = { packageName ->
                packageName == prodMicrosoftAuthenticator
            },
            isValidBroker = { brokerData ->
                brokerData == prodMicrosoftAuthenticator
            }
        )

        Assert.assertNull(client.cachedData)
        Assert.assertEquals(0, cache.readCount)

        // Trigger "reading from storage"
        val result = client.getActiveBrokerWithInMemoryCache(null)

        Assert.assertEquals(prodMicrosoftAuthenticator, result)
        Assert.assertEquals(prodMicrosoftAuthenticator, client.cachedData!!.brokerData)
        Assert.assertEquals(1, cache.readCount)

        // If we invoke the API again, the read count should not increase, as the value is read from in-memory cache.
        client.getActiveBrokerWithInMemoryCache(null)
        Assert.assertEquals(prodMicrosoftAuthenticator, client.cachedData!!.brokerData)
        Assert.assertEquals(1, cache.readCount)
    }

    /**
     * Test that the value is read from in memory cache, not going through the discovery flow or even the storage.
     **/
    @Test
    fun testReadFromInMemoryCache_WithEmptyStorage() {
        val cache = object : InMemoryActiveBrokerCache() {
            var readCount = 0
            override fun getCachedActiveBroker(): BrokerData? {
                readCount++
                return super.getCachedActiveBroker()
            }
        }

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                throw IllegalStateException("getActiveBrokerFromAccountManager should not be called when the ipc operation succeeded.")
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    if (bundle.targetBrokerAppPackageName == prodMicrosoftAuthenticator.packageName) {
                        val returnBundle = Bundle()
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY,
                            prodMicrosoftAuthenticator.packageName
                        )
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY,
                            prodMicrosoftAuthenticator.signingCertificateThumbprint
                        )
                        return returnBundle
                    }

                    throw IllegalStateException()
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return true
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled = { packageName ->
                packageName == prodMicrosoftAuthenticator
            },
            isValidBroker = { brokerData ->
                brokerData == prodMicrosoftAuthenticator
            }
        )

        Assert.assertNull(client.cachedData)
        Assert.assertEquals(0, cache.readCount)

        // Trigger "reading from storage"
        val result = client.getActiveBrokerWithInMemoryCache(null)

        Assert.assertEquals(prodMicrosoftAuthenticator, result)
        Assert.assertEquals(prodMicrosoftAuthenticator, cache.activeBroker)
        Assert.assertEquals(prodMicrosoftAuthenticator, client.cachedData!!.brokerData)
        Assert.assertEquals(1, cache.readCount)

        // If we invoke the API again, the read count should not increase, as the value is read from in-memory cache.
        client.getActiveBrokerWithInMemoryCache(null)
        Assert.assertEquals(prodMicrosoftAuthenticator, client.cachedData!!.brokerData)
        Assert.assertEquals(1, cache.readCount)
    }

    /**
     * Test that if the broker is not installed, we will never perform any IPC or storage read after the first attempt.
     **/
    @Test
    fun testReadFromInMemoryCache_BrokerNotInstalled() {
        val cache = object : InMemoryActiveBrokerCache() {
            var readCount = 0
            override fun getCachedActiveBroker(): BrokerData? {
                readCount++
                return super.getCachedActiveBroker()
            }
        }

        var accountManagerReadCount = 0
        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                accountManagerReadCount++
                null
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    throw IllegalStateException()
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return true
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled = { false },
            isValidBroker = { false }
        )

        Assert.assertNull(client.cachedData)
        Assert.assertEquals(0, cache.readCount)

        // Trigger "reading from storage"
        val result = client.getActiveBrokerWithInMemoryCache(null)

        Assert.assertNull(result)
        Assert.assertNull(cache.activeBroker)
        Assert.assertNull(client.cachedData!!.brokerData)
        Assert.assertEquals(1, cache.readCount)
        Assert.assertEquals(1, accountManagerReadCount)

        // If we invoke the API again, the read counts should not increase, as the value is read from in-memory cache.
        client.getActiveBrokerWithInMemoryCache(null)
        Assert.assertNull(client.cachedData!!.brokerData)
        Assert.assertEquals(1, cache.readCount)
        Assert.assertEquals(1, accountManagerReadCount)
    }

    /**
     * Test concurrent access to in-memory cache from multiple coroutines.
     * All coroutines should read from cache without triggering discovery flow or storage operations.
     **/
    @Test
    fun testReadFromInMemoryCache_ConcurrentCoroutines() {
        val cache = object : InMemoryActiveBrokerCache() {
            val readCount = AtomicInteger(0)
            override fun getCachedActiveBroker(): BrokerData? {
                readCount.incrementAndGet()
                return super.getCachedActiveBroker()
            }
        }
        // Pre-populate the cache with Microsoft Authenticator as the active broker
        cache.setCachedActiveBroker(prodMicrosoftAuthenticator)

        // Create multiple clients that share the same cache
        val client = getClientForInMemoryCacheTest(cache)

        // Run multiple coroutines concurrently (same thread, multiple coroutines)
        runBlocking {
            launch {
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
            }
            launch {
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
            }
            launch {
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
            }
        }

        // Verify the cache state after all concurrent operations
        Assert.assertEquals(prodMicrosoftAuthenticator, client.cachedData!!.brokerData)
        Assert.assertEquals(1, cache.readCount.get())
    }

    /**
     * Test concurrent access to in-memory cache from multiple threads.
     * All threads should read from cache without triggering discovery flow or storage operations.
     **/
    @Test
    fun testReadFromInMemoryCache_Concurrent() {
        val cache = object : InMemoryActiveBrokerCache() {
            val readCount = AtomicInteger(0)
            override fun getCachedActiveBroker(): BrokerData? {
                readCount.incrementAndGet()
                return super.getCachedActiveBroker()
            }
        }
        // Pre-populate the cache with Microsoft Authenticator as the active broker
        cache.setCachedActiveBroker(prodMicrosoftAuthenticator)

        val countDownLatch = CountDownLatch(3)
        val client = getClientForInMemoryCacheTest(cache)

        // Start multiple threads that all try to get the active broker
        Thread {
            try {
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
            } finally {
                countDownLatch.countDown()
            }
        }.start()

        Thread {
            try {
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
            } finally {
                countDownLatch.countDown()
            }
        }.start()

        Thread {
            try {
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
                Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
            } finally {
                countDownLatch.countDown()
            }
        }.start()

        // Wait for all threads to complete
        countDownLatch.await()

        // Verify the cache state after all concurrent operations
        Assert.assertEquals(prodMicrosoftAuthenticator, client.cachedData!!.brokerData)
        Assert.assertEquals(1, cache.readCount.get())
    }

    // Helper method to create a client that will fail if any discovery operations are triggered
    private fun getClientForInMemoryCacheTest(cache: InMemoryActiveBrokerCache): BrokerDiscoveryClient {
        return BrokerDiscoveryClient(
            brokerCandidates = setOf(
                prodMicrosoftAuthenticator, prodCompanyPortal
            ),
            getActiveBrokerFromAccountManager = {
                throw IllegalStateException("getActiveBrokerFromAccountManager should not be called when reading from cache")
            },
            ipcStrategy = object : IIpcStrategy {
                override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                    throw IllegalStateException("communicateToBroker should not be called when reading from cache")
                }
                override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                    return targetedBrokerPackageName == prodMicrosoftAuthenticator.packageName ||
                            targetedBrokerPackageName == prodCompanyPortal.packageName
                }
                override fun getType(): IIpcStrategy.Type {
                    return IIpcStrategy.Type.CONTENT_PROVIDER
                }
            },
            cache = cache,
            isPackageInstalled = { brokerData ->
                brokerData == prodMicrosoftAuthenticator || brokerData == prodCompanyPortal
            },
            isValidBroker = { brokerData ->
                brokerData == prodMicrosoftAuthenticator || brokerData == prodCompanyPortal
            }
        )
    }

    /**
     * End-to-end test for the encryption key mismatch bug.
     *
     * Simulates Company Portal scenario:
     * 1. MSAL sets a predefined key → cache data is encrypted with it (U001 prefix).
     * 2. On next launch, WPJ API uses a different key for encryption (simulating keystore).
     * 3. Reading cache fails decryption (ClientException caught by EncryptedNameValueStorage) → null.
     * 4. BrokerDiscoveryClient falls back to IPC discovery — no crash.
     * 5. After IPC, cache is re-populated with the new key and is readable.
     *
     * Uses real StorageEncryptionManager subclasses and ClientActiveBrokerCache.
     * Uses a second PredefinedKeyProvider to stand in for the Android KeyStore key
     * (which is unavailable in Robolectric).
     */
    @Test
    fun testCacheDecryptionFailure_FallsBackToIpcDiscovery() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()

        // Ensure test isolation: clear any leftover data in the broker SDK cache SharedPreferences
        // and the SharedPreferencesFileManager singleton cache.
        context.getSharedPreferences(BROKER_SDK_CACHE_FILE_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        SharedPreferencesFileManager.clearSingletonCache()
        AuthenticationSettings.INSTANCE.clearSecretKeysForTestCases()

        try {
            // A mock "keystore" key provider using a different key AND a different identifier than
            // the predefined one. PredefinedKeyProvider always uses "U001", so we need a custom
            // ISecretKeyProvider with a distinct identifier (e.g. "KS01") to simulate the real
            // KeyStoreBackedSecretKeyProvider behavior.
            val mockKeystoreKeyProvider = object : ISecretKeyProvider {
                override val alias: String = "MOCK_KEYSTORE_KEY"
                override val keyTypeIdentifier: String = "KS01"
                override val key: javax.crypto.SecretKey = AES256SecretKeyGenerator.generateKeyFromRawBytes(MockData.ANOTHER_PREDEFINED_KEY)
                override val cipherTransformation: String = "AES/CBC/PKCS5Padding"
            }

            // Step 1: Write cache data using the predefined key (simulates MSAL-initialized path).
            AuthenticationSettings.INSTANCE.setSecretKey(MockData.PREDEFINED_KEY)
            val writeEncryptionManager = AndroidAuthSdkStorageEncryptionManager(context)
            val writeSupplier = AndroidStorageSupplier(context, writeEncryptionManager)
            val writeCache = ClientActiveBrokerCache.getBrokerSdkCache(writeSupplier)
            writeCache.setCachedActiveBroker(prodMicrosoftAuthenticator)

            // Verify data was written successfully.
            Assert.assertEquals(prodMicrosoftAuthenticator, writeCache.getCachedActiveBroker())

            // Step 2: Clear the predefined key and SharedPreferencesFileManager cache
            //         (simulates app restart where MSAL hasn't initialized).
            AuthenticationSettings.INSTANCE.clearSecretKeysForTestCases()
            SharedPreferencesFileManager.clearSingletonCache()

            // Step 3: Create a "keystore-only" encryption manager that uses the mock keystore key
            //         and throws ClientException for U001-encrypted data (simulates the fix).
            val readEncryptionManager = object : StorageEncryptionManager() {
                override fun getKeyProviderForEncryption(): ISecretKeyProvider {
                    return mockKeystoreKeyProvider
                }

                override fun getKeyProviderForDecryption(cipherText: ByteArray): List<ISecretKeyProvider> {
                    val keyIdentifier = getKeyIdentifierFromCipherText(cipherText)
                    if (PredefinedKeyProvider.USER_PROVIDED_KEY_IDENTIFIER.equals(keyIdentifier, ignoreCase = true)) {
                        throw ClientException(
                            ErrorStrings.DECRYPTION_FAILED,
                            "Cipher Text is encrypted by USER_PROVIDED_KEY_IDENTIFIER, " +
                                    "but mPredefinedKeyProvider is null."
                        )
                    }
                    // For data encrypted with the mock keystore key ("KS01"), return it.
                    return listOf(mockKeystoreKeyProvider)
                }
            }
            val readSupplier = AndroidStorageSupplier(context, readEncryptionManager)
            val readCache = ClientActiveBrokerCache.getBrokerSdkCache(readSupplier)

            // Step 4: Use this cache in BrokerDiscoveryClient — should fall back to IPC, not crash.
            val client = BrokerDiscoveryClient(
                brokerCandidates = setOf(
                    prodMicrosoftAuthenticator, prodCompanyPortal
                ),
                getActiveBrokerFromAccountManager = {
                    throw IllegalStateException("Should not fall back to AccountManager when IPC succeeds")
                },
                ipcStrategy = object : IIpcStrategy {
                    override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle {
                        val returnBundle = Bundle()
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY,
                            prodCompanyPortal.packageName
                        )
                        returnBundle.putString(
                            BrokerDiscoveryClient.ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY,
                            prodCompanyPortal.signingCertificateThumbprint
                        )
                        return returnBundle
                    }
                    override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean {
                        return true
                    }
                    override fun getType(): IIpcStrategy.Type {
                        return IIpcStrategy.Type.CONTENT_PROVIDER
                    }
                },
                cache = readCache,
                isPackageInstalled = {
                    it == prodMicrosoftAuthenticator || it == prodCompanyPortal
                },
                isValidBroker = { true }
            )

            // Should NOT crash — should fall back to IPC and discover Company Portal.
            val result = client.getActiveBroker()
            Assert.assertEquals(prodCompanyPortal, result)

            // After IPC re-populates the cache, it should be readable with the mock keystore key.
            Assert.assertEquals(prodCompanyPortal, readCache.getCachedActiveBroker())
        } finally {
            // Restore global state to avoid leaking into other tests.
            context.getSharedPreferences(BROKER_SDK_CACHE_FILE_NAME, Context.MODE_PRIVATE)
                .edit().clear().commit()
            SharedPreferencesFileManager.clearSingletonCache()
            AuthenticationSettings.INSTANCE.clearSecretKeysForTestCases()
        }
    }

    @After
    fun tearDown() {
        CommonFlightsManager.resetFlightsManager()
        OTelUtility.setSpanFactory(DefaultOTelSpanFactory())
    }

    private class CapturingSpanFactory(
        private val targetName: String,
        private val throwOnCreate: Boolean = false,
        private val throwOnSetStatus: Boolean = false,
        private val throwOnSetAttribute: Boolean = false,
        private val throwOnEnd: Boolean = false
    ) : IOTelSpanFactory {
        private val delegate = DefaultOTelSpanFactory()
        val capturedSpans: MutableList<RecordingSpan> = mutableListOf()
        var createAttemptCount: Int = 0

        private fun capture(): RecordingSpan {
            createAttemptCount++
            if (throwOnCreate) {
                throw RuntimeException("Simulated OTel createSpan failure")
            }
            val span = RecordingSpan(
                throwOnSetStatus = throwOnSetStatus,
                throwOnSetAttribute = throwOnSetAttribute,
                throwOnEnd = throwOnEnd
            )
            synchronized(capturedSpans) {
                capturedSpans.add(span)
            }
            return span
        }

        override fun createSpan(name: String): Span =
            if (name == targetName) capture() else delegate.createSpan(name)

        override fun createSpan(name: String, callingPackageName: String): Span =
            if (name == targetName) capture() else delegate.createSpan(name, callingPackageName)

        override fun createSpanFromParent(name: String, parentSpanContext: SpanContext?): Span =
            if (name == targetName) capture() else delegate.createSpanFromParent(name, parentSpanContext)

        override fun createSpanFromParent(
            name: String,
            parentSpanContext: SpanContext?,
            callingPackageName: String
        ): Span =
            if (name == targetName) capture() else delegate.createSpanFromParent(
                name,
                parentSpanContext,
                callingPackageName
            )
    }

    private class RecordingSpan(
        private val throwOnSetStatus: Boolean = false,
        private val throwOnSetAttribute: Boolean = false,
        private val throwOnEnd: Boolean = false
    ) : Span {
        val attributes: MutableMap<String, Any?> = LinkedHashMap()
        var statusCode: StatusCode = StatusCode.UNSET
        var statusDescription: String = ""
        var statusAttemptCount: Int = 0
        var attributeAttemptCount: Int = 0
        var endCount: Int = 0
        var recordedExceptionCount: Int = 0

        override fun <T : Any?> setAttribute(key: AttributeKey<T>, value: T?): Span {
            attributeAttemptCount++
            if (throwOnSetAttribute) {
                throw RuntimeException("Simulated OTel setAttribute failure for ${key.key}")
            }
            attributes[key.key] = value
            return this
        }

        override fun addEvent(name: String, attributes: Attributes): Span = this

        override fun addEvent(
            name: String,
            attributes: Attributes,
            timestamp: Long,
            unit: TimeUnit
        ): Span = this

        override fun setStatus(statusCode: StatusCode, description: String): Span {
            statusAttemptCount++
            if (throwOnSetStatus) {
                throw RuntimeException("Simulated OTel setStatus failure")
            }
            this.statusCode = statusCode
            this.statusDescription = description
            return this
        }

        override fun recordException(exception: Throwable, additionalAttributes: Attributes): Span {
            recordedExceptionCount++
            return this
        }

        override fun updateName(name: String): Span = this

        override fun end() {
            endCount++
            if (throwOnEnd) {
                throw RuntimeException("Simulated OTel end failure")
            }
        }

        override fun end(timestamp: Long, unit: TimeUnit) {
            end()
        }

        override fun getSpanContext(): SpanContext = SpanContext.getInvalid()

        override fun isRecording(): Boolean = true
    }

    private fun setDiscoveryLatencyTelemetryFlight(enabled: Boolean) {
        val provider = object : IFlightsProvider {
            override fun isFlightEnabled(flightConfig: IFlightConfig): Boolean =
                if (flightConfig == CommonFlight.ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY) {
                    enabled
                } else {
                    flightConfig.defaultValue as Boolean
                }

            override fun getBooleanValue(flightConfig: IFlightConfig): Boolean = isFlightEnabled(flightConfig)
            override fun getIntValue(flightConfig: IFlightConfig): Int = flightConfig.defaultValue as Int
            override fun getDoubleValue(flightConfig: IFlightConfig): Double = flightConfig.defaultValue as Double
            override fun getStringValue(flightConfig: IFlightConfig): String = flightConfig.defaultValue as String
            override fun getJsonValue(flightConfig: IFlightConfig): JSONObject = flightConfig.defaultValue as JSONObject
        }
        val manager = object : IFlightsManager {
            override fun getFlightsProvider(waitForConfigsWithTimeoutInMs: Long): IFlightsProvider = provider
            override fun getFlightsProviderForTenant(
                tenantId: String,
                waitForConfigsWithTimeoutInMs: Long
            ): IFlightsProvider = provider
        }
        CommonFlightsManager.initializeCommonFlightsManager(manager)
    }

    private fun setThrowingFlightsManager() {
        val throwingManager = object : IFlightsManager {
            override fun getFlightsProvider(waitForConfigsWithTimeoutInMs: Long): IFlightsProvider {
                throw IllegalStateException("Simulated ECS flights provider failure")
            }

            override fun getFlightsProviderForTenant(
                tenantId: String,
                waitForConfigsWithTimeoutInMs: Long
            ): IFlightsProvider {
                throw IllegalStateException("Simulated ECS flights provider failure")
            }
        }
        CommonFlightsManager.initializeCommonFlightsManager(throwingManager)
    }

    private fun createIpcStrategy(
        onCommunicate: (BrokerOperationBundle) -> Bundle?
    ): IIpcStrategy = object : IIpcStrategy {
        override fun communicateToBroker(bundle: BrokerOperationBundle): Bundle? = onCommunicate(bundle)
        override fun isSupportedByTargetedBroker(targetedBrokerPackageName: String): Boolean = true
        override fun getType(): IIpcStrategy.Type = IIpcStrategy.Type.CONTENT_PROVIDER
    }

    private fun createSuccessBundle(
        broker: BrokerData,
        protocolVersion: String? = null,
        forceExecuted: Boolean = false
    ): Bundle = Bundle().apply {
        putString(BrokerDiscoveryClient.ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY, broker.packageName)
        putString(
            BrokerDiscoveryClient.ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY,
            broker.signingCertificateThumbprint
        )
        if (forceExecuted) {
            putBoolean(BrokerDiscoveryClient.FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_EXECUTED_BUNDLE_KEY, true)
        }
        if (protocolVersion != null) {
            putString(BrokerDiscoveryClient.BROKER_DISCOVERY_PROTOCOL_VERSION_BUNDLE_KEY, protocolVersion)
        }
    }

    @Test
    fun testDiscoveryLatencyTelemetry_flightOff_emitsNoSpansAndDoesNotReadProtocolKey() {
        CommonFlightsManager.resetFlightsManager()
        val spanFactory = CapturingSpanFactory(SpanName.BrokerDiscoveryClientDiscovery.name)
        OTelUtility.setSpanFactory(spanFactory)

        val mockBundle = mockk<Bundle>()
        every { mockBundle.getSerializable(BrokerDiscoveryClient.ERROR_BUNDLE_KEY) } returns null
        every {
            mockBundle.containsKey(BrokerDiscoveryClient.FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_EXECUTED_BUNDLE_KEY)
        } returns true
        every {
            mockBundle.getString(BrokerDiscoveryClient.ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY)
        } returns prodMicrosoftAuthenticator.packageName
        every {
            mockBundle.getString(BrokerDiscoveryClient.ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY)
        } returns prodMicrosoftAuthenticator.signingCertificateThumbprint

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { throw IllegalStateException("AM should not be called") },
            ipcStrategy = createIpcStrategy { mockBundle },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )

        Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBroker(shouldSkipCache = true))
        Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
        Assert.assertEquals(prodMicrosoftAuthenticator, client.forceBrokerRediscovery(prodMicrosoftAuthenticator))

        Assert.assertTrue(spanFactory.capturedSpans.isEmpty())
        verify(exactly = 0) {
            mockBundle.getString(BrokerDiscoveryClient.BROKER_DISCOVERY_PROTOCOL_VERSION_BUNDLE_KEY)
        }
    }

    @Test
    fun testDiscoveryLatencyTelemetry_providerThrows_fallsBackToDisabledWithZeroSpansAndBundleReads() {
        setThrowingFlightsManager()
        val spanFactory = CapturingSpanFactory(SpanName.BrokerDiscoveryClientDiscovery.name)
        OTelUtility.setSpanFactory(spanFactory)

        val mockBundle = mockk<Bundle>()
        every { mockBundle.getSerializable(BrokerDiscoveryClient.ERROR_BUNDLE_KEY) } returns null
        every {
            mockBundle.getString(BrokerDiscoveryClient.ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY)
        } returns prodMicrosoftAuthenticator.packageName
        every {
            mockBundle.getString(BrokerDiscoveryClient.ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY)
        } returns prodMicrosoftAuthenticator.signingCertificateThumbprint

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { throw IllegalStateException("AM should not be called") },
            ipcStrategy = createIpcStrategy { mockBundle },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )

        Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBroker(shouldSkipCache = true))
        Assert.assertTrue(spanFactory.capturedSpans.isEmpty())
        verify(exactly = 0) {
            mockBundle.getString(BrokerDiscoveryClient.BROKER_DISCOVERY_PROTOCOL_VERSION_BUNDLE_KEY)
        }
    }

    @Test
    fun testDiscoveryLatencyTelemetry_flightOn_ipcSuccessEmitsProtocolAndInstalledValidCandidateCount() {
        setDiscoveryLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory(SpanName.BrokerDiscoveryClientDiscovery.name)
        OTelUtility.setSpanFactory(spanFactory)

        val uninstalledCandidate = BrokerData("com.example.uninstalled", "sig-uninstalled")
        val invalidCandidate = BrokerData("com.example.invalid", "sig-invalid")
        val protocolVersions = listOf(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_V2,
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_BROKER_CACHE
        )

        protocolVersions.forEachIndexed { index, expectedProtocol ->
            val client = BrokerDiscoveryClient(
                brokerCandidates = setOf(
                    prodMicrosoftAuthenticator,
                    prodCompanyPortal,
                    uninstalledCandidate,
                    invalidCandidate
                ),
                getActiveBrokerFromAccountManager = { throw IllegalStateException("AM should not be called") },
                ipcStrategy = createIpcStrategy {
                    createSuccessBundle(prodMicrosoftAuthenticator, protocolVersion = expectedProtocol)
                },
                cache = InMemoryActiveBrokerCache(),
                isPackageInstalled = { it != uninstalledCandidate },
                isValidBroker = { it != invalidCandidate }
            )

            Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBroker(shouldSkipCache = true))
            Assert.assertEquals(index + 1, spanFactory.capturedSpans.size)
            val span = spanFactory.capturedSpans[index]
            Assert.assertEquals(StatusCode.OK, span.statusCode)
            Assert.assertEquals(1, span.endCount)
            Assert.assertEquals(0, span.recordedExceptionCount)
            Assert.assertEquals(
                expectedProtocol,
                span.attributes[AttributeName.broker_discovery_protocol_version.name]
            )
            Assert.assertEquals(
                2L,
                span.attributes[AttributeName.broker_discovery_candidate_count.name]
            )
            val durationMs = span.attributes[AttributeName.broker_discovery_total_duration_ms.name] as Long
            Assert.assertTrue("durationMs must be non-negative", durationMs >= 0L)
        }
    }

    @Test
    fun testDiscoveryLatencyTelemetry_flightOn_oldBrokerOmittingKeyAndUntrustedKeyMapToUnknown() {
        setDiscoveryLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory(SpanName.BrokerDiscoveryClientDiscovery.name)
        OTelUtility.setSpanFactory(spanFactory)

        val rawInputs = listOf<String?>(null, "untrusted-user@contoso.com-value")
        rawInputs.forEachIndexed { index, rawProtocol ->
            val client = BrokerDiscoveryClient(
                brokerCandidates = setOf(prodMicrosoftAuthenticator),
                getActiveBrokerFromAccountManager = { throw IllegalStateException("AM should not be called") },
                ipcStrategy = createIpcStrategy {
                    createSuccessBundle(prodMicrosoftAuthenticator, protocolVersion = rawProtocol)
                },
                cache = InMemoryActiveBrokerCache(),
                isPackageInstalled = { true },
                isValidBroker = { true }
            )

            Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBroker(shouldSkipCache = true))
            val span = spanFactory.capturedSpans[index]
            Assert.assertEquals(StatusCode.OK, span.statusCode)
            Assert.assertEquals(1, span.endCount)
            Assert.assertEquals(
                BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_UNKNOWN,
                span.attributes[AttributeName.broker_discovery_protocol_version.name]
            )
            Assert.assertEquals(
                1L,
                span.attributes[AttributeName.broker_discovery_candidate_count.name]
            )
        }
    }

    @Test
    fun testDiscoveryLatencyTelemetry_flightOn_inMemoryCacheMissAndHitEmitSingleSpanEach() {
        setDiscoveryLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory(SpanName.BrokerDiscoveryClientDiscovery.name)
        OTelUtility.setSpanFactory(spanFactory)

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { throw IllegalStateException("AM should not be called") },
            ipcStrategy = createIpcStrategy {
                createSuccessBundle(
                    prodMicrosoftAuthenticator,
                    protocolVersion = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_V2
                )
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )

        // First call: in-memory cache miss -> IPC discovery -> single span with protocol="2", candidates=1L
        Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
        Assert.assertEquals(1, spanFactory.capturedSpans.size)
        val missSpan = spanFactory.capturedSpans[0]
        Assert.assertEquals(StatusCode.OK, missSpan.statusCode)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_V2,
            missSpan.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(1L, missSpan.attributes[AttributeName.broker_discovery_candidate_count.name])

        // Second call: in-memory cache hit -> single span with protocol="cache", candidates=0L
        Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBrokerWithInMemoryCache(null))
        Assert.assertEquals(2, spanFactory.capturedSpans.size)
        val hitSpan = spanFactory.capturedSpans[1]
        Assert.assertEquals(StatusCode.OK, hitSpan.statusCode)
        Assert.assertEquals(1, hitSpan.endCount)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_CACHE,
            hitSpan.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(0L, hitSpan.attributes[AttributeName.broker_discovery_candidate_count.name])
        Assert.assertTrue((hitSpan.attributes[AttributeName.broker_discovery_total_duration_ms.name] as Long) >= 0L)

        // Null cached in-memory broker also emits protocol="cache", candidates=0L
        client.cachedData = BrokerDiscoveryClient.CachedBrokerData(null)
        Assert.assertNull(client.getActiveBrokerWithInMemoryCache(null))
        Assert.assertEquals(3, spanFactory.capturedSpans.size)
        val nullHitSpan = spanFactory.capturedSpans[2]
        Assert.assertEquals(StatusCode.OK, nullHitSpan.statusCode)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_CACHE,
            nullHitSpan.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(0L, nullHitSpan.attributes[AttributeName.broker_discovery_candidate_count.name])
    }

    @Test
    fun testDiscoveryLatencyTelemetry_flightOn_persistentCacheHitAndCachedAccountManager() {
        setDiscoveryLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory(SpanName.BrokerDiscoveryClientDiscovery.name)
        OTelUtility.setSpanFactory(spanFactory)

        val persistentCache = InMemoryActiveBrokerCache().apply {
            setCachedActiveBroker(prodMicrosoftAuthenticator)
        }
        val cachedClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator, prodCompanyPortal),
            getActiveBrokerFromAccountManager = { throw IllegalStateException("AM should not be called") },
            ipcStrategy = createIpcStrategy { throw IllegalStateException("IPC should not be called") },
            cache = persistentCache,
            isPackageInstalled = { true },
            isValidBroker = { true }
        )

        Assert.assertEquals(prodMicrosoftAuthenticator, cachedClient.getActiveBroker(shouldSkipCache = false))
        Assert.assertEquals(1, spanFactory.capturedSpans.size)
        val cacheSpan = spanFactory.capturedSpans[0]
        Assert.assertEquals(StatusCode.OK, cacheSpan.statusCode)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_CACHE,
            cacheSpan.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(0L, cacheSpan.attributes[AttributeName.broker_discovery_candidate_count.name])

        val amCache = InMemoryActiveBrokerCache().apply {
            setShouldUseAccountManagerForTheNextMilliseconds(TimeUnit.MINUTES.toMillis(60))
        }
        val amClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator, prodCompanyPortal),
            getActiveBrokerFromAccountManager = { prodCompanyPortal },
            ipcStrategy = createIpcStrategy { throw IllegalStateException("IPC should not be called") },
            cache = amCache,
            isPackageInstalled = { true },
            isValidBroker = { true }
        )

        Assert.assertEquals(prodCompanyPortal, amClient.getActiveBroker(shouldSkipCache = false))
        Assert.assertEquals(2, spanFactory.capturedSpans.size)
        val amSpan = spanFactory.capturedSpans[1]
        Assert.assertEquals(StatusCode.OK, amSpan.statusCode)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_ACCOUNT_MANAGER,
            amSpan.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(0L, amSpan.attributes[AttributeName.broker_discovery_candidate_count.name])
    }

    @Test
    fun testDiscoveryLatencyTelemetry_flightOn_ipcFailureFallsBackToAccountManagerWithCandidateCount() {
        setDiscoveryLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory(SpanName.BrokerDiscoveryClientDiscovery.name)
        OTelUtility.setSpanFactory(spanFactory)

        val cache = InMemoryActiveBrokerCache()
        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator, prodCompanyPortal),
            getActiveBrokerFromAccountManager = { prodCompanyPortal },
            ipcStrategy = createIpcStrategy {
                throw BrokerCommunicationException(
                    BrokerCommunicationException.Category.OPERATION_NOT_SUPPORTED_ON_SERVER_SIDE,
                    IIpcStrategy.Type.CONTENT_PROVIDER,
                    null,
                    null
                )
            },
            cache = cache,
            isPackageInstalled = { true },
            isValidBroker = { true }
        )

        Assert.assertEquals(prodCompanyPortal, client.getActiveBroker(shouldSkipCache = false))
        Assert.assertTrue("60-minute AccountManager fallback TTL must be preserved", cache.shouldUseAccountManager())
        Assert.assertEquals(1, spanFactory.capturedSpans.size)
        val span = spanFactory.capturedSpans[0]
        Assert.assertEquals(StatusCode.OK, span.statusCode)
        Assert.assertEquals(1, span.endCount)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_ACCOUNT_MANAGER,
            span.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(2L, span.attributes[AttributeName.broker_discovery_candidate_count.name])
        Assert.assertTrue((span.attributes[AttributeName.broker_discovery_total_duration_ms.name] as Long) >= 0L)
    }

    @Test
    fun testDiscoveryLatencyTelemetry_flightOn_forceBrokerRediscoverySuccessAndErrors() {
        setDiscoveryLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory(SpanName.BrokerDiscoveryClientDiscovery.name)
        OTelUtility.setSpanFactory(spanFactory)

        // 1. Success with protocol version "2"
        val successClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy {
                createSuccessBundle(
                    prodMicrosoftAuthenticator,
                    protocolVersion = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_V2,
                    forceExecuted = true
                )
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )
        Assert.assertEquals(prodMicrosoftAuthenticator, successClient.forceBrokerRediscovery(prodMicrosoftAuthenticator))
        val successSpan = spanFactory.capturedSpans[0]
        Assert.assertEquals(StatusCode.OK, successSpan.statusCode)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_V2,
            successSpan.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(1L, successSpan.attributes[AttributeName.broker_discovery_candidate_count.name])

        // 2. Success with old broker omitting protocol version key -> "unknown"
        val oldBrokerClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy {
                createSuccessBundle(prodMicrosoftAuthenticator, protocolVersion = null, forceExecuted = true)
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )
        Assert.assertEquals(prodMicrosoftAuthenticator, oldBrokerClient.forceBrokerRediscovery(prodMicrosoftAuthenticator))
        val oldBrokerSpan = spanFactory.capturedSpans[1]
        Assert.assertEquals(StatusCode.OK, oldBrokerSpan.statusCode)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_UNKNOWN,
            oldBrokerSpan.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(1L, oldBrokerSpan.attributes[AttributeName.broker_discovery_candidate_count.name])

        // 3. Pre-IPC rejection: PACKAGE_NOT_INSTALLED -> candidates=0L, protocol="unknown", ERROR
        val notInstalledClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy { throw IllegalStateException("IPC should not run") },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { false },
            isValidBroker = { true }
        )
        val notInstalledEx = Assert.assertThrows(ClientException::class.java) {
            notInstalledClient.forceBrokerRediscovery(prodMicrosoftAuthenticator)
        }
        Assert.assertEquals(
            BrokerDiscoveryClient.FORCE_TRIGGER_BROKER_DISCOVERY_PACKAGE_NOT_INSTALLED,
            notInstalledEx.errorCode
        )
        val notInstalledSpan = spanFactory.capturedSpans[2]
        Assert.assertEquals(StatusCode.ERROR, notInstalledSpan.statusCode)
        Assert.assertEquals(0, notInstalledSpan.recordedExceptionCount)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_UNKNOWN,
            notInstalledSpan.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(0L, notInstalledSpan.attributes[AttributeName.broker_discovery_candidate_count.name])
        Assert.assertEquals(
            BrokerDiscoveryClient.FORCE_TRIGGER_BROKER_DISCOVERY_PACKAGE_NOT_INSTALLED,
            notInstalledSpan.attributes[AttributeName.error_code.name]
        )

        // 4. Pre-IPC rejection: NOT_VALID_BROKER -> candidates=0L, protocol="unknown", ERROR
        val invalidBrokerClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy { throw IllegalStateException("IPC should not run") },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { false }
        )
        val invalidBrokerEx = Assert.assertThrows(ClientException::class.java) {
            invalidBrokerClient.forceBrokerRediscovery(prodMicrosoftAuthenticator)
        }
        Assert.assertEquals(
            BrokerDiscoveryClient.FORCE_TRIGGER_BROKER_DISCOVERY_NOT_VALID_BROKER,
            invalidBrokerEx.errorCode
        )
        val invalidBrokerSpan = spanFactory.capturedSpans[3]
        Assert.assertEquals(StatusCode.ERROR, invalidBrokerSpan.statusCode)
        Assert.assertEquals(0L, invalidBrokerSpan.attributes[AttributeName.broker_discovery_candidate_count.name])
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_UNKNOWN,
            invalidBrokerSpan.attributes[AttributeName.broker_discovery_protocol_version.name]
        )

        // 5. Post-validation IPC error: ONLY_SUPPORTS_ACCOUNT_MANAGER_ERROR_CODE -> protocol="0", candidates=1L
        val v0ErrorClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy {
                Bundle().apply {
                    putSerializable(
                        BrokerDiscoveryClient.ERROR_BUNDLE_KEY,
                        ClientException(ONLY_SUPPORTS_ACCOUNT_MANAGER_ERROR_CODE, "v0 only")
                    )
                }
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )
        val v0Ex = Assert.assertThrows(ClientException::class.java) {
            v0ErrorClient.forceBrokerRediscovery(prodMicrosoftAuthenticator)
        }
        Assert.assertEquals(ONLY_SUPPORTS_ACCOUNT_MANAGER_ERROR_CODE, v0Ex.errorCode)
        val v0Span = spanFactory.capturedSpans[4]
        Assert.assertEquals(StatusCode.ERROR, v0Span.statusCode)
        Assert.assertEquals(0, v0Span.recordedExceptionCount)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_V0,
            v0Span.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(1L, v0Span.attributes[AttributeName.broker_discovery_candidate_count.name])
        Assert.assertEquals(
            ONLY_SUPPORTS_ACCOUNT_MANAGER_ERROR_CODE,
            v0Span.attributes[AttributeName.error_code.name]
        )

        // 6. Post-validation IPC error: OPERATION_NOT_SUPPORTED -> protocol="unknown", candidates=1L
        val unsupportedClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy {
                createSuccessBundle(prodMicrosoftAuthenticator, protocolVersion = null, forceExecuted = false)
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )
        val unsupportedEx = Assert.assertThrows(ClientException::class.java) {
            unsupportedClient.forceBrokerRediscovery(prodMicrosoftAuthenticator)
        }
        Assert.assertEquals(
            BrokerDiscoveryClient.FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_NOT_SUPPORTED,
            unsupportedEx.errorCode
        )
        val unsupportedSpan = spanFactory.capturedSpans[5]
        Assert.assertEquals(StatusCode.ERROR, unsupportedSpan.statusCode)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_UNKNOWN,
            unsupportedSpan.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(1L, unsupportedSpan.attributes[AttributeName.broker_discovery_candidate_count.name])
        Assert.assertEquals(
            BrokerDiscoveryClient.FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_NOT_SUPPORTED,
            unsupportedSpan.attributes[AttributeName.error_code.name]
        )
    }

    @Test
    fun testDiscoveryLatencyTelemetry_flightOn_unexpectedThrowableEscapeOnCacheAndAccountManagerPaths() {
        setDiscoveryLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory(SpanName.BrokerDiscoveryClientDiscovery.name)
        OTelUtility.setSpanFactory(spanFactory)

        // 1. Pre-IPC cache read exception -> protocol="unknown", candidates=0L, ERROR, exact Throwable rethrown
        val readFailure = IllegalStateException("cache read failed for user@contoso.com")
        val failingReadCache = object : InMemoryActiveBrokerCache() {
            override fun getCachedActiveBroker(): BrokerData? = throw readFailure
        }
        val readFailClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator, prodCompanyPortal),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy { null },
            cache = failingReadCache,
            isPackageInstalled = { true },
            isValidBroker = { true }
        )
        val caughtRead = Assert.assertThrows(IllegalStateException::class.java) {
            readFailClient.getActiveBroker(shouldSkipCache = false)
        }
        Assert.assertSame(readFailure, caughtRead)
        val readSpan = spanFactory.capturedSpans[0]
        Assert.assertEquals(StatusCode.ERROR, readSpan.statusCode)
        Assert.assertEquals(0, readSpan.recordedExceptionCount)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_UNKNOWN,
            readSpan.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(0L, readSpan.attributes[AttributeName.broker_discovery_candidate_count.name])

        // 2. Post-IPC cache write exception -> protocol="unknown", candidates=2L, ERROR
        val writeFailure = IllegalStateException("cache write failed")
        val failingWriteCache = object : InMemoryActiveBrokerCache() {
            override fun setCachedActiveBroker(brokerData: BrokerData) = throw writeFailure
        }
        val writeFailClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator, prodCompanyPortal),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy {
                createSuccessBundle(
                    prodMicrosoftAuthenticator,
                    protocolVersion = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_V2
                )
            },
            cache = failingWriteCache,
            isPackageInstalled = { true },
            isValidBroker = { true }
        )
        val caughtWrite = Assert.assertThrows(IllegalStateException::class.java) {
            writeFailClient.getActiveBroker(shouldSkipCache = true)
        }
        Assert.assertSame(writeFailure, caughtWrite)
        val writeSpan = spanFactory.capturedSpans[1]
        Assert.assertEquals(StatusCode.ERROR, writeSpan.statusCode)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_UNKNOWN,
            writeSpan.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(2L, writeSpan.attributes[AttributeName.broker_discovery_candidate_count.name])

        // 3. Post-IPC AccountManager fallback exception -> protocol="account_manager", candidates=2L, ERROR
        val amFailure = IllegalStateException("AccountManager unavailable")
        val amFailClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator, prodCompanyPortal),
            getActiveBrokerFromAccountManager = { throw amFailure },
            ipcStrategy = createIpcStrategy { null },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )
        val caughtAm = Assert.assertThrows(IllegalStateException::class.java) {
            amFailClient.getActiveBrokerWithInMemoryCache(null)
        }
        Assert.assertSame(amFailure, caughtAm)
        val amSpan = spanFactory.capturedSpans[2]
        Assert.assertEquals(StatusCode.ERROR, amSpan.statusCode)
        Assert.assertEquals(0, amSpan.recordedExceptionCount)
        Assert.assertEquals(
            BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_ACCOUNT_MANAGER,
            amSpan.attributes[AttributeName.broker_discovery_protocol_version.name]
        )
        Assert.assertEquals(2L, amSpan.attributes[AttributeName.broker_discovery_candidate_count.name])
    }

    @Test
    fun testDiscoveryLatencyTelemetry_activeAttemptRollbackStopsSubsequentSpansImmediately() {
        val spanFactory = CapturingSpanFactory(SpanName.BrokerDiscoveryClientDiscovery.name)
        OTelUtility.setSpanFactory(spanFactory)

        val client = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy {
                createSuccessBundle(
                    prodMicrosoftAuthenticator,
                    protocolVersion = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_V2
                )
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )

        setDiscoveryLatencyTelemetryFlight(true)
        Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBroker(shouldSkipCache = true))
        Assert.assertEquals(1, spanFactory.capturedSpans.size)

        // Disabling the flight mid-session immediately stops emission on subsequent calls.
        setDiscoveryLatencyTelemetryFlight(false)
        Assert.assertEquals(prodMicrosoftAuthenticator, client.getActiveBroker(shouldSkipCache = true))
        Assert.assertEquals(1, spanFactory.capturedSpans.size)
    }

    @Test
    fun testDiscoveryLatencyTelemetry_strictPiiExclusionAcrossSuccessAndErrorPaths() {
        setDiscoveryLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory(SpanName.BrokerDiscoveryClientDiscovery.name)
        OTelUtility.setSpanFactory(spanFactory)

        val piiEmail = "alice@contoso.com"
        val piiTenant = "9188040d-6c67-4c5b-b112-36a304b66dad"
        val piiToken = "eyJhbGciOiJSUzI1NiJ9.secret.signature"
        val allowedAttributeKeys = setOf(
            AttributeName.broker_discovery_protocol_version.name,
            AttributeName.broker_discovery_candidate_count.name,
            AttributeName.broker_discovery_total_duration_ms.name,
            AttributeName.error_code.name
        )

        // Success path with untrusted PII-laden protocol version string in IPC bundle
        val successClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy {
                createSuccessBundle(
                    prodMicrosoftAuthenticator,
                    protocolVersion = "$piiEmail|$piiTenant|$piiToken|${prodMicrosoftAuthenticator.signingCertificateThumbprint}"
                )
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )
        Assert.assertEquals(prodMicrosoftAuthenticator, successClient.getActiveBroker(shouldSkipCache = true))

        // Error path with allowlisted error code and PII in exception message
        val errorClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy {
                Bundle().apply {
                    putSerializable(
                        BrokerDiscoveryClient.ERROR_BUNDLE_KEY,
                        ClientException(
                            BrokerDiscoveryClient.FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_DISABLED,
                            "Sensitive failure: $piiEmail $piiTenant $piiToken ${prodMicrosoftAuthenticator.signingCertificateThumbprint}"
                        )
                    )
                }
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )
        Assert.assertThrows(ClientException::class.java) {
            errorClient.forceBrokerRediscovery(prodMicrosoftAuthenticator)
        }
        Assert.assertEquals(
            BrokerDiscoveryClient.FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_DISABLED,
            spanFactory.capturedSpans[1].attributes[AttributeName.error_code.name]
        )

        // Error path with PII-like untrusted IPC-supplied errorCode in addition to PII message -> error_code omitted
        val piiErrorCode =
            "$piiEmail|$piiTenant|$piiToken|${prodMicrosoftAuthenticator.signingCertificateThumbprint}"
        val untrustedPiiCodeException = ClientException(
            piiErrorCode,
            "Sensitive failure: $piiEmail $piiTenant $piiToken"
        )
        val piiErrorCodeClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy {
                Bundle().apply {
                    putSerializable(BrokerDiscoveryClient.ERROR_BUNDLE_KEY, untrustedPiiCodeException)
                }
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )
        val caughtPiiCodeEx = Assert.assertThrows(ClientException::class.java) {
            piiErrorCodeClient.forceBrokerRediscovery(prodMicrosoftAuthenticator)
        }
        Assert.assertSame(untrustedPiiCodeException, caughtPiiCodeEx)
        val piiCodeSpan = spanFactory.capturedSpans[2]
        Assert.assertEquals(StatusCode.ERROR, piiCodeSpan.statusCode)
        Assert.assertFalse(
            "Untrusted IPC errorCode must be omitted from AttributeName.error_code",
            piiCodeSpan.attributes.containsKey(AttributeName.error_code.name)
        )

        // Error path with arbitrary unknown non-PII IPC-supplied errorCode -> error_code omitted
        val unknownCodeException = ClientException("ARBITRARY_UNTRUSTED_IPC_ERROR", "unknown error")
        val unknownCodeClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy {
                Bundle().apply {
                    putSerializable(BrokerDiscoveryClient.ERROR_BUNDLE_KEY, unknownCodeException)
                }
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )
        val caughtUnknownCodeEx = Assert.assertThrows(ClientException::class.java) {
            unknownCodeClient.forceBrokerRediscovery(prodMicrosoftAuthenticator)
        }
        Assert.assertSame(unknownCodeException, caughtUnknownCodeEx)
        val unknownCodeSpan = spanFactory.capturedSpans[3]
        Assert.assertEquals(StatusCode.ERROR, unknownCodeSpan.statusCode)
        Assert.assertFalse(
            "Unknown IPC errorCode must be omitted from AttributeName.error_code",
            unknownCodeSpan.attributes.containsKey(AttributeName.error_code.name)
        )

        // Allowlisted static discovery error codes (UNAUTHORIZED_CLIENT, ACCOUNT_MANAGER_FAILED) are preserved
        val unauthorizedClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy {
                Bundle().apply {
                    putSerializable(
                        BrokerDiscoveryClient.ERROR_BUNDLE_KEY,
                        ClientException(ErrorStrings.UNAUTHORIZED_CLIENT, "caller not allowed: $piiEmail")
                    )
                }
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )
        Assert.assertThrows(ClientException::class.java) {
            unauthorizedClient.forceBrokerRediscovery(prodMicrosoftAuthenticator)
        }
        Assert.assertEquals(
            ErrorStrings.UNAUTHORIZED_CLIENT,
            spanFactory.capturedSpans[4].attributes[AttributeName.error_code.name]
        )

        val amFailedClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = {
                throw ClientException(ClientException.ACCOUNT_MANAGER_FAILED, "AM failed for $piiEmail")
            },
            ipcStrategy = createIpcStrategy { null },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )
        Assert.assertThrows(ClientException::class.java) {
            amFailedClient.getActiveBroker(shouldSkipCache = false)
        }
        Assert.assertEquals(
            ClientException.ACCOUNT_MANAGER_FAILED,
            spanFactory.capturedSpans[5].attributes[AttributeName.error_code.name]
        )

        Assert.assertEquals(6, spanFactory.capturedSpans.size)
        spanFactory.capturedSpans.forEach { span ->
            Assert.assertEquals(0, span.recordedExceptionCount)
            Assert.assertTrue(
                "Only allowed non-PII attributes may be emitted; found ${span.attributes.keys}",
                allowedAttributeKeys.containsAll(span.attributes.keys)
            )
            span.attributes.values.forEach { value ->
                val serialized = value?.toString().orEmpty()
                Assert.assertFalse("UPN must never appear in telemetry", serialized.contains(piiEmail))
                Assert.assertFalse("Tenant ID must never appear in telemetry", serialized.contains(piiTenant))
                Assert.assertFalse("Token must never appear in telemetry", serialized.contains(piiToken))
                Assert.assertFalse(
                    "Broker thumbprint must never appear in telemetry",
                    serialized.contains(prodMicrosoftAuthenticator.signingCertificateThumbprint)
                )
            }
        }
    }

    private fun verifyOtelFaultInjectionResilience(
        throwOnCreate: Boolean = false,
        throwOnSetStatus: Boolean = false,
        throwOnSetAttribute: Boolean = false,
        throwOnEnd: Boolean = false
    ) {
        setDiscoveryLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory(
            targetName = SpanName.BrokerDiscoveryClientDiscovery.name,
            throwOnCreate = throwOnCreate,
            throwOnSetStatus = throwOnSetStatus,
            throwOnSetAttribute = throwOnSetAttribute,
            throwOnEnd = throwOnEnd
        )
        OTelUtility.setSpanFactory(spanFactory)

        // 1. Success path: discovery executes once, returns broker, preserves telemetry callbacks, and attempts end()
        val successIpcCalls = AtomicInteger(0)
        val lockAcquiredCount = AtomicInteger(0)
        val queryFinishCount = AtomicInteger(0)
        val callback = object : IBrokerDiscoveryClientTelemetryCallback {
            override fun onLockAcquired(durationInNanoSeconds: Long) {
                lockAcquiredCount.incrementAndGet()
            }

            override fun onReadFromCache(durationInNanoSeconds: Long) {}
            override fun onFinishCheckingIfPackageIsInstalled(durationInNanoSeconds: Long) {}
            override fun onFinishCheckingIfValidBroker(durationInNanoSeconds: Long) {}
            override fun onFinishCheckingIfSupportedByTargetedBroker(durationInNanoSeconds: Long) {}
            override fun onFinishQueryingResultFromBroker(durationInNanoSeconds: Long) {
                queryFinishCount.incrementAndGet()
            }

            override fun onUseAccountManager() {}
        }

        val successClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { throw IllegalStateException("AM should not be called") },
            ipcStrategy = createIpcStrategy {
                successIpcCalls.incrementAndGet()
                createSuccessBundle(
                    prodMicrosoftAuthenticator,
                    protocolVersion = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_V2
                )
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )

        val result = successClient.getActiveBroker(shouldSkipCache = true, telemetryCallback = callback)
        Assert.assertEquals(prodMicrosoftAuthenticator, result)
        Assert.assertEquals("Discovery IPC must execute exactly once", 1, successIpcCalls.get())
        Assert.assertEquals("onLockAcquired callback must fire once", 1, lockAcquiredCount.get())
        Assert.assertEquals("onFinishQueryingResultFromBroker callback must fire once", 1, queryFinishCount.get())

        // 2. Error path: discovery executes once, exact original exception is preserved, and attempts end()
        val errorIpcCalls = AtomicInteger(0)
        val originalException = ClientException(
            BrokerDiscoveryClient.FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_DISABLED,
            "simulated disabled"
        )
        val errorClient = BrokerDiscoveryClient(
            brokerCandidates = setOf(prodMicrosoftAuthenticator),
            getActiveBrokerFromAccountManager = { null },
            ipcStrategy = createIpcStrategy {
                errorIpcCalls.incrementAndGet()
                Bundle().apply {
                    putSerializable(BrokerDiscoveryClient.ERROR_BUNDLE_KEY, originalException)
                }
            },
            cache = InMemoryActiveBrokerCache(),
            isPackageInstalled = { true },
            isValidBroker = { true }
        )

        val caught = Assert.assertThrows(ClientException::class.java) {
            errorClient.forceBrokerRediscovery(prodMicrosoftAuthenticator)
        }
        Assert.assertSame("Original exception instance must be preserved", originalException, caught)
        Assert.assertEquals("Error path IPC must execute exactly once", 1, errorIpcCalls.get())

        Assert.assertEquals(2, spanFactory.createAttemptCount)
        if (throwOnCreate) {
            Assert.assertTrue(spanFactory.capturedSpans.isEmpty())
        } else {
            Assert.assertEquals(2, spanFactory.capturedSpans.size)
            spanFactory.capturedSpans.forEach { span ->
                Assert.assertEquals("span.end() must be attempted exactly once", 1, span.endCount)
                if (throwOnSetStatus) {
                    Assert.assertTrue("setStatus must have been attempted", span.statusAttemptCount >= 1)
                }
                if (throwOnSetAttribute) {
                    Assert.assertTrue("setAttribute must have been attempted", span.attributeAttemptCount >= 1)
                }
            }
        }
    }

    @Test
    fun testDiscoveryLatencyTelemetry_flightOn_otelSpanCreationFailureDoesNotDisruptDiscovery() {
        verifyOtelFaultInjectionResilience(throwOnCreate = true)
    }

    @Test
    fun testDiscoveryLatencyTelemetry_flightOn_otelStatusUpdateFailureDoesNotDisruptDiscovery() {
        verifyOtelFaultInjectionResilience(throwOnSetStatus = true)
    }

    @Test
    fun testDiscoveryLatencyTelemetry_flightOn_otelAttributeWriteFailureDoesNotDisruptDiscoveryAndStillEndsSpan() {
        verifyOtelFaultInjectionResilience(throwOnSetAttribute = true)
    }

    @Test
    fun testDiscoveryLatencyTelemetry_flightOn_otelSpanEndFailureDoesNotDisruptDiscovery() {
        verifyOtelFaultInjectionResilience(throwOnEnd = true)
    }
}