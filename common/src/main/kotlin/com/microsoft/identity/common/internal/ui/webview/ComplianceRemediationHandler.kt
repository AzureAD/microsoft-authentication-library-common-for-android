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
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.webkit.WebView
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.MainThread
import androidx.annotation.AnyThread
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.SHARED_INTUNE_RELEASE_SIGNATURE_SHA512
import com.microsoft.identity.common.internal.broker.BrokerValidator
import com.microsoft.identity.common.internal.broker.PackageHelper
import com.microsoft.identity.common.internal.platform.DeviceManagementAppResolver
import com.microsoft.identity.common.internal.providers.oauth2.AuthorizationActivity
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import com.microsoft.identity.common.java.opentelemetry.SpanName
import com.microsoft.identity.common.logging.Logger
import io.opentelemetry.api.baggage.Baggage
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.context.Context
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Owns one outstanding compliance remediation handoff at a time, allowing sequential handoffs.
 *
 * The Fragment retains the original authorization request. A companion return only triggers a
 * recheck; this handler never decides whether authentication succeeded.
 *
 * Launch, return and telemetry operations run on main; only [invalidate] may run on another thread.
 *
 * @param activeWebView Supplies the current request's WebView, or null when it can no longer resume.
 * @param recheckAuthorization Reloads the original authorization request on the supplied WebView.
 * @param reportRecheckError Forwards navigation failures to the existing authorization error path.
 */
