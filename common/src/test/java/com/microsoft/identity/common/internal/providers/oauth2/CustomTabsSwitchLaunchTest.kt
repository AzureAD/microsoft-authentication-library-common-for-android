// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.providers.oauth2

import android.content.Intent
import android.os.Build
import androidx.browser.customtabs.CustomTabsIntent
import androidx.fragment.app.FragmentActivity
import com.microsoft.identity.common.internal.ui.browser.CustomTabsManager
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Verifies switch-browser Custom Tab launch and resource cleanup. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class CustomTabsSwitchLaunchTest {
    private val activity = mock<FragmentActivity>()
    private lateinit var tabs: MockedConstruction<CustomTabsManager>
    private lateinit var strategy: CustomTabsLaunchStrategy
    private val input = Intent().apply {
        putExtra(SwitchBrowserActivity.BROWSER_PACKAGE_NAME, "synthetic.browser")
        putExtra(SwitchBrowserActivity.PROCESS_URI, "https://login.example.test/process?request=synthetic")
    }

    @Before
    fun setUp() {
        whenever(activity.intent).thenReturn(input)
        tabs = Mockito.mockConstruction(CustomTabsManager::class.java) { manager, _ ->
            whenever(manager.customTabsIntent).thenReturn(CustomTabsIntent.Builder().build())
        }
        strategy = CustomTabsLaunchStrategy(activity)
    }

    @After
    fun tearDown() {
        tabs.close()
    }

    @Test
    fun browserWithoutCustomTabsUsesExplicitPackage() {
        strategy.launch()
        val intent = argumentCaptor<Intent>()
        verify(activity).startActivity(intent.capture())
        assertEquals(Intent.ACTION_VIEW, intent.firstValue.action)
        assertEquals("synthetic.browser", intent.firstValue.`package`)
        assertEquals(input.getStringExtra(SwitchBrowserActivity.PROCESS_URI), intent.firstValue.dataString)
        verify(tabs.constructed().single(), never()).bind(any(), any())
    }

    @Test
    fun successfulBindingUsesCustomTabsIntent() {
        input.putExtra(SwitchBrowserActivity.BROWSER_SUPPORTS_CUSTOM_TABS, true)
        val manager = tabs.constructed().single()
        whenever(manager.bind(activity, "synthetic.browser")).thenReturn(true)
        strategy.launch()
        verify(activity).startActivity(manager.customTabsIntent.intent)
        assertEquals(input.getStringExtra(SwitchBrowserActivity.PROCESS_URI), manager.customTabsIntent.intent.dataString)
    }

    @Test
    fun failedBindingStillLaunchesProcessUri() {
        input.putExtra(SwitchBrowserActivity.BROWSER_SUPPORTS_CUSTOM_TABS, true)
        whenever(tabs.constructed().single().bind(activity, "synthetic.browser")).thenReturn(false)
        strategy.launch()
        val intent = argumentCaptor<Intent>()
        verify(activity).startActivity(intent.capture())
        assertEquals(Intent.ACTION_VIEW, intent.firstValue.action)
        assertEquals(input.getStringExtra(SwitchBrowserActivity.PROCESS_URI), intent.firstValue.dataString)
    }

    @Test
    fun absentExtrasFinishesWithoutBrowserLaunch() {
        whenever(activity.intent).thenReturn(Intent())
        strategy.launch()
        verify(activity).finish()
        verify(activity, never()).startActivity(any())
    }

    @Test
    fun blankPackageFinishesWithoutBinding() {
        input.putExtra(SwitchBrowserActivity.BROWSER_PACKAGE_NAME, " ")
        strategy.launch()
        verify(activity).finish()
        verify(tabs.constructed().single(), never()).bind(any(), any())
    }

    @Test
    fun missingProcessUriFinishesWithoutBrowserLaunch() {
        input.removeExtra(SwitchBrowserActivity.PROCESS_URI)
        strategy.launch()
        verify(activity).finish()
        verify(activity, never()).startActivity(any())
    }

    @Test
    fun cleanupUnbindsAndCancellationIsHandledOnResume() {
        assertTrue(strategy.handlesCancellationOnResume())
        strategy.cleanup()
        verify(tabs.constructed().single()).unbind()
    }
}
