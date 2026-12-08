// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.ui.webview

import android.app.Activity
import android.os.Build
import android.webkit.ClientCertRequest
import android.webkit.WebView
import com.microsoft.identity.common.internal.ui.webview.certbasedauth.AbstractCertBasedAuthChallengeHandler
import com.microsoft.identity.common.internal.ui.webview.certbasedauth.AbstractSmartcardCertBasedAuthChallengeHandler
import com.microsoft.identity.common.internal.ui.webview.certbasedauth.CertBasedAuthFactory
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserProtocolCoordinator
import com.microsoft.identity.common.java.providers.RawAuthorizationResult
import com.microsoft.identity.common.java.ui.webview.authorization.IAuthorizationCompletionCallback
import org.junit.After
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.Principal

/** Exercises certificate selection, replacement, cancellation, and result completion. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class AzureActiveDirectoryWebViewClientCertificateTest {
    private lateinit var factories: MockedConstruction<CertBasedAuthFactory>
    private lateinit var client: AzureActiveDirectoryWebViewClient
    private lateinit var factory: CertBasedAuthFactory
    private val request = mock<ClientCertRequest>()
    private val view = mock<WebView>()
    private val result = RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED)
    private val completion = mock<ISendResultCallback>()

    @Before
    fun setUp() {
        factories = Mockito.mockConstruction(CertBasedAuthFactory::class.java)
        client = AzureActiveDirectoryWebViewClient(
            Robolectric.buildActivity(Activity::class.java).get(),
            mock<IAuthorizationCompletionCallback>(),
            mock<OnPageLoadedCallback>(),
            "msauth://synthetic-client/callback",
            mock<SwitchBrowserProtocolCoordinator>(),
            "synthetic-tenant",
            false
        )
        factory = factories.constructed().single()
    }

    @After
    fun tearDown() {
        factories.close()
    }

    @Test
    fun deviceAuthenticationIssuerCancelsTlsWithoutOpeningCertificateSelection() {
        whenever(request.principals).thenReturn(arrayOf(
            Principal { "CN=Contoso Certificate Authority" },
            Principal { "CN=MS-Organization-Access, DC=contoso" }
        ))

        client.onReceivedClientCertRequest(view, request)

        verify(request).cancel()
        verifyNoInteractions(factory)
    }

    @Test
    fun absentIssuerListAllowsCertificateSelection() {
        client.onReceivedClientCertRequest(view, request)
        val handler = mock<AbstractCertBasedAuthChallengeHandler>()
        selectedHandler(handler)

        verify(handler).processChallenge(request)
        verify(request, never()).cancel()
    }

    @Test
    fun unrelatedIssuerAllowsCertificateSelection() {
        whenever(request.principals).thenReturn(arrayOf(Principal { "CN=Contoso Certificate Authority" }))

        client.onReceivedClientCertRequest(view, request)
        val handler = mock<AbstractCertBasedAuthChallengeHandler>()
        selectedHandler(handler)

        verify(handler).processChallenge(request)
        verify(request, never()).cancel()
    }

    @Test
    fun cancelledCertificateSelectionCancelsTlsRequest() {
        whenever(request.principals).thenReturn(emptyArray())

        client.onReceivedClientCertRequest(view, request)
        selectedHandler(null)

        verify(request).cancel()
    }

    @Test
    fun replacementCleansUpPreviousHandlerBeforeStartingSelection() {
        val previous = mock<AbstractCertBasedAuthChallengeHandler>()
        client.onReceivedClientCertRequest(view, request)
        selectedHandler(previous)
        clearInvocations(factory, previous)
        val nextRequest = mock<ClientCertRequest>()

        client.onReceivedClientCertRequest(view, nextRequest)

        inOrder(previous, factory) {
            verify(previous).cleanUp()
            verify(factory).createCertBasedAuthChallengeHandler(any())
        }
        val replacement = mock<AbstractCertBasedAuthChallengeHandler>()
        selectedHandler(replacement)
        verify(replacement).processChallenge(nextRequest)
        verify(previous, never()).processChallenge(nextRequest)
    }

    @Test
    fun resultWithoutCertificateHandlerCompletesImmediately() {
        client.finalizeBeforeSendingResult(result, completion)

        verify(completion).onResultReady()
        verifyNoInteractions(factory)
    }

    @Test
    fun ordinaryCertificateResultCompletesAfterHandlerFinalization() {
        val handler = mock<AbstractCertBasedAuthChallengeHandler>()
        client.onReceivedClientCertRequest(view, request)
        selectedHandler(handler)

        client.finalizeBeforeSendingResult(result, completion)

        inOrder(handler, completion) {
            verify(handler).emitTelemetryForCertBasedAuthResults(result)
            verify(completion).onResultReady()
        }
    }

    @Test
    fun smartcardResultWaitsForRemovalBeforeCompleting() {
        val handler = mock<AbstractSmartcardCertBasedAuthChallengeHandler<*>>()
        client.onReceivedClientCertRequest(view, request)
        selectedHandler(handler)

        client.finalizeBeforeSendingResult(result, completion)

        val callback = argumentCaptor<ISendResultCallback>()
        inOrder(handler) {
            verify(handler).emitTelemetryForCertBasedAuthResults(result)
            verify(handler).promptSmartcardRemovalForResult(callback.capture())
        }
        assertSame(completion, callback.firstValue)
        verifyNoInteractions(completion)
        callback.firstValue.onResultReady()
        verify(completion).onResultReady()
    }

    @Test
    fun destroyWithoutCertificateSelectionStillReleasesFactory() {
        client.onDestroy()

        verify(factory).onDestroy()
    }

    @Test
    fun destroyReleasesSelectedHandlerBeforeFactory() {
        val handler = mock<AbstractCertBasedAuthChallengeHandler>()
        client.onReceivedClientCertRequest(view, request)
        selectedHandler(handler)

        client.onDestroy()

        inOrder(handler, factory) {
            verify(handler).cleanUp()
            verify(factory).onDestroy()
        }
    }

    private fun selectedHandler(handler: AbstractCertBasedAuthChallengeHandler?) {
        val callback = argumentCaptor<CertBasedAuthFactory.CertBasedAuthChallengeHandlerCallback>()
        verify(factory).createCertBasedAuthChallengeHandler(callback.capture())
        callback.firstValue.onReceived(handler)
    }
}
