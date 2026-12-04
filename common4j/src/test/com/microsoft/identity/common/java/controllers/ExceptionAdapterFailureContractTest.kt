// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.controllers

import com.microsoft.identity.common.java.exception.*
import com.microsoft.identity.common.java.providers.microsoft.MicrosoftAuthorizationErrorResponse
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationErrorResponse
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationResult
import com.microsoft.identity.common.java.providers.oauth2.AuthorizationStatus
import com.microsoft.identity.common.java.providers.oauth2.TokenErrorResponse
import com.microsoft.identity.common.java.providers.oauth2.TokenResult
import com.microsoft.identity.common.java.telemetry.CliTelemInfo
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.security.*
import java.security.cert.CertificateException
import java.util.concurrent.ExecutionException

/** Covers domain error mapping, cancellation and retention of transport diagnostics. */
class ExceptionAdapterFailureContractTest {
    @Test
    fun securityFailuresAreMappedToTheirSpecificClientErrorAndPreserveCauses() {
        val cases = listOf(
            CertificateException("synthetic") to ClientException.CERTIFICATE_LOAD_FAILURE,
            KeyStoreException("synthetic") to ClientException.KEYSTORE_NOT_INITIALIZED,
            NoSuchAlgorithmException("synthetic") to ClientException.NO_SUCH_ALGORITHM,
            InvalidAlgorithmParameterException("synthetic") to ClientException.INVALID_ALG_PARAMETER,
            UnrecoverableEntryException("synthetic") to ClientException.INVALID_PROTECTION_PARAMS,
            InvalidKeyException("synthetic") to ClientException.INVALID_KEY
        )
        for ((failure, expected) in cases) {
            val error = ExceptionAdapter.clientExceptionFromException(failure)
            assertEquals(expected, error.errorCode)
            assertSame(failure, error.cause)
            assertEquals(failure.message, error.message)
        }
    }

    @Test
    fun ioFailuresInsideExecutionExceptionsRetainTheUnderlyingCause() {
        val cause = IOException("synthetic transport failure")

        val error = ExceptionAdapter.clientExceptionFromException(ExecutionException(cause))

        assertEquals(ClientException.IO_ERROR, error.errorCode)
        assertSame(cause, error.cause)
    }

    @Test
    fun interruptedOperationsAreNotReportedAsUnknownErrors() {
        val cause = InterruptedException("synthetic")

        val error = ExceptionAdapter.clientExceptionFromException(cause)

        assertEquals(ClientException.INTERRUPTED_OPERATION, error.errorCode)
        assertSame(cause, error.cause)
    }

    @Test
    fun nullPointerFailureRetainsItsMessageAndCause() {
        val cause = NullPointerException("synthetic null")

        val error = ExceptionAdapter.clientExceptionFromException(cause)

        assertEquals(ClientException.NULL_POINTER_ERROR, error.errorCode)
        assertEquals("synthetic null", error.message)
        assertSame(cause, error.cause)
    }

    @Test
    fun outOfMemoryFailureIsMappedWithoutAttemptingARealAllocationFailure() {
        val cause = OutOfMemoryError("synthetic memory pressure")

        val error = ExceptionAdapter.clientExceptionFromException(cause)

        assertEquals(ClientException.OUT_OF_MEMORY, error.errorCode)
        assertSame(cause, error.cause)
    }

    @Test
    fun domainExceptionsArePreservedWhenUnwrappingAsyncResults() {
        val original = ServiceException("synthetic_service_error", "synthetic", null)

        assertSame(original, ExceptionAdapter.baseExceptionFromException(ExecutionException(original)))
    }

    @Test
    fun unknownSecurityFailuresKeepTheOriginalFailureInsteadOfAnUnrelatedCryptoCode() {
        val cause = GeneralSecurityException("synthetic unsupported security failure")

        val error = ExceptionAdapter.clientExceptionFromException(cause)

        assertEquals(ClientException.UNKNOWN_ERROR, error.errorCode)
        assertSame(cause, error.cause)
    }

