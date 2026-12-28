// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.authapp

/** Identifies the independently gated launch path that requested local availability. */
enum class AuthAppAvailabilityFlow {
    /** Brokered sign-in hosted by a verified broker. */
    BROKERED,

    /** Company Portal signing in locally without brokering. */
    COMPANY_PORTAL_LOCAL
}
