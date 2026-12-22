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
import android.net.Uri
import android.webkit.WebResourceRequest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.testing.TestLifecycleOwner
import com.microsoft.identity.common.internal.fido.ExtendedTestWebView
import com.microsoft.identity.common.internal.fido.FidoManagerFactory
import com.microsoft.identity.common.internal.fido.IFidoManager
import com.microsoft.identity.common.internal.fido.IFidoManagerProvider
import com.microsoft.identity.common.internal.fido.TestFidoManager
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserProtocolCoordinator
import com.microsoft.identity.common.java.constants.FidoConstants
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightConfig
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.opentelemetry.DefaultOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.IOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import com.microsoft.identity.common.java.opentelemetry.SpanName
import com.microsoft.identity.common.java.providers.RawAuthorizationResult
import com.microsoft.identity.common.java.telemetry.Telemetry
import com.microsoft.identity.common.java.telemetry.events.ErrorEvent
import com.microsoft.identity.common.java.ui.webview.authorization.IAuthorizationCompletionCallback
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.StatusCode
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.model.MultipleFailureException
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.android.controller.ActivityController

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PasskeyEndpointDispatchTest {
    private val callback = mock(IAuthorizationCompletionCallback::class.java)
    private val span = mock(Span::class.java)
    private val lifecycleOwner = TestLifecycleOwner()
    private val originalBrokerCheck = FidoManagerFactory.isBrokerHosted
    private lateinit var activityController: ActivityController<Activity>
    private lateinit var activity: Activity
    private lateinit var webView: ExtendedTestWebView
    private lateinit var client: AzureActiveDirectoryWebViewClient
    private val originalRequestUrl = "https://login.windows.net/tenant/authorize"
    private var observed = true
    private var enforced = false
    private var policySpans = 0
    private var providerSelections = 0
    private var cancelProvider = false

    @Before
    fun setUp() {
        activityController = Robolectric.buildActivity(Activity::class.java)
        activity = activityController.get()
        activityController.setup()
        webView = spy(ExtendedTestWebView())
        webView.setViewTreeLifecycleOwner(lifecycleOwner)
        FidoManagerFactory.isBrokerHosted = { true }
        assertTrue(FidoManagerFactory.setProvider(activity, object : IFidoManagerProvider {
            override fun getFidoManager(activity: Activity): IFidoManager {
                providerSelections++
                if (!cancelProvider) return TestFidoManager()
                return object : IFidoManager {
                    override suspend fun authenticate(
                        challenge: String, relyingPartyIdentifier: String,
                        allowedCredentials: List<String>?, userVerificationPolicy: String,
                        correlationId: String?, span: Span
                    ): String = throw CancellationException("Synthetic cancellation")
                }
            }
        }))
        val provider = mock(IFlightsProvider::class.java)
        `when`(provider.getIntValue(any(IFlightConfig::class.java))).thenAnswer {
            it.getArgument<IFlightConfig>(0).defaultValue as Int
        }
        `when`(provider.isFlightEnabled(any(IFlightConfig::class.java))).thenAnswer {
            when (val flight = it.getArgument<IFlightConfig>(0)) {
                CommonFlight.ENABLE_PASSKEY_ENDPOINT_POLICY_OBSERVATION -> observed
                CommonFlight.ENFORCE_PASSKEY_ENDPOINT_POLICY -> enforced
                else -> flight.defaultValue == true
            }
        }
        CommonFlightsManager.initializeCommonFlightsManager(object : IFlightsManager {
            override fun getFlightsProvider(waitForConfigsWithTimeoutInMs: Long) = provider
            override fun getFlightsProviderForTenant(tenantId: String, waitForConfigsWithTimeoutInMs: Long) = provider
        })
        OTelUtility.setSpanFactory(object : IOTelSpanFactory {
            override fun createSpan(name: String): Span {
                if (name == SpanName.ProcessPasskeyEndpointPolicy.name) {
                    policySpans++
                    return span
                }
                return Span.getInvalid()
            }
            override fun createSpan(name: String, callingPackageName: String) = createSpan(name)
            override fun createSpanFromParent(name: String, parentSpanContext: SpanContext?) = createSpan(name)
            override fun createSpanFromParent(name: String, parentSpanContext: SpanContext?, callingPackageName: String) =
                createSpan(name)
        })
        `when`(callback.originalAuthorizationRequestUrl).thenReturn(originalRequestUrl)
        client = AzureActiveDirectoryWebViewClient(
            activity, callback, mock(OnPageLoadedCallback::class.java), "app://callback",
            mock(SwitchBrowserProtocolCoordinator::class.java), null, false
        )
        client.setRequestUrl(originalRequestUrl)
    }

    @After
    fun tearDown() {
        val failures = mutableListOf<Throwable>()
        // Attempt every cleanup even after partial setup, without hiding failures.
        listOf<() -> Unit>(
            { if (::client.isInitialized) client.onDestroy() },
            { lifecycleOwner.currentState = Lifecycle.State.DESTROYED },
            { if (::webView.isInitialized) webView.setViewTreeLifecycleOwner(null) },
            { if (::webView.isInitialized) webView.destroy() },
            { if (::activityController.isInitialized) activityController.pause().stop().destroy() },
            { if (::activity.isInitialized) FidoManagerFactory.setProvider(activity, null) },
            { FidoManagerFactory.isBrokerHosted = originalBrokerCheck },
            { CommonFlightsManager.resetFlightsManager() },
            { OTelUtility.setSpanFactory(DefaultOTelSpanFactory()) },
            // Release inline-mock invocation arguments that can retain WebView callbacks.
            { framework().clearInlineMocks() }
        ).forEach { cleanup ->
            try {
                cleanup()
            } catch (failure: Throwable) {
                failures.add(failure)
            }
        }
        MultipleFailureException.assertEmpty(failures)
    }

    private fun dispatch(
        submitUrl: String? = "https://login.microsoftonline.com/common/credential",
        version: String = "1.0",
        modern: Boolean = false,
        mainFrame: Boolean = true,
        challengeValue: String = "sample-challenge",
        client: AzureActiveDirectoryWebViewClient = this.client
    ) {
        val query = Uri.Builder()
            .appendQueryParameter("challenge", challengeValue)
            .appendQueryParameter("relyingPartyIdentifier", "login.microsoft.com")
            .appendQueryParameter("version", version)
            .apply {
                if (submitUrl != null) appendQueryParameter("submitUrl", submitUrl)
            }
            .appendQueryParameter("context", "sample-context sample-flow-token")
            .build().encodedQuery
        val url = "${FidoConstants.PASSKEY_PROTOCOL_REDIRECT}?$query"
        if (modern) {
            val request = mock(WebResourceRequest::class.java)
            `when`(request.url).thenReturn(Uri.parse(url))
            `when`(request.isForMainFrame).thenReturn(mainFrame)
            assertTrue(client.shouldOverrideUrlLoading(webView, request))
        } else {
            assertTrue(client.shouldOverrideUrlLoading(webView, url))
        }
    }

    @Test
    fun shadowInvalidDestinationRetainsLegacyAssertion() {
        dispatch("https://unlisted.example/common/credential")
        assertEquals(1, providerSelections)
        assertTrue(webView.isRegularAssertion())
        val headers = requireNotNull(webView.headers)
        verify(webView).loadUrl("https://unlisted.example/common/credential", headers)
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "WOULD_REJECT")
        verify(span).setStatus(StatusCode.OK)
        verify(span, never()).recordException(any(Throwable::class.java))
        verify(span).end()
        verify(callback).getOriginalAuthorizationRequestUrl()
        verifyNoMoreInteractions(callback)
    }

    @Test
    fun shadowApprovedDestinationWorksWithDefaultProvider() {
        CommonFlightsManager.resetFlightsManager()
        dispatch()
        assertEquals(1, policySpans)
        assertEquals(1, providerSelections)
        assertTrue(webView.isRegularAssertion())
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_enforced.name, false)
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "ALLOW")
    }

    @Test
    fun enforcedInvalidDestinationBlocksBeforeProviderAndAnyResponse() {
        enforced = true
        dispatch("https://unlisted.example/common/credential", modern = true)
        assertEquals(0, providerSelections)
        assertFalse(webView.urlLoaded)
        verify(webView).stopLoading()
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "BLOCK")
        val exception = ArgumentCaptor.forClass(ClientException::class.java)
        verify(span).recordException(exception.capture())
        assertEquals(ClientException.PASSKEY_PROTOCOL_REQUEST_PARSING_ERROR, exception.value.errorCode)
        assertEquals(
            "Passkey endpoint policy rejected the challenge: " +
                "incoming=ALLOWED, submit=HOST_NOT_ALLOWED.",
            exception.value.message
        )
        verify(span).setStatus(StatusCode.ERROR)
        verify(span).end()
        val result = ArgumentCaptor.forClass(RawAuthorizationResult::class.java)
        verify(callback).onChallengeResponseReceived(result.capture())
        assertEquals(RawAuthorizationResult.ResultCode.NON_OAUTH_ERROR, result.value.resultCode)
        assertEquals(
            ClientException.PASSKEY_PROTOCOL_REQUEST_PARSING_ERROR,
            result.value.exception?.errorCode
        )
    }

    @Test
    fun enforcedApprovedDestinationWorksAlsoForSubframeCallback() {
        enforced = true
        val destination = "https://login.microsoftonline.com/common/credential?passKeyAuth=1.0%2Fpasskey"
        dispatch(submitUrl = destination, modern = true, mainFrame = false)
        assertEquals(1, providerSelections)
        assertTrue(webView.isRegularAssertion())
        val headers = requireNotNull(webView.headers)
        verify(webView).loadUrl(destination, headers)
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_enforced.name, true)
        verify(span, never()).recordException(any(Throwable::class.java))
    }

    @Test
    fun masterOffOverridesEnforcementAndDoesNoPolicyWork() {
        observed = false
        enforced = true
        dispatch("https://unlisted.example/common/credential", modern = true)
        assertEquals(0, policySpans)
        assertEquals(1, providerSelections)
        assertTrue(webView.isRegularAssertion())
        verifyNoInteractions(span, callback)
        verify(webView, never()).stopLoading()
    }

    @Test
    fun masterOffPreservesLegacyErrorResponse() {
        observed = false
        dispatch("https://unlisted.example/common/credential", version = "unsupported")
        assertEquals(0, policySpans)
        assertTrue(webView.hasContext())
        assertFalse(webView.isRegularAssertion())
        verifyNoInteractions(span, callback)
    }

    @Test
    fun shadowInvalidChallengeRetainsLegacyErrorResponse() {
        dispatch("https://unlisted.example/common/credential", version = "unsupported")
        assertEquals(1, providerSelections)
        assertTrue(webView.urlLoaded)
        assertTrue(webView.hasContext())
        assertFalse(webView.isRegularAssertion())
        verify(span).setStatus(StatusCode.OK)
    }

    @Test
    fun shadowInvalidSubmitPreservesLegacyErrorEventsAndResponse() {
        listOf(null, "", " \t", "not a url", "custom://response.example/common/credential")
            .forEach { submitUrl ->
                listOf(false, true).forEach { observationEnabled ->
                    observed = observationEnabled
                    clearInvocations(span, callback)
                    mockStatic(Telemetry::class.java).use { telemetry ->
                        dispatch(submitUrl)

                        // Legacy validation and returnError each construct an exception.
                        telemetry.verify({ Telemetry.emit(any(ErrorEvent::class.java)) }, times(2))
                    }
                    val result = ArgumentCaptor.forClass(RawAuthorizationResult::class.java)
                    verify(callback).onChallengeResponseReceived(result.capture())
                    assertEquals(RawAuthorizationResult.ResultCode.NON_OAUTH_ERROR, result.value.resultCode)
                    assertEquals(
                        ClientException.PASSKEY_PROTOCOL_REQUEST_PARSING_ERROR,
                        result.value.exception?.errorCode
                    )
                    assertEquals(
                        when {
                            submitUrl == null -> "submitUrl not provided"
                            submitUrl.isBlank() -> "submitUrl is empty"
                            else -> "submitUrl value is malformed."
                        },
                        result.value.exception?.message
                    )
                    assertFalse(webView.urlLoaded)
                    verify(webView, atLeastOnce()).stopLoading()
                    if (observationEnabled) {
                        verify(span).setAttribute(AttributeName.passkey_submit_endpoint_result.name, "MALFORMED")
                        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "WOULD_REJECT")
                        verify(span).setStatus(StatusCode.OK)
                        verify(span, never()).recordException(any(Throwable::class.java))
                    } else {
                        verifyNoInteractions(span)
                    }
                }
            }
    }

    @Test
    fun rejectedDestinationCannotReceiveChallengeError() {
        enforced = true
        dispatch("https://unlisted.example/common/credential", version = "unsupported")
        assertEquals(0, providerSelections)
        assertFalse(webView.urlLoaded)
    }

    @Test
    fun shadowProviderFailureRetainsLegacyErrorResponse() {
        dispatch("https://unlisted.example/common/credential", challengeValue = TestFidoManager.EXCEPTION_CHALLENGE)
        assertEquals(1, providerSelections)
        assertTrue(webView.hasContext())
        assertFalse(webView.isRegularAssertion())
        verify(span).setStatus(StatusCode.OK)
    }

    @Test
    fun admittedCancellationRetainsLegacyErrorResponse() {
        enforced = true
        cancelProvider = true
        dispatch()
        assertTrue(webView.hasContext())
        assertFalse(webView.isRegularAssertion())
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "ALLOW")
    }

    @Test
    fun rejectedDestinationNeverReachesCancellingProvider() {
        enforced = true
        cancelProvider = true
        dispatch("https://unlisted.example/common/credential")
        assertEquals(0, providerSelections)
        assertFalse(webView.urlLoaded)
    }

    @Test
    fun originalRequestNotCurrentWebViewDeterminesIncomingHost() {
        enforced = true
        doReturn("https://login.microsoftonline.com/authorize").`when`(webView).getUrl()
        val original = "https://unlisted.example/authorize"
        `when`(callback.originalAuthorizationRequestUrl).thenReturn(original)
        client.setRequestUrl(original)
        dispatch()
        assertEquals(0, providerSelections)
        assertFalse(webView.urlLoaded)
        verify(span).setAttribute(AttributeName.passkey_incoming_endpoint_result.name, "HOST_NOT_ALLOWED")
    }

    @Test
    fun allowedContinuationCannotReplaceRejectedOriginalRequest() {
        enforced = true
        val original = "https://unlisted.example/authorize"
        `when`(callback.originalAuthorizationRequestUrl).thenReturn(original)
        client.setRequestUrl(original)
        client.setRequestUrl("https://login.microsoftonline.com/switchbrowser/resume")

        dispatch(modern = true)

        assertEquals(0, providerSelections)
        assertFalse(webView.urlLoaded)
        verify(webView).stopLoading()
        verify(span).setAttribute(AttributeName.passkey_incoming_endpoint_result.name, "HOST_NOT_ALLOWED")
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "BLOCK")
    }

    @Test
    fun repeatedContinuationsDoNotReplaceAllowedOriginalRequest() {
        enforced = true
        client.setRequestUrl("https://unlisted.example/first-resume")
        client.setRequestUrl("https://another-unlisted.example/second-resume")

        dispatch()

        assertEquals(1, providerSelections)
        assertTrue(webView.isRegularAssertion())
        verify(span).setAttribute(AttributeName.passkey_incoming_endpoint_result.name, "ALLOWED")
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "ALLOW")
    }

    @Test
    fun shadowRejectedOriginalRecordsMismatchWithoutBlockingContinuation() {
        `when`(callback.originalAuthorizationRequestUrl).thenReturn("https://unlisted.example/authorize")
        client.setRequestUrl("https://login.microsoftonline.com/switchbrowser/resume")

        dispatch()

        assertEquals(1, providerSelections)
        assertTrue(webView.isRegularAssertion())
        verify(span).setAttribute(AttributeName.passkey_incoming_endpoint_result.name, "HOST_NOT_ALLOWED")
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "WOULD_REJECT")
    }

    @Test
    fun missingOriginalDoesNotFallBackToAllowedNavigation() {
        enforced = true
        doCallRealMethod().`when`(callback).getOriginalAuthorizationRequestUrl()
        client.setRequestUrl("https://login.microsoftonline.com/switchbrowser/resume")

        dispatch()

        assertEquals(0, providerSelections)
        assertFalse(webView.urlLoaded)
        verify(span).setAttribute(AttributeName.passkey_incoming_endpoint_result.name, "MISSING")
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "BLOCK")
    }

    @Test
    fun observationEnabledAfterClientCreationReadsOriginalRequest() {
        observed = false
        enforced = true
        val client = AzureActiveDirectoryWebViewClient(
            activity, callback, mock(OnPageLoadedCallback::class.java), "app://callback",
            mock(SwitchBrowserProtocolCoordinator::class.java), null, false
        )
        try {
            client.setRequestUrl("https://unlisted.example/resume")
            verifyNoInteractions(callback)
            observed = true

            dispatch(client = client)

            assertEquals(1, providerSelections)
            assertTrue(webView.isRegularAssertion())
            verify(callback).getOriginalAuthorizationRequestUrl()
            verify(span).setAttribute(AttributeName.passkey_incoming_endpoint_result.name, "ALLOWED")
        } finally {
            client.onDestroy()
        }
    }

    @Test
    fun policyTelemetryContainsNoRawProtocolData() {
        dispatch("https://unlisted.example/common/credential?value=private-query")
        mockingDetails(span).invocations.forEach { invocation ->
            invocation.arguments.filterIsInstance<String>().forEach { value ->
                listOf(
                    "login.windows.net", "unlisted.example", "login.microsoft.com",
                    "sample-context", "sample-flow-token", "sample-challenge", "private-query"
                ).forEach { assertFalse(value.contains(it)) }
            }
        }
        assertEquals(1, policySpans)
    }
}
