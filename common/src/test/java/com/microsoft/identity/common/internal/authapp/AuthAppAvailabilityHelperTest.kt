// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.internal.authapp

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.COMPANY_PORTAL_APP_PACKAGE_NAME
import com.microsoft.identity.common.internal.broker.BrokerData
import com.microsoft.identity.common.internal.broker.IBrokerValidator
import com.microsoft.identity.common.java.authapp.AuthAppAvailabilityLaunch
import com.microsoft.identity.common.java.authapp.IAuthAppLocalAvailability
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationRequest
import com.microsoft.identity.common.java.ui.AuthorizationAgent
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URL
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AuthAppAvailabilityHelperTest {
    @Test
    fun evaluate_masterOffOrUnreadableSkipsAllFeatureWork() {
        val context = mock(Context::class.java)
        val validator = mock(IBrokerValidator::class.java)
        val client = AndroidAuthAppAvailabilityClient(context, validator)
        val request = request()
        val span = validSpan()
        val launch = AuthAppAvailabilityLaunch.brokered(
            request,
            AuthorizationAgent.WEBVIEW,
            BrokerData.prodBrokers.first().packageName,
            true,
            span
        )
        val disabled = helper(context, validator, client) { false }
        val unreadable = helper(context, validator, client) {
            throw IllegalStateException("flight configuration unavailable")
        }

        assertNull(evaluateOnWorker(disabled, launch))
        assertNull(evaluateOnWorker(unreadable, launch))

        verifyNoInteractions(context, validator, span)
    }

    @Test
    fun evaluate_flowDecisionControlsQueryAndFlowATelemetryWithoutChangingRequest() {
        val brokerPackage = BrokerData.prodBrokers.first().packageName
        val context = mock(Context::class.java)
        val validator = mock(IBrokerValidator::class.java)
        val packageManager = mock(PackageManager::class.java)
        val contentResolver = mock(ContentResolver::class.java)
        `when`(context.packageName).thenReturn(brokerPackage)
        `when`(context.packageManager).thenReturn(packageManager)
        `when`(context.contentResolver).thenReturn(contentResolver)
        `when`(validator.isValidBrokerPackage(brokerPackage)).thenReturn(true)
        `when`(packageManager.resolveContentProvider(any(String::class.java), eq(0))).thenReturn(null)
        val request = request()
        val originalUrl = request.authorizationRequestAsHttpRequest.toString()
        val client = AndroidAuthAppAvailabilityClient(context, validator)
        val helper = helper(context, validator, client) { true }
        val controlSpan = validSpan()
        val controlLaunch = AuthAppAvailabilityLaunch.brokered(
            request,
            AuthorizationAgent.WEBVIEW,
            brokerPackage,
            false,
            controlSpan
        )

        assertNull(evaluateOnWorker(helper, controlLaunch))

        verify(packageManager, never()).resolveContentProvider(any(String::class.java), eq(0))
        verify(controlSpan).setAttribute(
            AttributeName.auth_app_availability_group.name,
            AvailabilityAttempt.CONTROL
        )
        verify(controlSpan).setAttribute(
            AttributeName.auth_app_availability_outcome.name,
            AvailabilityOutcome.FLIGHT_OFF
        )

        val flightSpan = validSpan()
        val flightLaunch = AuthAppAvailabilityLaunch.brokered(
            request,
            AuthorizationAgent.WEBVIEW,
            brokerPackage,
            true,
            flightSpan
        )
        assertNull(evaluateOnWorker(helper, flightLaunch))

        verify(packageManager).resolveContentProvider(any(String::class.java), eq(0))
        verify(flightSpan).setAttribute(
            AttributeName.auth_app_availability_group.name,
            AvailabilityAttempt.FLIGHT
        )
        verify(flightSpan).setAttribute(
            AttributeName.auth_app_availability_outcome.name,
            AvailabilityOutcome.UNSUPPORTED
        )
        assertEquals(originalUrl, request.authorizationRequestAsHttpRequest.toString())
        verifyNoInteractions(contentResolver)
    }

    @Test
    fun evaluate_flowChangesOnRetry_usesCurrentDecisionRegardlessOfSpanValidity() {
        for (span in listOf(validSpan(), Span.getInvalid())) {
            val client = mock(AndroidAuthAppAvailabilityClient::class.java)
            runBlocking {
                `when`(client.query(null)).thenReturn(AvailabilityResult.Header(HEADER_VALUE))
            }
            val helper = helper(trustedBrokerContext(), trustingValidator(), client) { true }
            val request = request()
            fun launch(enabled: Boolean) = AuthAppAvailabilityLaunch.brokered(
                request, AuthorizationAgent.WEBVIEW, ORIGINAL_APP, enabled, span
            )

            assertNull(evaluateOnWorker(helper, launch(false)))
            verifyNoInteractions(client)
            assertTrue(evaluateOnWorker(helper, launch(true)) is AuthAppLocalHeader)
            assertNull(evaluateOnWorker(helper, launch(false)))
            runBlocking { verify(client).query(null) }
        }
    }

    @Test
    fun evaluate_companyPortalUsesOnlyItsSelectedFlowGateAndDoesNotEmitFlowATelemetry() {
        val context = mock(Context::class.java)
        val validator = mock(IBrokerValidator::class.java)
        val packageManager = mock(PackageManager::class.java)
        val contentResolver = mock(ContentResolver::class.java)
        `when`(context.packageName).thenReturn(COMPANY_PORTAL_APP_PACKAGE_NAME)
        `when`(context.packageManager).thenReturn(packageManager)
        `when`(context.contentResolver).thenReturn(contentResolver)
        `when`(validator.isValidBrokerPackage(COMPANY_PORTAL_APP_PACKAGE_NAME)).thenReturn(true)
        `when`(packageManager.resolveContentProvider(any(String::class.java), eq(0))).thenReturn(null)
        val helper = helper(
            context,
            validator,
            AndroidAuthAppAvailabilityClient(context, validator)
        ) { true }
        val request = request()

        assertNull(
            evaluateOnWorker(
                helper,
                AuthAppAvailabilityLaunch.companyPortalLocal(
                    request,
                    AuthorizationAgent.WEBVIEW,
                    COMPANY_PORTAL_APP_PACKAGE_NAME,
                    false
                )
            )
        )
        verify(packageManager, never()).resolveContentProvider(any(String::class.java), eq(0))

        assertNull(
            evaluateOnWorker(
                helper,
                AuthAppAvailabilityLaunch.companyPortalLocal(
                    request,
                    AuthorizationAgent.WEBVIEW,
                    COMPANY_PORTAL_APP_PACKAGE_NAME,
                    true
                )
            )
        )
        verify(packageManager).resolveContentProvider(any(String::class.java), eq(0))
        verifyNoInteractions(contentResolver)
    }

    @Test
    fun evaluate_providerReportsAvailability_returnsHeaderBoundToAuthorizeUrl() {
        val client = mock(AndroidAuthAppAvailabilityClient::class.java)
        runBlocking {
            `when`(client.query("user@contoso.com")).thenReturn(AvailabilityResult.Header(HEADER_VALUE))
        }
        val request = request(loginHint = "User@Contoso.com")
        val authorizeUrl = request.authorizationRequestAsHttpRequest.toString()
        val helper = helper(trustedBrokerContext(), trustingValidator(), client) { true }

        val result = evaluateOnWorker(helper, brokeredLaunch(request))

        assertTrue(result is AuthAppLocalHeader)
        val webView = mock(WebView::class.java)
        AuthAppLocalHeader.loadInitial(
            webView, authorizeUrl, hashMapOf(), result as AuthAppLocalHeader
        ) { true }
        verify(webView).loadUrl(
            authorizeUrl,
            hashMapOf(LOCAL_HEADER to HEADER_VALUE)
        )
    }

    @Test
    fun evaluate_queryInterrupted_throwsInterruptedOperationAndRestoresInterruptFlag() {
        val client = mock(AndroidAuthAppAvailabilityClient::class.java)
        runBlocking {
            `when`(client.query(any())).thenAnswer { throw InterruptedException("query interrupted") }
        }
        val helper = helper(trustedBrokerContext(), trustingValidator(), client) { true }

        val (error, interrupted) = runBlocking(Dispatchers.IO) {
            val caught = try {
                helper.evaluate(brokeredLaunch(request()))
                null
            } catch (e: ClientException) {
                e
            }
            // Reads and clears the flag so the shared worker thread is not left interrupted.
            caught to Thread.interrupted()
        }

        assertEquals(ClientException.INTERRUPTED_OPERATION, error?.errorCode)
        assertTrue(error?.cause is InterruptedException)
        assertTrue(interrupted)
    }

    @Test
    fun evaluate_queryCancelled_rethrowsCancellation() {
        val cancellation = CancellationException("sign-in cancelled")
        val client = mock(AndroidAuthAppAvailabilityClient::class.java)
        runBlocking {
            `when`(client.query(any())).thenThrow(cancellation)
        }
        val helper = helper(trustedBrokerContext(), trustingValidator(), client) { true }

        val thrown = runBlocking(Dispatchers.IO) {
            try {
                helper.evaluate(brokeredLaunch(request()))
                null
            } catch (e: CancellationException) {
                e
            }
        }

        assertSame(cancellation, thrown)
    }

    @Test
    fun evaluate_sdkBelowOreo_returnsNullWithoutCheckingHostOrQuerying() {
        val context = trustedBrokerContext()
        val validator = trustingValidator()
        val client = mock(AndroidAuthAppAvailabilityClient::class.java)
        val helper = helper(context, validator, client, sdkInt = Build.VERSION_CODES.N_MR1) { true }

        assertNull(evaluateOnWorker(helper, brokeredLaunch(request())))

        verifyNoInteractions(context, validator, client)
    }

    @Test
    fun evaluate_webViewOlderThan88OrUnknown_returnsUnsupportedWithoutCheckingHostOrQuerying() {
        val context = trustedBrokerContext()
        val validator = trustingValidator()
        val client = mock(AndroidAuthAppAvailabilityClient::class.java)

        listOf("87.0.4280.141", "", "unknown", null).forEach { version ->
            val span = validSpan()
            assertNull(
                evaluateOnWorker(
                    helper(context, validator, client, webViewVersionName = version) { true },
                    AuthAppAvailabilityLaunch.brokered(request(), AuthorizationAgent.WEBVIEW, ORIGINAL_APP, true, span)
                )
            )
            verify(span).setAttribute(
                AttributeName.auth_app_availability_outcome.name,
                AvailabilityOutcome.UNSUPPORTED
            )
        }
        verifyNoInteractions(context, validator, client)

        // WebView 88 passes the gate; a control-cohort launch then stops before any provider query.
        val span = validSpan()
        assertNull(
            evaluateOnWorker(
                helper(context, validator, client, webViewVersionName = "88.0.4324.93") { true },
                AuthAppAvailabilityLaunch.brokered(request(), AuthorizationAgent.WEBVIEW, ORIGINAL_APP, false, span)
            )
        )
        verify(span).setAttribute(
            AttributeName.auth_app_availability_outcome.name,
            AvailabilityOutcome.FLIGHT_OFF
        )
        verifyNoInteractions(client)
    }

    @Test
    fun evaluate_mainThreadOrNonWebViewAgent_returnsNullWithoutCheckingHostOrQuerying() {
        val context = trustedBrokerContext()
        val validator = trustingValidator()
        val client = mock(AndroidAuthAppAvailabilityClient::class.java)
        val helper = helper(context, validator, client) { true }

        assertSame(Looper.getMainLooper(), Looper.myLooper())
        assertNull(helper.evaluate(brokeredLaunch(request())))
        assertNull(
            evaluateOnWorker(
                helper,
                brokeredLaunch(request(), authorizationAgent = AuthorizationAgent.BROWSER)
            )
        )

        verifyNoInteractions(context, validator, client)
    }

    @Test
    fun evaluate_untrustedHost_returnsNullWithoutQuerying() {
        val client = mock(AndroidAuthAppAvailabilityClient::class.java)
        val untrustedContext = mock(Context::class.java)
        `when`(untrustedContext.packageName).thenReturn("com.contoso.untrusted")
        val untrustedHostValidator = mock(IBrokerValidator::class.java)
        `when`(untrustedHostValidator.isValidBrokerPackage("com.contoso.untrusted")).thenReturn(true)
        val unsignedBrokerValidator = mock(IBrokerValidator::class.java)
        `when`(unsignedBrokerValidator.isValidBrokerPackage(BROKER_PACKAGE)).thenReturn(false)

        assertNull(
            evaluateOnWorker(
                helper(untrustedContext, untrustedHostValidator, client) { true },
                brokeredLaunch(request())
            )
        )
        assertNull(
            evaluateOnWorker(
                helper(trustedBrokerContext(), unsignedBrokerValidator, client) { true },
                brokeredLaunch(request())
            )
        )
        assertNull(
            evaluateOnWorker(
                helper(trustedBrokerContext(), trustingValidator(), client) { true },
                brokeredLaunch(request(), verifiedOriginalApp = " ")
            )
        )
        assertNull(
            evaluateOnWorker(
                helper(trustedBrokerContext(), trustingValidator(), client) { true },
                AuthAppAvailabilityLaunch.companyPortalLocal(
                    request(),
                    AuthorizationAgent.WEBVIEW,
                    BROKER_PACKAGE,
                    true
                )
            )
        )

        verifyNoInteractions(client)
    }

    @Test
    fun evaluate_caseVariantHostOrVerifiedPackage_rejectsBeforeBrokerValidation() {
        val context = mock(Context::class.java)
        val validator = mock(IBrokerValidator::class.java)
        val client = mock(AndroidAuthAppAvailabilityClient::class.java)
        val helper = helper(context, validator, client) { true }
        val portalVariant = COMPANY_PORTAL_APP_PACKAGE_NAME.uppercase(Locale.ROOT)
        fun portalLaunch(verifiedHost: String) = AuthAppAvailabilityLaunch.companyPortalLocal(
            request(), AuthorizationAgent.WEBVIEW, verifiedHost, true
        )

        `when`(context.packageName).thenReturn(BROKER_PACKAGE.uppercase(Locale.ROOT))
        assertNull(evaluateOnWorker(helper, brokeredLaunch(request())))

        `when`(context.packageName).thenReturn(portalVariant)
        assertNull(evaluateOnWorker(helper, portalLaunch(portalVariant)))

        `when`(context.packageName).thenReturn(COMPANY_PORTAL_APP_PACKAGE_NAME)
        assertNull(evaluateOnWorker(helper, portalLaunch(portalVariant)))

        verifyNoInteractions(validator, client)
    }

    @Test
    fun evaluate_authorizeUrlCannotBeBuilt_returnsNullWithoutQuerying() {
        val client = mock(AndroidAuthAppAvailabilityClient::class.java)
        val request = mock(MicrosoftStsAuthorizationRequest::class.java)
        `when`(request.authorizationRequestAsHttpRequest)
            .thenThrow(ClientException(ClientException.MALFORMED_URL, "Malformed authorization endpoint"))
        val helper = helper(trustedBrokerContext(), trustingValidator(), client) { true }

        assertNull(evaluateOnWorker(helper, brokeredLaunch(request)))

        verifyNoInteractions(client)
    }

    @Test
    fun evaluate_authorizeUrlOutsidePublicCloud_returnsNullWithoutQuerying() {
        val client = mock(AndroidAuthAppAvailabilityClient::class.java)
        val helper = helper(trustedBrokerContext(), trustingValidator(), client) { true }

        assertNull(
            evaluateOnWorker(
                helper,
                brokeredLaunch(request(authority = "https://login.microsoftonline.us/common"))
            )
        )

        verifyNoInteractions(client)
    }

    @Test
    fun constructor_productionWiringWithDefaultFlights_skipsAllFeatureWork() {
        CommonFlightsManager.resetFlightsManager()
        val helper = AuthAppAvailabilityHelper(ApplicationProvider.getApplicationContext<Context>())
        val span = validSpan()

        assertNull(
            evaluateOnWorker(
                helper,
                AuthAppAvailabilityLaunch.brokered(
                    request(),
                    AuthorizationAgent.WEBVIEW,
                    ORIGINAL_APP,
                    true,
                    span
                )
            )
        )

        verifyNoInteractions(span)
    }

    @Test
    fun reportAttachFailed_calledTwice_discardsHeaderAndReportsOnce() {
        val span = validSpan()
        val localHeader = AuthAppLocalHeader(DESTINATION, HEADER_VALUE, AvailabilityAttempt.begin(span))
        val webView = mock(WebView::class.java)

        localHeader.reportAttachFailed()
        localHeader.reportAttachFailed()
        AuthAppLocalHeader.loadInitial(webView, DESTINATION, hashMapOf(), localHeader) { true }

        verify(span, times(1)).setAttribute(
            AttributeName.auth_app_availability_outcome.name,
            AvailabilityOutcome.HEADER_ATTACH_FAILED
        )
        verify(webView).loadUrl(DESTINATION, hashMapOf())
        verifyNoMoreInteractions(webView)
    }

    @Test
    fun toString_pendingHeader_doesNotExposeAccounts() {
        val localHeader = AuthAppLocalHeader(DESTINATION, HEADER_VALUE, null)

        assertEquals("AuthAppLocalHeader", localHeader.toString())
    }

    @Test
    fun attach_commonCreatedHandle_roundTripsThroughIntentExtras() {
        val localHeader = AuthAppLocalHeader(DESTINATION, HEADER_VALUE, null)
        val intent = Intent()

        assertTrue(attachFromJava(intent, localHeader))

        assertSame(localHeader, AuthAppLocalHeader.from(intent.extras!!))
    }

    @Test
    fun attach_foreignAvailabilityOrIntentFailure_returnsFalse() {
        val foreign = object : IAuthAppLocalAvailability {
            override fun reportAttachFailed() = Unit
        }
        val intent = Intent()
        val failingIntent = mock(Intent::class.java)
        doThrow(RuntimeException("Bundle cannot be attached"))
            .`when`(failingIntent).putExtras(any(Bundle::class.java))

        assertFalse(attachFromJava(intent, foreign))
        assertNull(intent.extras)
        assertFalse(attachFromJava(failingIntent, AuthAppLocalHeader(DESTINATION, HEADER_VALUE, null)))
    }

    @Test
    fun loadInitial_withoutLocalHandle_loadsSanitizedHeadersOnly() {
        val webView = mock(WebView::class.java)
        val headers = hashMapOf("Accept" to "application/json", "X-MS-AUTHAPP-LOCAL" to "caller-value")

        AuthAppLocalHeader.loadInitial(webView, DESTINATION, headers, null) { true }

        verify(webView).loadUrl(DESTINATION, hashMapOf("Accept" to "application/json"))
        verifyNoMoreInteractions(webView)
    }

    @Test
    fun loadInitial_fromJavaWithDefaultFlights_loadsSafeHeadersOnly() {
        CommonFlightsManager.resetFlightsManager()
        val webView = mock(WebView::class.java)
        val headers = hashMapOf("Accept" to "application/json")
        val localHeader = AuthAppLocalHeader(DESTINATION, HEADER_VALUE, null)

        loadInitialFromJava(webView, DESTINATION, headers, localHeader)

        verify(webView).loadUrl(DESTINATION, headers)
        verifyNoMoreInteractions(webView)
    }

    @Test
    fun loadInitial_reusedAfterHeaderSent_loadsSafeHeadersAndKeepsHeaderSentOutcome() {
        val span = validSpan()
        val localHeader = AuthAppLocalHeader(DESTINATION, HEADER_VALUE, AvailabilityAttempt.begin(span))
        val webView = mock(WebView::class.java)
        val headers = hashMapOf("Accept" to "application/json")

        // The second call models activity recreation reading the same Binder from the original intent.
        AuthAppLocalHeader.loadInitial(webView, DESTINATION, headers, localHeader) { true }
        AuthAppLocalHeader.loadInitial(webView, DESTINATION, headers, localHeader) { true }

        verify(webView, times(1)).loadUrl(
            DESTINATION,
            hashMapOf("Accept" to "application/json", LOCAL_HEADER to HEADER_VALUE)
        )
        verify(webView).loadUrl(DESTINATION, headers)
        verify(span).setAttribute(
            AttributeName.auth_app_availability_outcome.name,
            AvailabilityOutcome.HEADER_SENT
        )
        verify(span, never()).setAttribute(
            AttributeName.auth_app_availability_outcome.name,
            AvailabilityOutcome.HEADER_ATTACH_FAILED
        )
    }

    @Test
    fun loadInitial_oneTimeHeaderLoadFails_fallsBackToSafeHeadersAndConsumesHandle() {
        val span = validSpan()
        val localHeader = AuthAppLocalHeader(DESTINATION, HEADER_VALUE, AvailabilityAttempt.begin(span))
        val webView = mock(WebView::class.java)
        val headers = hashMapOf("Accept" to "application/json")
        val headersWithLocalValue = hashMapOf("Accept" to "application/json", LOCAL_HEADER to HEADER_VALUE)
        doThrow(RuntimeException("WebView rejected the load"))
            .`when`(webView).loadUrl(DESTINATION, headersWithLocalValue)

        AuthAppLocalHeader.loadInitial(webView, DESTINATION, headers, localHeader) { true }

        verify(webView).loadUrl(DESTINATION, headers)
        verify(span).setAttribute(
            AttributeName.auth_app_availability_outcome.name,
            AvailabilityOutcome.HEADER_ATTACH_FAILED
        )
        AuthAppLocalHeader.loadInitial(webView, DESTINATION, headers, localHeader) { true }
        verify(webView, times(1)).loadUrl(DESTINATION, headersWithLocalValue)
        verify(webView, times(2)).loadUrl(DESTINATION, headers)
    }

    private fun helper(
        context: Context,
        validator: IBrokerValidator,
        client: AndroidAuthAppAvailabilityClient,
        sdkInt: Int = Build.VERSION_CODES.O,
        webViewVersionName: String? = SUPPORTED_WEBVIEW_VERSION,
        consumerEnabled: () -> Boolean
    ) = AuthAppAvailabilityHelper(
        context,
        validator,
        consumerEnabled,
        client,
        sdkInt,
        { 100L },
        { webViewVersionName }
    )

    private fun evaluateOnWorker(
        helper: AuthAppAvailabilityHelper,
        launch: AuthAppAvailabilityLaunch
    ) = runBlocking(Dispatchers.IO) {
        helper.evaluate(launch)
    }

    private fun request(
        authority: String = "https://login.microsoftonline.com/common",
        loginHint: String? = null
    ) = MicrosoftStsAuthorizationRequest.Builder()
        .setAuthority(URL(authority))
        .setLoginHint(loginHint)
        .build()

    private fun validSpan(): Span {
        val span = mock(Span::class.java)
        val spanContext = mock(SpanContext::class.java)
        `when`(span.spanContext).thenReturn(spanContext)
        `when`(spanContext.isValid).thenReturn(true)
        return span
    }

    /** Host whose package is a production broker; pair with [trustingValidator] for a valid signature. */
    private fun trustedBrokerContext(): Context = mock(Context::class.java).also {
        `when`(it.packageName).thenReturn(BROKER_PACKAGE)
    }

    private fun trustingValidator(): IBrokerValidator = mock(IBrokerValidator::class.java).also {
        `when`(it.isValidBrokerPackage(BROKER_PACKAGE)).thenReturn(true)
    }

    private fun brokeredLaunch(
        request: MicrosoftStsAuthorizationRequest,
        authorizationAgent: AuthorizationAgent = AuthorizationAgent.WEBVIEW,
        verifiedOriginalApp: String = ORIGINAL_APP
    ) = AuthAppAvailabilityLaunch.brokered(
        request,
        authorizationAgent,
        verifiedOriginalApp,
        true,
        Span.getInvalid()
    )

    /**
     * Production code calls these entry points from Java. Kotlin call sites bind to the companion
     * object instead, so invoke the static methods that Java callers actually use.
     */
    private fun attachFromJava(intent: Intent, availability: IAuthAppLocalAvailability): Boolean =
        AuthAppLocalHeader::class.java
            .getMethod("attach", Intent::class.java, IAuthAppLocalAvailability::class.java)
            .invoke(null, intent, availability) as Boolean

    private fun loadInitialFromJava(
        webView: WebView,
        destination: String,
        headers: HashMap<String, String>,
        handle: AuthAppLocalHeader?
    ) {
        AuthAppLocalHeader::class.java
            .getMethod(
                "loadInitial",
                WebView::class.java,
                String::class.java,
                HashMap::class.java,
                AuthAppLocalHeader::class.java
            )
            .invoke(null, webView, destination, headers, handle)
    }

    private companion object {
        val BROKER_PACKAGE: String = BrokerData.prodBrokers.first().packageName
        const val ORIGINAL_APP = "com.contoso.original"
        const val DESTINATION = "https://login.microsoftonline.com/common/oauth2/v2.0/authorize"
        const val LOCAL_HEADER = "x-ms-authapp-local"
        const val HEADER_VALUE = "\"user%40contoso.com\""
        const val SUPPORTED_WEBVIEW_VERSION = "149.0.7827.5"
    }
}
