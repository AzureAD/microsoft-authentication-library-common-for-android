// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.internal.authapp

import android.content.Context
import android.os.Build
import android.os.Looper
import androidx.annotation.RequiresApi
import com.microsoft.identity.common.internal.broker.BrokerValidator
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupResult
import com.microsoft.identity.common.java.authapp.IAuthAppRestoreStateLookup
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.logging.Logger
import kotlinx.coroutines.runBlocking
import java.net.URLDecoder
import java.util.Locale

/**
 * Android [IAuthAppRestoreStateLookup]: asks the verified Authenticator whether the account for a
 * login hint needs restore, reusing the bounded v1 local-account provider.
 *
 * TEMPORARY: retired when AuthUX PBI 3825572 ships.
 *
 * The lookup is gated by [CommonFlight.ENABLE_AUTH_APP_RESTORE_GUIDANCE]; when it is off no IPC is
 * performed. It never logs the login hint, account data, restore state or credential type.
 */
class AndroidAuthAppRestoreStateLookup internal constructor(
    private val client: AndroidAuthAppAvailabilityClient,
    private val flightEnabled: () -> Boolean
) : IAuthAppRestoreStateLookup {

    // BrokerValidator's default allow-list follows BrokerData's shared debug-trust setting.
    constructor(context: Context) : this(
        AndroidAuthAppAvailabilityClient(context, BrokerValidator(context)),
        ::isRestoreGuidanceEnabled
    )

    override fun lookup(loginHint: String?): AuthAppRestoreLookupResult {
        val result = try {
            resolve(loginHint)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            failOpen(AuthAppRestoreLookupOutcome.ERROR)
        } catch (_: RuntimeException) {
            failOpen(AuthAppRestoreLookupOutcome.ERROR)
        }
        if (result.outcome in LOGGED_OUTCOMES) {
            val methodTag = "$TAG:lookup"
            Logger.info(methodTag, "Restore-state lookup failed open: ${result.outcome.name}")
        }
        return result
    }

    private fun resolve(loginHint: String?): AuthAppRestoreLookupResult {
        if (!isFlightEnabled()) return failOpen(AuthAppRestoreLookupOutcome.FLIGHT_OFF)
        if (loginHint.isNullOrBlank()) return failOpen(AuthAppRestoreLookupOutcome.NO_LOGIN_HINT)
        // The lookup blocks on IPC, so a main-thread call is a caller bug that must fail open.
        if (Looper.myLooper() == Looper.getMainLooper()) return failOpen(AuthAppRestoreLookupOutcome.ERROR)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return failOpen(AuthAppRestoreLookupOutcome.PROVIDER_UNAVAILABLE)
        }
        val hint = normalizeHint(loginHint) ?: return failOpen(AuthAppRestoreLookupOutcome.NO_MATCH)
        return queryBlocking(hint)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun queryBlocking(hint: String): AuthAppRestoreLookupResult =
        runBlocking { client.queryRestore(hint) }

    private fun isFlightEnabled(): Boolean = try {
        flightEnabled()
    } catch (_: RuntimeException) {
        false
    }

    private companion object {
        val TAG: String = AndroidAuthAppRestoreStateLookup::class.java.simpleName

        /** Fail-open reasons worth a diagnostic log; match and restore outcomes are never logged. */
        val LOGGED_OUTCOMES = setOf(
            AuthAppRestoreLookupOutcome.PROVIDER_UNAVAILABLE,
            AuthAppRestoreLookupOutcome.FIELDS_UNSUPPORTED,
            AuthAppRestoreLookupOutcome.TIMEOUT,
            AuthAppRestoreLookupOutcome.ERROR
        )
    }
}

private const val MAX_UPN_LENGTH = 320

private fun failOpen(outcome: AuthAppRestoreLookupOutcome) = AuthAppRestoreLookupResult(outcome, false)

private fun isRestoreGuidanceEnabled(): Boolean = try {
    CommonFlightsManager.getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_AUTH_APP_RESTORE_GUIDANCE)
} catch (_: RuntimeException) {
    false
}

/**
 * Decodes percent-escapes once while keeping a literal `+`, trims, and lower-cases the hint, in the same
 * order as the availability helper and Authenticator's provider so all three name the same account.
 * Returns null when the result is not a plausible single UPN; no alias is inferred.
 */
private fun normalizeHint(raw: String): String? {
    val value = try {
        URLDecoder.decode(raw.replace("+", "%2B"), Charsets.UTF_8.name()).trim()
    } catch (_: IllegalArgumentException) {
        return null
    }
    val at = value.indexOf('@')
    if (value.length !in 3..MAX_UPN_LENGTH ||
        at <= 0 ||
        at != value.lastIndexOf('@') ||
        at == value.lastIndex ||
        value.any { it.isWhitespace() || it.isISOControl() || it == '\uFFFD' }
    ) return null
    return value.lowercase(Locale.ROOT)
}
