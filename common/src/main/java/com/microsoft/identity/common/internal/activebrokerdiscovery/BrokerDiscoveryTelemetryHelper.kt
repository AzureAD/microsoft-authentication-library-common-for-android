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

import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.logging.Logger
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import com.microsoft.identity.common.java.opentelemetry.SpanName
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.StatusCode
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Default-off OpenTelemetry latency telemetry helper for [BrokerDiscoveryClient].
 *
 * Isolates flight evaluation, non-PII protocol string sanitization, span creation,
 * monotonic duration recording, and telemetry failure containment so disabled paths
 * incur zero span/timer allocations and telemetry errors never alter discovery outcomes.
 */
internal object BrokerDiscoveryTelemetryHelper {
    private const val TAG = "BrokerDiscoveryTelemetryHelper"

    const val DATA_SOURCE_IN_MEMORY_CACHE = "in_memory_cache"
    const val DATA_SOURCE_CACHE = "cache"
    const val DATA_SOURCE_IPC_QUERY = "ipc_query"
    const val DATA_SOURCE_FORCE_REDISCOVERY = "force_rediscovery"
    const val DATA_SOURCE_ACCOUNT_MANAGER_BACKOFF = "account_manager_backoff"
    const val DATA_SOURCE_ACCOUNT_MANAGER_FALLBACK = "account_manager_fallback"

    const val PROTOCOL_VERSION_CACHED = "cached"
    const val PROTOCOL_VERSION_ACCOUNT_MANAGER = "account_manager"
    const val PROTOCOL_VERSION_UNRESOLVED = "unresolved"

    private const val MAX_NUMERIC_PROTOCOL_LENGTH = 4

    private val ALLOWED_PROTOCOL_SENTINELS = setOf(
        PROTOCOL_VERSION_CACHED,
        PROTOCOL_VERSION_ACCOUNT_MANAGER,
        PROTOCOL_VERSION_UNRESOLVED
    )

    internal val ALLOWED_ATTRIBUTE_NAMES = setOf(
        AttributeName.broker_discovery_protocol_version.name,
        AttributeName.broker_discovery_candidate_count.name,
        AttributeName.broker_discovery_duration_ms.name,
        AttributeName.broker_data_source.name
    )

    /**
     * Evaluates the default-off discovery latency telemetry flight once from local state.
     * Fails closed to `false` if the flight provider throws an unexpected [RuntimeException].
     */
    fun isEnabled(): Boolean {
        return try {
            CommonFlightsManager.getFlightsProvider(0)
                .isFlightEnabled(CommonFlight.ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Logger.warn(
                "$TAG:isEnabled",
                "Failed to evaluate discovery latency telemetry flight: ${e.javaClass.simpleName}"
            )
            false
        }
    }

    /**
     * Restricts IPC-supplied protocol version strings to the closed sentinel set
     * (`cached`, `account_manager`, `unresolved`) or up to 4 ASCII digits (`0`, `1`, `2`, ...),
     * mapping all other values to `unresolved` to prevent PII injection or cardinality explosion.
     */
    fun sanitizeProtocolVersion(raw: String?): String = when {
        raw.isNullOrEmpty() -> PROTOCOL_VERSION_UNRESOLVED
        raw in ALLOWED_PROTOCOL_SENTINELS -> raw
        raw.length <= MAX_NUMERIC_PROTOCOL_LENGTH && raw.all { it in '0'..'9' } -> raw
        else -> PROTOCOL_VERSION_UNRESOLVED
    }

    /**
     * Captures the pre-lock monotonic start timestamp and opens a single
     * [SpanName.BrokerDiscoveryClientGetActiveBroker] span. Returns `null` if span creation
     * throws an unexpected [RuntimeException], keeping discovery unaffected.
     */
    fun startSession(): DiscoveryTelemetrySession? {
        return try {
            val startTimeNanos = System.nanoTime()
            val span = OTelUtility.createSpan(SpanName.BrokerDiscoveryClientGetActiveBroker.name)
            DiscoveryTelemetrySession(span = span, startTimeNanos = startTimeNanos)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Logger.warn(
                "$TAG:startSession",
                "Failed to start discovery telemetry span: ${e.javaClass.simpleName}"
            )
            null
        }
    }

    /**
     * Executes [block] inside a single discovery telemetry session when the caller has already
     * confirmed [isEnabled] is `true`. Guarantees monotonic duration recording and [Span.end]
     * in `finally` (including on [CancellationException], which is re-thrown unchanged).
     */
    fun <T> withStartedSession(block: (DiscoveryTelemetrySession?) -> T): T {
        val session = startSession()
        return try {
            block(session)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            session?.recordError(t)
            throw t
        } finally {
            session?.finish()
        }
    }

    private inline fun runTelemetrySafely(operation: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Logger.warn(
                "$TAG:$operation",
                "Ignoring unexpected telemetry failure: ${e.javaClass.simpleName}"
            )
        }
    }

    /**
     * Mutable per-invocation state holder for a single non-nested
     * [SpanName.BrokerDiscoveryClientGetActiveBroker] span.
     */
    internal class DiscoveryTelemetrySession internal constructor(
        private val span: Span,
        private val startTimeNanos: Long
    ) {
        private var dataSource: String? = null
        private var protocolVersion: String = PROTOCOL_VERSION_UNRESOLVED
        private var candidateCount: Long = 0L
        private var statusCode: StatusCode? = null
        private var finished: Boolean = false

        fun recordMetadata(
            dataSource: String,
            protocolVersion: String,
            candidateCount: Long
        ) {
            this.dataSource = dataSource
            this.protocolVersion = sanitizeProtocolVersion(protocolVersion)
            this.candidateCount = candidateCount.coerceAtLeast(0L)
        }

        fun recordSuccess(
            dataSource: String,
            protocolVersion: String,
            candidateCount: Long
        ) {
            recordMetadata(dataSource, protocolVersion, candidateCount)
            this.statusCode = StatusCode.OK
        }

        fun recordError(throwable: Throwable) {
            this.statusCode = StatusCode.ERROR
            runTelemetrySafely("recordError") {
                span.recordException(throwable)
                span.setStatus(StatusCode.ERROR)
            }
        }

        fun finish() {
            if (finished) {
                return
            }
            finished = true
            try {
                runTelemetrySafely("finish:attributes") {
                    dataSource?.let {
                        span.setAttribute(AttributeName.broker_data_source.name, it)
                    }
                    span.setAttribute(
                        AttributeName.broker_discovery_protocol_version.name,
                        protocolVersion
                    )
                    span.setAttribute(
                        AttributeName.broker_discovery_candidate_count.name,
                        candidateCount
                    )
                    val durationMs = TimeUnit.NANOSECONDS
                        .toMillis(System.nanoTime() - startTimeNanos)
                        .coerceAtLeast(0L)
                    span.setAttribute(
                        AttributeName.broker_discovery_duration_ms.name,
                        durationMs
                    )
                    if (statusCode == StatusCode.OK) {
                        span.setStatus(StatusCode.OK)
                    }
                }
            } finally {
                runTelemetrySafely("finish:end") {
                    span.end()
                }
            }
        }
    }
}
