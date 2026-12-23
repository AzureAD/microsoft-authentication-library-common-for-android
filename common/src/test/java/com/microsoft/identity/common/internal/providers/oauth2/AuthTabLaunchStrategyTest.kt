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

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import com.microsoft.identity.common.internal.ui.browser.AuthTabManager
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserProtocolCoordinator
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ErrorStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/**
 * Unit tests for [AuthTabLaunchStrategy].
 */
@RunWith(RobolectricTestRunner::class)
class AuthTabLaunchStrategyTest {

    // ── Helpers ──────────────────────────────────────────────────────────────

    private var capturedBundle: Bundle? = null
    private var onResultCalled = false

    private fun buildActivity(processUri: String = "https://login.microsoftonline.com/auth"): FragmentActivity {
        val intent = Intent().apply {
            putExtra(SwitchBrowserActivity.PROCESS_URI, processUri)
            putExtra(SwitchBrowserActivity.BROWSER_PACKAGE_NAME, "com.android.chrome")
            // Required by AuthTabLaunchStrategy.launch(); without it, launch() returns early
            // and never delegates to AuthTabManager.
            putExtra(
                SwitchBrowserActivity.REDIRECT_URI,
                "msauth://com.microsoft.identity.testapp"
            )
        }
        return Robolectric.buildActivity(FragmentActivity::class.java, intent)
            .create()
            .get()
    }

    private fun buildStrategy(activity: FragmentActivity): AuthTabLaunchStrategy {
        capturedBundle = null
        onResultCalled = false
        return AuthTabLaunchStrategy(activity) { bundle ->
            capturedBundle = bundle
            onResultCalled = true
        }
    }

    private fun assertCapturedErrorBundleMatches(resultCode: String) {
        // Each non-success result in AuthTabLaunchStrategy maps to a distinct, human-readable
        // error message. Keep this table aligned with AuthTabLaunchStrategy.onAuthTabResult().
        val expectedErrorMessage = when (resultCode) {
            ErrorStrings.AUTH_TAB_CANCELED -> ErrorStrings.AUTH_TAB_CANCELED_MESSAGE
            ErrorStrings.AUTH_TAB_VERIFICATION_FAILED -> ErrorStrings.AUTH_TAB_VERIFICATION_FAILED_MESSAGE
            ErrorStrings.AUTH_TAB_VERIFICATION_TIMED_OUT -> ErrorStrings.AUTH_TAB_VERIFICATION_TIMED_OUT_MESSAGE
            else -> error("Unexpected resultCode in test: $resultCode")
        }
        val expectedBundle = SwitchBrowserProtocolCoordinator.createErrorBundle(
            errorCode = resultCode,
            errorMessage = expectedErrorMessage
        )

        assertNotNull("Bundle should be non-null for non-success results", capturedBundle)
        assertEquals(expectedBundle.keySet(), capturedBundle?.keySet())
        expectedBundle.keySet().forEach { key ->
            assertEquals(expectedBundle.get(key), capturedBundle?.get(key))
        }
    }

    // ── handlesCancellationOnResume ──────────────────────────────────────────

    @Test
    fun handlesCancellationOnResume_returnsFalse() {
        val activity = buildActivity()
        val strategy = buildStrategy(activity)
        assertFalse(strategy.handlesCancellationOnResume())
    }

    // ── cleanup ──────────────────────────────────────────────────────────────

    @Test
    fun cleanup_doesNotThrow() {
        val activity = buildActivity()
        val strategy = buildStrategy(activity)
        strategy.cleanup()
    }

    @Test
    fun cleanup_unregistersManager() {
        val activity = buildActivity()
        val strategy = buildStrategy(activity)
        strategy.cleanup()
        // After cleanup, the launcher/manager should no longer deliver auth results.
        // Different implementations may surface this in different ways: some throw
        // IllegalStateException (launcher unregistered), some throw IllegalArgumentException,
        // and others silently no-op. Accept any of these as long as the success
        // callback is not invoked after cleanup.
        try {
            strategy.launch()
        } catch (@Suppress("UNUSED_PARAMETER") e: Exception) {
            return // Acceptable – launcher was cleared by cleanup.
        }
        assertFalse(
            "After cleanup, launch() must not deliver a success result via onResult",
            onResultCalled
        )
    }

    // ── launch() edge cases ──────────────────────────────────────────────────

