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
import android.os.Build
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class ComplianceRemediationUrlTest {
    @Test
    fun acceptsTheNineInterimHosts() {
        val hosts = listOf(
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
        for (host in hosts) {
            assertTrue(host, ComplianceRemediationUrl.isSupported("browser://$host/?portalAction=Compliance"))
        }
    }

    @Test
    fun matchesHostIgnoringCaseButPreservesQueryCase() {
        assertTrue(ComplianceRemediationUrl.isSupported("BROWSER://PORTAL.MANAGE.MICROSOFT.COM/?portalAction=Compliance"))
        for (query in listOf("portalaction=Compliance", "PortalAction=Compliance", "portalAction=compliance", "portalAction=COMPLIANCE")) {
            assertFalse(query, ComplianceRemediationUrl.isSupported("browser://portal.manage.microsoft.com/?$query"))
        }
    }

    @Test
    fun rejectsHostsOutsideTheExactAllowlist() {
        for (host in listOf(
            "portal.manage.microsoft.com.example.test",
            "sub.portal.manage.microsoft.com",
            "portal.manage.microsoft.de",
            "portal.manage.example.test",
        )) {
            assertFalse(host, ComplianceRemediationUrl.isSupported("browser://$host/?portalAction=Compliance"))
        }
    }

    @Test
    fun parsesActionInsteadOfMatchingSubstrings() {
        for (query in listOf(
            "next=portalAction%3DCompliance",
            "prefixportalAction=Compliance",
            "portalAction=ComplianceExtra",
            "portalAction=",
            "other=Compliance",
            "",
        )) {
            assertFalse(query, ComplianceRemediationUrl.isSupported("browser://portal.manage.microsoft.com/?$query"))
        }
        assertTrue(ComplianceRemediationUrl.isSupported("browser://portal.manage.microsoft.com/?portalAction=%43ompliance"))
        assertFalse(ComplianceRemediationUrl.isSupported("browser://portal.manage.microsoft.com/"))
        assertFalse(ComplianceRemediationUrl.isSupported("browser:opaque?portalAction=Compliance"))
    }

    @Test
    fun doesNotAddPathPortFragmentOrQueryMultiplicityRestrictions() {
        for (url in listOf(
            "browser://portal.manage.microsoft.com?portalAction=Compliance",
            "browser://portal.manage.microsoft.com/continue?portalAction=Compliance",
            "browser://portal.manage.microsoft.com:443/continue?other=1&portalAction=Compliance#remediation",
            "browser://portal.manage.microsoft.com/?portalAction=Compliance&portalAction=Other",
        )) {
            assertTrue(url, ComplianceRemediationUrl.isSupported(url))
        }
    }

    @Test
    fun parsingFailurePreservesExistingHandling() {
        val url = "browser://portal.manage.microsoft.com/?portalAction=Compliance"
        Mockito.mockStatic(Uri::class.java).use { uris ->
            uris.`when`<Uri> { Uri.parse(url) }.thenThrow(IllegalArgumentException("Synthetic parse failure"))
            assertFalse(ComplianceRemediationUrl.isSupported(url))
        }
    }

    @Test
    fun recognizesOnlyTheComplianceProtocolHost() {
        assertTrue(ComplianceRemediationUrl.isComplianceRedirect("MSAUTH://COMPLIANCE?intuneRedirectUrl=x"))
        for (url in listOf("msauth://wpj/", "msauth://compliance.example.test/",
            "msauth://other/compliance", "browser://compliance/", "msauth:compliance")) {
            assertFalse(url, ComplianceRemediationUrl.isComplianceRedirect(url))
        }
    }

    @Test
    fun websiteContinuationPreservesDestinationThenAppendsOuterParameters() {
        val destination = "https://example.test/continue?shared=inner&opaque=a%252Fb&inApp=false#section"
        val url = Uri.Builder().scheme("msauth").authority("compliance")
            .appendQueryParameter("intuneRedirectUrl", destination)
            .appendQueryParameter("shared", "outer")
            .appendQueryParameter("extra", "one + two")
            .appendQueryParameter("extra", "three")
            .appendQueryParameter("inApp", "supplied")
            .build().toString()
        val website = Uri.parse(ComplianceRemediationUrl.getWebsiteUrl(url))

        assertEquals(listOf("inner", "outer"), website.getQueryParameters("shared"))
        assertEquals(listOf("one + two", "three"), website.getQueryParameters("extra"))
        assertEquals(listOf("false", "supplied"), website.getQueryParameters("inApp"))
        assertEquals("a%2Fb", website.getQueryParameter("opaque"))
        assertEquals("section", website.fragment)
        assertFalse(website.queryParameterNames.contains("intuneRedirectUrl"))
    }

    @Test
    fun websiteContinuationDoesNotRequirePortalHostOrComplianceAction() {
        for (destination in listOf("http://example.test/continue", "https://example.test/continue",
            "browser://portal.manage.microsoft.com/continue")) {
            val url = "msauth://compliance?intuneRedirectUrl=${Uri.encode(destination)}"
            assertEquals(destination, ComplianceRemediationUrl.getWebsiteUrl(url))
        }
    }

    @Test
    fun rejectsMissingOrNonWebsiteContinuation() {
        assertNull(ComplianceRemediationUrl.getWebsiteUrl("msauth://compliance"))
        for (destination in listOf("", " ", "/relative", "https://", "javascript:alert(1)",
            "file:///local", "msauth://wpj/")) {
            val url = "msauth://compliance?intuneRedirectUrl=${Uri.encode(destination)}"
            assertNull(destination, ComplianceRemediationUrl.getWebsiteUrl(url))
        }
    }
}
