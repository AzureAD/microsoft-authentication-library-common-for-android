// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.authapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.util.Locale

/**
 * Pins the shared restore-lookup contract that Broker consumes. TEMPORARY: retired with the lookup
 * when AuthUX PBI 3825572 ships.
 */
class AuthAppRestoreLookupContractTest {
    @Test
    fun outcomes_keepTheNamesBrokerRecordsAsTelemetryValues() {
        // Broker records outcome.name in lower case as the auth_app_restore_lookup_outcome attribute,
        // so renaming or adding a value changes what dashboards see.
        val telemetryValues = AuthAppRestoreLookupOutcome.values().map { it.name.lowercase(Locale.ROOT) }

        assertEquals(
            listOf(
                "needs_restore",
                "not_needed",
                "no_match",
                "no_login_hint",
                "flight_off",
                "provider_unavailable",
                "fields_unsupported",
                "timeout",
                "error"
            ),
            telemetryValues
        )
    }

    @Test
    fun result_isComparedByOutcomeAndPasskeyFlag() {
        val passkey = AuthAppRestoreLookupResult(AuthAppRestoreLookupOutcome.NEEDS_RESTORE, true)

        assertEquals(AuthAppRestoreLookupOutcome.NEEDS_RESTORE, passkey.outcome)
        assertEquals(true, passkey.isPasskey)
        assertEquals(passkey, AuthAppRestoreLookupResult(AuthAppRestoreLookupOutcome.NEEDS_RESTORE, true))
        assertNotEquals(passkey, AuthAppRestoreLookupResult(AuthAppRestoreLookupOutcome.NEEDS_RESTORE, false))
        assertNotEquals(passkey, AuthAppRestoreLookupResult(AuthAppRestoreLookupOutcome.NOT_NEEDED, true))
    }

    @Test
    fun constants_matchTheQueryParameterAddedToTheAuthorizeRequest() {
        assertEquals("auth_app_restore", AuthAppRestoreConstants.QUERY_PARAM)
        assertEquals("no_old_phone", AuthAppRestoreConstants.NO_OLD_PHONE)
    }
}
