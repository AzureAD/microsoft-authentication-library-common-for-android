// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.internal.authapp

import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import io.opentelemetry.api.trace.Span
import java.util.Collections
import java.util.WeakHashMap

/** Bounded values for [AttributeName.auth_app_availability_outcome]. */
internal object AvailabilityOutcome {
    const val NOT_ELIGIBLE = "not_eligible"
    const val FLIGHT_OFF = "flight_off"
    const val UNSUPPORTED = "unsupported"
    const val REJECTED = "rejected"
    const val PROVIDER_DISABLED = "provider_disabled"
    const val PROVIDER_ERROR = "provider_error"
    const val PROVIDER_INVALID_REQUEST = "provider_invalid_request"

    /** Authenticator held the request when the 1 s check budget ran out, or it reported its own TIMEOUT. */
    const val PROVIDER_TIMEOUT = "provider_timeout"

    /** The 1 s check budget ran out before the request reached Authenticator, or no query worker was free. */
    const val TIMEOUT = "timeout"

    const val INCOMPLETE = "incomplete"
    const val INVALID_RESPONSE = "invalid_response"
    const val OVERSIZED = "oversized"
    const val CANCELLED = "cancelled"
    const val HEADER_READY = "header_ready"
    const val HEADER_ATTACH_FAILED = "header_attach_failed"
    const val HEADER_SENT = "header_sent"
}

/** Independent default-off master switch; a missing provider or unreadable setting is disabled. */
internal object AuthAppAvailabilityConsumer {
    @JvmStatic
    fun isEnabled(): Boolean = try {
        CommonFlightsManager.getFlightsProvider()
            .isFlightEnabled(CommonFlight.ENABLE_AUTH_APP_AVAILABILITY_CONSUMER)
    } catch (_: RuntimeException) {
        false
    }
}

/**
 * Flow A telemetry state for one interactive span.
 *
 * The first eligible launch fixes the reporting cohort, not the flow decision for later launches.
 * Only the most recently evaluated launch may update outcome and duration; later WebView handoff
 * updates that launch's outcome without changing the check duration.
 */
internal class AvailabilityAttempt private constructor(
    private val span: Span,
    private val signIn: SignInState,
    private val generation: Long
) {
    private class SignInState {
        var cohortRecorded = false
        var generation = 0L
    }

    fun recordCohort(flowEnabled: Boolean) = synchronized(signIn) {
        if (!signIn.cohortRecorded) {
            signIn.cohortRecorded = true
            span.setAttribute(AttributeName.auth_app_availability_group.name, if (flowEnabled) FLIGHT else CONTROL)
        }
    }

    fun finish(outcome: String, durationMs: Long) = synchronized(signIn) {
        if (signIn.generation == generation) {
            span.setAttribute(AttributeName.auth_app_availability_outcome.name, outcome)
            span.setAttribute(AttributeName.auth_app_availability_duration_ms.name, durationMs)
        }
    }

    fun handoff(outcome: String) = synchronized(signIn) {
        if (signIn.generation == generation) {
            span.setAttribute(AttributeName.auth_app_availability_outcome.name, outcome)
        }
    }

    companion object {
        const val FLIGHT = "flight"
        const val CONTROL = "control"

        private val signIns: MutableMap<Span, SignInState> =
            Collections.synchronizedMap(WeakHashMap())

        fun begin(span: Span): AvailabilityAttempt {
            val signIn = if (span.spanContext.isValid) {
                synchronized(signIns) { signIns.getOrPut(span) { SignInState() } }
            } else {
                SignInState()
            }
            return AvailabilityAttempt(span, signIn, synchronized(signIn) { ++signIn.generation })
        }
    }
}
