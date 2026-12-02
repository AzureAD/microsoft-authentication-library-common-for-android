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

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** Matches only approved compliance-remediation destinations. */
internal object ComplianceRemediationUrl {
    // TODO: Confirm additional destination hosts for the supported clouds.
    private val supportedHosts: Set<String> = setOf("portal.manage-beta.microsoft.com")

    /** Requires a confirmed host and exactly one unambiguous compliance action. */
    @JvmStatic
    fun isSupported(url: String): Boolean {
        if ('\\' in url) {
            return false
        }
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return false
        }
        val host = uri.host ?: return false
        if (!uri.scheme.equals("browser", ignoreCase = true) ||
            supportedHosts.none { it.equals(host, ignoreCase = true) } ||
            !uri.rawAuthority.equals(host, ignoreCase = true) ||
            uri.rawPath != "/" ||
            uri.rawFragment != null
        ) {
            return false
        }

        val query = uri.rawQuery ?: return false
        var actionCount = 0
        for (parameter in query.split('&')) {
            val parts = parameter.split('=', limit = 2)
            val name = URLDecoder.decode(parts[0], StandardCharsets.UTF_8.name())
            // Do not admit parameter names that could change under another decoding pass.
            if ('%' in name) {
                return false
            }
            if (name == "portalAction") {
                actionCount++
                if (actionCount > 1 || parts.size != 2 ||
                    URLDecoder.decode(parts[1], StandardCharsets.UTF_8.name()) != "Compliance"
                ) {
                    return false
                }
            }
        }
        return actionCount == 1
    }
}