internal class ComplianceRemediationHandler(
    private val activity: Activity,
    private val launcher: ActivityResultLauncher<Intent>,
    private val activeWebView: Supplier<WebView?>,
    private val recheckAuthorization: Consumer<WebView>,
    private val reportRecheckError: Consumer<Throwable>,
    private val correlationId: String?,
    private val tenantId: String?,
) {
    /** Main-thread admission flag; set before launch to allow a synchronous return callback. */
    private var isAwaitingRemediationResult = false
    /** Cross-thread invalidation signal retaining the first termination reason. */
    @Volatile
    private var terminationReason: String? = null
    /** Serializes dispatch with invalidation, without holding the gate during target resolution. */
    private val dispatchLock = Any()
    /** Captured request context and parent, independent of ambient context at launch time. */
    private val requestContext = (activity as? AuthorizationActivity)?.otelContext ?: Context.root()
    private val requestParent = (activity as? AuthorizationActivity)?.spanContext
        ?: Span.fromContext(requestContext).spanContext
    /** Prevents initialization retries or a new span after observation has ended. */
    private var telemetryStarted = false
    /** One lazy observation across sequential handoffs; null before initialization or after cleanup. */
    private var telemetrySpan: Span? = null
    /** Monotonic milliseconds after launch returns; null until dispatch timing is observable. */
    private var dispatchedAt: Long? = null
    /** Whether this handler has lost permission to launch remediation or recheck authorization. */
    private val isInvalidated: Boolean get() = terminationReason != null

    /**
     * Returns true when native handling consumes navigation, including an already-pending handoff.
     * On false, callers must use [runWebsiteFallback] to revalidate ownership before continuing.
     * Unexpected preparation/launch failures propagate.
     */
    @MainThread
    fun tryLaunch(): Boolean {
        if (isInvalidated) {
            Logger.info(TAG, "Skipping remediation handoff: authorization ownership was invalidated.")
            return false
        }
        startTelemetry()
        val webView = activeWebView.get()
        if (webView == null) {
            Logger.info(TAG, "Skipping remediation handoff: no active authorization WebView.")
            return false
        }
        if (isInvalidated) {
            Logger.info(TAG, "Skipping remediation handoff: authorization was invalidated during admission.")
            return false
        }
        if (isAwaitingRemediationResult) {
            Logger.info(TAG, "Consuming repeated compliance navigation: a management-app handoff is already pending.")
            return true
        }
        return launchRemediation(webView)
    }

    /** Runs existing website handling only while this request still owns authorization dispatch. */
    @MainThread
    fun runWebsiteFallback(fallback: Runnable) {
        withActiveAuthorization {
            recordRoute(ROUTE_WEBSITE)
            fallback.run()
        }
    }

    /** Records a rejected website destination while the caller owns fallback dispatch. */
    @MainThread
    fun recordInvalidWebsiteDestination() {
        recordEvent(WEBSITE_FALLBACK_EVENT, OUTCOME_FAILED, REASON_INVALID_WEBSITE_DESTINATION)
    }

    /**
     * Runs [action] only while authorization is active and its WebView is available.
     * Holds the dispatch lock so background invalidation cannot overtake the action.
     */
    private inline fun withActiveAuthorization(action: () -> Unit) {
        synchronized(dispatchLock) {
            val webView = if (isInvalidated) null else activeWebView.get()
            if (webView == null || isInvalidated) {
                Logger.info(TAG, "Consuming compliance navigation: authorization is closed or its UI is unavailable.")
                return
            }
            action()
        }
    }

    /** Resolves and dispatches the management-app handoff; expected platform failures use fallback. */
    private fun launchRemediation(webView: WebView): Boolean {
        return try {
            val intent = resolveEligibleRemediationIntent()
            if (isInvalidated) {
                Logger.info(TAG, "Skipping remediation dispatch: authorization was invalidated during target resolution.")
                return false
            }
            if (intent == null) {
                Logger.info(TAG, "No eligible management-app target; website handling requires active authorization.")
                return false
            }
            withActiveAuthorization {
                webView.stopLoading()
                if (isInvalidated) return true
                isAwaitingRemediationResult = true
                dispatchedAt = null
                Logger.info(TAG, "Dispatching management-app compliance remediation.")
                launcher.launch(intent)
                // A synchronous callback can consume the return before launch() finishes.
                if (isAwaitingRemediationResult) {
                    dispatchedAt = SystemClock.elapsedRealtime()
                }
                recordRoute(ROUTE_MANAGEMENT_APP)
                recordEvent(LAUNCH_EVENT, OUTCOME_DISPATCHED)
            }
            true
        } catch (exception: RuntimeException) {
            isAwaitingRemediationResult = false
            val reason = when (exception) {
                is ActivityNotFoundException -> REASON_ACTIVITY_NOT_FOUND
                is SecurityException -> REASON_SECURITY_EXCEPTION
                else -> REASON_UNEXPECTED_FAILURE
            }
            if (exception !is ActivityNotFoundException && exception !is SecurityException) {
                recordEvent(LAUNCH_EVENT, OUTCOME_FAILED, reason)
                Logger.error(TAG, "Unexpected failure launching compliance remediation: ${exception.javaClass.simpleName}", null)
                throw exception
            }
            recordDecision(ROUTE_WEBSITE, reason)
            Logger.error(TAG, "Cannot launch compliance remediation; website handling requires active authorization: $reason", null)
            false
        }
    }

    /**
     * Consumes one pending return and immediately rechecks a still-active authorization request.
     * [resultCode] is diagnostic only: neither OK nor CANCELED decides authentication outcome.
     */
    @MainThread
    @JvmOverloads
    fun onRemediationActivityResult(resultCode: Int = Int.MIN_VALUE) {
        if (isInvalidated) {
            Logger.info(TAG, "Ignoring remediation return: authorization ownership was invalidated.")
            recordReturn(resultCode, OUTCOME_IGNORED_INACTIVE, REASON_CLOSED_REQUEST)
            return
        }
        if (!isAwaitingRemediationResult) {
            Logger.info(TAG, "Ignoring remediation return: no management-app handoff is pending.")
            recordReturn(resultCode, OUTCOME_IGNORED_DUPLICATE)
            return
        }
        isAwaitingRemediationResult = false
        val returnedAt = SystemClock.elapsedRealtime()
        val webView = activeWebView.get()
        if (webView == null || isInvalidated) {
            val reason = if (isInvalidated) REASON_CLOSED_REQUEST else REASON_INACTIVE_REQUEST
            Logger.info(TAG, "Ignoring remediation return: $reason.")
            recordReturn(resultCode, OUTCOME_IGNORED_INACTIVE, reason)
            return
        }
        Logger.info(TAG, "Accepted remediation return (resultCode=$resultCode); rechecking original authorization.")
        recordReturn(resultCode, OUTCOME_ACCEPTED, handoffDurationMs = dispatchedAt?.let { returnedAt - it })
        withActiveAuthorization {
            recheckOriginalAuthorization(webView)
        }
    }

    /** Replays directly on main; dispatch does not imply navigation or token completion. */
    private fun recheckOriginalAuthorization(webView: WebView) {
        try {
            recheckAuthorization.accept(webView)
            recordEvent(RECHECK_EVENT, OUTCOME_DISPATCHED)
        } catch (exception: RuntimeException) {
            recordEvent(RECHECK_EVENT, OUTCOME_FAILED, REASON_NAVIGATION_FAILURE)
            Logger.error(TAG, "Failed to recheck authorization after compliance remediation: ${exception.javaClass.simpleName}", null)
            reportRecheckError.accept(exception)
        }
    }

    /**
     * Permanently prevents further launches and return-triggered rechecks by this handler.
     *
     * Safe from any thread; the first reason wins. This does not complete or cancel authorization,
     * close the management app, or release UI resources. Call [finishTelemetry] on main during cleanup.
     * Waits for an already-admitted synchronous dispatch to finish, but not for target resolution.
     */
    @AnyThread
    @JvmOverloads
    fun invalidate(reason: String = REASON_AUTHORIZATION_CLOSED) {
        synchronized(dispatchLock) {
            // Preserve the first invalidation reason across background cancellation and UI teardown.
            if (terminationReason == null) terminationReason = reason
        }
    }

    /** Finalizes observation on the UI thread after immediate cross-thread invalidation. */
    @MainThread
    fun finishTelemetry() {
        if (isAwaitingRemediationResult) {
            recordEvent(INTERRUPTED_EVENT, OUTCOME_INTERRUPTED, terminationReason)
        }
        val span = telemetrySpan ?: return
        telemetrySpan = null
        try {
            span.end()
        } catch (exception: RuntimeException) {
            Logger.warn(TAG, "Cannot finish compliance remediation telemetry: ${exception.javaClass.simpleName}")
        }
    }

    /** Returns a package-targeted Intent only after owner, availability, signer and resolution checks. */
    private fun resolveEligibleRemediationIntent(): Intent? {
        val packageName = DeviceManagementAppResolver.resolveOwner(activity).appPackageName
        if (packageName == null) {
            recordDecision(ROUTE_WEBSITE, REASON_UNSUPPORTED_OWNER)
            return null
        }
        if (!PackageHelper(activity.packageManager).isPackageInstalledAndEnabled(packageName)) {
            Logger.warn(TAG, "The management app is unavailable or disabled.")
            recordDecision(ROUTE_WEBSITE, REASON_APP_UNAVAILABLE)
            return null
        }
        if (!BrokerValidator(activity).isSignedByKnownKeys(
                packageName, setOf(SHARED_INTUNE_RELEASE_SIGNATURE_SHA512),
            )
        ) {
            Logger.warn(TAG, "The management app does not have an approved release signing identity.")
            recordDecision(ROUTE_WEBSITE, REASON_UNTRUSTED_SIGNER)
            return null
        }
        // URI resolution alone does not prove companion support for the launch/return contract.
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(COMPLIANCE_REMEDIATION_URI))
            .setPackage(packageName)
        val target = intent.resolveActivity(activity.packageManager)
        if (target == null || target.packageName != packageName) {
            Logger.warn(TAG, "The management app cannot handle the remediation Intent.")
            recordDecision(ROUTE_WEBSITE, REASON_INTENT_UNRESOLVED)
            return null
        }
        return intent
    }

    /** Starts request-parented observation once; telemetry failure must not block remediation. */
    private fun startTelemetry() {
        if (telemetryStarted) return
        telemetryStarted = true
        try {
            val baggage = Baggage.fromContext(requestContext)
            val callingPackage = baggage.getEntryValue(AttributeName.calling_package_name.name).orEmpty()
            requestContext.makeCurrent().use {
                telemetrySpan = OTelUtility.createSpanFromParent(
                    SpanName.ComplianceRemediation.name, requestParent, callingPackage,
                )
            }
            (correlationId ?: baggage.getEntryValue(AttributeName.correlation_id.name))?.let {
                telemetrySpan?.setAttribute(AttributeName.correlation_id.name, it)
            }
            tenantId?.let { telemetrySpan?.setAttribute(AttributeName.tenant_id.name, it) }
            // Admission captured the effective enabled flight at the navigation boundary.
            telemetrySpan?.setAttribute(AttributeName.compliance_remediation_flight_enabled.name, true)
        } catch (exception: RuntimeException) {
            Logger.warn(TAG, "Cannot initialize compliance remediation telemetry: ${exception.javaClass.simpleName}")
        }
    }

    /** Records a bounded Android result; duration is omitted when dispatch time was not observed. */
    private fun recordReturn(
        resultCode: Int,
        outcome: String,
        reason: String? = null,
        handoffDurationMs: Long? = null,
    ) {
        val result = when (resultCode) {
            Activity.RESULT_OK -> ANDROID_RESULT_OK
            Activity.RESULT_CANCELED -> ANDROID_RESULT_CANCELED
            else -> ANDROID_RESULT_OTHER
        }
        val attributes = Attributes.builder()
            .put(AttributeName.compliance_remediation_android_result.name, result)
        handoffDurationMs?.let {
            attributes.put(AttributeName.compliance_remediation_handoff_duration_ms.name, it)
        }
        recordEvent(RETURN_EVENT, outcome, reason, attributes.build())
    }

    /** Records why native handling was unavailable; the route is set only when dispatch is admitted. */
    private fun recordDecision(route: String, reason: String) {
        if (isInvalidated) return
        recordEvent(DECISION_EVENT, route, reason)
    }

    /** Latest routing outcome, not a history of all handoffs in this authorization request. */
    private fun recordRoute(route: String) {
        try {
            telemetrySpan?.setAttribute(AttributeName.compliance_remediation_route.name, route)
        } catch (exception: RuntimeException) {
            Logger.warn(TAG, "Cannot record compliance remediation route: ${exception.javaClass.simpleName}")
        }
    }

    /** Adds diagnostics only to an existing span; never creates or reopens observation. */
    private fun recordEvent(name: String, outcome: String, reason: String? = null, extra: Attributes = Attributes.empty()) {
        val span = telemetrySpan ?: return
        try {
            val attributes = extra.toBuilder().put(AttributeName.operation_outcome.name, outcome)
            reason?.let { attributes.put(AttributeName.compliance_remediation_reason.name, it) }
            span.addEvent(name, attributes.build())
        } catch (exception: RuntimeException) {
            Logger.warn(TAG, "Cannot record compliance remediation telemetry: ${exception.javaClass.simpleName}")
        }
    }

    private companion object {
        private val TAG = ComplianceRemediationHandler::class.java.simpleName
        private const val DECISION_EVENT = "compliance_remediation_decision"
        private const val LAUNCH_EVENT = "compliance_remediation_launch"
        private const val RETURN_EVENT = "compliance_remediation_return"
        private const val RECHECK_EVENT = "compliance_remediation_recheck"
        private const val WEBSITE_FALLBACK_EVENT = "compliance_remediation_website_fallback"
        private const val INTERRUPTED_EVENT = "compliance_remediation_interrupted"

        private const val ROUTE_MANAGEMENT_APP = "management_app"
        private const val ROUTE_WEBSITE = "website"

        private const val OUTCOME_DISPATCHED = "dispatched"
        private const val OUTCOME_FAILED = "failed"
        private const val OUTCOME_ACCEPTED = "accepted"
        private const val OUTCOME_IGNORED_INACTIVE = "ignored_inactive"
        private const val OUTCOME_IGNORED_DUPLICATE = "ignored_duplicate"
        private const val OUTCOME_INTERRUPTED = "interrupted"

        private const val REASON_INACTIVE_REQUEST = "inactive_request"
        private const val REASON_CLOSED_REQUEST = "closed_request"
        private const val REASON_AUTHORIZATION_CLOSED = "authorization_closed"
        private const val REASON_ACTIVITY_NOT_FOUND = "activity_not_found"
        private const val REASON_SECURITY_EXCEPTION = "security_exception"
        private const val REASON_UNEXPECTED_FAILURE = "unexpected_failure"
        private const val REASON_NAVIGATION_FAILURE = "navigation_failure"
        private const val REASON_UNSUPPORTED_OWNER = "unsupported_owner"
        private const val REASON_APP_UNAVAILABLE = "app_unavailable"
        private const val REASON_UNTRUSTED_SIGNER = "untrusted_signer"
        private const val REASON_INTENT_UNRESOLVED = "intent_unresolved"
        private const val REASON_INVALID_WEBSITE_DESTINATION = "invalid_website_destination"

        private const val ANDROID_RESULT_OK = "ok"
        private const val ANDROID_RESULT_CANCELED = "canceled"
        private const val ANDROID_RESULT_OTHER = "other"

        /**
         * URI used to launch compliance remediation in the trusted management app.
         * The launch and return contract remains subject to Intune CE/Company Portal confirmation.
         */
        private const val COMPLIANCE_REMEDIATION_URI = "intune-remediation://compliance"
    }
}
