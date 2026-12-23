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
package com.microsoft.identity.common.internal.providers.oauth2

import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import com.microsoft.identity.common.internal.ui.browser.AuthTabManager
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserProtocolCoordinator
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserUriHelper
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.opentelemetry.SpanExtension
import com.microsoft.identity.common.logging.Logger
import io.opentelemetry.api.trace.StatusCode

/**
 * [BrowserLaunchStrategy] that uses the AndroidX Browser 1.9.0
 * [androidx.browser.auth.AuthTabIntent] API to launch authentication in a stripped-down,
 * secure browser tab.
 *
 * Only create this via [AuthTabStrategyProvider], which verifies the Auth Tab API is present at
 * runtime (Common compiles against browser 1.9.0 but does not ship it).
 *
 * Auth Tab delivers an explicit result callback for every outcome (success, cancellation, or
 * verification failure), so the on-resume heuristic used by Custom Tabs is not needed here:
 * [handlesCancellationOnResume] returns `false`.
 *
 *
 * @param activity   The hosting [FragmentActivity]; used to register the Auth Tab launcher
 *                   and to retrieve [SwitchBrowserActivity.PROCESS_URI] from intent extras.
 * @param onResult   Callback invoked when the Auth Tab flow completes. Receives a [Bundle]
 *                   containing either the resume parameters (on success) or an error bundle
 *                   with error code and message (on cancellation or failure).
 */
