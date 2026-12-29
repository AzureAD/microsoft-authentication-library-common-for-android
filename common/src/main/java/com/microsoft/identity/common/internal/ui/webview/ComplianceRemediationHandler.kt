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
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.logging.Logger
import io.opentelemetry.api.common.Attributes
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
 * @param correlationId The owning authorization request's correlation ID, not the ambient thread's.
 */
internal class ComplianceRemediationHandler @JvmOverloads constructor(
    private val activity: Activity,
    private val launcher: ActivityResultLauncher<Intent>,
    private val activeWebView: Supplier<WebView?>,
    private val recheckAuthorization: Consumer<WebView>,
    private val reportRecheckError: Consumer<Throwable>,
    private val telemetry: ComplianceRemediationTelemetry,
    private val correlationId: String? = null,
) {
    /** Main-thread admission flag; set before launch to allow a synchronous return callback. */
    var isAwaitingRemediationResult = false
        private set
    /** Cross-thread invalidation signal retaining the first termination reason. */
    @Volatile
    private var terminationReason: String? = null
    /** Serializes dispatch with invalidation, without holding the gate during target resolution. */
    private val dispatchLock = Any()
    /** Monotonic milliseconds after launch returns; null until dispatch timing is observable. */
    private var dispatchedAt: Long? = null
    private var handoffGeneration = 0
    /** Whether this handler has lost permission to launch remediation or recheck authorization. */
    private val isInvalidated: Boolean get() = terminationReason != null

    /**
     * Returns true when native handling consumes navigation, including an already-pending handoff.
     * On false, callers must use [runWebsiteFallback] to revalidate ownership before continuing.
     * Unexpected preparation/launch failures propagate.
     */
    @MainThread
    fun tryLaunch(): Boolean {
        if (!isInvalidated) telemetry.start(true)
        return telemetry.observe { tryLaunchInternal() }
    }

    private fun tryLaunchInternal(): Boolean {
        val methodTag = "$TAG:tryLaunchInternal"
        if (isInvalidated) {
            Logger.info(methodTag, "Skipping remediation handoff: authorization ownership was invalidated.")
            return false
        }
        val webView = activeWebView.get()
        if (webView == null) {
            Logger.info(methodTag, "Skipping remediation handoff: no active authorization WebView.")
            telemetry.endAttempt()
            return false
        }
        if (isInvalidated) {
            Logger.info(methodTag, "Skipping remediation handoff: authorization was invalidated during admission.")
            return false
        }
        if (isAwaitingRemediationResult) {
            Logger.info(methodTag, "Consuming repeated compliance navigation: a management-app handoff is already pending.")
            return true
        }
        return launchRemediation(webView)
    }

    /** Runs existing website handling only while this request still owns authorization dispatch. */
    @MainThread
    fun runWebsiteFallback(fallback: Runnable) {
        telemetry.runLegacyNavigation {
            withActiveAuthorization {
                recordRoute(ROUTE_WEBSITE)
                fallback.run()
            }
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
        val methodTag = "$TAG:withActiveAuthorization"
        synchronized(dispatchLock) {
            val webView = if (isInvalidated) null else activeWebView.get()
            if (webView == null || isInvalidated) {
                Logger.info(methodTag, "Consuming compliance navigation: authorization is closed or its UI is unavailable.")
                return
            }
            action()
        }
    }

    /** Resolves and dispatches the management-app handoff; expected platform failures use fallback. */
    private fun launchRemediation(webView: WebView): Boolean {
        val methodTag = "$TAG:launchRemediation"
        return try {
            val intent = resolveEligibleRemediationIntent()
            if (isInvalidated) {
                Logger.info(methodTag, "Skipping remediation dispatch: authorization was invalidated during target resolution.")
                return false
            }
            if (intent == null) {
                Logger.info(methodTag, "No eligible management-app target; website handling requires active authorization.")
                return false
            }
            withActiveAuthorization {
                webView.stopLoading()
                if (isInvalidated) return true
                isAwaitingRemediationResult = true
                dispatchedAt = null
                val generation = ++handoffGeneration
                Logger.info(methodTag, "Dispatching management-app compliance remediation.")
                launcher.launch(intent)
                // A synchronous callback can consume the return before launch() finishes.
                if (isAwaitingRemediationResult && handoffGeneration == generation) {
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
                telemetry.endAttempt()
                Logger.error(methodTag, "Unexpected failure launching compliance remediation: ${exception.javaClass.simpleName}", null)
                throw exception
            }
            recordDecision(ROUTE_WEBSITE, reason)
            Logger.error(methodTag, "Cannot launch compliance remediation; website handling requires active authorization: $reason", null)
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
        telemetry.observe { handleRemediationActivityResult(resultCode) }
    }

    private fun handleRemediationActivityResult(resultCode: Int) {
        val methodTag = "$TAG:handleRemediationActivityResult"
        if (isInvalidated) {
            Logger.info(methodTag, "Ignoring remediation return: authorization ownership was invalidated.")
            return
        }
        if (!isAwaitingRemediationResult) {
            Logger.info(methodTag, "Ignoring remediation return: no management-app handoff is pending.")
            return
        }
        isAwaitingRemediationResult = false
        // Release admission before recheck, which may synchronously enter the next attempt.
        telemetry.endAttempt()
        val returnedAt = SystemClock.elapsedRealtime()
        val webView = activeWebView.get()
        if (webView == null || isInvalidated) {
            val reason = if (isInvalidated) REASON_CLOSED_REQUEST else REASON_INACTIVE_REQUEST
            Logger.info(methodTag, "Ignoring remediation return: $reason.")
            recordReturn(resultCode, OUTCOME_IGNORED_INACTIVE, reason)
            return
        }
        Logger.info(methodTag, "Accepted remediation return (resultCode=$resultCode); rechecking original authorization.")
        recordReturn(resultCode, OUTCOME_ACCEPTED, handoffDurationMs = dispatchedAt?.let { returnedAt - it })
        withActiveAuthorization {
            recheckOriginalAuthorization(webView)
        }
    }

    /** Replays directly on main; dispatch does not imply navigation or token completion. */
    private fun recheckOriginalAuthorization(webView: WebView) {
        val methodTag = "$TAG:recheckOriginalAuthorization"
        try {
            recheckAuthorization.accept(webView)
            recordEvent(RECHECK_EVENT, OUTCOME_DISPATCHED)
        } catch (exception: RuntimeException) {
            recordEvent(RECHECK_EVENT, OUTCOME_FAILED, REASON_NAVIGATION_FAILURE)
            Logger.error(methodTag, "Failed to recheck authorization after compliance remediation: ${exception.javaClass.simpleName}", null)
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
        telemetry.observe {
            if (isAwaitingRemediationResult) {
                recordEvent(INTERRUPTED_EVENT, OUTCOME_INTERRUPTED, terminationReason)
                isAwaitingRemediationResult = false
            }
            telemetry.finish()
        }
    }

    /** Returns a package-targeted Intent only after owner, availability, signer and resolution checks. */
    private fun resolveEligibleRemediationIntent(): Intent? {
        val methodTag = "$TAG:resolveEligibleRemediationIntent"
        val packageName = DeviceManagementAppResolver.resolveOwner(activity).appPackageName
        if (packageName == null) {
            recordDecision(ROUTE_WEBSITE, REASON_UNSUPPORTED_OWNER)
            return null
        }
        if (!PackageHelper(activity.packageManager).isPackageInstalledAndEnabled(packageName)) {
            Logger.warn(methodTag, "The management app is unavailable or disabled.")
            recordDecision(ROUTE_WEBSITE, REASON_APP_UNAVAILABLE)
            return null
        }
        if (!BrokerValidator(activity).isSignedByKnownKeys(
                packageName, setOf(SHARED_INTUNE_RELEASE_SIGNATURE_SHA512),
            )
        ) {
            Logger.warn(methodTag, "The management app does not have an approved release signing identity.")
            recordDecision(ROUTE_WEBSITE, REASON_UNTRUSTED_SIGNER)
            return null
        }
        // URI resolution alone does not prove companion support for the launch/return contract.
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(COMPLIANCE_REMEDIATION_URI))
            .setPackage(packageName)
        if (!correlationId.isNullOrBlank()) {
            intent.putExtra(EXTRA_CORRELATION_ID, correlationId)
        }
        val target = intent.resolveActivity(activity.packageManager)
        if (target == null || target.packageName != packageName) {
            Logger.warn(methodTag, "The management app cannot handle the remediation Intent.")
            recordDecision(ROUTE_WEBSITE, REASON_INTENT_UNRESOLVED)
            return null
        }
        return intent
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

    /** Actual route for the current admitted attempt. */
    private fun recordRoute(route: String) {
        telemetry.recordRoute(route)
    }

    /** Adds diagnostics only to an existing span; never creates or reopens observation. */
    private fun recordEvent(name: String, outcome: String, reason: String? = null, extra: Attributes = Attributes.empty()) {
        telemetry.recordEvent(name, outcome, reason, extra)
    }

    private companion object {
        private val TAG = ComplianceRemediationHandler::class.java.simpleName
        private const val EXTRA_CORRELATION_ID = "correlation_id"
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
