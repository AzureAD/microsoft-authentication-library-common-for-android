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
package com.microsoft.identity.common.internal.ui.webview

import android.app.Activity
import androidx.annotation.AnyThread
import androidx.annotation.MainThread
import com.microsoft.identity.common.internal.providers.oauth2.AuthorizationActivity
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.opentelemetry.BaggageExtension
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import com.microsoft.identity.common.java.opentelemetry.SpanExtension
import com.microsoft.identity.common.java.opentelemetry.SpanName
import com.microsoft.identity.common.logging.Logger
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.context.Context

/**
 * Request-owned coordinator creating one observation per admitted remediation attempt.
 * All operations run on main except [invalidate], which prevents later initialization immediately.
 */
internal class ComplianceRemediationTelemetry(
    activity: Activity,
    private val correlationId: String?,
    private val tenantId: String?,
) {
    private val requestContext = (activity as? AuthorizationActivity)?.otelContext ?: Context.root()
    private val requestParent = (activity as? AuthorizationActivity)?.spanContext
        ?: SpanExtension.fromContext(requestContext).spanContext
    private var attempt: Attempt? = null
    private var recordingAttempt: Attempt? = null
    @Volatile
    private var closing = false
    private class Attempt {
        var span: Span? = null
        var navigationRecorded = false
        var finishRequested = false
        var operations = 0
    }

    /** Captures the flight cohort once per attempt, always using the original authorization parent. */
    @MainThread
    fun start(enabled: Boolean) {
        if (attempt != null || closing) return
        val current = Attempt()
        attempt = current
        recordSafely {
            val baggage = BaggageExtension.fromContext(requestContext)
            requestContext.makeCurrent().use {
                current.span = OTelUtility.createSpanFromParent(
                    SpanName.ComplianceRemediation.name, requestParent,
                    baggage.getEntryValue(AttributeName.calling_package_name.name).orEmpty(),
                )
            }
            (correlationId ?: baggage.getEntryValue(AttributeName.correlation_id.name))?.let {
                current.span?.setAttribute(AttributeName.correlation_id.name, it)
            }
            tenantId?.let { current.span?.setAttribute(AttributeName.tenant_id.name, it) }
            current.span?.setAttribute(AttributeName.compliance_remediation_flight_enabled.name, enabled)
        }
    }

    /** Pending duplicate navigation neither creates an attempt nor overwrites its routing decision. */
    @MainThread
    @JvmOverloads
    fun recordNavigation(
        enabled: Boolean,
        hasHandler: Boolean,
        redirectType: String,
        masterEnabled: Boolean? = null,
        msauthEnabled: Boolean? = null,
    ) {
        if (closing) return
        start(enabled)
        val current = attempt ?: return
        if (current.navigationRecorded) return
        current.navigationRecorded = true
        recordSafely {
            val attributes = Attributes.builder()
                .put(AttributeName.compliance_remediation_flight_enabled.name, enabled)
                .put(AttributeName.compliance_remediation_redirect_type.name, redirectType)
            masterEnabled?.let {
                attributes.put(AttributeName.compliance_remediation_master_flight_enabled.name, it)
                current.span?.setAttribute(AttributeName.compliance_remediation_master_flight_enabled.name, it)
            }
            msauthEnabled?.let {
                attributes.put(AttributeName.compliance_remediation_msauth_flight_enabled.name, it)
                current.span?.setAttribute(AttributeName.compliance_remediation_msauth_flight_enabled.name, it)
            }
            recordEvent(
                current,
                "compliance_remediation_routing",
                if (enabled && hasHandler) "native_handling" else "legacy_handling",
                extra = attributes.build(),
            )
        }
    }

    /** Keeps synchronous launch/recheck tails on their admitted attempt until they unwind. */
    @MainThread
    fun <T> observe(action: () -> T): T {
        val previous = recordingAttempt
        val current = attempt ?: previous
        recordingAttempt = current
        current?.let { it.operations++ }
        try {
            return action()
        } finally {
            recordingAttempt = previous
            current?.let {
                it.operations--
                if (it.finishRequested) finishAttempt(it)
            }
        }
    }

    /** Completes legacy handling unless a native handoff still owns the attempt's lifetime. */
    @MainThread
    @JvmOverloads
    fun runLegacyNavigation(completeAttempt: Boolean = true, action: Runnable) {
        observe {
            try {
                action.run()
            } finally {
                if (completeAttempt) endAttempt()
            }
        }
    }

    /** Records the actual route on the admitted attempt, including a synchronous operation's tail. */
    @MainThread
    fun recordRoute(route: String) {
        val current = recordingAttempt ?: attempt
        recordSafely { current?.span?.setAttribute(AttributeName.compliance_remediation_route.name, route) }
    }

    /** Adds diagnostics only to an existing observation, including an admitted operation's tail. */
    @MainThread
    fun recordEvent(
        name: String,
        outcome: String,
        reason: String? = null,
        extra: Attributes = Attributes.empty(),
    ) {
        recordEvent(recordingAttempt ?: attempt, name, outcome, reason, extra)
    }

    private fun recordEvent(
        attempt: Attempt?,
        name: String,
        outcome: String,
        reason: String? = null,
        extra: Attributes = Attributes.empty(),
    ) {
        val current = attempt?.span ?: return
        recordSafely {
            val attributes = extra.toBuilder().put(AttributeName.operation_outcome.name, outcome)
            reason?.let { attributes.put(AttributeName.compliance_remediation_reason.name, it) }
            current.addEvent(name, attributes.build())
        }
    }

    /** Prevents a late navigation from starting observation after authorization has terminated. */
    @AnyThread
    fun invalidate() {
        closing = true
    }

    /** Releases admission for the next attempt; admitted operations retain their original span. */
    @MainThread
    fun endAttempt() {
        val current = recordingAttempt ?: attempt ?: return
        finishAttempt(current)
    }

    private fun finishAttempt(current: Attempt) {
        if (attempt === current) attempt = null
        current.finishRequested = true
        if (current.operations != 0) return
        val span = current.span ?: return
        current.span = null
        recordSafely { span.end() }
    }

    /** Permanently closes admission and ends active observations after admitted operations unwind. */
    @MainThread
    fun finish() {
        invalidate()
        attempt?.let { finishAttempt(it) }
        recordingAttempt?.let { finishAttempt(it) }
    }

    private inline fun recordSafely(action: () -> Unit) {
        val methodTag = "$TAG:recordSafely"
        try {
            action()
        } catch (exception: RuntimeException) {
            Logger.warn(methodTag, "Cannot record compliance remediation telemetry: ${exception.javaClass.simpleName}")
        }
    }

    private companion object {
        private val TAG = ComplianceRemediationTelemetry::class.java.simpleName
    }
}
