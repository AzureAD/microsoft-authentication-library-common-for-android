// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.authapp

/**
 * Request-scoped UX-routing metadata returned by [IAuthAppRestoreStateLookup].
 *
 * It must not be persisted, logged, or used for authentication decisions.
 *
 * TEMPORARY: retired when AuthUX PBI 3825572 ships.
 *
 * @property outcome Lookup category.
 * @property isPasskey True only when [outcome] is [AuthAppRestoreLookupOutcome.NEEDS_RESTORE] and
 * Authenticator reported the credential to restore as a passkey. Absent, null, or malformed values
 * are never treated as a passkey.
 */
data class AuthAppRestoreLookupResult(
    val outcome: AuthAppRestoreLookupOutcome,
    val isPasskey: Boolean
)