class AuthTabLaunchStrategy(
    private val activity: FragmentActivity,
    private val onResult: (Bundle) -> Unit
) : BrowserLaunchStrategy {

    companion object {
        private val TAG: String = AuthTabLaunchStrategy::class.java.simpleName
    }

    private val authTabManager = AuthTabManager()

    init {
        authTabManager.registerLauncher(activity) { result ->
            onAuthTabResult(result)
        }
    }

    /**
     * Reads [SwitchBrowserActivity.PROCESS_URI] from the activity's intent extras, sets
     * telemetry attributes indicating Auth Tab is in use, then launches the Auth Tab.
     */
    override fun launch() {
        val methodTag = "$TAG:launch"
        val extras = activity.intent?.extras
        val processUri = extras?.getString(SwitchBrowserActivity.PROCESS_URI)
        if (processUri.isNullOrBlank()) {
            throw ClientException(ClientException.MISSING_PARAMETER,
                 ErrorStrings.AUTH_TAB_PROCESS_URI_MISSING
            )
        }
        val brokerRedirectUri = extras.getString(SwitchBrowserActivity.REDIRECT_URI)
        if (brokerRedirectUri.isNullOrBlank()) {
            throw ClientException(ClientException.MISSING_PARAMETER,
                 ErrorStrings.AUTH_TAB_REDIRECT_URI_MISSING
            )
        }
        // The browser package that Auth Tab support was evaluated against in
        // SwitchBrowserActivity.getLaunchStrategy(). We forward it so the Auth Tab is pinned to the
        // same browser; otherwise the OS may open the Auth Tab in a different default browser than
        // the one support was checked against, causing the redirect to never be delivered back and
        // the flow to surface a spurious RESULT_CANCELED.
        val browserPackageName = extras.getString(SwitchBrowserActivity.BROWSER_PACKAGE_NAME)
        if (browserPackageName.isNullOrBlank()) {
            throw ClientException(ClientException.MISSING_PARAMETER,
                 ErrorStrings.AUTH_TAB_BROWSER_PACKAGE_MISSING
            )
        }
        SpanExtension.current().setAttribute(
            AttributeName.redirect_uri.name,
            brokerRedirectUri
        )

        Logger.info(methodTag, "Launching Auth Tab pinned to browser: $browserPackageName")
        // Why we include the resume path in the redirect URI:
        //
        // In a switch-browser flow, there are two possible redirect URI patterns:
        //
        // 1) Deep link: msauth://Microsoft.AAD.BrokerPlugin
        //    - Routing is based only on the scheme, so appending the resume path is not required.
        //    - However, including it is harmless and helps keep behavior consistent across flows.
        //
        //    Reference:
        //    https://developer.android.com/reference/kotlin/androidx/browser/auth/AuthTabIntent#launch(androidx.activity.result.ActivityResultLauncher%3Candroid.content.Intent%3E,android.net.Uri,java.lang.String)
        //
        // 2) App link: https://login.microsoftonline.com/androidbroker/{broker_id}
        //    - Routing depends on both host and path.
        //    - If the resume path is omitted, multiple components (e.g., BrokerBrowserRedirectActivity
        //      and this AuthTabLaunchStrategy) may receive the redirect, requiring additional
        //      heuristics (onResume) to determine the correct handler.
        //    - Including the full resume path ensures the redirect is delivered only to the
        //      registered activity (AuthTabManager), avoiding ambiguity.
        //
        //    Reference:
        //    https://developer.android.com/reference/kotlin/androidx/browser/auth/AuthTabIntent#launch(androidx.activity.result.ActivityResultLauncher%3Candroid.content.Intent%3E,android.net.Uri,java.lang.String,java.lang.String)
        authTabManager.launch(
            uri = processUri.toUri(),
            redirectUri = SwitchBrowserUriHelper.buildResumeBrowserUri(brokerRedirectUri),
            browserPackage = browserPackageName
        )
    }

    /**
     * Auth Tab delivers an explicit cancellation callback, so the on-resume heuristic is
     * not required.
     *
     * @return `false` always.
     */
    override fun handlesCancellationOnResume(): Boolean = false

    /**
     * Unregisters the [AuthTabManager] launcher and releases held references.
     */
    override fun cleanup() {
        authTabManager.unregister()
    }

    // region private helpers

    /**
     * Exposed for unit tests to simulate an Auth Tab result without requiring an actual Auth Tab
     * launch. Do not call from production code.
     */
    @Suppress("VisibleForTests")
    internal fun simulateAuthTabResultForTest(result: AuthTabManager.AuthTabResult) {
        onAuthTabResult(result)
    }

    private fun onAuthTabResult(result: AuthTabManager.AuthTabResult) {
        when (result) {
            is AuthTabManager.AuthTabResult.Success -> handleSuccess(result.resultUri)
            is AuthTabManager.AuthTabResult.Canceled -> handleNonSuccess(
                ErrorStrings.AUTH_TAB_CANCELED,
                ErrorStrings.AUTH_TAB_CANCELED_MESSAGE
            )
            is AuthTabManager.AuthTabResult.VerificationFailed -> handleNonSuccess(
                ErrorStrings.AUTH_TAB_VERIFICATION_FAILED,
                ErrorStrings.AUTH_TAB_VERIFICATION_FAILED_MESSAGE
            )
            is AuthTabManager.AuthTabResult.VerificationTimedOut -> handleNonSuccess(
                ErrorStrings.AUTH_TAB_VERIFICATION_TIMED_OUT,
                ErrorStrings.AUTH_TAB_VERIFICATION_TIMED_OUT_MESSAGE
            )
        }
    }

    private fun handleSuccess(resultUri: Uri) {
        val methodTag = "$TAG:handleSuccess"
        Logger.info(methodTag, "Auth Tab succeeded")
        SpanExtension.current().setAttribute(AttributeName.auth_tab_result_code.name, "SUCCESS")
        SpanExtension.current().setStatus(StatusCode.OK)
        onResult(SwitchBrowserUriHelper.extractSwitchBrowserResumeParamsAsBundle(resultUri))
    }

    private fun handleNonSuccess(resultCode: String, errorMessage: String) {
        val methodTag = "$TAG:handleNonSuccess"
        Logger.info(methodTag, "Auth Tab ended with result code: $resultCode")
        SpanExtension.current().setAttribute(AttributeName.auth_tab_result_code.name, resultCode)
        SpanExtension.current().setStatus(StatusCode.ERROR)
        onResult(
            SwitchBrowserProtocolCoordinator.createErrorBundle(
                errorCode = resultCode,
                errorMessage = errorMessage
            )
        )
    }

    // endregion
}
