// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.commands

import com.microsoft.identity.common.java.commands.parameters.DeviceCodeFlowCommandParameters
import com.microsoft.identity.common.java.commands.parameters.InteractiveTokenCommandParameters
import com.microsoft.identity.common.java.commands.parameters.SilentTokenCommandParameters
import com.microsoft.identity.common.java.constants.OAuth2ErrorCode
import com.microsoft.identity.common.java.controllers.BaseController
import com.microsoft.identity.common.java.controllers.IControllerFactory
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.java.exception.UiRequiredException
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationResponse
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationResult
import com.microsoft.identity.common.java.providers.oauth2.TokenErrorResponse
import com.microsoft.identity.common.java.providers.oauth2.TokenResult
import com.microsoft.identity.common.java.result.AcquireTokenResult
import com.microsoft.identity.common.java.result.ILocalAuthenticationResult
import com.microsoft.identity.common.java.util.ported.PropertyBag
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.*
import java.io.IOException
import java.util.Date

/** Covers controller failover, interactive completion, and device-code callback ordering. */
class TokenCommandControllerContractTest {
    private val first = mock<BaseController>()
    private val second = mock<BaseController>()
    private val factory = mock<IControllerFactory>()
    private val callback = mock<CommandCallback<AcquireTokenResult, Exception>>()
    private val silentParameters = mock<SilentTokenCommandParameters>()
    private val interactiveParameters = mock<InteractiveTokenCommandParameters>()
    private val deviceParameters = mock<DeviceCodeFlowCommandParameters>()
    private val deviceCallback = mock<DeviceCodeFlowCommandCallback<AcquireTokenResult, Exception>>()
    private val authorization = mock<MicrosoftStsAuthorizationResult>()
    private val deviceResponse = mock<MicrosoftStsAuthorizationResponse>()

    @Before
    fun setUp() {
        whenever(factory.getAllControllers()).thenReturn(listOf(first, second))
        whenever(factory.getDefaultController()).thenReturn(first)
        whenever(silentParameters.applicationName).thenReturn("synthetic-app")
        whenever(interactiveParameters.applicationName).thenReturn("synthetic-app")
        whenever(deviceParameters.applicationName).thenReturn("synthetic-app")
        whenever(deviceParameters.correlationId).thenReturn("00000000-0000-0000-0000-000000000001")
    }

    @Test
    fun silentSuccessStopsAtFirstControllerAndReturnsItsExactResult() {
        val result = success()
        whenever(first.acquireTokenSilent(silentParameters)).thenReturn(result)

        assertSame(result, silent().execute())

        verify(second, never()).acquireTokenSilent(any())
    }

    @Test
    fun silentInvalidGrantFallsBackToNextController() {
        assertSilentFallback(UiRequiredException(OAuth2ErrorCode.INVALID_GRANT, "synthetic expired token"))
    }

    @Test
    fun silentMissingTokenFallsBackToNextController() {
        assertSilentFallback(ClientException(ErrorStrings.NO_TOKENS_FOUND))
    }

    @Test
    fun silentMissingAccountFallsBackToNextController() {
        assertSilentFallback(ClientException(ErrorStrings.NO_ACCOUNT_FOUND))
    }

    @Test
    fun silentNonRetryableClientFailureDoesNotTryAnotherController() {
        val failure = ClientException("synthetic-invalid-request")
        whenever(first.acquireTokenSilent(silentParameters)).thenThrow(failure)

        assertSame(failure, assertThrows(ClientException::class.java) { silent().execute() })

        verify(second, never()).acquireTokenSilent(any())
    }

    @Test
    fun silentFinalControllerFailurePreservesTheOriginalFallbackReason() {
        val original = UiRequiredException(OAuth2ErrorCode.INVALID_GRANT, "synthetic original failure")
        whenever(first.acquireTokenSilent(silentParameters)).thenThrow(original)
        whenever(second.acquireTokenSilent(silentParameters)).thenThrow(ClientException(ErrorStrings.NO_ACCOUNT_FOUND))

        assertSame(original, assertThrows(UiRequiredException::class.java) { silent().execute() })
    }

