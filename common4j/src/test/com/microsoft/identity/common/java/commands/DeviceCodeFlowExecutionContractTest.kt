// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.commands

import com.microsoft.identity.common.components.MockPlatformComponentsFactory
import com.microsoft.identity.common.java.authorities.Authority
import com.microsoft.identity.common.java.commands.parameters.DeviceCodeFlowCommandParameters
import com.microsoft.identity.common.java.controllers.BaseController
import com.microsoft.identity.common.java.controllers.IControllerFactory
import com.microsoft.identity.common.java.exception.BaseException
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationErrorResponse
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationResponse
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationResult
import com.microsoft.identity.common.java.providers.oauth2.AuthorizationStatus
import com.microsoft.identity.common.java.providers.oauth2.TokenErrorResponse
import com.microsoft.identity.common.java.providers.oauth2.TokenResult
import com.microsoft.identity.common.java.result.AcquireTokenResult
import com.microsoft.identity.common.java.result.ILocalAuthenticationResult
import com.microsoft.identity.common.java.request.SdkType
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.StatusCode
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*

/** Covers both DCF commands without running polling or network requests. */
class DeviceCodeFlowExecutionContractTest {
    private val controller = mock<BaseController>()
    private val factory = mock<IControllerFactory>()
    private val callback = mock<CommandCallback<Any, BaseException>>()
    private val authority = mock<Authority>()
    private val span = mock<Span>()
    private val knownAuthority = mock<Authority.KnownAuthorityResult>()
    private val authResult = MicrosoftStsAuthorizationResult(
        AuthorizationStatus.SUCCESS, MicrosoftStsAuthorizationResponse("synthetic-code", "state", emptyMap()))
    private lateinit var authorityCalls: MockedStatic<Authority>
    private lateinit var telemetry: MockedStatic<OTelUtility>

    @Before
    fun setUp() {
        whenever(factory.getDefaultController()).thenReturn(controller)
        whenever(knownAuthority.known).thenReturn(true)
        authorityCalls = Mockito.mockStatic(Authority::class.java)
        authorityCalls.`when`<Authority.KnownAuthorityResult> {
            Authority.getKnownAuthorityResult(authority)
        }.thenReturn(knownAuthority)
        telemetry = Mockito.mockStatic(OTelUtility::class.java)
        telemetry.`when`<Span> { OTelUtility.createSpanFromParent(any(), anyOrNull()) }.thenReturn(span)
    }

    @After
    fun tearDown() {
        telemetry.close()
        authorityCalls.close()
    }

    @Test
    fun authorizationUsesDefaultControllerAndReturnsSameResult() {
        val parameters = parameters()
        whenever(controller.deviceCodeFlowAuthRequest(parameters)).thenReturn(authResult)

        assertSame(authResult, authCommand(parameters).execute())

        verify(controller).deviceCodeFlowAuthRequest(parameters)
        verify(span).setStatus(StatusCode.OK)
        verify(span).end()
        verifyNoInteractions(callback)
    }

    @Test
    fun unknownAuthorityStopsBeforeControllerNetworkWorkAndEndsSpan() {
        val failure = ClientException("unknown_authority", "synthetic untrusted authority")
        whenever(knownAuthority.known).thenReturn(false)
        whenever(knownAuthority.clientException).thenReturn(failure)

        assertSame(failure, assertThrows(ClientException::class.java) {
            authCommand(parameters()).execute()
        })

        verify(controller, never()).deviceCodeFlowAuthRequest(any())
        verify(span).recordException(failure)
        verify(span).setStatus(StatusCode.ERROR)
        verify(span).end()
    }

    @Test
    fun authorizationControllerFailureIsNotConvertedToAnEmptyResult() {
        val failure = ClientException("network_error", "synthetic transport failure")
        whenever(controller.deviceCodeFlowAuthRequest(any())).thenThrow(failure)

        assertSame(failure, assertThrows(ClientException::class.java) {
            authCommand(parameters()).execute()
        })

        verify(span).recordException(failure)
        verify(span).end()
    }

    @Test
    fun absentAuthorizationResultReturnsNullAndClosesErrorSpan() {
        assertNull(authCommand(parameters()).execute())

        verify(span).setStatus(StatusCode.ERROR, "empty result")
        verify(span).end()
    }

