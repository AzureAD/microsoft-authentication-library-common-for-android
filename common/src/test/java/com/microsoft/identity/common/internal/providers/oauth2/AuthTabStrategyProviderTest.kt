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
package com.microsoft.identity.common.internal.providers.oauth2

import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import com.microsoft.identity.common.internal.ui.browser.AuthTabManager
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import io.mockk.every
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Tests for [AuthTabStrategyProvider].
 */
@RunWith(RobolectricTestRunner::class)
class AuthTabStrategyProviderTest {

    private val browserPackage = "com.test.browser"

    @After
    fun tearDown() {
        unmockkAll()
        CommonFlightsManager.resetFlightsManager()
    }

    @Test
    fun authTabApiPresent_whenBrowser19OnClasspath() {
        assertTrue(AuthTabStrategyProvider.isAuthTabApiPresent())
    }

    @Test
    fun isClassPresent_returnsFalse_whenClassMissing() {
        // Models an app shipping androidx.browser < 1.9.0, where AuthTabIntent does not exist.
        assertFalse(
            AuthTabStrategyProvider.isClassPresent(
                "androidx.browser.auth.DoesNotExist",
                javaClass.classLoader
            )
        )
    }

    @Test
    fun isClassPresent_returnsFalse_whenClassFailsToLink() {
        // Models an incompatible (e.g. pre-release) androidx.browser whose classes fail to link.
        val failingLoader = object : ClassLoader(null) {
            override fun loadClass(name: String?, resolve: Boolean): Class<*> =
                throw NoClassDefFoundError(name)
        }

        assertFalse(AuthTabStrategyProvider.isClassPresent("androidx.browser.auth.AuthTabIntent", failingLoader))
    }

    @Test
    fun enabledAndBrowserSupportsAuthTab_returnsSupportedAndAuthTabStrategy() {
        mockkObject(AuthTabManager)
        every { AuthTabManager.isSupported(any(), browserPackage) } returns true
        // Strategies register an ActivityResult launcher, which must happen before STARTED.
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).create().get()

        assertTrue(AuthTabStrategyProvider.isAuthTabSupported(RuntimeEnvironment.getApplication(), browserPackage))
        val strategy = AuthTabStrategyProvider.createStrategy(activity) { _: Bundle -> }
        assertTrue(strategy is AuthTabLaunchStrategy)
        strategy!!.cleanup()
    }

    @Test
    fun createStrategy_returnsNull_whenAuthTabApiFailsToLink() {
        // Models an androidx.browser snapshot whose Auth Tab API signature differs from 1.9.0.
        mockkConstructor(AuthTabManager::class)
        every { anyConstructed<AuthTabManager>().registerLauncher(any(), any()) } throws
            NoSuchMethodError("registerActivityResultLauncher")
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).create().get()

        assertNull(AuthTabStrategyProvider.createStrategy(activity) { _: Bundle -> })
    }

    @Test
    fun enabledButBrowserDoesNotSupportAuthTab_returnsUnsupported() {
        mockkObject(AuthTabManager)
        every { AuthTabManager.isSupported(any(), any()) } returns false

        assertFalse(AuthTabStrategyProvider.isAuthTabSupported(RuntimeEnvironment.getApplication(), browserPackage))
    }

    @Test
    fun flightDisabled_returnsUnsupportedAndNoStrategy() {
        setAllFlights(enabled = false)
        mockkObject(AuthTabManager)

        assertFalse(AuthTabStrategyProvider.isAuthTabSupported(RuntimeEnvironment.getApplication(), browserPackage))
        assertNull(AuthTabStrategyProvider.createStrategy(mock<FragmentActivity>()) { _: Bundle -> })
        verify(exactly = 0) { AuthTabManager.isSupported(any(), any()) }
    }

    @Test
    fun authTabApiMissing_returnsUnsupportedAndNoStrategy() {
        mockkObject(AuthTabStrategyProvider, AuthTabManager)
        every { AuthTabStrategyProvider.isAuthTabApiPresent() } returns false

        assertFalse(AuthTabStrategyProvider.isAuthTabSupported(RuntimeEnvironment.getApplication(), browserPackage))
        assertNull(AuthTabStrategyProvider.createStrategy(mock<FragmentActivity>()) { _: Bundle -> })
        verify(exactly = 0) { AuthTabManager.isSupported(any(), any()) }
    }

    private fun setAllFlights(enabled: Boolean) {
        val provider = mock<IFlightsProvider> { on { isFlightEnabled(any()) } doReturn enabled }
        val manager = object : IFlightsManager {
            override fun getFlightsProvider(waitForConfigsWithTimeoutInMs: Long) = provider
            override fun getFlightsProviderForTenant(tenantId: String, waitForConfigsWithTimeoutInMs: Long) = provider
        }
        CommonFlightsManager.initializeCommonFlightsManager(manager)
    }
}