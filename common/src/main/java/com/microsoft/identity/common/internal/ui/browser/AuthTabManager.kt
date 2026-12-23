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
package com.microsoft.identity.common.internal.ui.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResultLauncher
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import androidx.fragment.app.FragmentActivity
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_APP_LINK_REDIRECT_URL_SCHEME
import com.microsoft.identity.common.java.AuthenticationConstants.AAD.REDIRECT_PREFIX
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.logging.Logger

/**
 * Wraps the AndroidX Browser 1.9.0 [AuthTabIntent] API to provide a cleaner interface for
 * launching Auth Tabs and receiving typed results in the switch-browser authentication flow.
 *
 * Common only compiles against browser 1.9.0 (compileOnly), so this class must only be loaded
 * after [com.microsoft.identity.common.internal.providers.oauth2.AuthTabStrategyProvider] has
 * confirmed the Auth Tab API is present at runtime.
 *
 * **Lifecycle contract**: [registerLauncher] MUST be called inside [FragmentActivity.onCreate]
 * (before the activity reaches the STARTED state), exactly once per instance. Call [unregister]
 * in [FragmentActivity.onDestroy] to release references.
 */
class AuthTabManager {

    /**
     * Typed result of an Auth Tab operation.
     */
    sealed class AuthTabResult {
        /** Authentication completed successfully and the redirect URI was received. */
        data class Success(val resultUri: Uri) : AuthTabResult()

        /** User dismissed or cancelled the Auth Tab. */
        object Canceled : AuthTabResult()

        /** The Auth Tab redirect verification failed. */
        object VerificationFailed : AuthTabResult()

        /** The Auth Tab redirect verification timed out. */
        object VerificationTimedOut : AuthTabResult()
    }

    private var launcher: ActivityResultLauncher<Intent>? = null

    companion object {
        private val TAG: String = AuthTabManager::class.java.simpleName

        /**
         * Returns `true` if the browser identified by [browserPackage] supports Auth Tab on the
         * given [context]. Returns `false` on any exception to avoid crashing the caller.
         *
         * Internally delegates to [CustomTabsClient.isAuthTabSupported], which may perform a
         * package-manager query. Prefer calling this method off the main thread to avoid ANRs.
         *
         * @param context        Android context used to query the browser.
         * @param browserPackage Package name of the browser to check.
         */
        fun isSupported(context: Context, browserPackage: String): Boolean {
            val methodTag = "$TAG:isSupported"
            return try {
                CustomTabsClient.isAuthTabSupported(context, browserPackage)
            } catch (e: Exception) {
                Logger.warn(
                    methodTag,
                    "Exception checking Auth Tab support for $browserPackage: ${e.message}"
                )
                false
            } catch (e: LinkageError) {
                // Incompatible (e.g. pre-release) androidx.browser on the app's classpath.
                Logger.warn(
                    methodTag,
                    "Incompatible androidx.browser Auth Tab API: ${e.message}"
                )
                false
            }
        }
    }

    /**
     * Registers the [AuthTabIntent] activity-result launcher with [activity].
     *
     * Must be called in [FragmentActivity.onCreate] before the activity is STARTED.
     * The supplied [callback] is invoked on the main thread when the Auth Tab returns a result.
     *
     * Calling this method more than once on the same instance will unregister the previously
     * registered launcher before registering the new one.
     *
     * @param activity The hosting [FragmentActivity].
     * @param callback Receives the typed [AuthTabResult] when Auth Tab completes.
     */
    fun registerLauncher(activity: FragmentActivity, callback: (AuthTabResult) -> Unit) {
        val methodTag = "$TAG:registerLauncher"
        // Unregister any existing launcher to avoid multiple registrations
        unregister()

        launcher = AuthTabIntent.registerActivityResultLauncher(activity) { authResult ->
            val result = when (authResult.resultCode) {
                AuthTabIntent.RESULT_OK ->
                    if (authResult.resultUri != null) AuthTabResult.Success(authResult.resultUri!!)
                    else AuthTabResult.VerificationFailed
                AuthTabIntent.RESULT_CANCELED -> AuthTabResult.Canceled
                AuthTabIntent.RESULT_VERIFICATION_FAILED -> AuthTabResult.VerificationFailed
                AuthTabIntent.RESULT_VERIFICATION_TIMED_OUT -> AuthTabResult.VerificationTimedOut
                else -> AuthTabResult.Canceled
            }
            Logger.info(
                methodTag,
                "Auth Tab returned: resultCode=${authResult.resultCode}, " +
                    "hasResultUri=${authResult.resultUri != null}, " +
                    "mappedResult=${result.javaClass.simpleName}"
            )
            callback(result)
        }
    }