    @Test
    fun silentUnexpectedFallbackFailureDoesNotReplaceOriginalDomainException() {
        val original = ClientException(ErrorStrings.NO_TOKENS_FOUND)
        whenever(first.acquireTokenSilent(silentParameters)).thenThrow(original)
        whenever(second.acquireTokenSilent(silentParameters)).thenThrow(IOException("synthetic fallback failure"))

        assertSame(original, assertThrows(ClientException::class.java) { silent().execute() })
    }

    @Test
    fun silentUnexpectedFirstControllerFailureIsPropagatedWithoutFailover() {
        val failure = IOException("synthetic cache IO failure")
        whenever(first.acquireTokenSilent(silentParameters)).thenThrow(failure)

        assertSame(failure, assertThrows(IOException::class.java) { silent().execute() })

        verify(second, never()).acquireTokenSilent(any())
    }

    @Test
    fun silentFailedResultCanFallThroughToSuccessfulController() {
        whenever(first.acquireTokenSilent(silentParameters)).thenReturn(failureResult())
        val result = success()
        whenever(second.acquireTokenSilent(silentParameters)).thenReturn(result)

        assertSame(result, silent().execute())
    }

    @Test
    fun silentExhaustedControllersReturnLastUnsuccessfulResult() {
        whenever(first.acquireTokenSilent(silentParameters)).thenReturn(failureResult())
        val result = failureResult()
        whenever(second.acquireTokenSilent(silentParameters)).thenReturn(result)

        assertSame(result, silent().execute())
    }

    @Test
    fun silentWithoutControllersReturnsNoResult() {
        whenever(factory.getAllControllers()).thenReturn(emptyList())

        assertNull(silent().execute())
    }

    @Test
    fun interactiveUsesDefaultControllerAndRoutesAuthorizationCompletionBackToIt() {
        val result = success()
        whenever(first.acquireToken(interactiveParameters)).thenReturn(result)
        val command = interactive()

        assertSame(result, command.execute())
        val data = PropertyBag()
        command.onFinishAuthorizationSession(101, 202, data)

        inOrder(first) {
            verify(first).acquireToken(interactiveParameters)
            verify(first).onFinishAuthorizationSession(101, 202, data)
        }
        verifyNoInteractions(second)
    }

    @Test
    fun interactiveControllerCanReturnNoResult() {
        assertNull(interactive().execute())
    }

    @Test
    fun interactiveFailedTokenResultIsReturnedToDispatcherForErrorAdaptation() {
        val result = failureResult()
        whenever(first.acquireToken(interactiveParameters)).thenReturn(result)

        assertSame(result, interactive().execute())
    }

    @Test
    fun interactiveControllerFailureIsNotReplaced() {
        val failure = ClientException("synthetic-interactive-failure")
        whenever(first.acquireToken(interactiveParameters)).thenThrow(failure)

        assertSame(failure, assertThrows(ClientException::class.java) { interactive().execute() })
    }

    @Test
    fun deviceCodeCallbackRunsBeforeTokenAcquisitionAndPreservesAuthorizationData() {
        prepareDeviceAuthorization("60")
        val result = success()
        whenever(first.acquireDeviceCodeFlowToken(authorization, deviceParameters)).thenReturn(result)
        val before = System.currentTimeMillis()

        assertSame(result, device().execute())

        val expiry = argumentCaptor<Date>()
        inOrder(first, deviceCallback) {
            verify(first).deviceCodeFlowAuthRequest(deviceParameters)
            verify(deviceCallback).onUserCodeReceived(
                eq("https://verify.example.test"), eq("ABCD-EFGH"), eq("synthetic instructions"), expiry.capture()
            )
            verify(first).acquireDeviceCodeFlowToken(authorization, deviceParameters)
        }
        assertTrue(expiry.firstValue.time >= before + 60000)
        assertTrue(expiry.firstValue.time <= System.currentTimeMillis() + 60000)
    }

    @Test
    fun malformedDeviceCodeExpiryDoesNotPreventCallbackOrTokenAcquisition() {
        prepareDeviceAuthorization("not-a-number")
        val result = success()
        whenever(first.acquireDeviceCodeFlowToken(authorization, deviceParameters)).thenReturn(result)
        val before = System.currentTimeMillis()

        assertSame(result, device().execute())

        val expiry = argumentCaptor<Date>()
        verify(deviceCallback).onUserCodeReceived(any(), any(), any(), expiry.capture())
        assertTrue(expiry.firstValue.time in before..System.currentTimeMillis())
    }

