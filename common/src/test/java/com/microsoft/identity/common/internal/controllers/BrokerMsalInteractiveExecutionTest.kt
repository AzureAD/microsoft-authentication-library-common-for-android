// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.controllers

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.microsoft.identity.common.PropertyBagUtil
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.*
import com.microsoft.identity.common.components.MockPlatformComponentsFactory
import com.microsoft.identity.common.internal.broker.BrokerActivity
import com.microsoft.identity.common.internal.broker.ipc.BrokerOperationBundle
import com.microsoft.identity.common.internal.broker.ipc.BrokerOperationBundle.Operation.*
import com.microsoft.identity.common.internal.broker.ipc.IIpcStrategy
import com.microsoft.identity.common.internal.commands.parameters.AndroidInteractiveTokenCommandParameters
import com.microsoft.identity.common.internal.result.MsalBrokerResultAdapter
import com.microsoft.identity.common.java.AuthenticationConstants.LocalBroadcasterAliases.RETURN_BROKER_INTERACTIVE_ACQUIRE_TOKEN_RESULT
import com.microsoft.identity.common.java.authorities.Authority
import com.microsoft.identity.common.java.authscheme.BearerAuthenticationSchemeInternal
import com.microsoft.identity.common.java.cache.CacheRecord
import com.microsoft.identity.common.java.commands.parameters.InteractiveTokenCommandParameters
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.java.exception.UnsupportedBrokerException
import com.microsoft.identity.common.java.request.SdkType
import com.microsoft.identity.common.java.providers.oauth2.OpenIdConnectPromptParameter
import com.microsoft.identity.common.java.result.LocalAuthenticationResult
import com.microsoft.identity.common.java.ui.AuthorizationAgent
import com.microsoft.identity.common.java.util.ported.LocalBroadcaster
import com.microsoft.identity.common.java.util.ported.PropertyBag
import com.microsoft.identity.internal.testutils.MockRecords
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URL

