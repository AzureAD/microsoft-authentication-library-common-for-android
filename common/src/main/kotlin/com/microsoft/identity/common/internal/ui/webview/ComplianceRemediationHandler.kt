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
import android.webkit.WebView
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.MainThread
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.SHARED_INTUNE_RELEASE_SIGNATURE_SHA512
import com.microsoft.identity.common.internal.broker.BrokerValidator
import com.microsoft.identity.common.internal.broker.PackageHelper
import com.microsoft.identity.common.logging.Logger
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Owns a request's flight-enabled remediation handoff, not its authorization lifecycle.
 * The Fragment supplies a WebView only while its originating authorization remains active.
 */
internal class ComplianceRemediationHandler(
    private val activity: Activity,
    private val launcher: ActivityResultLauncher<Intent>,
    private val activeWebView: Supplier<WebView?>,
    private val recheckAuthorization: Consumer<WebView>,
    private val reportRecheckError: Consumer<Throwable>,
) {
    private var isAwaitingRemediationResult = false
    private var isClosed = false

    /** Consumes an existing handoff or launches one; false retains legacy website handling. */
    @MainThread
    fun tryLaunch(): Boolean {
        if (isClosed) {
            Logger.info(TAG, "Ignoring remediation launch after cleanup.")
            return false
        }
        Logger.info(TAG, "Supported compliance link admitted.")
        val webView = activeWebView.get()
        if (webView == null) {
            Logger.info(TAG, "Authorization is inactive; using existing website handling.")
            return false
        }
        if (isAwaitingRemediationResult) {
            Logger.info(TAG, "Suppressing duplicate compliance link while awaiting remediation result.")
            return true
        }
        return try {
            val intent = createIntent()
            if (intent == null) {
                Logger.info(TAG, "No eligible remediation target; using existing website handling.")
                return false
            }
            webView.stopLoading()
            isAwaitingRemediationResult = true
            Logger.info(TAG, "Remediation Intent validated; launching management app.")
            launcher.launch(intent)
            Logger.info(TAG, "Remediation launch call returned; awaiting Activity Result.")
            true
        } catch (exception: RuntimeException) {
            isAwaitingRemediationResult = false
            if (exception !is ActivityNotFoundException && exception !is SecurityException) {
                Logger.error(TAG, "Unexpected failure launching compliance remediation.", exception)
                throw exception
            }
            Logger.error(
                TAG,
                "Cannot launch compliance remediation; using existing website handling.",
                exception,
            )
            false
        }
    }

    /** Consumes a launcher result once and rechecks active authorization on the main thread. */
    @MainThread
    fun onRemediationActivityResult() {
        if (!isAwaitingRemediationResult) {
            Logger.info(TAG, "Ignoring remediation return without an outstanding handoff.")
            return
        }
        isAwaitingRemediationResult = false
        val webView = activeWebView.get()
        if (webView == null) {
            Logger.info(TAG, "Ignoring remediation return for an inactive authorization.")
            return
        }
        try {
            Logger.info(TAG, "Remediation return accepted; rechecking authorization.")
            recheckAuthorization.accept(webView)
        } catch (exception: RuntimeException) {
            Logger.error(TAG, "Failed to recheck authorization after compliance remediation.", exception)
            reportRecheckError.accept(exception)
        }
    }

    /** Permanently invalidates this handler without completing or cancelling authorization. */
    @MainThread
    fun close() {
        Logger.info(TAG, "Closing remediation handler; awaitingResult=$isAwaitingRemediationResult.")
        isClosed = true
        isAwaitingRemediationResult = false
    }

    private fun createIntent(): Intent? {
        val packageName = DeviceCaRequestRouter.resolveDeviceManagementAppPackage(activity)
            ?: return null
        if (!PackageHelper(activity.packageManager).isPackageInstalledAndEnabled(packageName)) {
            Logger.warn(TAG, "The management app is unavailable or disabled.")
            return null
        }
        if (!BrokerValidator(activity).isSignedByKnownKeys(
                packageName,
                setOf(SHARED_INTUNE_RELEASE_SIGNATURE_SHA512),
            )
        ) {
            Logger.warn(TAG, "The management app does not have an approved release signing identity.")
            return null
        }
        val intent = DeviceCaRequestRouter.createReWpjManagementAppIntent(packageName)
        // Intent resolution is provisional eligibility, not proof of result-contract support.
        val target = intent.resolveActivity(activity.packageManager)
        if (target == null || target.packageName != packageName) {
            Logger.warn(TAG, "The management app cannot handle the remediation Intent.")
            return null
        }
        return intent
    }

    private companion object {
        private val TAG = ComplianceRemediationHandler::class.java.simpleName
    }
}