    @Test
    fun deviceCodeNullTokenResultIsReturnedWithoutRetryingAuthorization() {
        prepareDeviceAuthorization("60")

        assertNull(device().execute())

        verify(first).deviceCodeFlowAuthRequest(deviceParameters)
        verify(first).acquireDeviceCodeFlowToken(authorization, deviceParameters)
    }

    @Test
    fun deviceCodeAuthorizationFailureDoesNotNotifyUserOrStartTokenRequest() {
        val failure = ClientException("synthetic-device-authorization-failure")
        whenever(first.deviceCodeFlowAuthRequest(deviceParameters)).thenThrow(failure)

        assertSame(failure, assertThrows(ClientException::class.java) { device().execute() })

        verifyNoInteractions(deviceCallback)
        verify(first, never()).acquireDeviceCodeFlowToken(any(), any())
    }

    @Test
    fun deviceCodeUserCallbackFailurePreventsTokenAcquisition() {
        prepareDeviceAuthorization("60")
        val failure = IllegalStateException("synthetic callback failure")
        doThrow(failure).whenever(deviceCallback).onUserCodeReceived(any(), any(), any(), any())

        assertSame(failure, assertThrows(IllegalStateException::class.java) { device().execute() })

        verify(first, never()).acquireDeviceCodeFlowToken(any(), any())
    }

    @Test
    fun deviceCodeTokenFailureIsPropagatedAfterUserNotification() {
        prepareDeviceAuthorization("60")
        val failure = IOException("synthetic token request failure")
        whenever(first.acquireDeviceCodeFlowToken(authorization, deviceParameters)).thenThrow(failure)

        assertSame(failure, assertThrows(IOException::class.java) { device().execute() })

        verify(deviceCallback).onUserCodeReceived(any(), any(), any(), any())
    }

    @Test
    fun deviceCodePendingResponseIsReturnedToTheCaller() {
        prepareDeviceAuthorization("60")
        val result = failureResult(ErrorStrings.DEVICE_CODE_FLOW_AUTHORIZATION_PENDING_ERROR_CODE)
        whenever(first.acquireDeviceCodeFlowToken(authorization, deviceParameters)).thenReturn(result)

        assertSame(result, device().execute())
    }

    @Test
    fun deviceCodeRejectedTokenResponseIsReturnedToTheCaller() {
        prepareDeviceAuthorization("60")
        val result = failureResult()
        whenever(first.acquireDeviceCodeFlowToken(authorization, deviceParameters)).thenReturn(result)

        assertSame(result, device().execute())
    }

    private fun assertSilentFallback(failure: Exception) {
        val result = success()
        whenever(first.acquireTokenSilent(silentParameters)).thenThrow(failure)
        whenever(second.acquireTokenSilent(silentParameters)).thenReturn(result)

        assertSame(result, silent().execute())

        inOrder(first, second) {
            verify(first).acquireTokenSilent(silentParameters)
            verify(second).acquireTokenSilent(silentParameters)
        }
    }

    private fun prepareDeviceAuthorization(expires: String) {
        whenever(first.deviceCodeFlowAuthRequest(deviceParameters)).thenReturn(authorization)
        whenever(authorization.authorizationResponse).thenReturn(deviceResponse)
        whenever(deviceResponse.expiresIn).thenReturn(expires)
        whenever(deviceResponse.verificationUri).thenReturn("https://verify.example.test")
        whenever(deviceResponse.userCode).thenReturn("ABCD-EFGH")
        whenever(deviceResponse.message).thenReturn("synthetic instructions")
    }

    private fun success(): AcquireTokenResult {
        val local = mock<ILocalAuthenticationResult>()
        whenever(local.isServicedFromCache).thenReturn(true)
        return AcquireTokenResult().apply { localAuthenticationResult = local }
    }

    private fun failureResult(code: String = "synthetic_service_error") = AcquireTokenResult().apply {
        tokenResult = TokenResult(null, TokenErrorResponse().apply {
            error = code
            errorDescription = "synthetic token error"
        })
    }

    private fun silent() = SilentTokenCommand(silentParameters, factory, callback, "synthetic-silent-api")
    private fun interactive() = InteractiveTokenCommand(interactiveParameters, factory, callback, "synthetic-interactive-api")
    private fun device() = DeviceCodeFlowCommand(deviceParameters, factory, deviceCallback, "synthetic-device-api")
}
