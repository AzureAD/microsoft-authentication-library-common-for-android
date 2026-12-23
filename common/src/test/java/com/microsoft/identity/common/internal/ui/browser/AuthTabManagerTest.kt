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
package com.microsoft.identity.common.internal.ui.browser

import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner

/**
 * Unit tests for [AuthTabManager].
 */
@RunWith(RobolectricTestRunner::class)
class AuthTabManagerTest {

    // ── isSupported ─────────────────────────────────────────────────────────

    @Test
    fun isSupported_returnsTrueWhenBrowserSupportsAuthTab() {
        val context = mock<Context>()
        Mockito.mockStatic(CustomTabsClient::class.java).use { mockedStatic: MockedStatic<CustomTabsClient> ->
            mockedStatic.`when`<Boolean> {
                CustomTabsClient.isAuthTabSupported(eq(context), eq("com.android.chrome"))
            }.thenReturn(true)

            assertTrue(AuthTabManager.isSupported(context, "com.android.chrome"))
        }
    }

    @Test
    fun isSupported_returnsFalseWhenBrowserDoesNotSupportAuthTab() {
        val context = mock<Context>()
        Mockito.mockStatic(CustomTabsClient::class.java).use { mockedStatic: MockedStatic<CustomTabsClient> ->
            mockedStatic.`when`<Boolean> {
                CustomTabsClient.isAuthTabSupported(any(), any())
            }.thenReturn(false)

            assertFalse(AuthTabManager.isSupported(context, "com.android.chrome"))
        }
    }

    @Test
    fun isSupported_returnsFalseWhenExceptionIsThrown() {
        val context = mock<Context>()
        Mockito.mockStatic(CustomTabsClient::class.java).use { mockedStatic: MockedStatic<CustomTabsClient> ->
            mockedStatic.`when`<Boolean> {
                CustomTabsClient.isAuthTabSupported(any(), any())
            }.thenThrow(RuntimeException("simulated exception"))

            assertFalse(AuthTabManager.isSupported(context, "com.android.chrome"))
        }
    }

    // ── launch ───────────────────────────────────────────────────────────────

    @Test
    fun launch_throwsIllegalStateExceptionWhenNotRegistered() {
        val manager = AuthTabManager()
        val uri = Uri.parse("https://login.microsoftonline.com/auth")
        val redirectUri = Uri.parse("msauth://com.microsoft.identity.testapp/callback")
        try {
            manager.launch(uri, redirectUri, "com.android.chrome")
            fail("Expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertTrue(
                "Error message should mention registerLauncher",
                e.message?.contains("registerLauncher") == true
            )
        }
    }

    // ── unregister ───────────────────────────────────────────────────────────

    @Test
    fun unregister_clearsLauncherWithoutThrowing() {
        val manager = AuthTabManager()
        // Should not throw even when called before registerLauncher
        manager.unregister()
        // Verify launch fails after unregister (launcher is null)
        try {
            manager.launch(
                Uri.parse("https://login.microsoftonline.com"),
                Uri.parse("msauth://com.microsoft.identity.testapp/callback"),
                "com.android.chrome"
            )
            fail("Expected IllegalStateException after unregister")
        } catch (@Suppress("UNUSED_PARAMETER") e: IllegalStateException) {
            // Expected – launcher was cleared
        }
    }
}