    @Test
    fun userAndSdkCancellationProduceDifferentDomainExceptions() {
        val response = MicrosoftStsAuthorizationErrorResponse("synthetic_cancel", "synthetic description")

        assertTrue(ExceptionAdapter.exceptionFromAuthorizationResult(
            MicrosoftStsAuthorizationResult(AuthorizationStatus.USER_CANCEL, response), null) is UserCancelException)
        val sdk = ExceptionAdapter.exceptionFromAuthorizationResult(
            MicrosoftStsAuthorizationResult(AuthorizationStatus.SDK_CANCEL, response), null)
        assertTrue(sdk is ClientException)
        assertEquals("synthetic_cancel", sdk.errorCode)
    }

    @Test
    fun missingAuthorizationErrorResponseProducesAnExplicitClientError() {
        val result = MicrosoftStsAuthorizationResult(AuthorizationStatus.FAIL, null as MicrosoftStsAuthorizationErrorResponse?)

        val error = ExceptionAdapter.exceptionFromAuthorizationResult(result, null)

        assertEquals(ClientException.AUTHORIZATION_RESULT_NULL_ERROR_RESPONSE, error.errorCode)
    }

    @Test
    fun deviceRegistrationAndStrongRegistrationRequirementsRemainDistinct() {
        val response = MicrosoftStsAuthorizationErrorResponse(
            MicrosoftAuthorizationErrorResponse.DEVICE_REGISTRATION_NEEDED, "synthetic registration")
        response.upnToWpj = "synthetic@example.test"
        val result = MicrosoftStsAuthorizationResult(AuthorizationStatus.FAIL, response)

        assertTrue(ExceptionAdapter.exceptionFromAuthorizationResult(result, null) is DeviceRegistrationRequiredException)
        response.isTokenProtectionRequired = true
        assertTrue(ExceptionAdapter.exceptionFromAuthorizationResult(result, null) is StrongDeviceRegistrationRequiredException)
    }

    @Test
    fun insufficientRegistrationMapsToItsOwnDomainException() {
        val response = MicrosoftStsAuthorizationErrorResponse(
            MicrosoftAuthorizationErrorResponse.INSUFFICIENT_DEVICE_REGISTRATION, "synthetic upgrade")
        response.upnToWpj = "synthetic@example.test"

        val error = ExceptionAdapter.exceptionFromAuthorizationResult(
            MicrosoftStsAuthorizationResult(AuthorizationStatus.FAIL, response), null)

        assertTrue(error is InsufficientDeviceRegistrationException)
    }

    @Test
    fun tokenFailurePreservesStatusHeadersBodyAndSuberror() {
        val response = TokenErrorResponse().apply {
            error = "invalid_client"
            errorDescription = "synthetic failure"
            subError = "synthetic_suberror"
            statusCode = 401
            responseBody = """{"error":"invalid_client"}"""
            responseHeadersJson = """{"synthetic-header":["synthetic-value"]}"""
        }

        val error = ExceptionAdapter.exceptionFromTokenResult(TokenResult(null, response), null)

        assertEquals(401, error.httpStatusCode)
        assertEquals("synthetic_suberror", error.subErrorCode)
        assertEquals(listOf("synthetic-value"), error.httpResponseHeaders["synthetic-header"])
        assertEquals("invalid_client", error.httpResponseBody["error"])
    }

    @Test
    fun malformedResponseHeadersDoNotLoseTheOriginalOAuthFailure() {
        val response = TokenErrorResponse().apply {
            error = "invalid_client"
            responseHeadersJson = "{"
            responseBody = """{"error":"invalid_client"}"""
        }

        val error = ExceptionAdapter.exceptionFromTokenResult(TokenResult(null, response), null)

        assertEquals("invalid_client", error.errorCode)
    }

    @Test
    fun serverTelemetryIsCopiedOntoTheTokenFailure() {
        val response = TokenErrorResponse().apply { error = "invalid_client" }
        val result = TokenResult(null, response)
        result.cliTelemInfo = CliTelemInfo.fromXMsCliTelemHeader("1,123,456,7.5,synthetic-ring")

        val error = ExceptionAdapter.exceptionFromTokenResult(result, null)

        assertEquals("123", error.cliTelemErrorCode)
        assertEquals("456", error.cliTelemSubErrorCode)
        assertEquals("7.5", error.refreshTokenAge)
        assertEquals("synthetic-ring", error.speRing)
    }
}
