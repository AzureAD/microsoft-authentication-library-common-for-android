// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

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
        return try {
            val uri = URI(url)
            val host = uri.host ?: return null
            if (!"https".equals(uri.scheme, ignoreCase = true) || uri.rawUserInfo != null ||
                (!allowFragment && uri.rawFragment != null)
            ) return null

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