/** Exercises interactive broker IPC, activity routing, and the real result-broadcast completion path. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class BrokerMsalInteractiveExecutionTest {
    private val context = spy(ApplicationProvider.getApplicationContext<Context>())
    private val activity = mock<Activity>()
    private val components = MockPlatformComponentsFactory.getNonFunctionalBuilder().build()
    private val strategy = mock<IIpcStrategy>()
    private val authority = mock<Authority>()
    private val adapter = MsalBrokerResultAdapter(false)
    private val launches = mutableListOf<Intent>()
    private val operations = mutableListOf<BrokerOperationBundle>()
    private var interactiveResponse: Bundle? = null
    private lateinit var completion: Bundle
    private lateinit var controller: BrokerMsalController

    @Before
    fun setUp() {
        whenever(authority.authorityURL).thenReturn(URL("https://login.example.test/tenant"))
        whenever(strategy.getType()).thenReturn(IIpcStrategy.Type.CONTENT_PROVIDER)
        whenever(strategy.communicateToBroker(any())).thenAnswer {
            val operation = it.getArgument<BrokerOperationBundle>(0)
            operations += operation
            if (operation.operation == MSAL_HELLO) Bundle().apply {
                putString(NEGOTIATED_BP_VERSION_KEY, "19.0")
            } else interactiveResponse
        }
        interactiveResponse = Bundle().apply {
            putString(BROKER_PACKAGE_NAME, "synthetic.broker")
            putString(BROKER_ACTIVITY_NAME, "synthetic.broker.AuthorizationActivity")
        }
        completion = success()
        doAnswer { invocation ->
            launches += invocation.getArgument<Intent>(0)
            LocalBroadcaster.INSTANCE.broadcast(RETURN_BROKER_INTERACTIVE_ACQUIRE_TOKEN_RESULT,
                PropertyBagUtil.fromBundle(completion))
            null
        }.whenever(context).startActivity(any())
        doAnswer { invocation ->
            launches += invocation.getArgument<Intent>(0)
            LocalBroadcaster.INSTANCE.broadcast(RETURN_BROKER_INTERACTIVE_ACQUIRE_TOKEN_RESULT,
                PropertyBagUtil.fromBundle(completion))
            null
        }.whenever(activity).startActivity(any())
        controller = BrokerMsalController(context, components, "synthetic.broker", listOf(strategy))
    }

    @After
    fun tearDown() {
        LocalBroadcaster.INSTANCE.unregisterCallback(RETURN_BROKER_INTERACTIVE_ACQUIRE_TOKEN_RESULT)
    }

    @Test
    fun contextOnlyInteractiveRequestUsesNewTaskAndReturnsBrokerTokenResult() {
        val result = controller.acquireToken(parameters())

        assertTrue(result.succeeded)
        assertEquals(MockRecords.getMockAccessTokenRecord_AAD().secret,
            result.localAuthenticationResult.accessToken)
        val launcher = launches.single()
        assertEquals(BrokerActivity::class.java.name, launcher.component?.className)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, launcher.flags)
        val brokerIntent = requireNotNull(launcher.getParcelableExtra<Intent>(BrokerActivity.BROKER_INTENT))
        assertEquals("synthetic.broker", brokerIntent.component?.packageName)
        assertEquals("19.0", brokerIntent.getStringExtra(NEGOTIATED_BP_VERSION_KEY))
        assertTrue(brokerIntent.extras?.size() ?: 0 > 3)
        assertEquals(MSAL_GET_INTENT_FOR_INTERACTIVE_REQUEST, operations.last().operation)
    }

    @Test
    fun suppliedActivityHostsInteractiveRequestWithoutStartingANewTask() {
        val parameters = AndroidInteractiveTokenCommandParameters.builder()
            .platformComponents(components).activity(activity).authority(authority)
            .clientId("synthetic-client").redirectUri("msauth://synthetic-client/callback")
            .scopes(mutableSetOf("User.Read")).authenticationScheme(BearerAuthenticationSchemeInternal())
            .requiredBrokerProtocolVersion("19.0").sdkType(SdkType.MSAL)
            .correlationId("4b2a1f2c-4c8f-45db-a203-24fb1a5d48e3")
            .applicationName("synthetic.app").applicationVersion("1.0").sdkVersion("8.0.0")
            .authorizationAgent(AuthorizationAgent.BROWSER)
            .prompt(OpenIdConnectPromptParameter.SELECT_ACCOUNT).build()

        assertTrue(controller.acquireToken(parameters).succeeded)

        assertEquals(0, launches.single().flags)
        verify(activity).startActivity(launches.single())
        verify(context, never()).startActivity(any())
    }

    @Test
    fun brokerInteractiveFailureReachesCallerInsteadOfReturningPartialSuccess() {
        completion = adapter.bundleFromBaseException(
            ClientException("synthetic_interactive_failure", "synthetic failure"), "19.0")

        val failure = assertThrows(ClientException::class.java) {
            controller.acquireToken(parameters())
        }

        assertEquals("synthetic_interactive_failure", failure.errorCode)
        assertEquals(1, launches.size)
    }

    @Test
    fun unsupportedBrokerCompletionUsesUnsupportedBrokerException() {
        completion = adapter.bundleFromBaseException(
            ClientException(ErrorStrings.UNSUPPORTED_BROKER_VERSION_ERROR_CODE, "synthetic unsupported version"),
            "19.0")

        assertThrows(UnsupportedBrokerException::class.java) {
            controller.acquireToken(parameters())
        }

        assertEquals(1, launches.size)
    }

    @Test
    fun missingInteractiveIntentResponseFailsBeforeAnyActivityLaunch() {
        interactiveResponse = null

        val failure = assertThrows(ClientException::class.java) {
            controller.acquireToken(parameters())
        }

        assertEquals(ClientException.INVALID_BROKER_BUNDLE, failure.errorCode)
        assertTrue(launches.isEmpty())
    }

    @Test
    fun interactiveIntentWithoutTargetActivityIsRejectedBeforeLaunch() {
        interactiveResponse?.remove(BROKER_ACTIVITY_NAME)

        val failure = assertThrows(ClientException::class.java) {
            controller.acquireToken(parameters())
        }

        assertEquals(ClientException.INVALID_BROKER_BUNDLE, failure.errorCode)
        assertTrue(launches.isEmpty())
    }

    @Test
    fun accountManagerStyleIntentWrapperIsUnwrappedBeforeActivityLaunch() {
        interactiveResponse = Bundle().apply {
            putParcelable(android.accounts.AccountManager.KEY_INTENT,
                Intent().putExtras(requireNotNull(interactiveResponse)))
        }

        assertTrue(controller.acquireToken(parameters()).succeeded)

        val brokerIntent = requireNotNull(launches.single().getParcelableExtra<Intent>(BrokerActivity.BROKER_INTENT))
        assertEquals("synthetic.broker.AuthorizationActivity", brokerIntent.component?.className)
    }

    @Test
    fun consecutiveInteractiveRequestsDoNotReusePreviousResultFuture() {
        assertTrue(controller.acquireToken(parameters()).succeeded)
        completion = adapter.bundleFromBaseException(
            ClientException("second_request_failure", "synthetic second request"), "19.0")

        val failure = assertThrows(ClientException::class.java) {
            controller.acquireToken(parameters())
        }

        assertEquals("second_request_failure", failure.errorCode)
        assertEquals(2, launches.size)
        assertEquals(2, operations.count { it.operation == MSAL_GET_INTENT_FOR_INTERACTIVE_REQUEST })
    }

    @Test
    fun interactiveBrokerControllerDoesNotAcceptNonBrokerAuthorizationCallbacks() {
        assertThrows(UnsupportedOperationException::class.java) {
            controller.onFinishAuthorizationSession(1, 2, PropertyBag())
        }
    }

    private fun parameters() = InteractiveTokenCommandParameters.builder()
        .platformComponents(components).authority(authority)
        .clientId("synthetic-client").redirectUri("msauth://synthetic-client/callback")
        .scopes(mutableSetOf("User.Read")).authenticationScheme(BearerAuthenticationSchemeInternal())
        .requiredBrokerProtocolVersion("19.0").sdkType(SdkType.MSAL)
        .correlationId("4b2a1f2c-4c8f-45db-a203-24fb1a5d48e3")
        .applicationName("synthetic.app").applicationVersion("1.0").sdkVersion("8.0.0")
        .authorizationAgent(AuthorizationAgent.BROWSER)
        .prompt(OpenIdConnectPromptParameter.SELECT_ACCOUNT).build()

    private fun success(): Bundle {
        val record = CacheRecord.builder().account(MockRecords.getMockAccountRecord_AAD())
            .idToken(MockRecords.getMockIdTokenRecord_AAD())
            .accessToken(MockRecords.getMockAccessTokenRecord_AAD())
            .refreshToken(MockRecords.getMockRefreshTokenRecord_AAD()).build()
        return adapter.bundleFromAuthenticationResult(
            LocalAuthenticationResult(record, listOf(record), SdkType.MSAL, false), "19.0")
    }
}
