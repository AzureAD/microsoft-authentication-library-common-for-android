// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.authapp

/**
 * Asks Authenticator whether the account for a login hint needs restore and whether the credential
 * to restore is a passkey.
 *
 * TEMPORARY: retired when AuthUX PBI 3825572 ships.
 */
fun interface IAuthAppRestoreStateLookup {
    /**
     * Performs one fail-open, time-bounded (at most about one second) lookup.
     *
     * This call blocks and must run on a worker thread. It never throws; every failure is reported
     * as a non-[AuthAppRestoreLookupOutcome.NEEDS_RESTORE] outcome.
     *
     * @param loginHint The request's `login_hint`. It is trimmed and compared case-insensitively;
     * percent-escapes are decoded once and a literal `+` is kept. No alias is inferred.
     */
    fun lookup(loginHint: String?): AuthAppRestoreLookupResult
}
