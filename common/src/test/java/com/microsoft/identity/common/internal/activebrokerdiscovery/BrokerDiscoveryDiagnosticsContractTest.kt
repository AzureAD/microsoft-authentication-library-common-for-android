// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.activebrokerdiscovery

import android.os.Build
import android.os.Bundle
import com.microsoft.identity.common.internal.activebrokerdiscovery.BrokerDiscoveryClient.Companion.ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY
import com.microsoft.identity.common.internal.activebrokerdiscovery.BrokerDiscoveryClient.Companion.ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY
import com.microsoft.identity.common.internal.activebrokerdiscovery.BrokerDiscoveryClient.Companion.BROKER_DISCOVERY_PROTOCOL_VERSION_BUNDLE_KEY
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
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightConfig
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.opentelemetry.DefaultOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.IOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import com.microsoft.identity.common.java.opentelemetry.SpanName
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.StatusCode
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.longThat
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/** Covers explicit broker rediscovery validation, error propagation, cache timing callbacks, and latency telemetry contracts. */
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

    @After
    fun tearDown() {
        CommonFlightsManager.resetFlightsManager()
        OTelUtility.setSpanFactory(DefaultOTelSpanFactory())
    }

    @Test
    fun defaultOffFlightCreatesZeroSpansAcrossAllDiscoveryEntryPoints() {
        CommonFlightsManager.resetFlightsManager()
        val spanFactory = CapturingSpanFactory()
        OTelUtility.setSpanFactory(spanFactory)
        whenever(strategy.communicateToBroker(any())).thenReturn(result(protocolVersion = "2"))
        whenever(cache.getCachedActiveBroker()).thenReturn(broker)
        whenever(strategy.isSupportedByTargetedBroker(broker.packageName)).thenReturn(true)

        assertEquals(broker, client.forceBrokerRediscovery(broker))
        assertEquals(broker, client.getActiveBroker(false, telemetry))
        assertEquals(broker, client.getActiveBrokerWithInMemoryCache(telemetry))

        assertTrue("Expected zero spans when flight is disabled", spanFactory.spans.isEmpty())
    }

    @Test
    fun forcedRediscoveryEmitsAllowlistedLatencySpanWithNegotiatedProtocolVersion() {
        configureLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory()
        OTelUtility.setSpanFactory(spanFactory)
        whenever(strategy.communicateToBroker(any())).thenReturn(result(protocolVersion = "2"))

        assertEquals(broker, client.forceBrokerRediscovery(broker))

        assertEquals(1, spanFactory.spans.size)
        val captured = spanFactory.spans.single()
        assertNonPiiAllowlist(captured)
        assertEquals(BrokerDiscoveryTelemetryHelper.DATA_SOURCE_FORCE_REDISCOVERY, captured.attributes[AttributeName.broker_data_source.name])
        assertEquals("2", captured.attributes[AttributeName.broker_discovery_protocol_version.name])
        assertEquals(1L, captured.attributes[AttributeName.broker_discovery_candidate_count.name])
        assertEquals(StatusCode.OK, captured.statusCode)
        assertTrue(captured.recordedExceptions.isEmpty())
    }

    @Test
    fun forcedRediscoverySanitizesMissingAndPiiLikeProtocolValuesToUnresolved() {
        configureLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory()
        OTelUtility.setSpanFactory(spanFactory)
        whenever(strategy.communicateToBroker(any())).thenReturn(
            result(protocolVersion = null),
            result(protocolVersion = "user@contoso.com"),
            result(protocolVersion = "12345")
        )

        assertEquals(broker, client.forceBrokerRediscovery(broker))
        assertEquals(broker, client.forceBrokerRediscovery(broker))
        assertEquals(broker, client.forceBrokerRediscovery(broker))

        assertEquals(3, spanFactory.spans.size)
        spanFactory.spans.forEach { captured ->
            assertNonPiiAllowlist(captured)
            assertEquals(BrokerDiscoveryTelemetryHelper.DATA_SOURCE_FORCE_REDISCOVERY, captured.attributes[AttributeName.broker_data_source.name])
            assertEquals(BrokerDiscoveryTelemetryHelper.PROTOCOL_VERSION_UNRESOLVED, captured.attributes[AttributeName.broker_discovery_protocol_version.name])
            assertEquals(1L, captured.attributes[AttributeName.broker_discovery_candidate_count.name])
            assertEquals(StatusCode.OK, captured.statusCode)
        }
    }

    @Test
    fun forcedRediscoveryUninstalledRejectionRecordsZeroCandidatesAndErrorSpan() {
        configureLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory()
        OTelUtility.setSpanFactory(spanFactory)
        installed = false

        val error = assertThrows(ClientException::class.java) { client.forceBrokerRediscovery(broker) }

        assertEquals(FORCE_TRIGGER_BROKER_DISCOVERY_PACKAGE_NOT_INSTALLED, error.errorCode)
        assertEquals(1, spanFactory.spans.size)
        val captured = spanFactory.spans.single()
        assertNonPiiAllowlist(captured)
        assertEquals(BrokerDiscoveryTelemetryHelper.DATA_SOURCE_FORCE_REDISCOVERY, captured.attributes[AttributeName.broker_data_source.name])
        assertEquals(BrokerDiscoveryTelemetryHelper.PROTOCOL_VERSION_UNRESOLVED, captured.attributes[AttributeName.broker_discovery_protocol_version.name])
        assertEquals(0L, captured.attributes[AttributeName.broker_discovery_candidate_count.name])
        assertEquals(StatusCode.ERROR, captured.statusCode)
        assertSame(error, captured.recordedExceptions.single())
    }

    @Test
    fun forcedRediscoveryUntrustedRejectionRecordsZeroCandidatesAndErrorSpan() {
        configureLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory()
        OTelUtility.setSpanFactory(spanFactory)
        trusted = false

        val error = assertThrows(ClientException::class.java) { client.forceBrokerRediscovery(broker) }

        assertEquals(FORCE_TRIGGER_BROKER_DISCOVERY_NOT_VALID_BROKER, error.errorCode)
        assertEquals(1, spanFactory.spans.size)
        val captured = spanFactory.spans.single()
        assertNonPiiAllowlist(captured)
        assertEquals(BrokerDiscoveryTelemetryHelper.DATA_SOURCE_FORCE_REDISCOVERY, captured.attributes[AttributeName.broker_data_source.name])
        assertEquals(BrokerDiscoveryTelemetryHelper.PROTOCOL_VERSION_UNRESOLVED, captured.attributes[AttributeName.broker_discovery_protocol_version.name])
        assertEquals(0L, captured.attributes[AttributeName.broker_discovery_candidate_count.name])
        assertEquals(StatusCode.ERROR, captured.statusCode)
        assertSame(error, captured.recordedExceptions.single())
    }

    @Test
    fun forcedRediscoveryDomainFailureRecordsCandidateCountOneAndErrorSpan() {
        configureLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory()
        OTelUtility.setSpanFactory(spanFactory)
        val failure = ClientException(FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_DISABLED, "synthetic disabled")
        whenever(strategy.communicateToBroker(any())).thenReturn(Bundle().apply {
            putSerializable(ERROR_BUNDLE_KEY, failure)
        })

        val error = assertThrows(ClientException::class.java) { client.forceBrokerRediscovery(broker) }

        assertSame(failure, error)
        assertEquals(1, spanFactory.spans.size)
        val captured = spanFactory.spans.single()
        assertNonPiiAllowlist(captured)
        assertEquals(BrokerDiscoveryTelemetryHelper.DATA_SOURCE_FORCE_REDISCOVERY, captured.attributes[AttributeName.broker_data_source.name])
        assertEquals(BrokerDiscoveryTelemetryHelper.PROTOCOL_VERSION_UNRESOLVED, captured.attributes[AttributeName.broker_discovery_protocol_version.name])
        assertEquals(1L, captured.attributes[AttributeName.broker_discovery_candidate_count.name])
        assertEquals(StatusCode.ERROR, captured.statusCode)
        assertSame(failure, captured.recordedExceptions.single())
    }

    @Test
    fun forcedRediscoveryUnsupportedAndNullResultsRecordErrorSpans() {
        configureLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory()
        OTelUtility.setSpanFactory(spanFactory)
        whenever(strategy.communicateToBroker(any())).thenReturn(
            result().apply { remove(FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_EXECUTED_BUNDLE_KEY) },
            null
        )

        val unsupported = assertThrows(ClientException::class.java) { client.forceBrokerRediscovery(broker) }
        val unexpected = assertThrows(ClientException::class.java) { client.forceBrokerRediscovery(broker) }

        assertEquals(FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_NOT_SUPPORTED, unsupported.errorCode)
        assertEquals(FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_UNEXPECTED_ERROR, unexpected.errorCode)
        assertEquals(2, spanFactory.spans.size)
        spanFactory.spans.forEach { captured ->
            assertNonPiiAllowlist(captured)
            assertEquals(BrokerDiscoveryTelemetryHelper.DATA_SOURCE_FORCE_REDISCOVERY, captured.attributes[AttributeName.broker_data_source.name])
            assertEquals(BrokerDiscoveryTelemetryHelper.PROTOCOL_VERSION_UNRESOLVED, captured.attributes[AttributeName.broker_discovery_protocol_version.name])
            assertEquals(1L, captured.attributes[AttributeName.broker_discovery_candidate_count.name])
            assertEquals(StatusCode.ERROR, captured.statusCode)
            assertEquals(1, captured.recordedExceptions.size)
        }
    }

    @Test
    fun persistedCacheHitEmitsSpanAndPreservesTelemetryCallbacksWhenFlightEnabled() {
        configureLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory()
        OTelUtility.setSpanFactory(spanFactory)
        whenever(cache.getCachedActiveBroker()).thenReturn(broker)
        whenever(strategy.isSupportedByTargetedBroker(broker.packageName)).thenReturn(true)

        assertEquals(broker, client.getActiveBroker(false, telemetry))

        verify(telemetry).onLockAcquired(longThat { it >= 0 })
        verify(telemetry).onReadFromCache(longThat { it >= 0 })
        verify(telemetry).onFinishCheckingIfPackageIsInstalled(longThat { it >= 0 })
        verify(telemetry).onFinishCheckingIfValidBroker(longThat { it >= 0 })
        verify(telemetry).onFinishCheckingIfSupportedByTargetedBroker(longThat { it >= 0 })
        verify(strategy, never()).communicateToBroker(any())
        assertEquals(1, spanFactory.spans.size)
        val captured = spanFactory.spans.single()
        assertNonPiiAllowlist(captured)
        assertEquals(BrokerDiscoveryTelemetryHelper.DATA_SOURCE_CACHE, captured.attributes[AttributeName.broker_data_source.name])
        assertEquals(BrokerDiscoveryTelemetryHelper.PROTOCOL_VERSION_CACHED, captured.attributes[AttributeName.broker_discovery_protocol_version.name])
        assertEquals(0L, captured.attributes[AttributeName.broker_discovery_candidate_count.name])
        assertEquals(StatusCode.OK, captured.statusCode)
    }

    @Test
    fun accountManagerBackoffAndIpcNullFallbackEmitExpectedTelemetryAndPreserveCallbacks() {
        configureLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory()
        OTelUtility.setSpanFactory(spanFactory)
        whenever(cache.shouldUseAccountManager()).thenReturn(true, false)
        whenever(strategy.communicateToBroker(any())).thenReturn(null)

        assertNull(client.getActiveBroker(false, telemetry))
        assertNull(client.getActiveBroker(true, telemetry))

        assertEquals(2, legacyCalls)
        verify(telemetry, times(2)).onUseAccountManager()
        verify(cache).clearCachedActiveBroker()
        verify(cache).setShouldUseAccountManagerForTheNextMilliseconds(longThat { it > 0 })
        assertEquals(2, spanFactory.spans.size)

        val backoffSpan = spanFactory.spans[0]
        assertNonPiiAllowlist(backoffSpan)
        assertEquals(BrokerDiscoveryTelemetryHelper.DATA_SOURCE_ACCOUNT_MANAGER_BACKOFF, backoffSpan.attributes[AttributeName.broker_data_source.name])
        assertEquals(BrokerDiscoveryTelemetryHelper.PROTOCOL_VERSION_ACCOUNT_MANAGER, backoffSpan.attributes[AttributeName.broker_discovery_protocol_version.name])
        assertEquals(0L, backoffSpan.attributes[AttributeName.broker_discovery_candidate_count.name])
        assertEquals(StatusCode.OK, backoffSpan.statusCode)

        val fallbackSpan = spanFactory.spans[1]
        assertNonPiiAllowlist(fallbackSpan)
        assertEquals(BrokerDiscoveryTelemetryHelper.DATA_SOURCE_ACCOUNT_MANAGER_FALLBACK, fallbackSpan.attributes[AttributeName.broker_data_source.name])
        assertEquals(BrokerDiscoveryTelemetryHelper.PROTOCOL_VERSION_ACCOUNT_MANAGER, fallbackSpan.attributes[AttributeName.broker_discovery_protocol_version.name])
        assertEquals(1L, fallbackSpan.attributes[AttributeName.broker_discovery_candidate_count.name])
        assertEquals(StatusCode.OK, fallbackSpan.statusCode)
    }

    @Test
    fun inMemoryCacheHitsAndStaleFallthroughEmitSingleNonNestedSpans() {
        configureLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory()
        OTelUtility.setSpanFactory(spanFactory)
        val stale = BrokerData("synthetic.old.broker", "old-signature")
        val discovery = BrokerDiscoveryClient(setOf(broker), { null }, strategy, cache, { true }, { it == broker })
        whenever(cache.getCachedActiveBroker()).thenReturn(broker)
        whenever(strategy.isSupportedByTargetedBroker(broker.packageName)).thenReturn(true)

        discovery.cachedData = BrokerDiscoveryClient.CachedBrokerData(null)
        assertNull(discovery.getActiveBrokerWithInMemoryCache(telemetry))

        discovery.cachedData = BrokerDiscoveryClient.CachedBrokerData(broker)
        assertEquals(broker, discovery.getActiveBrokerWithInMemoryCache(telemetry))

        discovery.cachedData = BrokerDiscoveryClient.CachedBrokerData(stale)
        assertEquals(broker, discovery.getActiveBrokerWithInMemoryCache(telemetry))
        assertEquals(broker, discovery.cachedData!!.brokerData)

        assertEquals(3, spanFactory.spans.size)
        assertNonPiiAllowlist(spanFactory.spans[0])
        assertEquals(BrokerDiscoveryTelemetryHelper.DATA_SOURCE_IN_MEMORY_CACHE, spanFactory.spans[0].attributes[AttributeName.broker_data_source.name])
        assertEquals(BrokerDiscoveryTelemetryHelper.PROTOCOL_VERSION_CACHED, spanFactory.spans[0].attributes[AttributeName.broker_discovery_protocol_version.name])
        assertEquals(0L, spanFactory.spans[0].attributes[AttributeName.broker_discovery_candidate_count.name])

        assertNonPiiAllowlist(spanFactory.spans[1])
        assertEquals(BrokerDiscoveryTelemetryHelper.DATA_SOURCE_IN_MEMORY_CACHE, spanFactory.spans[1].attributes[AttributeName.broker_data_source.name])
        assertEquals(BrokerDiscoveryTelemetryHelper.PROTOCOL_VERSION_CACHED, spanFactory.spans[1].attributes[AttributeName.broker_discovery_protocol_version.name])
        assertEquals(0L, spanFactory.spans[1].attributes[AttributeName.broker_discovery_candidate_count.name])

        assertNonPiiAllowlist(spanFactory.spans[2])
        assertEquals(BrokerDiscoveryTelemetryHelper.DATA_SOURCE_CACHE, spanFactory.spans[2].attributes[AttributeName.broker_data_source.name])
        assertEquals(BrokerDiscoveryTelemetryHelper.PROTOCOL_VERSION_CACHED, spanFactory.spans[2].attributes[AttributeName.broker_discovery_protocol_version.name])
        assertEquals(0L, spanFactory.spans[2].attributes[AttributeName.broker_discovery_candidate_count.name])
        assertEquals(StatusCode.OK, spanFactory.spans[2].statusCode)
    }

    @Test
    fun togglingFlightOffImmediatelyStopsSubsequentSpanEmission() {
        configureLatencyTelemetryFlight(true)
        val spanFactory = CapturingSpanFactory()
        OTelUtility.setSpanFactory(spanFactory)
        whenever(strategy.communicateToBroker(any())).thenReturn(result(protocolVersion = "1"))

        assertEquals(broker, client.forceBrokerRediscovery(broker))
        assertEquals(1, spanFactory.spans.size)

        configureLatencyTelemetryFlight(false)
        assertEquals(broker, client.forceBrokerRediscovery(broker))
        assertEquals(1, spanFactory.spans.size)
    }

    @Test
    fun sanitizeProtocolVersionEnforcesStrictBoundedNonPiiDomain() {
        assertEquals("0", BrokerDiscoveryTelemetryHelper.sanitizeProtocolVersion("0"))
        assertEquals("1", BrokerDiscoveryTelemetryHelper.sanitizeProtocolVersion("1"))
        assertEquals("2", BrokerDiscoveryTelemetryHelper.sanitizeProtocolVersion("2"))
        assertEquals("9999", BrokerDiscoveryTelemetryHelper.sanitizeProtocolVersion("9999"))
        assertEquals("cached", BrokerDiscoveryTelemetryHelper.sanitizeProtocolVersion("cached"))
        assertEquals("account_manager", BrokerDiscoveryTelemetryHelper.sanitizeProtocolVersion("account_manager"))
        assertEquals("unresolved", BrokerDiscoveryTelemetryHelper.sanitizeProtocolVersion("unresolved"))

        listOf(null, "", " ", "10000", "-1", "1.0", " 2 ", "user@contoso.com", "eyJtoken", "tenant-id").forEach { raw ->
            assertEquals(
                "Expected '$raw' to sanitize to unresolved",
                BrokerDiscoveryTelemetryHelper.PROTOCOL_VERSION_UNRESOLVED,
                BrokerDiscoveryTelemetryHelper.sanitizeProtocolVersion(raw)
            )
        }
    }

    @Test
    fun telemetryFailuresNeverAbortDiscoveryContract() {
        configureLatencyTelemetryFlight(true)
        whenever(strategy.communicateToBroker(any())).thenReturn(result(protocolVersion = "2"))

        OTelUtility.setSpanFactory(CapturingSpanFactory(failOnCreate = true))
        assertEquals(broker, client.forceBrokerRediscovery(broker))

        val failingSpanFactory = CapturingSpanFactory(failOnSetAttribute = true, failOnEnd = true)
        OTelUtility.setSpanFactory(failingSpanFactory)
        assertEquals(broker, client.getActiveBroker(true, telemetry))

        verify(cache, times(2)).setCachedActiveBroker(broker)
        verify(telemetry).onFinishQueryingResultFromBroker(longThat { it >= 0 })
        assertEquals(1, failingSpanFactory.spans.single().endCount)
    }

    private fun configureLatencyTelemetryFlight(enabled: Boolean) {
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
        CommonFlightsManager.initializeCommonFlightsManager(object : IFlightsManager {
            override fun getFlightsProvider(waitForConfigsWithTimeoutInMs: Long): IFlightsProvider = provider
            override fun getFlightsProviderForTenant(tenantId: String, waitForConfigsWithTimeoutInMs: Long): IFlightsProvider = provider
        })
    }

    private fun assertNonPiiAllowlist(captured: CapturedSpan) {
        assertEquals(SpanName.BrokerDiscoveryClientGetActiveBroker.name, captured.name)
        assertEquals(1, captured.endCount)
        assertEquals(BrokerDiscoveryTelemetryHelper.ALLOWED_ATTRIBUTE_NAMES, captured.attributes.keys)
        val durationMs = captured.attributes[AttributeName.broker_discovery_duration_ms.name] as Long
        assertTrue("Expected non-negative duration_ms but was $durationMs", durationMs >= 0L)
        val candidateCount = captured.attributes[AttributeName.broker_discovery_candidate_count.name] as Long
        assertTrue("Expected non-negative candidate_count but was $candidateCount", candidateCount >= 0L)
        val disallowedPiiFragments = listOf("user@contoso.com", "eyJ", "home_account_id", "local_account_id")
        captured.attributes.values.forEach { value ->
            val text = value?.toString().orEmpty()
            disallowedPiiFragments.forEach { forbidden ->
                assertFalse("Telemetry value must not contain '$forbidden': $text", text.contains(forbidden))
            }
        }
    }

    private fun result(protocolVersion: String? = null) = Bundle().apply {
        putString(ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY, broker.packageName)
        putString(ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY, broker.signingCertificateThumbprint)
        putBoolean(FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_EXECUTED_BUNDLE_KEY, true)
        if (protocolVersion != null) {
            putString(BROKER_DISCOVERY_PROTOCOL_VERSION_BUNDLE_KEY, protocolVersion)
        }
    }

    private class CapturingSpanFactory(
        private val failOnCreate: Boolean = false,
        private val failOnSetAttribute: Boolean = false,
        private val failOnEnd: Boolean = false
    ) : IOTelSpanFactory {
        val spans: MutableList<CapturedSpan> = mutableListOf()

        override fun createSpan(name: String): Span {
            if (failOnCreate) {
                throw IllegalStateException("synthetic createSpan failure")
            }
            return CapturedSpan(name, failOnSetAttribute, failOnEnd).also { spans.add(it) }.span
        }

        override fun createSpan(name: String, callingPackageName: String): Span = createSpan(name)
        override fun createSpanFromParent(name: String, parentSpanContext: SpanContext?): Span = createSpan(name)
        override fun createSpanFromParent(
            name: String,
            parentSpanContext: SpanContext?,
            callingPackageName: String
        ): Span = createSpan(name)
    }

    private class CapturedSpan(
        val name: String,
        private val failOnSetAttribute: Boolean,
        private val failOnEnd: Boolean
    ) {
        val attributes: MutableMap<String, Any?> = LinkedHashMap()
        val recordedExceptions: MutableList<Throwable> = mutableListOf()
        var statusCode: StatusCode? = null
        var endCount: Int = 0

        val span: Span = Proxy.newProxyInstance(
            Span::class.java.classLoader,
            arrayOf(Span::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "setAttribute" -> {
                    if (failOnSetAttribute) {
                        throw IllegalStateException("synthetic attribute failure")
                    }
                    if (args != null && args.size == 2) {
                        attributes[args[0].toString()] = args[1]
                    }
                    proxy
                }
                "setStatus" -> {
                    if (args != null && args.isNotEmpty() && args[0] is StatusCode) {
                        statusCode = args[0] as StatusCode
                    }
                    proxy
                }
                "recordException" -> {
                    if (args != null && args.isNotEmpty() && args[0] is Throwable) {
                        recordedExceptions.add(args[0] as Throwable)
                    }
                    proxy
                }
                "end" -> {
                    endCount++
                    if (failOnEnd) {
                        throw IllegalStateException("synthetic end failure")
                    }
                    null
                }
                "isRecording" -> endCount == 0
                "getSpanContext" -> SpanContext.getInvalid()
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "CapturedSpan($name)"
                else -> when (method.returnType) {
                    Span::class.java -> proxy
                    Boolean::class.javaPrimitiveType, Boolean::class.java -> false
                    else -> null
                }
            }
        } as Span
    }
}
