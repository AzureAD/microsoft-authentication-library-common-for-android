// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.authapp

/**
 * Opaque single-use local availability result bound to one authorize destination.
 *
 * The launch owner installs this on the transient authorization request. Only Common consumes it
 * at the matching initial embedded WebView load; its value is not exposed to the caller.
 */
interface IAuthAppLocalAvailability {
    /** Discards the result and reports a bounded attach failure when Flow A telemetry is available. */
    fun reportAttachFailed()
}
