// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.activebrokerdiscovery

import android.os.Build
import android.os.Bundle
import com.microsoft.identity.common.internal.activebrokerdiscovery.BrokerDiscoveryClient.Companion.ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY
import com.microsoft.identity.common.internal.activebrokerdiscovery.BrokerDiscoveryClient.Companion.ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY
import com.microsoft.identity.common.internal.activebrokerdiscovery.BrokerDiscoveryClient.Companion.ERROR_BUNDLE_KEY
import com.microsoft.identity.common.internal.activebrokerdiscovery.BrokerDiscoveryClient.Companion.FORCE_TRIGGER_BROKER_DISCOVERY_BUNDLE_KEY
import com.microsoft.identity.common.internal.activebrokerdiscovery.BrokerDiscoveryClient.Companion.FORCE_TRIGGER_BROKER_DISCOVERY_NOT_VALID_BROKER
import com.microsoft.identity.common.internal.activebrokerdiscovery.BrokerDiscoveryClient.Companion.FORCE_TRIGGER_BROKER_DISCOVERY_PACKAGE_NOT_INSTALLED
import com.microsoft.identity.common.internal.activebrokerdiscovery.BrokerDiscoveryClient.Companion.FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_EXECUTED_BUNDLE_KEY
import com.microsoft.identity.common.internal.activebrokerdiscovery.BrokerDiscoveryClient.Companion.FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_DISABLED
import com.microsoft.identity.common.internal.activebrokerdiscovery.BrokerDiscoveryClient.Companion.FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_NOT_SUPPORTED
import com.microsoft.identity.common.internal.activebrokerdiscovery.BrokerDiscoveryClient.Companion.FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_UNEXPECTED_ERROR
import com.microsoft.identity.common.internal.broker.BrokerData
import com.microsoft.identity.common.internal.broker.ipc.BrokerOperationBundle
import com.microsoft.identity.common.internal.broker.ipc.IIpcStrategy
import com.microsoft.identity.common.internal.cache.IClientActiveBrokerCache
import com.microsoft.identity.common.java.exception.ClientException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.longThat
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Covers explicit broker rediscovery validation, error propagation and cache timing callbacks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class BrokerDiscoveryDiagnosticsContractTest {
    private val broker = BrokerData("synthetic.broker", "synthetic-signature")
    private val strategy = mock<IIpcStrategy>()
    private val cache = mock<IClientActiveBrokerCache>()
    private val telemetry = mock<IBrokerDiscoveryClientTelemetryCallback>()
    private var installed = true
    private var trusted = true
    private var legacyCalls = 0
    private val client = BrokerDiscoveryClient(setOf(broker), {
        legacyCalls++
        null
    }, strategy, cache, { installed }, { trusted })

    @Test
    fun forcedRediscoverySendsTheForceFlagAndPersistsTheReturnedBroker() {
        whenever(strategy.communicateToBroker(any())).thenReturn(result())

        assertEquals(broker, client.forceBrokerRediscovery(broker))

        val request = argumentCaptor<BrokerOperationBundle>()
        verify(strategy).communicateToBroker(request.capture())
        assertEquals(broker.packageName, request.firstValue.targetBrokerAppPackageName)
        assertTrue(request.firstValue.bundle!!.getBoolean(FORCE_TRIGGER_BROKER_DISCOVERY_BUNDLE_KEY))
        verify(cache).setCachedActiveBroker(broker)
        assertEquals(0, legacyCalls)
    }

    @Test
    fun forcedRediscoveryRejectsUninstalledAppsBeforeIpc() {
        installed = false

        val error = assertThrows(ClientException::class.java) { client.forceBrokerRediscovery(broker) }

        assertEquals(FORCE_TRIGGER_BROKER_DISCOVERY_PACKAGE_NOT_INSTALLED, error.errorCode)
        verifyNoInteractions(strategy, cache)
    }

    @Test
    fun forcedRediscoveryRejectsUntrustedAppsBeforeIpc() {
        trusted = false

        val error = assertThrows(ClientException::class.java) { client.forceBrokerRediscovery(broker) }

        assertEquals(FORCE_TRIGGER_BROKER_DISCOVERY_NOT_VALID_BROKER, error.errorCode)
        verifyNoInteractions(strategy, cache)
    }

    @Test
    fun missingForceProtocolMarkerIsReportedAsAnUnsupportedOperation() {
        whenever(strategy.communicateToBroker(any())).thenReturn(result().apply {
            remove(FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_EXECUTED_BUNDLE_KEY)
        })

        val error = assertThrows(ClientException::class.java) { client.forceBrokerRediscovery(broker) }

        assertEquals(FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_NOT_SUPPORTED, error.errorCode)
        verify(cache, never()).setCachedActiveBroker(any())
    }

    @Test
    fun brokerDomainFailureIsPreservedWithoutLegacyFallback() {
        val failure = ClientException(FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_DISABLED, "synthetic disabled")
        whenever(strategy.communicateToBroker(any())).thenReturn(Bundle().apply {
            putSerializable(ERROR_BUNDLE_KEY, failure)
        })

        val error = assertThrows(ClientException::class.java) { client.forceBrokerRediscovery(broker) }

        assertSame(failure, error)
        assertEquals(0, legacyCalls)
        verifyNoInteractions(cache)
    }

    @Test
    fun incompleteBrokerIdentityIsWrappedAsAnUnexpectedProtocolFailure() {
        whenever(strategy.communicateToBroker(any())).thenReturn(result().apply {
            remove(ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY)
        })

        val error = assertThrows(ClientException::class.java) { client.forceBrokerRediscovery(broker) }

        assertEquals(FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_UNEXPECTED_ERROR, error.errorCode)
        assertTrue(error.cause is NoSuchElementException)
        verifyNoInteractions(cache)
    }

    @Test
    fun emptyForceResultIsReportedAsAnUnexpectedFailure() {
        whenever(strategy.communicateToBroker(any())).thenReturn(null)

        val error = assertThrows(ClientException::class.java) { client.forceBrokerRediscovery(broker) }

        assertEquals(FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_UNEXPECTED_ERROR, error.errorCode)
        verifyNoInteractions(cache)
    }

    @Test
    fun validPersistedBrokerReportsEachValidationTimingWithoutQueryingIpc() {
        whenever(cache.getCachedActiveBroker()).thenReturn(broker)
        whenever(strategy.isSupportedByTargetedBroker(broker.packageName)).thenReturn(true)

        assertEquals(broker, client.getActiveBroker(false, telemetry))

        verify(telemetry).onLockAcquired(longThat { it >= 0 })
        verify(telemetry).onReadFromCache(longThat { it >= 0 })
        verify(telemetry).onFinishCheckingIfPackageIsInstalled(longThat { it >= 0 })
        verify(telemetry).onFinishCheckingIfValidBroker(longThat { it >= 0 })
        verify(telemetry).onFinishCheckingIfSupportedByTargetedBroker(longThat { it >= 0 })
        verify(strategy, never()).communicateToBroker(any())
    }

    @Test
    fun accountManagerPreferenceReportsFallbackWithoutQueryingInstalledBrokers() {
        whenever(cache.shouldUseAccountManager()).thenReturn(true)

        assertNull(client.getActiveBroker(false, telemetry))

        assertEquals(1, legacyCalls)
        verify(telemetry).onUseAccountManager()
        verifyNoInteractions(strategy)
    }

    @Test
    fun freshIpcDiscoveryReportsElapsedTimeAndPersistsItsResult() {
        whenever(strategy.communicateToBroker(any())).thenReturn(result())

        assertEquals(broker, client.getActiveBroker(true, telemetry))

        verify(telemetry).onFinishQueryingResultFromBroker(longThat { it >= 0 })
        verify(cache).setCachedActiveBroker(broker)
    }

    @Test
    fun invalidInMemoryWinnerIsRevalidatedUnderLockAndReplacedFromPersistentCache() {
        val stale = BrokerData("synthetic.old.broker", "old-signature")
        val discovery = BrokerDiscoveryClient(setOf(broker), { null }, strategy, cache,
            { true }, { it == broker })
        discovery.cachedData = BrokerDiscoveryClient.CachedBrokerData(stale)
        whenever(cache.getCachedActiveBroker()).thenReturn(broker)
        whenever(strategy.isSupportedByTargetedBroker(broker.packageName)).thenReturn(true)

        assertEquals(broker, discovery.getActiveBrokerWithInMemoryCache(telemetry))
        assertEquals(broker, discovery.cachedData!!.brokerData)
        verify(telemetry).onLockAcquired(any())
    }

    private fun result() = Bundle().apply {
        putString(ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY, broker.packageName)
        putString(ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY, broker.signingCertificateThumbprint)
        putBoolean(FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_EXECUTED_BUNDLE_KEY, true)
    }
}
