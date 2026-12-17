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
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.testing.TestLifecycleOwner
import com.microsoft.identity.common.internal.fido.ExtendedTestWebView
import com.microsoft.identity.common.internal.fido.FidoManagerFactory
import com.microsoft.identity.common.internal.fido.IFidoManager
import com.microsoft.identity.common.internal.fido.IFidoManagerProvider
import com.microsoft.identity.common.internal.fido.TestFidoManager
import com.microsoft.identity.common.internal.providers.oauth2.AuthorizationActivity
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
import com.microsoft.identity.common.java.opentelemetry.OpenTelemetryHolder
import com.microsoft.identity.common.java.opentelemetry.SpanName
import com.microsoft.identity.common.java.ui.webview.authorization.IAuthorizationCompletionCallback
import io.opentelemetry.api.baggage.Baggage
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.TraceFlags
import io.opentelemetry.api.trace.TraceState
import io.opentelemetry.context.Context
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.common.CompletableResultCode
import io.opentelemetry.sdk.trace.ReadableSpan
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.SpanProcessor
import io.opentelemetry.sdk.trace.data.LinkData
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.samplers.Sampler
import io.opentelemetry.sdk.trace.samplers.SamplingResult
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PasskeyEndpointDispatchTest {
    private val callback = mock(IAuthorizationCompletionCallback::class.java)
    private val span = mock(Span::class.java)
    private val lifecycleOwner = TestLifecycleOwner()
    private val originalBrokerCheck = FidoManagerFactory.isBrokerHosted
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
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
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
        FidoManagerFactory.setProvider(activity, null)
        FidoManagerFactory.isBrokerHosted = originalBrokerCheck
        CommonFlightsManager.resetFlightsManager()
        OTelUtility.setSpanFactory(DefaultOTelSpanFactory())
        activity.finish()
    }

    private fun dispatch(
        submitUrl: String = "https://login.microsoftonline.com/common/credential",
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
            .appendQueryParameter("submitUrl", submitUrl)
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
    fun policyCallerIsAvailableAtSdkSamplingTimeAndParentMetadataIsPreserved() {
        enforced = true
        val callerKey = AttributeKey.stringKey(AttributeName.calling_package_name.name)
        val caller = "com.example.caller"
        val parent = SpanContext.create(
            "0123456789abcdef0123456789abcdef", "1111111111111111",
            TraceFlags.getDefault(), TraceState.getDefault()
        )
        val host = mock(AuthorizationActivity::class.java)
        `when`(host.applicationContext).thenReturn(activity.applicationContext)
        `when`(host.spanContext).thenReturn(parent)
        `when`(host.otelContext).thenReturn(Baggage.builder()
            .put(callerKey.key, caller)
            .put(AttributeName.correlation_id.name, "baggage-cid")
            .build().storeInContext(Context.root()))
        val client = AzureActiveDirectoryWebViewClient(
            host, callback, mock(OnPageLoadedCallback::class.java), "app://callback",
            mock(SwitchBrowserProtocolCoordinator::class.java), "tenant-id",
            false, false, null, "request-cid"
        )
        client.setRequestUrl(originalRequestUrl)
        val previousTelemetry = OpenTelemetryHolder.getOpenTelemetry()
        OTelUtility.setSpanFactory(DefaultOTelSpanFactory())
        try {
            for (spanRate in listOf(0.0, 1.0)) {
                val samplingAttributes = mutableListOf<Attributes>()
                val endedSpans = mutableListOf<SpanData>()
                val sampler = object : Sampler {
                    override fun shouldSample(
                        parentContext: Context, traceId: String, name: String,
                        spanKind: SpanKind, attributes: Attributes, parentLinks: List<LinkData>
                    ): SamplingResult {
                        if (name != SpanName.ProcessPasskeyEndpointPolicy.name) return SamplingResult.drop()
                        samplingAttributes.add(attributes)
                        val rate = if (attributes.get(callerKey) == caller) 1.0 - spanRate else spanRate
                        return Sampler.traceIdRatioBased(rate).shouldSample(
                            parentContext, traceId, name, spanKind, attributes, parentLinks
                        )
                    }

                    override fun getDescription() = "Caller-specific policy sampling"
                }
                val processor = mock(SpanProcessor::class.java)
                `when`(processor.isEndRequired).thenReturn(true)
                `when`(processor.shutdown()).thenReturn(CompletableResultCode.ofSuccess())
                doAnswer {
                    endedSpans.add(it.getArgument<ReadableSpan>(0).toSpanData())
                    null
                }.`when`(processor).onEnd(any(ReadableSpan::class.java))
                SdkTracerProvider.builder().setSampler(sampler).addSpanProcessor(processor)
                    .build().use { provider ->
                        OpenTelemetryHolder.setOpenTelemetry(
                            OpenTelemetrySdk.builder().setTracerProvider(provider).build()
                        )
                        dispatch("https://unlisted.example/common/credential", client = client)
                    }
                assertEquals(caller, samplingAttributes.single().get(callerKey))
                assertEquals(if (spanRate == 0.0) 1 else 0, endedSpans.size)
                if (endedSpans.isNotEmpty()) {
                    val data = endedSpans.single()
                    assertEquals(parent.spanId, data.parentSpanId)
                    assertEquals("tenant-id", data.attributes.get(
                        AttributeKey.stringKey(AttributeName.tenant_id.name)))
                    assertEquals("request-cid", data.attributes.get(
                        AttributeKey.stringKey(AttributeName.correlation_id.name)))
                    assertEquals(StatusCode.ERROR, data.status.statusCode)
                    val event = data.events.single()
                    assertEquals("exception", event.name)
                    assertEquals(ClientException::class.java.name, event.attributes.get(
                        AttributeKey.stringKey("exception.type")))
                    assertEquals(
                        "Passkey endpoint policy rejected the challenge: " +
                            "incoming=ALLOWED, submit=HOST_NOT_ALLOWED.",
                        event.attributes.get(AttributeKey.stringKey("exception.message"))
                    )
                    assertEquals("BLOCK", data.attributes.get(
                        AttributeKey.stringKey(AttributeName.passkey_endpoint_policy_action.name)))
                    assertEquals("ALLOWED", data.attributes.get(
                        AttributeKey.stringKey(AttributeName.passkey_incoming_endpoint_result.name)))
                }
            }
        } finally {
            OpenTelemetryHolder.setOpenTelemetry(previousTelemetry)
        }
        assertEquals(0, providerSelections)
        assertFalse(webView.urlLoaded)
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
        verify(span).setStatus(StatusCode.ERROR)
        verify(span).end()
        assertFalse(mockingDetails(callback).invocations.isEmpty())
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
        client.setRequestUrl("https://unlisted.example/resume")
        verifyNoInteractions(callback)
        observed = true

        dispatch(client = client)

        assertEquals(1, providerSelections)
        assertTrue(webView.isRegularAssertion())
        verify(callback).getOriginalAuthorizationRequestUrl()
        verify(span).setAttribute(AttributeName.passkey_incoming_endpoint_result.name, "ALLOWED")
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