    @Test
    fun authorizationDeclineRetainsServerErrorAndRecordsFailure() {
        val declined = MicrosoftStsAuthorizationResult(AuthorizationStatus.FAIL,
            MicrosoftStsAuthorizationErrorResponse("authorization_declined", "synthetic decline"))
        whenever(controller.deviceCodeFlowAuthRequest(any())).thenReturn(declined)

        assertSame(declined, authCommand(parameters()).execute())

        verify(span).recordException(argThat { this is BaseException && errorCode == "authorization_declined" })
        verify(span).setStatus(StatusCode.ERROR)
        verify(span).end()
    }

    @Test
    fun deviceIdClaimIsDetectedBeforeAuthorizationExecution() {
        val parameters = parameters().toBuilder()
            .claimsRequestJson("""{"access_token":{"deviceid":null}}""").build()
        whenever(controller.deviceCodeFlowAuthRequest(parameters)).thenReturn(authResult)

        assertSame(authResult, authCommand(parameters).execute())

        verify(span).setAttribute(AttributeName.is_device_id_claims_requested.name, true)
        verify(span).end()
    }

    @Test
    fun tokenCommandPassesOriginalAuthorizationAndParametersToController() {
        val parameters = parameters()
        val token = AcquireTokenResult().apply {
            localAuthenticationResult = mock<ILocalAuthenticationResult>()
        }
        whenever(controller.acquireDeviceCodeFlowToken(authResult, parameters)).thenReturn(token)

        assertSame(token, tokenCommand(parameters).execute())

        verify(controller).acquireDeviceCodeFlowToken(same(authResult), same(parameters))
        verify(span).setStatus(StatusCode.OK)
        verify(span).end()
        verifyNoInteractions(callback)
    }

    @Test
    fun tokenControllerFailureIsPropagatedAndSpanIsEnded() {
        val failure = ClientException("network_error", "synthetic token transport failure")
        whenever(controller.acquireDeviceCodeFlowToken(any(), any())).thenThrow(failure)

        assertSame(failure, assertThrows(ClientException::class.java) {
            tokenCommand(parameters()).execute()
        })

        verify(span).recordException(failure)
        verify(span).end()
    }

    @Test
    fun absentTokenResultRemainsNullRatherThanSuccess() {
        assertNull(tokenCommand(parameters()).execute())

        verify(span).setStatus(StatusCode.ERROR, "empty result")
        verify(span).end()
    }

    @Test
    fun authorizationPendingIsReturnedForCallerPollingWithoutRecordingAnException() {
        val pending = tokenError("authorization_pending")
        whenever(controller.acquireDeviceCodeFlowToken(any(), any())).thenReturn(pending)

        assertSame(pending, tokenCommand(parameters()).execute())

        verify(span, never()).recordException(any())
        verify(span).setStatus(StatusCode.ERROR, "empty exception")
        verify(span).end()
    }

    @Test
    fun terminalTokenFailureIsDistinguishedFromAuthorizationPending() {
        val expired = tokenError("expired_token")
        whenever(controller.acquireDeviceCodeFlowToken(any(), any())).thenReturn(expired)

        assertSame(expired, tokenCommand(parameters()).execute())

        verify(span).recordException(argThat { this is BaseException && errorCode == "expired_token" })
        verify(span).setStatus(StatusCode.ERROR)
        verify(span).end()
    }

    private fun tokenError(code: String) = AcquireTokenResult().apply {
        tokenResult = TokenResult(TokenErrorResponse().apply {
            error = code
            errorDescription = "synthetic DCF response"
        })
    }

    private fun parameters() = DeviceCodeFlowCommandParameters.builder()
        .platformComponents(MockPlatformComponentsFactory.getNonFunctionalBuilder().build())
        .authority(authority)
        .clientId("synthetic-client")
        .applicationName("synthetic-app")
        .correlationId("synthetic-correlation")
        .sdkType(SdkType.MSAL)
        .scopes(setOf("User.Read"))
        .build()

    private fun authCommand(parameters: DeviceCodeFlowCommandParameters) =
        DeviceCodeFlowAuthResultCommand(parameters, factory, callback, "synthetic-api")

    private fun tokenCommand(parameters: DeviceCodeFlowCommandParameters) =
        DeviceCodeFlowTokenResultCommand(parameters, authResult, factory, callback, "synthetic-api")
}
