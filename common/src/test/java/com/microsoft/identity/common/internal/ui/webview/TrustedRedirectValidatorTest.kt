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
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectoryCloud
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrustedRedirectValidatorTest {
    private val host = "redirect.example.test"

    @Before
    fun setUp() {
        AzureActiveDirectory.putCloud(host, AzureActiveDirectoryCloud(host, host, listOf(host)))
    }

    @Test
    fun `validated default HTTPS origins preserve paths queries and navigation fragments`() {
        assertTrue(TrustedRedirectValidator.isTrusted("https://$host/path?q=one%20two"))
        assertTrue(TrustedRedirectValidator.isTrusted("HTTPS://$host:443/path#section"))
    }

    @Test
    fun `unencoded query characters do not affect origin validation`() {
        listOf(
            "https://$host/path?state={\"a\":[1|2]}^", "https://$host?state={a}", "https://$host/path?next=a\\@b"
        ).forEach {
            assertTrue(it, TrustedRedirectValidator.isTrusted(it))
            assertNotNull(it, TrustedRedirectValidator.parseDestination(it, allowFragment = false))
        }
        listOf(
            "http://$host?q={a}", "https://user@$host?q={a}", "https://$host:8443?q={a}",
            "https://docs.example.test\\@$host?q={a}", "https://unknown.invalid?next=https://$host/{a}",
            "https://unknown.invalid?@$host/", "https://unknown.invalid#@$host/", "https://?q=$host"
        ).forEach { assertFalse(it, TrustedRedirectValidator.isTrusted(it)) }
    }

    @Test
    fun `fragments are rejected when not allowed`() {
        listOf("https://$host/path#", "https://$host/path?q={a}#section", "https://$host#a?q=b").forEach {
            assertNull(it, TrustedRedirectValidator.parseDestination(it, allowFragment = false))
            assertNotNull(it, TrustedRedirectValidator.parseDestination(it))
        }
    }

    @Test
    fun `unsupported or ambiguous destinations are rejected`() {
        listOf(
            "http://$host", "https:///path", "https://user@$host", "https://$host:",
            "https://$host:8443", "https://$host:invalid", "https://$host/path with space",
            "https://$host/docs\\intro", "https://docs.example.test\\@$host/path",
            "https://unknown.invalid", "relative"
        ).forEach { assertFalse(it, TrustedRedirectValidator.isTrusted(it)) }
    }
}
