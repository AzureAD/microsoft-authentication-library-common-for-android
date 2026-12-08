// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.controllers

import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.*
import com.microsoft.identity.common.components.MockPlatformComponentsFactory
import com.microsoft.identity.common.internal.broker.BrokerRequest
import com.microsoft.identity.common.internal.broker.ipc.BrokerOperationBundle
import com.microsoft.identity.common.internal.broker.ipc.BrokerOperationBundle.Operation.*
import com.microsoft.identity.common.internal.broker.ipc.IIpcStrategy
import com.microsoft.identity.common.internal.request.AuthenticationSchemeTypeAdapter
import com.microsoft.identity.common.internal.result.MsalBrokerResultAdapter
import com.microsoft.identity.common.internal.util.GzipUtil
import com.microsoft.identity.common.java.authorities.Authority
import com.microsoft.identity.common.java.authscheme.BearerAuthenticationSchemeInternal
import com.microsoft.identity.common.java.authscheme.PopAuthenticationSchemeWithClientKeyInternal
import com.microsoft.identity.common.java.cache.CacheRecord
import com.microsoft.identity.common.java.commands.parameters.*
import com.microsoft.identity.common.java.dto.AccountRecord
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.java.exception.UnsupportedBrokerException
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationErrorResponse
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationResult
import com.microsoft.identity.common.java.providers.oauth2.AuthorizationStatus
import com.microsoft.identity.common.java.request.SdkType
import com.microsoft.identity.common.java.util.ObjectMapper
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URL

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class BrokerMsalControllerIpcContractTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val components = MockPlatformComponentsFactory.getNonFunctionalBuilder().build()
    private val strategy = mock<IIpcStrategy>()
    private val adapter = MsalBrokerResultAdapter(false)
    private val authority = mock<Authority>()
    private val requests = mutableListOf<BrokerOperationBundle>()
    private val account = AccountRecord().apply {
        homeAccountId = "uid.utid"
        localAccountId = "object"
        username = "user@example.test"
        environment = "login.example.test"
    }
    private var response: Bundle? = null
    private lateinit var controller: BrokerMsalController

    @Before
    fun setUp() {
        whenever(authority.authorityURL).thenReturn(URL("https://login.example.test/tenant"))
        whenever(strategy.getType()).thenReturn(IIpcStrategy.Type.CONTENT_PROVIDER)
        whenever(strategy.communicateToBroker(any())).thenAnswer {
            val request = it.getArgument<BrokerOperationBundle>(0)
            requests.add(request)
            if (request.operation == MSAL_HELLO) Bundle().apply {
                putString(NEGOTIATED_BP_VERSION_KEY, "19.0")
            } else response
        }
        controller = BrokerMsalController(context, components, "synthetic.broker", listOf(strategy))
    }

    @Test
    fun accountEnumerationRoundTripsAccountAndTargetsSelectedBroker() {
        response = adapter.bundleFromAccounts(listOf(CacheRecord.builder().account(account).build()), "19.0")
        val result = controller.getAccounts(command())
        assertEquals("uid.utid", result.single().account.homeAccountId)
        val request = requests.last()
        assertEquals(MSAL_GET_ACCOUNTS, request.operation)
        assertEquals("synthetic.broker", request.targetBrokerAppPackageName)
        assertEquals("client", request.bundle?.getString(ACCOUNT_CLIENTID_KEY))
    }

    @Test
    fun accountEnumerationRejectsMissingResponse() {
        val error = assertThrows(ClientException::class.java) { controller.getAccounts(command()) }
        assertEquals(ClientException.INVALID_BROKER_BUNDLE, error.errorCode)
    }

    @Test
    fun sharedDeviceCurrentAccountUsesSharedAccountOperation() {
        response = adapter.bundleFromAccounts(listOf(CacheRecord.builder().account(account).build()), "19.0")
        val result = controller.getCurrentAccount(command().toBuilder().isSharedDevice(true).build())
        assertEquals("uid.utid", result.single().account.homeAccountId)
        assertEquals(MSAL_GET_CURRENT_ACCOUNT_IN_SHARED_DEVICE, requests.last().operation)
    }

    @Test
    fun privateDeviceCurrentAccountUsesNormalEnumeration() {
        response = adapter.bundleFromAccounts(emptyList(), "19.0")
        assertTrue(controller.getCurrentAccount(command()).isEmpty())
        assertEquals(MSAL_GET_ACCOUNTS, requests.last().operation)
    }

    @Test
    fun sharedCurrentAccountRejectsMissingResponse() {
        assertThrows(ClientException::class.java) {
            controller.getCurrentAccount(command().toBuilder().isSharedDevice(true).build())
        }
    }

    @Test
    fun removeAccountPreservesPartitionAndAcceptsLegacyNullSuccess() {
        assertTrue(controller.removeAccount(removal()))
        assertEquals(MSAL_REMOVE_ACCOUNT, requests.last().operation)
        assertEquals("uid.utid", requests.last().bundle?.getString(ACCOUNT_HOME_ACCOUNT_ID))
        assertEquals("login.example.test", requests.last().bundle?.getString(ENVIRONMENT))
    }

    @Test
    fun removeAccountPropagatesBrokerFailure() {
        response = failure("synthetic_remove_failure")
        val error = assertThrows(ClientException::class.java) { controller.removeAccount(removal()) }
        assertEquals("synthetic_remove_failure", error.errorCode)
    }

    @Test
    fun sharedDeviceRemovalUsesGlobalSignOutRatherThanIndividualAccountRemoval() {
        assertTrue(controller.removeCurrentAccount(removal().toBuilder().isSharedDevice(true).build()))
        assertEquals(MSAL_SIGN_OUT_FROM_SHARED_DEVICE, requests.last().operation)
        assertFalse(requests.last().bundle!!.containsKey(ACCOUNT_HOME_ACCOUNT_ID))
    }

    @Test
    fun privateDeviceRemovalUsesIndividualAccountRemoval() {
        assertTrue(controller.removeCurrentAccount(removal()))
        assertEquals(MSAL_REMOVE_ACCOUNT, requests.last().operation)
    }

    @Test
    fun deviceModeUsesDirectOperationWithoutHello() {
        response = adapter.bundleFromDeviceMode(true)
        assertTrue(controller.getDeviceMode(command()))
        assertEquals(listOf(MSAL_GET_DEVICE_MODE), requests.map { it.operation })
    }

    @Test
    fun missingDeviceModeResponseIsAnErrorRatherThanPrivateMode() {
        assertThrows(ClientException::class.java) { controller.getDeviceMode(command()) }
    }

    @Test
    fun silentRequestPreservesRequestMetadataAndPropagatesBrokerError() {
        response = failure("synthetic_silent_failure")
        val error = assertThrows(ClientException::class.java) { controller.acquireTokenSilent(silent()) }
        assertEquals("synthetic_silent_failure", error.errorCode)
        val request = requests.last()
        assertEquals(MSAL_ACQUIRE_TOKEN_SILENT, request.operation)
        val decoded = decode(request.bundle!!)
        assertEquals("uid.utid", decoded.homeAccountId)
        assertEquals("User.Read", decoded.scope)
        assertEquals("correlation", decoded.correlationId)
    }

    @Test
    fun missingSilentResponseIsRejected() {
        val error = assertThrows(ClientException::class.java) { controller.acquireTokenSilent(silent()) }
        assertEquals(ClientException.INVALID_BROKER_BUNDLE, error.errorCode)
    }

    @Test
    fun clientKeyPopRequiresSupportingProtocolBeforeAnyIpc() {
        val parameters = silent().toBuilder()
            .authenticationScheme(mock<PopAuthenticationSchemeWithClientKeyInternal>())
            .requiredBrokerProtocolVersion("10.0").build()
        val error = assertThrows(ClientException::class.java) { controller.acquireTokenSilent(parameters) }
        assertEquals(ClientException.AUTH_SCHEME_NOT_SUPPORTED, error.errorCode)
        verify(strategy, never()).communicateToBroker(any())
    }

    @Test
    fun nestedApplicationRequiresSupportingProtocolBeforeAnyIpc() {
        val parameters = nested().toBuilder().requiredBrokerProtocolVersion("14.0").build()
        val error = assertThrows(ClientException::class.java) { controller.acquireTokenSilent(parameters) }
        assertEquals(ClientException.NESTED_APP_AUTH_NOT_SUPPORTED, error.errorCode)
        verify(strategy, never()).communicateToBroker(any())
    }

    @Test
    fun nestedApplicationRequiresBothChildIdentifiers() {
        for (parameters in listOf(
            nested().toBuilder().childClientId(null).build(),
            nested().toBuilder().childRedirectUri(null).build()
        )) {
            val error = assertThrows(ClientException::class.java) { controller.acquireTokenSilent(parameters) }
            assertEquals(ClientException.NESTED_APP_INVALID_PARAMETERS, error.errorCode)
        }
        verify(strategy, never()).communicateToBroker(any())
    }

    @Test
    fun nestedApplicationRejectsNonOneAuthCallerBeforeIpc() {
        val error = assertThrows(ClientException::class.java) {
            controller.acquireTokenSilent(nested().toBuilder().sdkType(SdkType.MSAL).build())
        }
        assertEquals(ClientException.NESTED_APP_INVALID_PARAMETERS, error.errorCode)
        verify(strategy, never()).communicateToBroker(any())
    }

    @Test
    fun supportedNestedApplicationReachesBrokerWithoutLosingChildIdentifiers() {
        response = failure("synthetic_nested_failure")
        assertThrows(ClientException::class.java) { controller.acquireTokenSilent(nested()) }
        val request = decode(requests.last().bundle!!)
        assertEquals("child-client", request.childClientId)
        assertEquals("msauth://child/redirect", request.childRedirectUri)
    }

    @Test
    fun unsupportedBrokerResponseIsNotReportedAsAnOrdinaryTokenFailure() {
        response = failure(ErrorStrings.UNSUPPORTED_BROKER_VERSION_ERROR_CODE)
        assertThrows(UnsupportedBrokerException::class.java) { controller.acquireTokenSilent(silent()) }
    }

    @Test
    fun deviceCodeAuthorizationResponseIsDeserializedWithoutPolling() {
        val authorization = MicrosoftStsAuthorizationResult(
            AuthorizationStatus.FAIL,
            MicrosoftStsAuthorizationErrorResponse("authorization_declined", "synthetic decline")
        )
        response = Bundle().apply {
            putString(BROKER_DCF_AUTH_RESULT, ObjectMapper.serializeObjectToJsonString(authorization))
        }
        val result = controller.deviceCodeFlowAuthRequest(deviceCode())
        assertEquals(AuthorizationStatus.FAIL, result.authorizationStatus)
        assertEquals("authorization_declined", result.authorizationErrorResponse.error)
        assertEquals(MSAL_FETCH_DCF_AUTH_RESULT, requests.last().operation)
    }

    @Test
    fun missingDeviceCodeAuthorizationResponseIsRejected() {
        assertThrows(ClientException::class.java) { controller.deviceCodeFlowAuthRequest(deviceCode()) }
    }

    @Test
    fun deviceCodeTerminalFailurePropagatesWithoutPolling() {
        response = failure(ErrorStrings.DEVICE_CODE_FLOW_EXPIRED_TOKEN_ERROR_CODE)
        val authorization = MicrosoftStsAuthorizationResult(
            AuthorizationStatus.FAIL,
            MicrosoftStsAuthorizationErrorResponse("authorization_pending", "synthetic pending")
        )
        val error = assertThrows(ClientException::class.java) {
            controller.acquireDeviceCodeFlowToken(authorization, deviceCode())
        }
        assertEquals(ErrorStrings.DEVICE_CODE_FLOW_EXPIRED_TOKEN_ERROR_CODE, error.errorCode)
        assertEquals(1, requests.count { it.operation == MSAL_ACQUIRE_TOKEN_DCF })
    }

    private fun command() = CommandParameters.builder().platformComponents(components)
        .clientId("client").redirectUri("msauth://test/redirect")
        .requiredBrokerProtocolVersion("19.0").build()

    private fun removal() = RemoveAccountCommandParameters.builder().platformComponents(components)
        .clientId("client").account(account).requiredBrokerProtocolVersion("19.0").build()

    private fun silent() = SilentTokenCommandParameters.builder().platformComponents(components)
        .authority(authority).clientId("client").redirectUri("msauth://test/redirect")
        .account(account).scopes(setOf("User.Read"))
        .authenticationScheme(BearerAuthenticationSchemeInternal()).sdkType(SdkType.MSAL)
        .applicationName("test.app").applicationVersion("1.0").sdkVersion("9.0")
        .correlationId("correlation").requiredBrokerProtocolVersion("19.0").build()

    private fun nested() = silent().toBuilder().childClientId("child-client")
        .childRedirectUri("msauth://child/redirect").sdkType(SdkType.MSAL_CPP).build()

    private fun deviceCode() = DeviceCodeFlowCommandParameters.builder().platformComponents(components)
        .authority(authority).clientId("client").redirectUri("msauth://test/redirect")
        .scopes(setOf("User.Read")).authenticationScheme(BearerAuthenticationSchemeInternal())
        .sdkType(SdkType.MSAL).applicationName("test.app").applicationVersion("1.0")
        .sdkVersion("9.0").correlationId("correlation").requiredBrokerProtocolVersion("19.0").build()

    private fun failure(code: String): Bundle =
        adapter.bundleFromBaseException(ClientException(code, "synthetic failure"), "1.0")

    private fun decode(bundle: Bundle): BrokerRequest {
        val compressed = bundle.getByteArray(BROKER_REQUEST_V2_COMPRESSED)
        val json = if (compressed == null) bundle.getString(BROKER_REQUEST_V2)
            else GzipUtil.decompressBytesToString(compressed)
        return AuthenticationSchemeTypeAdapter.getGsonInstance().fromJson(json, BrokerRequest::class.java)
    }
}
