// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.authapp

/**
 * Result category of an [IAuthAppRestoreStateLookup] request.
 *
 * Only [NEEDS_RESTORE] may lead to UI. Every other value is fail-open: the caller continues the
 * original sign-in unchanged.
 *
 * TEMPORARY: retired when AuthUX PBI 3825572 ships.
 */
enum class AuthAppRestoreLookupOutcome {
    /** The login hint matches exactly one Authenticator account that needs restore. */
    NEEDS_RESTORE,

    /** The login hint matches exactly one Authenticator account that does not need restore. */
    NOT_NEEDED,

    /** No Authenticator account matches the login hint, or the match was ambiguous. */
    NO_MATCH,

    /** The login hint is missing or blank. No IPC was performed. */
    NO_LOGIN_HINT,

    /** The Common flight is off. No IPC was performed. */
    FLIGHT_OFF,

    /** Authenticator is absent, cannot be verified, or the platform cannot query it. */
    PROVIDER_UNAVAILABLE,

    /** Authenticator answered without honoring the restore-state fields (older version or flight off). */
    FIELDS_UNSUPPORTED,

    /** The bounded lookup did not complete in time. */
    TIMEOUT,

    /** The lookup failed or the response was malformed. */
    ERROR
}
