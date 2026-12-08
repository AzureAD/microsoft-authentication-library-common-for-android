// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.ui.webview

import android.app.Activity
import android.content.Intent
import android.os.Build
import com.microsoft.identity.common.internal.providers.oauth2.AuthorizationActivityFactory
import com.microsoft.identity.common.internal.providers.oauth2.AuthorizationActivityParameters
import com.microsoft.identity.common.java.AuthenticationConstants.UIRequest.BROWSER_FLOW
import com.microsoft.identity.common.java.providers.RawAuthorizationResult
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.*
import com.microsoft.identity.common.java.providers.oauth2.AuthorizationStatus
import com.microsoft.identity.common.java.ui.AuthorizationAgent
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URI
import java.util.concurrent.TimeUnit

/** Covers real embedded authorization intent assembly and future completion. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class EmbeddedAuthorizationExecutionTest {
    private val host = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = spy(host.get())
    private val request = mock<MicrosoftStsAuthorizationRequest>()
    private val oauth = mock<MicrosoftStsOAuth2Strategy>()
    private val parameters = mutableListOf<AuthorizationActivityParameters>()
    private lateinit var factory: MockedStatic<AuthorizationActivityFactory>
    private val strategy = EmbeddedWebViewAuthorizationStrategy<MicrosoftStsOAuth2Strategy, MicrosoftStsAuthorizationRequest>(
        activity.applicationContext, activity, null)

    @Before
    fun setUp() {
        whenever(request.authorizationRequestAsHttpRequest).thenReturn(URI("https://login.example.test/authorize"))
        whenever(request.redirectUri).thenReturn("msauth://synthetic/callback")
        whenever(request.requestHeaders).thenReturn(hashMapOf("synthetic-header" to "value"))
        whenever(request.libraryName).thenReturn("synthetic-library")
        whenever(request.libraryVersion).thenReturn("1.2.3")
        whenever(request.utid).thenReturn("synthetic-tenant")
        whenever(request.isWebViewZoomEnabled).thenReturn(true)
        whenever(oauth.authorizationResultFactory).thenReturn(MicrosoftStsAuthorizationResultFactory())
        factory = Mockito.mockStatic(AuthorizationActivityFactory::class.java)
        factory.`when`<Intent> { AuthorizationActivityFactory.getAuthorizationActivityIntent(any()) }
            .thenAnswer {
                parameters += it.getArgument<AuthorizationActivityParameters>(0)
                Intent("synthetic.EMBEDDED_AUTH")
            }
    }

    @After
    fun tearDown() {
        factory.close()
        host.pause().stop().destroy()
    }

    @Test
    fun requestPreservesRedirectHeadersLibraryMetadataAndZoomSettings() {
        val future = strategy.requestAuthorization(request, oauth)
        val value = parameters.single()
        assertEquals(AuthorizationAgent.WEBVIEW, value.authorizationAgent)
        assertEquals(request.authorizationRequestAsHttpRequest.toString(), value.requestUrl)
        assertEquals(request.redirectUri, value.redirectUri)
        assertEquals(request.requestHeaders, value.requestHeader)
        assertEquals("synthetic-library", value.sourceLibraryName)
        assertEquals("1.2.3", value.sourceLibraryVersion)
        assertEquals("synthetic-tenant", value.utid)
        assertTrue(value.webViewZoomEnabled)
        assertFalse(value.webViewZoomControlsEnabled)
        assertNull(value.authIntent)
        assertFalse(future.isDone)
        verify(activity).startActivity(any())
    }

    @Test
    fun nestedRequestUsesHubRedirectInsteadOfChildRedirect() {
        whenever(request.brkRedirectUri).thenReturn("msauth://synthetic-hub/callback")
        strategy.requestAuthorization(request, oauth)
        assertEquals("msauth://synthetic-hub/callback", parameters.single().redirectUri)
    }

    @Test
    fun cancellationCompletesPendingAuthorizationFuture() {
        val future = strategy.requestAuthorization(request, oauth)
        strategy.completeAuthorization(BROWSER_FLOW,
            RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED))
        assertEquals(AuthorizationStatus.USER_CANCEL, future.get(1, TimeUnit.SECONDS).authorizationStatus)
    }

    @Test
    fun unrelatedRequestCodeDoesNotCompleteAuthorization() {
        val future = strategy.requestAuthorization(request, oauth)
        strategy.completeAuthorization(-99,
            RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED))
        assertFalse(future.isDone)
    }

    @Test
    fun staleCancellationBeforeRequestDoesNotPreventLaterAuthorization() {
        strategy.completeAuthorization(BROWSER_FLOW,
            RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED))
        val future = strategy.requestAuthorization(request, oauth)
        assertFalse(future.isDone)
    }
}
