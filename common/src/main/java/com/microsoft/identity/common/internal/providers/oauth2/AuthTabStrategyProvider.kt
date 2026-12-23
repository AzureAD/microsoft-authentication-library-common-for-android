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

import android.content.Context
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import com.microsoft.identity.common.internal.ui.browser.AuthTabManager
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.logging.Logger

/**
 * Decides whether the switch browser flow can use Auth Tab and creates its strategy.
 *
 * Common compiles against androidx.browser 1.9.0 (compileOnly) but ships 1.7.0, so consumers are
 * not forced to raise compileSdk. Auth Tab is therefore used only when the app has browser >= 1.9.0
 * on its runtime classpath; otherwise the caller falls back to Custom Tabs. Classes referencing the
 * Auth Tab API ([AuthTabManager], [AuthTabLaunchStrategy]) must only be touched after [isEnabled].
 */
object AuthTabStrategyProvider {

    private const val AUTH_TAB_INTENT_CLASS = "androidx.browser.auth.AuthTabIntent"

    private val TAG = AuthTabStrategyProvider::class.java.simpleName

    private val authTabApiPresent: Boolean by lazy {
        isClassPresent(AUTH_TAB_INTENT_CLASS, AuthTabStrategyProvider::class.java.classLoader)
    }

    /**
     * Returns true if Auth Tab is enabled and supported by the provided browser package.
     */
    fun isAuthTabSupported(context: Context, browserPackage: String): Boolean =
        isEnabled() && AuthTabManager.isSupported(context, browserPackage)

    /**
     * Creates an [AuthTabLaunchStrategy], or returns null if Auth Tab is not enabled or the app's
     * androidx.browser is binary-incompatible with the 1.9.0 API Common compiles against.
     */
    fun createStrategy(
        activity: FragmentActivity,
        onResult: (Bundle) -> Unit
    ): BrowserLaunchStrategy? {
        val methodTag = "$TAG:createStrategy"
        if (!isEnabled()) return null
        return try {
            AuthTabLaunchStrategy(activity, onResult)
        } catch (e: LinkageError) {
            // e.g. an unreleased androidx.browser snapshot changed an Auth Tab API signature.
            Logger.warn(methodTag, "Auth Tab API failed to link: ${e.javaClass.simpleName}")
            null
        }
    }

    /**
     * Returns true if the Auth Tab API is present at runtime and the kill switch is on.
     */
    internal fun isEnabled(): Boolean =
        isAuthTabApiPresent() && CommonFlightsManager.getFlightsProvider()
            .isFlightEnabled(CommonFlight.ENABLE_AUTH_TAB_FOR_SWITCH_BROWSER)

    internal fun isAuthTabApiPresent(): Boolean = authTabApiPresent

    /**
     * Returns true if [className] can be loaded from [classLoader] without initializing it.
     */
    internal fun isClassPresent(className: String, classLoader: ClassLoader?): Boolean {
        val methodTag = "$TAG:isClassPresent"
        return try {
            Class.forName(className, false, classLoader)
            true
        } catch (e: ClassNotFoundException) {
            Logger.info(methodTag, "$className not present at runtime.")
            false
        } catch (e: LinkageError) {
            Logger.warn(methodTag, "$className failed to link: ${e.javaClass.simpleName}")
            false
        }
    }
}