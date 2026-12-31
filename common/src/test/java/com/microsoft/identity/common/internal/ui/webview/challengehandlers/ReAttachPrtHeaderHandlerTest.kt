// All rights reserved.
//
// This code is licensed under the MIT License.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files(the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and / or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions :
//
// The above copyright notice and this permission notice shall be included in
// all copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
// THE SOFTWARE.
package com.microsoft.identity.common.internal.ui.webview.challengehandlers

import android.app.Activity
import android.webkit.WebView
import com.microsoft.identity.common.adal.internal.AuthenticationConstants
import com.microsoft.identity.common.internal.ui.webview.AzureActiveDirectoryWebViewClient
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserProtocolCoordinator
import com.microsoft.identity.common.java.AuthenticationConstants.AAD.AUTHORIZATION
import com.microsoft.identity.common.java.broker.CommonRefreshTokenCredentialProvider
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectory
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectoryCloud
import com.microsoft.identity.common.java.ui.webview.authorization.IAuthorizationCompletionCallback
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.opentelemetry.api.trace.Span
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReAttachPrtHeaderHandlerTest {

    private lateinit var webView: WebView
    private lateinit var headers: HashMap<String, String>
    private lateinit var span: Span
    private lateinit var reAttachPrtHeaderHandler: ReAttachPrtHeaderHandler

    @Before
    fun setUp() {
        webView = mock(WebView::class.java)
        headers = HashMap()
        span = mock(Span::class.java)
        reAttachPrtHeaderHandler = ReAttachPrtHeaderHandler(webView, headers, span)
    }

    @Test
    fun `cross cloud continuation filters headers independently of nonce rollback`() {
        val host = "cloud.example.test"
        AzureActiveDirectory.putCloud(host, AzureActiveDirectoryCloud(host, host, listOf(host)))
        headers[AuthenticationConstants.Broker.PRT_RESPONSE_HEADER] = "sample"
        headers[AUTHORIZATION] = "Bearer sample"
        headers["Accept"] = "text/html"
        val provider = CommonFlightsManager.getFlightsProvider()
        mockkObject(provider)
        every { provider.isFlightEnabled(CommonFlight.VALIDATE_NONCE_REDIRECT) } returns false
        val handler = ReAttachPrtHeaderHandler.forCrossCloud(webView, headers, span)
        val url = "https://$host:8443/common"
        handler.processChallenge(url)
        verify(webView).loadUrl(url, mapOf("Accept" to "text/html"))
        verify(span).setAttribute(AttributeName.cross_cloud_redirect_credential_header_stripped.name, true)
        assertEquals("sample", headers[AuthenticationConstants.Broker.PRT_RESPONSE_HEADER])
        assertEquals("Bearer sample", headers[AUTHORIZATION])
        val allowed = "https://$host:443/common"
        handler.processChallenge(allowed)
        verify(webView).loadUrl(allowed, headers)
        verify(span).setAttribute(AttributeName.cross_cloud_redirect_credential_header_stripped.name, false)
    }

    @Test
    fun `cross cloud header telemetry is false on rollback and absent from other flows`() {
        val attribute = AttributeName.cross_cloud_redirect_credential_header_stripped.name
        val url = "https://cloud.example.test:8443/common"
        reAttachPrtHeaderHandler.processChallenge(url)
        verify(span, never()).setAttribute(eq(attribute), anyBoolean())

        val provider = CommonFlightsManager.getFlightsProvider()
        mockkObject(provider)
        every { provider.isFlightEnabled(CommonFlight.VALIDATE_CROSS_CLOUD_REDIRECT) } returns false
        ReAttachPrtHeaderHandler.forCrossCloud(webView, headers, span).processChallenge(url)
        verify(span).setAttribute(attribute, false)
    }

    @Test
    fun `cross cloud destination without a path is still filtered`() {
        val host = "cloud.example.test"
        val start = "start.example.test"
        for (cloud in listOf(start, host)) {
            AzureActiveDirectory.putCloud(cloud, AzureActiveDirectoryCloud(cloud, cloud, listOf(cloud)))
        }
        val client = newWebViewClient()
        headers[AuthenticationConstants.Broker.PRT_RESPONSE_HEADER] = "sample"
        headers["Accept"] = "text/html"
        client.setRequestHeaders(headers)
        client.setRequestUrl("https://$start/organizations/authorize")

        for (url in listOf("https://$host:8443", "https://$host:8443/")) {
            assertTrue(url, client.shouldOverrideUrlLoading(webView, url))
            verify(webView).loadUrl(url, mapOf("Accept" to "text/html"))
        }
    }

    @Test
    fun `alias of the starting cloud is not a cross cloud redirect`() {
        val preferred = "preferred.alias.example.test"
        val alias = "other.alias.example.test"
        val cloud = AzureActiveDirectoryCloud(preferred, preferred, listOf(preferred, alias))
        AzureActiveDirectory.putCloud(preferred, cloud)
        AzureActiveDirectory.putCloud(alias, cloud)
        val client = newWebViewClient()
        client.setRequestHeaders(headers)
        client.setRequestUrl("https://$preferred/organizations/authorize")

        assertFalse(client.shouldOverrideUrlLoading(webView, "https://$alias/organizations/authorize"))
        verify(webView, never()).loadUrl(anyString(), anyMap())
    }

    @Test
    fun `cross cloud rollback preserves trusted navigation and leaves nonce policy active`() {
        val host = "cloud.example.test"
        val start = "start.example.test"
        for (cloud in listOf(start, host)) {
            AzureActiveDirectory.putCloud(cloud, AzureActiveDirectoryCloud(cloud, cloud, listOf(cloud)))
        }
        val client = newWebViewClient()
        headers[AuthenticationConstants.Broker.PRT_RESPONSE_HEADER] = "sample"
        client.setRequestHeaders(headers)
        client.setRequestUrl("https://$start/organizations/authorize")
        val url = "https://$host:8443/organizations/authorize"
        assertTrue(client.shouldOverrideUrlLoading(webView, url))
        verify(webView).loadUrl(url, emptyMap())

        val provider = CommonFlightsManager.getFlightsProvider()
        mockkObject(provider)
        every { provider.isFlightEnabled(CommonFlight.VALIDATE_CROSS_CLOUD_REDIRECT) } returns false
        val allowed = "https://$host/organizations/authorize"
        assertTrue(client.shouldOverrideUrlLoading(webView, allowed))
        verify(webView).loadUrl(allowed, headers)
        assertTrue(client.shouldOverrideUrlLoading(webView, url))
        verify(webView).loadUrl(url, headers)
        assertFalse(NonceRedirectHandler.shouldForwardCredentialHeaders(url))
    }

    @Test
    fun `cross cloud destination that fails validation does not fall through to WebCP authorize`() {
        val host = "cloud.example.test"
        val start = "start.example.test"
        for (cloud in listOf(start, host)) {
            AzureActiveDirectory.putCloud(cloud, AzureActiveDirectoryCloud(cloud, cloud, listOf(cloud)))
        }
        val client = newWebViewClient()
        AzureActiveDirectoryWebViewClient::class.java.getDeclaredField("mInWebCpFlow").apply {
            isAccessible = true
            setBoolean(client, true)
        }
        headers[AuthenticationConstants.Broker.PRT_RESPONSE_HEADER] = "sample"
        headers["Accept"] = "text/html"
        client.setRequestHeaders(headers)
        client.setRequestUrl("https://$start/organizations/authorize")
        val pathAndQuery =
            "/organizations/authorize?client_id=${AuthenticationConstants.Broker.WEBCP_CLIENT_ID}"

        for (authority in listOf("$host:8443", "user@$host")) {
            val url = "https://$authority$pathAndQuery"
            assertTrue(url, client.shouldOverrideUrlLoading(webView, url))
            verify(webView).loadUrl(url, mapOf("Accept" to "text/html"))
        }

        val allowed = "https://$host$pathAndQuery"
        assertTrue(client.shouldOverrideUrlLoading(webView, allowed))
        verify(webView).loadUrl(allowed, headers)
    }

    private fun newWebViewClient() = AzureActiveDirectoryWebViewClient(
        Robolectric.buildActivity(Activity::class.java).get(),
        mock(IAuthorizationCompletionCallback::class.java),
        {},
        "msauth://synthetic.app/redirect",
        mock(SwitchBrowserProtocolCoordinator::class.java),
        null,
        false
    )

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `testProcessChallenge success`() {
        val testUrl = "https://example.com?login_hint=testuser"
        reAttachPrtHeaderHandler.processChallenge(testUrl)
        verify(webView).loadUrl(eq(testUrl), eq(headers))
    }

    @Test
    fun `testProcessChallenge when exception is thrown`() {
        val testUrl = "https://example.com?login_hint=testuser"

        mockkObject(CommonRefreshTokenCredentialProvider)
        every {
            CommonRefreshTokenCredentialProvider.getRefreshTokenCredential(
                testUrl,
                "testuser"
            )
        } throws Exception()

        try {
            reAttachPrtHeaderHandler.processChallenge(testUrl)
        } catch (e: Exception) {
            verify(webView, never()).loadUrl(eq(testUrl), eq(headers))
        }
    }

    @Test
    fun `modifyHeadersWithRefreshTokenCredential should update headers when prt is available`() {
        val url = "https://login.microsoftonline.com?login_hint=testuser"
        val username = "testuser"
        val refreshTokenCredential = "refreshTokenCredential"

        mockkObject(CommonRefreshTokenCredentialProvider)
        every {
            CommonRefreshTokenCredentialProvider.getRefreshTokenCredential(
                url,
                username
            )
        } returns refreshTokenCredential

        // Call the method
        reAttachPrtHeaderHandler.modifyHeadersWithRefreshTokenCredential(url)
        verify(span).setAttribute(
            AttributeName.is_new_refresh_token_cred_header_attached.name,
            true
        )
        unmockkAll()
    }

    @Test
    fun `modifyHeadersWithRefreshTokenCredential should not update headers when login_hint is missing`() {
        val url = "https://login.microsoftonline.com"
        reAttachPrtHeaderHandler.modifyHeadersWithRefreshTokenCredential(url)
        verify(span, never()).setAttribute(
            AttributeName.is_new_refresh_token_cred_header_attached.name,
            true
        )
    }

    @Test
    fun `modifyHeadersWithRefreshTokenCredential null refresh token credential`() {
        val url = "https://login.microsoftonline.com?login_hint=testuser"
        reAttachPrtHeaderHandler.modifyHeadersWithRefreshTokenCredential(url)
        verify(span, never()).setAttribute(
            AttributeName.is_new_refresh_token_cred_header_attached.name,
            true
        )
    }
}
