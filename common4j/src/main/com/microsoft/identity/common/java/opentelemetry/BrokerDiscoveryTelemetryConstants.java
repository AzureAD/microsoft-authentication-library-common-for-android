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

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * Shared non-PII protocol-version allowlist constants and sanitizer for active broker discovery
 * OpenTelemetry latency telemetry.
 */
public final class BrokerDiscoveryTelemetryConstants {

    public static final String PROTOCOL_VERSION_V0 = "0";
    public static final String PROTOCOL_VERSION_V1 = "1";
    public static final String PROTOCOL_VERSION_V2 = "2";
    public static final String PROTOCOL_VERSION_CACHE = "cache";
    public static final String PROTOCOL_VERSION_BROKER_CACHE = "broker_cache";
    public static final String PROTOCOL_VERSION_ACCOUNT_MANAGER = "account_manager";
    public static final String PROTOCOL_VERSION_UNKNOWN = "unknown";

    private BrokerDiscoveryTelemetryConstants() {
        // Utility class; do not instantiate.
    }

    /**
     * Sanitizes a raw protocol version token against the closed 7-token non-PII allowlist.
     * Any {@code null}, empty, unrecognized, or untrusted value is mapped to
     * {@link #PROTOCOL_VERSION_UNKNOWN}.
     *
     * @param raw the raw protocol version token (potentially received over IPC).
     * @return an allowlisted non-PII protocol version token.
     */
    @Nonnull
    public static String sanitizeProtocolVersion(@Nullable final String raw) {
        if (raw == null) {
            return PROTOCOL_VERSION_UNKNOWN;
        }
        switch (raw) {
            case PROTOCOL_VERSION_V0:
            case PROTOCOL_VERSION_V1:
            case PROTOCOL_VERSION_V2:
            case PROTOCOL_VERSION_CACHE:
            case PROTOCOL_VERSION_BROKER_CACHE:
            case PROTOCOL_VERSION_ACCOUNT_MANAGER:
            case PROTOCOL_VERSION_UNKNOWN:
                return raw;
            default:
                return PROTOCOL_VERSION_UNKNOWN;
        }
    }
}
