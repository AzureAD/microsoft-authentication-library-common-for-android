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
package com.microsoft.identity.common.java.opentelemetry

import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightConfig
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the shared active broker discovery latency OpenTelemetry schema and default-off
 * [CommonFlight.ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY] contract in `common4j`.
 */
class BrokerDiscoveryLatencySchemaTest {

    @After
    fun tearDown() {
        CommonFlightsManager.resetFlightsManager()
    }

    @Test
    fun spanNames_defineClientAndBrokerCacheDiscoverySpans() {
        assertEquals(
            SpanName.BrokerDiscoveryClientGetActiveBroker,
            SpanName.valueOf("BrokerDiscoveryClientGetActiveBroker")
        )
        assertEquals(
            SpanName.BrokerDiscoveryManagerGetActiveBroker,
            SpanName.valueOf("BrokerDiscoveryManagerGetActiveBroker")
        )
        assertEquals(
            "BrokerDiscoveryManagerPerformDiscoveryProcess",
            SpanName.BrokerDiscoveryManagerPerformDiscoveryProcess.name
        )
    }

    @Test
    fun attributeNames_defineDiscoveryLatencyNonPiiSchema() {
        val latencyAttributes = listOf(
            AttributeName.valueOf("broker_discovery_protocol_version"),
            AttributeName.valueOf("broker_discovery_candidate_count"),
            AttributeName.valueOf("broker_discovery_duration_ms"),
            AttributeName.valueOf("broker_data_source")
        )

        assertEquals(AttributeName.broker_discovery_protocol_version, latencyAttributes[0])
        assertEquals(AttributeName.broker_discovery_candidate_count, latencyAttributes[1])
        assertEquals(AttributeName.broker_discovery_duration_ms, latencyAttributes[2])
        assertEquals(AttributeName.broker_data_source, latencyAttributes[3])

        val disallowedPiiFragments = listOf("account", "token", "email", "upn", "tenant", "secret")
        for (attribute in latencyAttributes) {
            val lower = attribute.name.lowercase()
            for (fragment in disallowedPiiFragments) {
                assertFalse(
                    "Attribute ${attribute.name} must not contain PII fragment '$fragment'",
                    lower.contains(fragment)
                )
            }
        }
    }

    @Test
    fun commonFlight_enableBrokerDiscoveryLatencyTelemetry_defaultsToBooleanFalse() {
        val flight = CommonFlight.ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY

        assertEquals("EnableBrokerDiscoveryLatencyTelemetry", flight.key)
        assertTrue("defaultValue must be Boolean", flight.defaultValue is Boolean)
        assertEquals(false, flight.defaultValue)
    }

    @Test
    fun commonFlightsManager_defaultProvider_resolvesDiscoveryLatencyFlightToFalse() {
        CommonFlightsManager.resetFlightsManager()

        assertFalse(
            CommonFlightsManager.getFlightsProvider(0)
                .isFlightEnabled(CommonFlight.ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY)
        )
        assertFalse(
            CommonFlightsManager.getFlightsProvider(0)
                .getBooleanValue(CommonFlight.ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY)
        )
        assertFalse(
            CommonFlightsManager.getFlightsProviderForTenant("synthetic-tenant", 0)
                .isFlightEnabled(CommonFlight.ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY)
        )
    }

    @Test
    fun commonFlightsManager_missingOrInvalidConfigFallback_resolvesToBooleanFalse() {
        val fallbackProvider = object : IFlightsProvider {
            override fun isFlightEnabled(flightConfig: IFlightConfig): Boolean =
                getBooleanValue(flightConfig)

            override fun getBooleanValue(flightConfig: IFlightConfig): Boolean =
                flightConfig.defaultValue as Boolean

            override fun getIntValue(flightConfig: IFlightConfig): Int =
                flightConfig.defaultValue as Int

            override fun getDoubleValue(flightConfig: IFlightConfig): Double =
                flightConfig.defaultValue as Double

            override fun getStringValue(flightConfig: IFlightConfig): String =
                flightConfig.defaultValue as String

            override fun getJsonValue(flightConfig: IFlightConfig): JSONObject =
                flightConfig.defaultValue as JSONObject
        }

        CommonFlightsManager.initializeCommonFlightsManager(object : IFlightsManager {
            override fun getFlightsProvider(waitForConfigsWithTimeoutInMs: Long): IFlightsProvider =
                fallbackProvider

            override fun getFlightsProviderForTenant(
                tenantId: String,
                waitForConfigsWithTimeoutInMs: Long
            ): IFlightsProvider = fallbackProvider
        })

        assertFalse(
            CommonFlightsManager.getFlightsProvider(0)
                .isFlightEnabled(CommonFlight.ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY)
        )
    }
}
