// Copyright (c) Microsoft Corporation.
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

import android.webkit.WebView
import com.microsoft.identity.common.adal.internal.AuthenticationConstants
import com.microsoft.identity.common.adal.internal.util.StringExtensions
import com.microsoft.identity.common.internal.ui.webview.TrustedRedirectValidator
import com.microsoft.identity.common.java.broker.CommonRefreshTokenCredentialProvider
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.logging.Logger
import io.opentelemetry.api.trace.Span

/**
 * Handler for attaching prt credential header on web view in redirect scenarios.
 */
class ReAttachPrtHeaderHandler private constructor(
    private val webView: WebView,
    private val headers: HashMap<String, String>,
    private val span: Span,
    private val crossCloud: Boolean
) : IChallengeHandler<String, Void> {
    constructor(webView: WebView, headers: HashMap<String, String>, span: Span) :
        this(webView, headers, span, crossCloud = false)

    internal companion object {
        /** Restricts the cross-cloud policy to that flow, leaving WebCP unchanged. */
        @JvmStatic
        fun forCrossCloud(webView: WebView, headers: HashMap<String, String>, span: Span) =
            ReAttachPrtHeaderHandler(webView, headers, span, crossCloud = true)
    }

    private val TAG = ReAttachPrtHeaderHandler::class.java.simpleName

    override fun processChallenge(inputUrl: String): Void? {
        val methodTag = "$TAG:processChallenge"
        val stripCredentialHeaders = crossCloud && CommonFlightsManager.getFlightsProvider()
            .isFlightEnabled(CommonFlight.VALIDATE_CROSS_CLOUD_REDIRECT) &&
            !TrustedRedirectValidator.isTrusted(inputUrl)
        if (crossCloud) {
            span.setAttribute(
                AttributeName.cross_cloud_redirect_credential_header_stripped.name,
                stripCredentialHeaders
            )
        }
        if (stripCredentialHeaders) {
            Logger.warn(
                methodTag,
                "Cross-cloud redirect target did not pass destination checks; " +
                    "loading without credential headers."
            )
            webView.loadUrl(inputUrl, NonceRedirectHandler.withoutCredentialHeaders(headers))
            return null
        }
        Logger.info(methodTag, "Processing challenge to attach prt header.")
        modifyHeadersWithRefreshTokenCredential(inputUrl)
        webView.loadUrl(inputUrl, headers)
        return null
    }

    // Updates the headers by attaching a refresh token credential header.
    // Making it accessible for testing.
    fun modifyHeadersWithRefreshTokenCredential(
        url: String,
    ) {
        val methodTag = "$TAG:modifyHeadersWithRefreshTokenCredential"
        val parameters: Map<String, String> = StringExtensions.getUrlParameters(url)
        val username = parameters["login_hint"]
        if (!username.isNullOrEmpty()) {
            val updatedRefreshTokenCredentialHeader =
                CommonRefreshTokenCredentialProvider.getRefreshTokenCredential(
                    url, username
                )
            if (!updatedRefreshTokenCredentialHeader.isNullOrEmpty()) {
                Logger.info(methodTag, "Attaching refresh token credential in headers.")
                span.setAttribute(AttributeName.is_new_refresh_token_cred_header_attached.name, true)
                headers[AuthenticationConstants.Broker.PRT_RESPONSE_HEADER] =
                    updatedRefreshTokenCredentialHeader
            }
        }
    }
}
