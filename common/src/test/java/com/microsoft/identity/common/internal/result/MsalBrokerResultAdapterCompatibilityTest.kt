// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.result

import android.accounts.AccountManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.*
import com.microsoft.identity.common.internal.broker.BrokerResult
import com.microsoft.identity.common.internal.util.GzipUtil
import com.microsoft.identity.common.java.exception.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** Covers legacy exception formats and malformed broker IPC payloads through public adapters. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class MsalBrokerResultAdapterCompatibilityTest {
    private val adapter = MsalBrokerResultAdapter(false)

    @Test
    fun intuneExceptionRoundTripPreservesPolicyRecoveryContext() {
        val original = IntuneAppProtectionPolicyRequiredException("unauthorized_client", "synthetic policy")
        original.accountUpn = "user@example.test"
        original.accountUserId = "synthetic-local"
        original.tenantId = "synthetic-tenant"
        original.authorityUrl = "https://login.example.test/tenant"
        original.subErrorCode = "protection_policy_required"
        val restored = adapter.getBaseExceptionFromBundle(adapter.bundleFromBaseException(original, "19.0"))
        assertTrue(restored is IntuneAppProtectionPolicyRequiredException)
        restored as IntuneAppProtectionPolicyRequiredException
        assertEquals(original.accountUpn, restored.accountUpn)
        assertEquals(original.accountUserId, restored.accountUserId)
        assertEquals(original.tenantId, restored.tenantId)
        assertEquals(original.authorityUrl, restored.authorityUrl)
        assertEquals(original.subErrorCode, restored.subErrorCode)
    }

    @Test
    fun legacyPolicyErrorWithoutExceptionTypeRestoresIntuneRecoveryFields() {
        val result = brokerResult("unauthorized_client")
            .subErrorCode("protection_policy_required")
            .tenantId("synthetic-tenant").authority("https://login.example.test/tenant")
            .localAccountId("synthetic-local").userName("user@example.test")
            .httpResponseBody("""{"error":"unauthorized_client"}""")
            .httpResponseHeaders("""{"WWW-Authenticate":["synthetic-challenge"]}""")
            .build()
        val error = decode(result) as IntuneAppProtectionPolicyRequiredException
        assertEquals("synthetic-tenant", error.tenantId)
        assertEquals("synthetic-local", error.accountUserId)
        assertEquals("user@example.test", error.accountUpn)
        assertEquals("unauthorized_client", error.httpResponseBody["error"])
        assertEquals(listOf("synthetic-challenge"), error.httpResponseHeaders["WWW-Authenticate"])
    }

    @Test
    fun malformedPolicyHttpBodyDoesNotDiscardPolicyRecoveryContext() {
        val error = decode(brokerResult("unauthorized_client")
            .exceptionType(IntuneAppProtectionPolicyRequiredException.sName)
            .httpResponseBody("not-json").tenantId("synthetic-tenant").build())
        assertTrue(error is IntuneAppProtectionPolicyRequiredException)
        assertEquals("synthetic-tenant", (error as IntuneAppProtectionPolicyRequiredException).tenantId)
    }

    @Test
    fun legacyCancellationAndArgumentErrorsRestoreTheirSpecificTypes() {
        assertTrue(decode(brokerResult(ErrorStrings.USER_CANCELLED).build()) is UserCancelException)
        val argument = decode(brokerResult(ArgumentException.ILLEGAL_ARGUMENT_ERROR_CODE).build())
        assertTrue(argument is ArgumentException)
        assertEquals("synthetic message", argument.message)
    }

    @Test
    fun legacyErrorsWithHttpPayloadAreServiceExceptions() {
        val error = decode(brokerResult("synthetic_service")
            .httpResponseBody("""{"error":"synthetic_service","detail":"synthetic detail"}""")
            .httpResponseHeaders("""{"Retry-After":["5"]}""").build())
        assertTrue(error is ServiceException)
        error as ServiceException
        assertEquals("synthetic detail", error.httpResponseBody["detail"])
        assertEquals(listOf("5"), error.httpResponseHeaders["Retry-After"])
    }

    @Test
    fun malformedServiceBodyStillReturnsTypedServiceError() {
        val error = decode(brokerResult("synthetic_service").exceptionType(ServiceException.sName)
            .httpResponseBody("not-json").build())
        assertTrue(error is ServiceException)
        assertEquals("synthetic_service", error.errorCode)
        assertEquals("synthetic message", error.message)
    }

    @Test
    fun unknownTypedExceptionFallsBackToClientExceptionWithDiagnosticContext() {
        val result = brokerResult("synthetic_client").exceptionType("FutureBrokerException")
            .correlationId("synthetic-correlation").cliTelemErrorCode("123")
            .cliTelemSubErrorCode("456").speRing("synthetic-ring").refreshTokenAge("7").build()
        val error = decode(result)
        assertEquals(ClientException::class.java, error.javaClass)
        assertEquals("synthetic-correlation", error.correlationId)
        assertEquals("123", error.cliTelemErrorCode)
        assertEquals("456", error.cliTelemSubErrorCode)
        assertEquals("synthetic-ring", error.speRing)
        assertEquals("7", error.refreshTokenAge)
    }

    @Test
    fun typedArgumentErrorUsesBrokerRequestOperation() {
        val error = decode(brokerResult("synthetic_argument").exceptionType(ArgumentException.sName).build())
        assertTrue(error is ArgumentException)
        assertEquals(ArgumentException.BROKER_TOKEN_REQUEST_OPERATION_NAME, (error as ArgumentException).operationName)
    }

    @Test
    fun compressionFailureFallsBackToReadableUncompressedBrokerResult() {
        val result = brokerResult("synthetic_fallback").build()
        Mockito.mockStatic(GzipUtil::class.java, Mockito.CALLS_REAL_METHODS).use { gzip ->
            gzip.`when`<ByteArray> { GzipUtil.compressString(org.mockito.kotlin.any()) }
                .thenThrow(IOException("synthetic compression failure"))
            val bundle = adapter.bundleFromBrokerResult(result, "19.0")
            assertNotNull(bundle.getString(BROKER_RESULT_V2))
            assertNull(bundle.getByteArray(BROKER_RESULT_V2_COMPRESSED))
            assertEquals("synthetic_fallback", adapter.brokerResultFromBundle(bundle).errorCode)
        }
    }

    @Test
    fun corruptCompressedResultReportsInvalidBundleWithCause() {
        val bundle = Bundle().apply { putByteArray(BROKER_RESULT_V2_COMPRESSED, byteArrayOf(1, 2, 3)) }
        val error = assertThrows(ClientException::class.java) { adapter.brokerResultFromBundle(bundle) }
        assertEquals(ClientException.INVALID_BROKER_BUNDLE, error.errorCode)
        assertTrue(error.cause is IOException)
    }

    @Test
    fun accountManagerInteractiveIntentIsUnwrappedAndPinnedToBrokerComponent() {
        val request = Bundle().apply {
            putString(BROKER_PACKAGE_NAME, "synthetic.broker")
            putString(BROKER_ACTIVITY_NAME, "synthetic.broker.LoginActivity")
            putString("synthetic-extra", "retained")
        }
        val result = Bundle().apply {
            putParcelable(AccountManager.KEY_INTENT, Intent().putExtras(request))
        }
        val intent = adapter.getIntentForInteractiveRequestFromResultBundle(result, "19.0")
        assertEquals("synthetic.broker", intent.`package`)
        assertEquals("synthetic.broker.LoginActivity", intent.component!!.className)
        assertEquals("retained", intent.getStringExtra("synthetic-extra"))
        assertEquals("19.0", intent.getStringExtra(NEGOTIATED_BP_VERSION_KEY))
    }

    @Test
    fun directInteractiveBundleRejectsEitherMissingComponentField() {
        for (missing in listOf(BROKER_PACKAGE_NAME, BROKER_ACTIVITY_NAME)) {
            val request = Bundle().apply {
                putString(BROKER_PACKAGE_NAME, "synthetic.broker")
                putString(BROKER_ACTIVITY_NAME, "synthetic.broker.LoginActivity")
                remove(missing)
            }
            val error = assertThrows(ClientException::class.java) {
                adapter.getIntentForInteractiveRequestFromResultBundle(request, "19.0")
            }
            assertEquals(ClientException.INVALID_BROKER_BUNDLE, error.errorCode)
        }
    }

    @Test
    fun directInteractiveBundleIsPreservedWithNegotiatedProtocol() {
        val bundle = Bundle().apply {
            putString(BROKER_PACKAGE_NAME, "synthetic.broker")
            putString(BROKER_ACTIVITY_NAME, "synthetic.broker.LoginActivity")
        }
        assertSame(bundle, adapter.extractInteractiveRequestBundleFromResultBundle(bundle))
        assertEquals("1.0", adapter.getIntentForInteractiveRequestFromResultBundle(bundle, "1.0")
            .getStringExtra(NEGOTIATED_BP_VERSION_KEY))
    }

    @Test
    fun unknownPreferredAuthenticationMethodRequiresClientUpdate() {
        val bundle = Bundle().apply { putInt(PREFERRED_AUTH_METHOD_CODE, Int.MAX_VALUE) }
        val error = assertThrows(ClientException::class.java) {
            adapter.getPreferredAuthMethodFromResultBundle(bundle)
        }
        assertEquals(ClientException.CLIENT_UPDATE_REQUIRED, error.errorCode)
        assertTrue(error.cause is NoSuchElementException)
    }

    @Test
    fun missingPreferredAuthenticationMethodPropagatesBrokerError() {
        val bundle = adapter.bundleFromBrokerResult(
            brokerResult("synthetic_preferred_method").exceptionType(ClientException.sName).build(), "19.0")
        val error = assertThrows(ClientException::class.java) {
            adapter.getPreferredAuthMethodFromResultBundle(bundle)
        }
        assertEquals("synthetic_preferred_method", error.errorCode)
    }

    @Test
    fun webAppCompressedPayloadIsDecodedWithoutLosingContent() {
        val payload = """{"synthetic":"web-app-result"}"""
        val bundle = Bundle().apply {
            putByteArray(BROKER_WEB_APPS_SUCCESSFUL_RESULT_COMPRESSED, GzipUtil.compressString(payload))
        }
        assertEquals(payload, adapter.getExecuteWebAppRequestResultFromBundle(bundle))
    }

    @Test
    fun corruptWebAppCompressedPayloadReportsInvalidBundleAndCause() {
        val bundle = Bundle().apply {
            putByteArray(BROKER_WEB_APPS_SUCCESSFUL_RESULT_COMPRESSED, byteArrayOf(1, 2, 3))
        }
        val error = assertThrows(ClientException::class.java) {
            adapter.getExecuteWebAppRequestResultFromBundle(bundle)
        }
        assertEquals(ClientException.INVALID_BROKER_BUNDLE, error.errorCode)
        assertTrue(error.cause is IOException)
    }

    @Test
    fun explicitlyNullWebAppPayloadsReportInvalidBundle() {
        for (key in listOf(BROKER_WEB_APPS_SUCCESSFUL_RESULT_COMPRESSED,
            BROKER_WEB_APPS_SUCCESSFUL_RESULT, BROKER_WEB_APPS_ERROR_RESULT)) {
            val bundle = Bundle().apply {
                if (key == BROKER_WEB_APPS_SUCCESSFUL_RESULT_COMPRESSED) putByteArray(key, null)
                else putString(key, null)
            }
            val error = assertThrows(ClientException::class.java) {
                adapter.getExecuteWebAppRequestResultFromBundle(bundle)
            }
            assertEquals(ClientException.INVALID_BROKER_BUNDLE, error.errorCode)
            assertTrue(error.message!!.contains(key))
        }
    }

    @Test
    fun missingWebAppsContractIsAnInvalidBundle() {
        val error = assertThrows(ClientException::class.java) {
            adapter.getSupportedWebAppsContractFromBundle(Bundle())
        }
        assertEquals(ClientException.INVALID_BROKER_BUNDLE, error.errorCode)
    }

    private fun brokerResult(code: String): BrokerResult.Builder = BrokerResult.Builder()
        .success(false).errorCode(code).errorMessage("synthetic message")

    private fun decode(result: BrokerResult): BaseException =
        adapter.getBaseExceptionFromBundle(adapter.bundleFromBrokerResult(result, "19.0"))
}
