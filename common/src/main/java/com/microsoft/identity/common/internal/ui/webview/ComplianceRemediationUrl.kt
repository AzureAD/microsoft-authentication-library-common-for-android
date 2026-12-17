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
package com.microsoft.identity.common.internal.ui.webview

import android.net.Uri
import com.microsoft.identity.common.logging.Logger

/** Recognizes compliance links; the caller applies Broker, flight and main-frame restrictions. */
internal object ComplianceRemediationUrl {
    /*
     * Components of an msauth compliance redirect:
     * msauth://compliance?intuneRedirectUrl=<encoded website URL>.
     * The scheme and host identify the redirect; intuneRedirectUrl supplies
     * the website destination for compliance continuation.
     */
    private const val COMPLIANCE_SCHEME = "msauth"
    private const val COMPLIANCE_HOST = "compliance"
    private const val INTUNE_REDIRECT_URL = "intuneRedirectUrl"

    /** Portal hosts supported for compliance remediation. */
    private val supportedHosts = setOf(
        "portal.manage-dogfood.microsoft.com",
        "portal.manage-selfhost.microsoft.com",
        "portal.manage-beta.microsoft.com",
        "portal.manage.microsoft.com",
        "portal.manage-ppe.microsoft.us",
        "portal.manage.microsoft.us",
        "portal.manage-ppe.microsoftonline.cn",
        "portal.manage.microsoftonline.cn",
        "portal.manage.svc.sovcloud.fr",
    )

    /** Compares only the host without case sensitivity; query names and values remain unchanged. */
    @JvmStatic
    fun isSupported(url: String): Boolean = try {
        val uri = Uri.parse(url)
        val host = uri.host
        supportedHosts.any { it.equals(host, ignoreCase = true) } &&
            uri.getQueryParameter("portalAction") == "Compliance"
    } catch (exception: RuntimeException) {
        val methodTag = "$TAG:isSupported"
        Logger.warn(
            methodTag,
            "Compliance remediation query parsing failed; using existing website handling. " +
                "Exception: ${exception.javaClass.simpleName}",
        )
        false
    }

    /** Matches only the compliance protocol, not other msauth installation or authentication URLs. */
    @JvmStatic
    fun isComplianceRedirect(url: String): Boolean {
        val uri = Uri.parse(url)
        return COMPLIANCE_SCHEME.equals(uri.scheme, ignoreCase = true) &&
            COMPLIANCE_HOST.equals(uri.host, ignoreCase = true)
    }

    /**
     * Builds the website continuation for a recognized compliance redirect.
     *
     * Android query parsing decodes the destination once. Its query remains first; all other outer
     * parameters are appended, preserving collisions and supplied inApp values. No portal-host
     * allowlist is applied here. Only absolute website URLs (HTTP, HTTPS or browser) may be opened.
     * Missing or invalid destinations return null for the caller's authorization error path.
     */
    @JvmStatic
    fun getWebsiteUrl(url: String): String? = try {
        val uri = Uri.parse(url)
        val destination = uri.getQueryParameter(INTUNE_REDIRECT_URL)?.trim().orEmpty()
        val website = Uri.parse(destination)
        if (website.host.isNullOrBlank() ||
            !(website.scheme.equals("https", ignoreCase = true) ||
                website.scheme.equals("http", ignoreCase = true) ||
                website.scheme.equals("browser", ignoreCase = true))
        ) {
            null
        } else {
            val builder = website.normalizeScheme().buildUpon()
            for (name in uri.queryParameterNames) {
                if (name.isNotEmpty() && name != INTUNE_REDIRECT_URL) {
                    for (value in uri.getQueryParameters(name)) {
                        builder.appendQueryParameter(name, value)
                    }
                }
            }
            builder.build().toString()
        }
    } catch (exception: RuntimeException) {
        val methodTag = "$TAG:getWebsiteUrl"
        Logger.warn(methodTag, "Cannot parse compliance website destination: ${exception.javaClass.simpleName}")
        null
    }

    private val TAG = ComplianceRemediationUrl::class.java.simpleName
}