    /**
     * Builds an [AuthTabIntent] and launches it with the registered launcher.
     *
     * @param uri            The URI to open in the Auth Tab.
     * @param redirectUri    The URI used for the redirect back to the app, which may be in custom scheme or HTTPS format.
     * @param browserPackage Package name of the browser to pin the Auth Tab to. This MUST be the same
     *                       browser that Auth Tab support was evaluated against; pinning it prevents the
     *                       OS from opening the Auth Tab in a different default browser, which would leave
     *                       the redirect undelivered and surface a spurious [AuthTabResult.Canceled].
     * @throws IllegalStateException if [registerLauncher] has not been called.
     */
    fun launch(uri: Uri, redirectUri: Uri, browserPackage: String) {
        val methodTag = "$TAG:launch"
        val activeLauncher = checkNotNull(launcher) {
            "AuthTabManager.launch() called before registerLauncher()"
        }
        require(browserPackage.isNotBlank()) {
            "browserPackage must be provided to pin the Auth Tab to the evaluated browser."
        }
        val redirectScheme = checkNotNull(redirectUri.scheme) {
            "Redirect URI must have a scheme: $redirectUri"
        }
        val authTabIntent = AuthTabIntent.Builder().build()

        // Pin the Auth Tab to the browser that support was evaluated against. Mirrors
        // CustomTabsLaunchStrategy, which sets the package on its Custom Tabs intent. Without this the
        // OS may route the Auth Tab to a different default browser (e.g. Edge instead of the evaluated
        // Chrome), so the app-link/redirect is never delivered back and the tab returns RESULT_CANCELED.
        authTabIntent.intent.setPackage(browserPackage)
        Logger.info(methodTag, "Launching Auth Tab pinned to browser: $browserPackage, redirect scheme: $redirectScheme")

        when {
            // For flows that result in a redirect with a custom scheme (e.g. msauth://Microsoft.AAD.BrokerPlugin)
            redirectScheme.equals(REDIRECT_PREFIX, ignoreCase = true) -> {
                Logger.info(methodTag, "Launching Auth Tab with custom-scheme redirect")
                authTabIntent.launch(activeLauncher, uri, redirectScheme)
            }
            // For flows that result in a redirect with an HTTPS scheme (e.g. https://login.microsoftonline.com/androidbroker/com.microsoft.identity.testuserapp)
            redirectScheme.equals(BROKER_APP_LINK_REDIRECT_URL_SCHEME, ignoreCase = true) -> {
                val redirectHost = redirectUri.host
                val redirectPath = redirectUri.path
                if (redirectHost.isNullOrBlank() || redirectPath.isNullOrBlank()) {
                    Logger.error(methodTag, "Invalid HTTPS redirect URI: missing host or path.", null)
                    throw ClientException(
                        ClientException.MALFORMED_URL,
                        "HTTPS Auth Tab redirect URI must contain both a host and a path."
                    )
                }
                Logger.info(methodTag, "Launching Auth Tab with app-link redirect (host/path present)")
                authTabIntent.launch(activeLauncher, uri, redirectHost, redirectPath)
            }
            else -> {
                Logger.error(methodTag, "Unsupported redirect scheme for Auth Tab: $redirectScheme", null)
                throw ClientException(
                    ClientException.UNSUPPORTED_URL,
                    "Only custom schemes (e.g. msauth) and HTTPS schemes with host/path (e.g. https://login.microsoftonline.com/androidbroker/{broker_id}) are supported for Auth Tab redirects."
                )
            }
        }
    }

    /**
     * Unregisters the launcher and releases all held references.
     * Safe to call multiple times.
     */
    fun unregister() {
        launcher?.unregister()
        launcher = null
    }
}
