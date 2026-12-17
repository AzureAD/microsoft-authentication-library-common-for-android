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
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import com.microsoft.identity.common.java.opentelemetry.SpanName
import com.microsoft.identity.common.logging.Logger
import io.opentelemetry.api.baggage.Baggage
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.context.Context

/**
 * One lazy observation of a live authorization request, shared by routing and remediation.
 * All operations run on main except [invalidate], which prevents later initialization immediately.
 */
internal class ComplianceRemediationTelemetry(
    activity: Activity,
    private val correlationId: String?,
    private val tenantId: String?,
) {
    private val requestContext = (activity as? AuthorizationActivity)?.otelContext ?: Context.root()
    private val requestParent = (activity as? AuthorizationActivity)?.spanContext
        ?: Span.fromContext(requestContext).spanContext
    private var started = false
    private var span: Span? = null
    @Volatile
    private var closing = false
    private var finishRequested = false
    private var operations = 0

    /** Captures the initial flight cohort once, even if later navigation observes a new value. */
    @MainThread
    fun start(enabled: Boolean) {
        if (started || closing) return
        started = true
        recordSafely {
            val baggage = Baggage.fromContext(requestContext)
            requestContext.makeCurrent().use {
                span = OTelUtility.createSpanFromParent(
                    SpanName.ComplianceRemediation.name, requestParent,
                    baggage.getEntryValue(AttributeName.calling_package_name.name).orEmpty(),
                )
            }
            (correlationId ?: baggage.getEntryValue(AttributeName.correlation_id.name))?.let {
                span?.setAttribute(AttributeName.correlation_id.name, it)
            }
            tenantId?.let { span?.setAttribute(AttributeName.tenant_id.name, it) }
            span?.setAttribute(AttributeName.compliance_remediation_flight_enabled.name, enabled)
        }
    }

    /** Records each routing decision without creating another observation or changing its cohort. */
    @MainThread
    fun recordNavigation(enabled: Boolean, hasHandler: Boolean, redirectType: String) {
        if (closing) return
        start(enabled)
        recordEvent(
            "compliance_remediation_routing",
            if (enabled && hasHandler) "native_handling" else "legacy_handling",
            extra = Attributes.builder()
                .put(AttributeName.compliance_remediation_flight_enabled.name, enabled)
                .put(AttributeName.compliance_remediation_redirect_type.name, redirectType)
                .build(),
        )
    }

    /** Allows synchronous terminal callbacks to finish recording before the shared span ends. */
    @MainThread
    fun <T> observe(action: () -> T): T {
        operations++
        try {
            return action()
        } finally {
            operations--
            if (finishRequested && operations == 0) finish()
        }
    }

    /** Updates the latest admitted route; it is not a history of individual attempts. */
    @MainThread
    fun recordRoute(route: String) {
        recordSafely { span?.setAttribute(AttributeName.compliance_remediation_route.name, route) }
    }

    /** Adds diagnostics only to an existing observation, including an admitted operation's tail. */
    @MainThread
    fun recordEvent(
        name: String,
        outcome: String,
        reason: String? = null,
        extra: Attributes = Attributes.empty(),
    ) {
        val current = span ?: return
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

    /** Ends at most once, after any already-admitted synchronous operation has unwound. */
    @MainThread
    fun finish() {
        invalidate()
        finishRequested = true
        if (operations != 0) return
        val current = span ?: return
        span = null
        recordSafely { current.end() }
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
