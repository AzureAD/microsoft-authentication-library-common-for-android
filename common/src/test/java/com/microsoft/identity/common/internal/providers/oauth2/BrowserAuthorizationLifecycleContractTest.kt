// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.providers.oauth2

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentKey.AUTH_INTENT
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.java.logging.DiagnosticContext
import com.microsoft.identity.common.java.providers.RawAuthorizationResult
import com.microsoft.identity.common.java.providers.RawAuthorizationResult.ResultCode
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URI

/** Exercises browser launch, return, cancellation, and restored state in both hosting modes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class BrowserAuthorizationLifecycleContractTest {
    private val host = Robolectric.buildActivity(FragmentActivity::class.java).setup()
    private val browser = CapturingBrowserFragment()
    private val currentTask = CapturingCurrentTaskFragment()
    private val authIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(
        "https://login.example.test/tenant/authorize"))
    private val redirect = "msauth://synthetic-client/callback?code=synthetic-code&state=state"
    private val callingActivityField = BrowserAuthorizationFragment::class.java
        .getDeclaredField("sCallingActivityClass").apply { isAccessible = true }
    private val responseField = BrowserAuthorizationFragment::class.java
        .getDeclaredField("sCustomTabResponseUri").apply { isAccessible = true }
    private var originalCallingActivity: Any? = null
    private var originalResponse: Any? = null

    @Before
    fun setUp() {
        originalCallingActivity = callingActivityField.get(null)
        originalResponse = responseField.get(null)
        responseField.set(null, null)
        browser.setInstanceState(state())
        currentTask.setInstanceState(state())
        host.get().supportFragmentManager.beginTransaction()
            .add(browser, "browser")
            .setMaxLifecycle(browser, Lifecycle.State.CREATED)
            .add(currentTask, "current-task")
            .setMaxLifecycle(currentTask, Lifecycle.State.CREATED)
            .commitNow()
    }

    @After
    fun tearDown() {
        host.pause().stop().destroy()
        callingActivityField.set(null, originalCallingActivity)
        responseField.set(null, originalResponse)
        DiagnosticContext.INSTANCE.clear()
    }

    @Test
    fun initialBrowserResumeLaunchesAuthorizationWithoutCompleting() {
        browser.onResume()

        assertEquals(listOf(authIntent), browser.launches)
        assertTrue(browser.results.isEmpty())
        assertEquals(0, browser.finishes)
    }

    @Test
    fun browserReturnWithoutRedirectIsUserCancellation() {
        browser.onResume()

        browser.onResume()

        assertEquals(ResultCode.CANCELLED, browser.results.single().resultCode)
        assertEquals(1, browser.finishes)
        assertEquals(1, browser.launches.size)
    }

    @Test
    fun browserRedirectCompletesAndPreservesAuthorizationUri() {
        browser.onResume()
        val returnIntent = BrowserAuthorizationFragment.createCustomTabResponseIntent(host.get(), redirect)

        browser.onResume()

        assertEquals(FragmentActivity::class.java.name, requireNotNull(returnIntent).component?.className)
        assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP, returnIntent.flags)
        assertEquals(ResultCode.COMPLETED, browser.results.single().resultCode)
        assertEquals(URI(redirect), browser.results.single().authorizationFinalUri)
        assertEquals(1, browser.finishes)
    }

    @Test
    fun consumedBrowserRedirectIsNotReusedBySubsequentResume() {
        browser.onResume()
        BrowserAuthorizationFragment.createCustomTabResponseIntent(host.get(), redirect)
        browser.onResume()

        browser.onResume()

        assertEquals(listOf(ResultCode.COMPLETED, ResultCode.CANCELLED),
            browser.results.map { it.resultCode })
    }

    @Test
    fun browserWithoutAuthorizationIntentCompletesWithExplicitClientError() {
        browser.extractState(state().apply { remove(AUTH_INTENT) })

        browser.onResume()

        assertEquals(ErrorStrings.AUTHORIZATION_INTENT_IS_NULL,
            requireNotNull(browser.results.single().exception).errorCode)
        assertTrue(browser.launches.isEmpty())
        assertEquals(1, browser.finishes)
    }

    @Test
    fun browserRestorationDoesNotRelaunchAlreadyStartedAuthorization() {
        browser.onResume()
        val saved = Bundle()
        browser.onSaveInstanceState(saved)
        browser.extractState(saved)

        browser.onResume()

        assertEquals(1, browser.launches.size)
        assertEquals(ResultCode.CANCELLED, browser.results.single().resultCode)
        assertEquals("synthetic-correlation", browser.correlationId)
    }

    @Test
    fun responseCannotRestoreBrowserHostAfterProcessStateHasBeenLost() {
        callingActivityField.set(null, null)

        assertNull(BrowserAuthorizationFragment.createCustomTabResponseIntent(host.get(), redirect))
    }

    @Test
    fun currentTaskInitialResumeLaunchesAuthorizationWithoutCompleting() {
        currentTask.onResume()

        assertEquals(listOf(authIntent), currentTask.launches)
        assertTrue(currentTask.results.isEmpty())
        assertEquals(0, currentTask.finishes)
    }

    @Test
    fun currentTaskReturnWithoutResponseCancelsAuthorization() {
        currentTask.onResume()

        currentTask.onResume()

        assertEquals(ResultCode.CANCELLED, currentTask.results.single().resultCode)
        assertEquals(1, currentTask.launches.size)
        assertEquals(1, currentTask.finishes)
    }

    @Test
    fun currentTaskWithoutAuthorizationIntentReturnsExplicitClientError() {
        currentTask.extractState(state().apply { remove(AUTH_INTENT) })

        currentTask.onResume()

        assertEquals(ErrorStrings.AUTHORIZATION_INTENT_IS_NULL,
            requireNotNull(currentTask.results.single().exception).errorCode)
        assertTrue(currentTask.launches.isEmpty())
    }

    @Test
    fun currentTaskRestorationPreservesLaunchStateAndCorrelation() {
        currentTask.onResume()
        val saved = Bundle()
        currentTask.onSaveInstanceState(saved)
        currentTask.extractState(saved)

        currentTask.onResume()

        assertEquals(1, currentTask.launches.size)
        assertEquals(ResultCode.CANCELLED, currentTask.results.single().resultCode)
        assertEquals("synthetic-correlation", currentTask.correlationId)
    }

    @Test
    fun currentTaskRedirectReturnsCompletedResultWithoutAnotherBrowserLaunch() {
        currentTask.completeAuthorizationInBrowserFlow(redirect)

        assertEquals(ResultCode.COMPLETED, currentTask.results.single().resultCode)
        assertEquals(URI(redirect), currentTask.results.single().authorizationFinalUri)
        assertTrue(currentTask.launches.isEmpty())
        assertEquals(1, currentTask.finishes)
    }

    @Test
    fun currentTaskOAuthErrorRemainsAvailableForProtocolResultMapping() {
        val response = "msauth://synthetic-client/callback?error=access_denied&error_description=declined"

        currentTask.completeAuthorizationInBrowserFlow(response)

        assertEquals(URI(response), currentTask.results.single().authorizationFinalUri)
        assertEquals(1, currentTask.finishes)
        assertTrue(currentTask.launches.isEmpty())
    }

    @Test
    fun currentTaskResponseIntentTargetsCurrentTaskHostWithResponsePayload() {
        val intent = requireNotNull(
            CurrentTaskBrowserAuthorizationFragment.createCustomTabResponseIntent(host.get(), redirect))

        assertEquals(CurrentTaskAuthorizationActivity::class.java.name, intent.component?.className)
        assertEquals(redirect, intent.getStringExtra("RESPONSE_URI"))
        assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or
            Intent.FLAG_ACTIVITY_NO_HISTORY, intent.flags)
        assertNotNull(intent.action)
    }

    @Test
    fun sdkCancellationIsDistinguishedFromUserCancellation() {
        browser.cancelAuthorization(false)

        assertEquals(ResultCode.SDK_CANCELLED, browser.results.single().resultCode)
        assertEquals(1, browser.finishes)
    }

    @Test
    fun backButtonCancelsCurrentTaskAsUserRatherThanSdk() {
        currentTask.handleBackButtonPressed()

        assertEquals(ResultCode.CANCELLED, currentTask.results.single().resultCode)
        assertEquals(1, currentTask.finishes)
    }

    private fun state() = Bundle().apply {
        putParcelable(AUTH_INTENT, authIntent)
        putString(DiagnosticContext.CORRELATION_ID, "synthetic-correlation")
    }

    /** Captures only external activity launches and fragment removal; result broadcasting stays real. */
    class CapturingBrowserFragment : BrowserAuthorizationFragment() {
        val launches = mutableListOf<Intent>()
        val results = mutableListOf<RawAuthorizationResult>()
        var finishes = 0

        override fun startActivity(intent: Intent) { launches += intent }
        public override fun sendResult(result: RawAuthorizationResult) {
            super.sendResult(result)
            results += result
        }
        public override fun finish() { finishes++ }
    }

    /** Current-task counterpart using the same real result/broadcast path. */
    class CapturingCurrentTaskFragment : CurrentTaskBrowserAuthorizationFragment() {
        val launches = mutableListOf<Intent>()
        val results = mutableListOf<RawAuthorizationResult>()
        var finishes = 0

        override fun startActivity(intent: Intent) { launches += intent }
        public override fun sendResult(result: RawAuthorizationResult) {
            super.sendResult(result)
            results += result
        }
        public override fun finish() { finishes++ }
    }
}
