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
package com.microsoft.identity.common.java.opentelemetry;

import org.junit.Assert;
import org.junit.Test;

/**
 * Unit tests for {@link BrokerDiscoveryTelemetryConstants} and shared discovery OTel schema enums.
 */
public class BrokerDiscoveryTelemetryConstantsTest {

    @Test
    public void testSanitizeProtocolVersion_allowsAllSevenClosedTokensUnchanged() {
        Assert.assertEquals("0", BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_V0);
        Assert.assertEquals("1", BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_V1);
        Assert.assertEquals("2", BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_V2);
        Assert.assertEquals("cache", BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_CACHE);
        Assert.assertEquals("broker_cache", BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_BROKER_CACHE);
        Assert.assertEquals("account_manager", BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_ACCOUNT_MANAGER);
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_UNKNOWN);

        Assert.assertEquals("0", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("0"));
        Assert.assertEquals("1", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("1"));
        Assert.assertEquals("2", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("2"));
        Assert.assertEquals("cache", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("cache"));
        Assert.assertEquals("broker_cache", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("broker_cache"));
        Assert.assertEquals("account_manager", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("account_manager"));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("unknown"));
    }

    @Test
    public void testSanitizeProtocolVersion_mapsNullEmptyMalformedAndPiiToUnknown() {
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion(null));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion(""));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("   "));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion(" 2 "));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("cache\n"));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("CACHE"));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("Broker_Cache"));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("v2"));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("3"));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("-1"));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("user@contoso.com"));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("9188040d-6c67-4c5b-b112-36a304b66dad"));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("eyJhbGciOiJSUzI1NiJ9.payload.sig"));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("com.azure.authenticator"));
        Assert.assertEquals("unknown", BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion("ho040S3ffZkmxqtQrSwpTVOn9r0="));
    }

    @Test
    public void testSharedDiscoveryOtelSchemaNames() {
        Assert.assertEquals("broker_discovery_protocol_version",
                AttributeName.broker_discovery_protocol_version.name());
        Assert.assertEquals("broker_discovery_candidate_count",
                AttributeName.broker_discovery_candidate_count.name());
        Assert.assertEquals("broker_discovery_total_duration_ms",
                AttributeName.broker_discovery_total_duration_ms.name());
        Assert.assertEquals("BrokerDiscoveryClientDiscovery",
                SpanName.BrokerDiscoveryClientDiscovery.name());
        Assert.assertEquals("BrokerDiscoveryManagerGetActiveBroker",
                SpanName.BrokerDiscoveryManagerGetActiveBroker.name());
    }
}
