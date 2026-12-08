// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.ui.browser

import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.browser.customtabs.CustomTabsIntent
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentKey.REDIRECT_URI
import com.microsoft.identity.common.internal.providers.oauth2.AuthorizationActivityFactory
import com.microsoft.identity.common.internal.providers.oauth2.AuthorizationActivityParameters
import com.microsoft.identity.common.internal.providers.oauth2.BrowserRedirectValidator
import com.microsoft.identity.common.internal.ui.CurrentTaskBrowserAuthorizationStrategy
import com.microsoft.identity.common.java.AuthenticationConstants.UIRequest.BROWSER_FLOW
import com.microsoft.identity.common.java.browser.Browser
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.providers.RawAuthorizationResult
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationRequest
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationResultFactory
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsOAuth2Strategy
import com.microsoft.identity.common.java.providers.oauth2.AuthorizationStatus
import com.microsoft.identity.common.java.ui.AuthorizationAgent
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URI
import java.util.concurrent.TimeUnit

/** Covers browser fallback, request routing, result completion, and custom-tab resource ownership. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class BrowserAuthorizationStrategyContractTest {
    private val host = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = spy(host.get())
    private val browser = mock<Browser>()
    private val request = mock<MicrosoftStsAuthorizationRequest>()
    private val oauth = mock<MicrosoftStsOAuth2Strategy>()
    private val parameters = mutableListOf<AuthorizationActivityParameters>()
    private val createdIntents = mutableListOf<Intent>()
    private val strategies = mutableListOf<BrowserAuthorizationStrategy<MicrosoftStsOAuth2Strategy, MicrosoftStsAuthorizationRequest>>()
    private lateinit var factory: MockedStatic<AuthorizationActivityFactory>
    private lateinit var validator: MockedStatic<BrowserRedirectValidator>
    private lateinit var tabs: MockedConstruction<CustomTabsManager>
    private var bindSucceeds = false

    @Before
    fun setUp() {
        val flights = mock<IFlightsProvider>()
        val manager = mock<IFlightsManager>()
        whenever(manager.getFlightsProvider(any())).thenReturn(flights)
        CommonFlightsManager.initializeCommonFlightsManager(manager)
        whenever(browser.packageName).thenReturn("synthetic.browser")
        whenever(request.authorizationRequestAsHttpRequest).thenReturn(
            URI("https://login.example.test/tenant/authorize?state=synthetic"))
        whenever(request.redirectUri).thenReturn("msauth://synthetic-client/callback")
        whenever(request.requestHeaders).thenReturn(hashMapOf("synthetic-header" to "value"))
        whenever(oauth.authorizationResultFactory).thenReturn(MicrosoftStsAuthorizationResultFactory())
        factory = Mockito.mockStatic(AuthorizationActivityFactory::class.java)
        factory.`when`<Intent> {
            AuthorizationActivityFactory.getAuthorizationActivityIntent(any())
        }.thenAnswer {
            val value = it.getArgument<AuthorizationActivityParameters>(0)
            parameters += value
            Intent("synthetic.authorization").putExtra(REDIRECT_URI, value.redirectUri)
                .also { intent -> createdIntents += intent }
        }
        validator = Mockito.mockStatic(BrowserRedirectValidator::class.java)
        tabs = Mockito.mockConstruction(CustomTabsManager::class.java) { instance, _ ->
            whenever(instance.bind(any(), any())).thenAnswer { bindSucceeds }
            whenever(instance.customTabsIntent).thenReturn(CustomTabsIntent.Builder().build())
        }
    }

    @After
    fun tearDown() {
        strategies.forEach { it.dispose() }
        tabs.close()
        validator.close()
        factory.close()
        CommonFlightsManager.resetFlightsManager()
        host.pause().stop().destroy()
    }

    @Test
    fun unsupportedCustomTabsUsesExplicitBrowserPackageAndOriginalRequestUri() {
        val future = strategy().requestAuthorization(request, oauth)

        assertFalse(future.isDone)
        val auth = requireNotNull(parameters.single().authIntent)
        assertEquals(Intent.ACTION_VIEW, auth.action)
        assertEquals("synthetic.browser", auth.`package`)
        assertEquals(request.authorizationRequestAsHttpRequest.toString(), auth.dataString)
        assertTrue(tabs.constructed().isEmpty())
        verify(activity).startActivity(createdIntents.single())
    }

    @Test
    fun successfulCustomTabsBindingUsesBoundIntentInsteadOfPlainBrowserIntent() {
        whenever(browser.isCustomTabsServiceSupported).thenReturn(true)
        bindSucceeds = true

        strategy().requestAuthorization(request, oauth)

        val manager = tabs.constructed().single()
        assertSame(manager.customTabsIntent.intent, parameters.single().authIntent)
        assertEquals(request.authorizationRequestAsHttpRequest.toString(),
            parameters.single().authIntent?.dataString)
        verify(manager).bind(activity.applicationContext, "synthetic.browser")
    }

    @Test
    fun failedCustomTabsBindingFallsBackToExplicitBrowserWithoutFailingRequest() {
        whenever(browser.isCustomTabsServiceSupported).thenReturn(true)

        val future = strategy().requestAuthorization(request, oauth)

        assertFalse(future.isDone)
        assertEquals("synthetic.browser", parameters.single().authIntent?.`package`)
        assertEquals(Intent.ACTION_VIEW, parameters.single().authIntent?.action)
    }

    @Test
    fun authorizationParametersPreserveHeadersAndUseBrowserAgent() {
        strategy().requestAuthorization(request, oauth)

        val captured = parameters.single()
        assertEquals(AuthorizationAgent.BROWSER, captured.authorizationAgent)
        assertEquals(request.requestHeaders, captured.requestHeader)
        assertEquals(request.redirectUri, captured.redirectUri)
        assertEquals(request.authorizationRequestAsHttpRequest.toString(), captured.requestUrl)
    }

    @Test
    fun nestedRequestUsesHubRedirectRatherThanClientRedirect() {
        whenever(request.brkRedirectUri).thenReturn("msauth://synthetic-hub/callback")

        strategy().requestAuthorization(request, oauth)

        assertEquals("msauth://synthetic-hub/callback", parameters.single().redirectUri)
    }

    @Test
    fun brokerRequestClearsTaskBeforeStartingAuthorizationActivity() {
        strategy(fromBroker = true).requestAuthorization(request, oauth)

        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK,
            createdIntents.single().flags)
    }

    @Test
    fun nonBrokerRequestStartsNewTaskWithoutClearingExistingTask() {
        strategy().requestAuthorization(request, oauth)

        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, createdIntents.single().flags)
    }

    @Test
    fun currentTaskRequestDoesNotForceAuthorizationIntoANewTask() {
        val value = CurrentTaskBrowserAuthorizationStrategy<MicrosoftStsOAuth2Strategy, MicrosoftStsAuthorizationRequest>(
            activity.applicationContext, activity, null, browser)
        strategies += value

        value.requestAuthorization(request, oauth)

        assertEquals(0, createdIntents.single().flags)
    }

    @Test
    fun matchingCompletionConvertsRawCancellationAndCompletesReturnedFuture() {
        val strategy = strategy()
        val future = strategy.requestAuthorization(request, oauth)

        strategy.completeAuthorization(BROWSER_FLOW,
            RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED))

        assertTrue(future.isDone)
        assertEquals(AuthorizationStatus.USER_CANCEL, future.get(1, TimeUnit.SECONDS).authorizationStatus)
    }

    @Test
    fun unrelatedCompletionDoesNotResolveOrDisposePendingAuthorization() {
        val strategy = strategy()
        val future = strategy.requestAuthorization(request, oauth)

        strategy.completeAuthorization(-1,
            RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED))

        assertFalse(future.isDone)
        strategy.completeAuthorization(BROWSER_FLOW,
            RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED))
        assertTrue(future.isDone)
    }

    @Test
    fun completionUnbindsCustomTabsBeforeReturningAuthorizationResult() {
        whenever(browser.isCustomTabsServiceSupported).thenReturn(true)
        bindSucceeds = true
        val strategy = strategy()
        strategy.requestAuthorization(request, oauth)

        strategy.completeAuthorization(BROWSER_FLOW,
            RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED))

        verify(tabs.constructed().single()).unbind()
    }

    @Test
    fun disposingRepeatedlyUnbindsOnlyOnce() {
        whenever(browser.isCustomTabsServiceSupported).thenReturn(true)
        val strategy = strategy()
        strategy.requestAuthorization(request, oauth)

        strategy.dispose()
        strategy.dispose()

        verify(tabs.constructed().single(), times(1)).unbind()
    }

    @Test
    fun disposedStrategyRejectsNewRequestBeforeLaunchingAnActivity() {
        val strategy = strategy()
        strategy.dispose()

        assertThrows(IllegalStateException::class.java) {
            strategy.requestAuthorization(request, oauth)
        }
        assertTrue(parameters.isEmpty())
        verify(activity, never()).startActivity(any())
    }

    @Test
    fun redirectSchemeConflictPropagatesWithoutLaunchingAuthorization() {
        val failure = ClientException("multiple_apps_listening", "synthetic redirect conflict")
        validator.`when`<Unit> {
            BrowserRedirectValidator.validateNoMultipleAppsListening(any(), any(), any())
        }.thenThrow(failure)

        assertSame(failure, assertThrows(ClientException::class.java) {
            strategy().requestAuthorization(request, oauth)
        })
        verify(activity, never()).startActivity(any())
    }

    private fun strategy(fromBroker: Boolean = false) =
        DefaultBrowserAuthorizationStrategy<MicrosoftStsOAuth2Strategy, MicrosoftStsAuthorizationRequest>(
            activity.applicationContext, activity, null, fromBroker, browser
        ).also { strategies += it }
}
