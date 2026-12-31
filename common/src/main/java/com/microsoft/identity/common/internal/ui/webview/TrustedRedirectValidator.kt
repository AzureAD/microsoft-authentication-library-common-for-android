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

import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectory
import java.net.MalformedURLException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL

/** Shared origin checks for WebView redirects. Does not initiate cloud discovery. */
internal object TrustedRedirectValidator {
    /** Returns whether [url] has a supported origin and a validated cloud host. */
    @JvmStatic
    fun isTrusted(url: String): Boolean =
        parseDestination(url)?.let { AzureActiveDirectory.isValidCloudHost(it) } == true

    /** Checks syntax before discovery. Callers must still validate the returned cloud host. */
    fun parseDestination(url: String, allowFragment: Boolean = true): URL? {
        if (!allowFragment && '#' in url) return null
        return try {
            // URI rejects characters such as { } | ^ that WebView accepts in a query. The authority
            // ends before the query and fragment, so only the part preceding them needs strict parsing.
            val uri = URI(url.substringBefore('#').substringBefore('?'))
            val host = uri.host ?: return null
            if (!"https".equals(uri.scheme, ignoreCase = true) || uri.rawUserInfo != null) return null

            // Compare the raw authority as well: a parsed port alone loses empty port delimiters.
            if (uri.rawAuthority != host && uri.rawAuthority != "$host:443") return null
            val parsed = URL(url)
            parsed.takeIf {
                host.equals(it.host, ignoreCase = true) && it.userInfo == null && it.port == uri.port
            }
        } catch (_: URISyntaxException) {
            null
        } catch (_: MalformedURLException) {
            null
        }
    }
}
