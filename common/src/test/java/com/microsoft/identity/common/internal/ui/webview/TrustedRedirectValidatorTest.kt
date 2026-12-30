// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.internal.ui.webview

import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectory
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectoryCloud
import org.junit.Assert.assertFalse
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
    fun `unsupported or ambiguous destinations are rejected`() {
        listOf(
            "http://$host", "https:///path", "https://user@$host", "https://$host:",
            "https://$host:8443", "https://$host:invalid", "https://$host/path with space",
            "https://$host/docs\\intro", "https://unknown.invalid", "relative"
        ).forEach { assertFalse(it, TrustedRedirectValidator.isTrusted(it)) }
    }
}