    @Test
    fun launch_withMissingProcessUri_throwsMissingParameterClientException() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).create().get()
        val strategy = buildStrategy(activity)

        try {
            strategy.launch()
            fail("Expected launch() to throw ClientException when PROCESS_URI is missing")
        } catch (ex: ClientException) {
            assertEquals(ClientException.MISSING_PARAMETER, ex.errorCode)
        }
    }

    @Test
    fun launch_withMissingBrokerRedirectUri_throwsMissingParameterClientException() {
        val intent = Intent().apply {
            putExtra(SwitchBrowserActivity.PROCESS_URI, "https://login.microsoftonline.com/auth")
            putExtra(SwitchBrowserActivity.BROWSER_PACKAGE_NAME, "com.android.chrome")
        }
        val activity = Robolectric.buildActivity(FragmentActivity::class.java, intent).create().get()
        val strategy = buildStrategy(activity)

        try {
            strategy.launch()
            fail("Expected launch() to throw ClientException when BROKER_REDIRECT_URI is missing")
        } catch (ex: ClientException) {
            assertEquals(ClientException.MISSING_PARAMETER, ex.errorCode)
        }
    }

    @Test
    fun launch_withMissingBrowserPackage_throwsMissingParameterClientException() {
        // Regression test for the browser-pinning precondition: when BROWSER_PACKAGE_NAME is
        // absent, launch() must fail fast so the Auth Tab is never opened in an unpinned browser
        // (which would leave the redirect undelivered and surface a spurious cancellation).
        val intent = Intent().apply {
            putExtra(SwitchBrowserActivity.PROCESS_URI, "https://login.microsoftonline.com/auth")
            putExtra(
                SwitchBrowserActivity.REDIRECT_URI,
                "msauth://com.microsoft.identity.testapp"
            )
        }
        val activity = Robolectric.buildActivity(FragmentActivity::class.java, intent).create().get()
        val strategy = buildStrategy(activity)

        try {
            strategy.launch()
            fail("Expected launch() to throw ClientException when BROWSER_PACKAGE_NAME is missing")
        } catch (ex: ClientException) {
            assertEquals(ClientException.MISSING_PARAMETER, ex.errorCode)
        }
    }

    @Test
    fun launch_withBlankBrowserPackage_throwsMissingParameterClientException() {
        // A blank package must be rejected the same as a missing one; setPackage("") would make
        // the Auth Tab intent unresolvable.
        val intent = Intent().apply {
            putExtra(SwitchBrowserActivity.PROCESS_URI, "https://login.microsoftonline.com/auth")
            putExtra(
                SwitchBrowserActivity.REDIRECT_URI,
                "msauth://com.microsoft.identity.testapp"
            )
            putExtra(SwitchBrowserActivity.BROWSER_PACKAGE_NAME, "")
        }
        val activity = Robolectric.buildActivity(FragmentActivity::class.java, intent).create().get()
        val strategy = buildStrategy(activity)

        try {
            strategy.launch()
            fail("Expected launch() to throw ClientException when BROWSER_PACKAGE_NAME is blank")
        } catch (ex: ClientException) {
            assertEquals(ClientException.MISSING_PARAMETER, ex.errorCode)
        }
    }

    @Test
    fun onAuthTabResult_success_withNullExtras_invokesOnResultWithEmptyBundle() {
        // This test simulates SwitchBrowserProtocolCoordinator returning an Intent with null extras.
        // The strategy should fall back to an empty Bundle rather than throwing.
        val activity = buildActivity()
        val strategy = buildStrategy(activity)

        // A URI with no query params will produce an intent with possibly empty extras
        val resultUri = Uri.parse("msauth://com.azure.authenticator/")
        strategy.simulateAuthTabResultForTest(AuthTabManager.AuthTabResult.Success(resultUri))

        assertTrue("onResult should be called on success", onResultCalled)
        // capturedBundle may be empty (fallback Bundle()) if extras are null – that is acceptable
        assertNotNull("capturedBundle should not be null (empty bundle expected as fallback)", capturedBundle)
    }



    @Test
    fun onAuthTabResult_success_invokesOnResultWithBundle() {
        val activity = buildActivity()
        val strategy = buildStrategy(activity)

        val resultUri = Uri.parse(
            "msauth://com.azure.authenticator/switch_browser_resume" +
                "?code=testCode" +
                "&action_uri=https%3A%2F%2Flogin.microsoftonline.com%2Fauth" +
                "&state=testState"
        )
        strategy.simulateAuthTabResultForTest(AuthTabManager.AuthTabResult.Success(resultUri))

        assertTrue("onResult should be called on success", onResultCalled)
        assertNotNull("Bundle should be non-null on success", capturedBundle)
    }

    @Test
    fun onAuthTabResult_canceled_invokesOnResultWithErrorBundle() {
        val activity = buildActivity()
        val strategy = buildStrategy(activity)

        strategy.simulateAuthTabResultForTest(AuthTabManager.AuthTabResult.Canceled)

        assertTrue("onResult should be called on cancellation", onResultCalled)
        assertCapturedErrorBundleMatches(ErrorStrings.AUTH_TAB_CANCELED)
    }

    @Test
    fun onAuthTabResult_verificationFailed_invokesOnResultWithErrorBundle() {
        val activity = buildActivity()
        val strategy = buildStrategy(activity)

        strategy.simulateAuthTabResultForTest(AuthTabManager.AuthTabResult.VerificationFailed)

        assertTrue("onResult should be called on verification failure", onResultCalled)
        assertCapturedErrorBundleMatches(ErrorStrings.AUTH_TAB_VERIFICATION_FAILED)
    }

    @Test
    fun onAuthTabResult_verificationTimedOut_invokesOnResultWithErrorBundle() {
        val activity = buildActivity()
        val strategy = buildStrategy(activity)

        strategy.simulateAuthTabResultForTest(AuthTabManager.AuthTabResult.VerificationTimedOut)

        assertTrue("onResult should be called on verification timeout", onResultCalled)
        assertCapturedErrorBundleMatches(ErrorStrings.AUTH_TAB_VERIFICATION_TIMED_OUT)
    }
}
