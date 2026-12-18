// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.internal.authapp

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.COMPANY_PORTAL_APP_PACKAGE_NAME
import com.microsoft.identity.common.internal.broker.BrokerData
import com.microsoft.identity.common.internal.broker.IBrokerValidator
import com.microsoft.identity.common.java.authapp.AuthAppAvailabilityLaunch
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationRequest
import com.microsoft.identity.common.java.ui.AuthorizationAgent
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URL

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

    private fun helper(
        context: Context,
        validator: IBrokerValidator,
        client: AndroidAuthAppAvailabilityClient,
        consumerEnabled: () -> Boolean
    ) = AuthAppAvailabilityHelper(
        context,
        validator,
        consumerEnabled,
        client,
        Build.VERSION_CODES.O,
        { 100L }
    )

    private fun evaluateOnWorker(
        helper: AuthAppAvailabilityHelper,
        launch: AuthAppAvailabilityLaunch
    ) = runBlocking(Dispatchers.IO) {
        helper.evaluate(launch)
    }

    private fun request() = MicrosoftStsAuthorizationRequest.Builder()
        .setAuthority(URL("https://login.microsoftonline.com/common"))
        .build()

    private fun validSpan(): Span {
        val span = mock(Span::class.java)
        val spanContext = mock(SpanContext::class.java)
        `when`(span.spanContext).thenReturn(spanContext)
        `when`(spanContext.isValid).thenReturn(true)
        return span
    }
}
