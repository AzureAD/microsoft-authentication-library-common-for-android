// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.providers.oauth2

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import androidx.fragment.app.Fragment
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentAction.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner

/** Covers same-task redirect routing and cancellation without inflating the host layout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class CurrentTaskActivityRoutingTest {
    private val fragment = mock<CurrentTaskBrowserAuthorizationFragment>()
    private lateinit var factory: MockedStatic<AuthorizationActivityFactory>
    private val controllers = mutableListOf<ActivityController<Host>>()

    @Before
    fun setUp() {
        factory = Mockito.mockStatic(AuthorizationActivityFactory::class.java)
        factory.`when`<Fragment> { AuthorizationActivityFactory.getAuthorizationFragmentFromStartIntent(any()) }
            .thenReturn(fragment)
    }

    @After
    fun tearDown() {
        controllers.forEach { it.destroy() }
        factory.close()
    }

    @Test
    fun initialRequestInstallsFragmentAndWaitsForBrowserReturn() {
        val controller = create().start().resume()
        val host = controller.get()
        assertSame(fragment, host.installed)
        assertEquals(1, host.receivers.size)
        assertFalse(host.isFinishing)
        verify(fragment).setInstanceState(any())
    }

    @Test
    fun unexpectedFragmentTypeIsRejectedInsteadOfLaunchingWrongUi() {
        factory.`when`<Fragment> { AuthorizationActivityFactory.getAuthorizationFragmentFromStartIntent(any()) }
            .thenReturn(mock<BrowserAuthorizationFragment>())
        val failure = assertThrows(IllegalStateException::class.java) { create() }
        assertEquals("Unexpected fragment type", failure.message)
    }

    @Test
    fun freshRedirectCompletesFragmentWithoutInstallingUi() {
        val controller = create(Intent(REDIRECT_RETURNED_ACTION).putExtra("RESPONSE_URI", "msauth://synthetic?code=value"))
        val host = controller.get()
        assertNull(host.installed)
        assertTrue(host.isFinishing)
        verify(fragment).completeAuthorizationInBrowserFlow("msauth://synthetic?code=value")
        val arguments = argumentCaptor<Bundle>()
        verify(fragment).setArguments(arguments.capture())
        assertTrue(arguments.firstValue.getBoolean("RESPONSE"))
    }

    @Test
    fun redirectToExistingHostUpdatesIntentAndCompletesOnResume() {
        val controller = create().start().resume().pause()
        val intent = Intent(REDIRECT_RETURNED_ACTION).putExtra("RESPONSE_URI", "msauth://synthetic?code=existing")
        controller.newIntent(intent).resume()
        val host = controller.get()
        assertSame(intent, host.intent)
        verify(fragment).completeAuthorizationInBrowserFlow("msauth://synthetic?code=existing")
        assertTrue(host.isFinishing)
        assertFalse(host.unregistered.isEmpty())
    }

    @Test
    fun browserClosedWithoutRedirectFinishesAndUnregistersReceiver() {
        val controller = create().start().resume().pause().resume()
        assertTrue(controller.get().isFinishing)
        assertEquals(controller.get().receivers.single(), controller.get().unregistered.single())
        verify(fragment, never()).completeAuthorizationInBrowserFlow(any())
    }

    @Test
    fun restoredHostDoesNotRegisterDuplicateReceiver() {
        val controller = create(state = Bundle()).start().resume()
        assertTrue(controller.get().receivers.isEmpty())
        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun redirectBroadcastBringsExistingTaskForwardWithClearTop() {
        val host = create().get()
        host.receivers.single().onReceive(host, Intent(REDIRECT_RETURNED_ACTION))
        val intent = host.launches.single()
        assertEquals(REFRESH_TO_CLOSE, intent.action)
        assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP, intent.flags)
        assertEquals(Host::class.java.superclass?.name, intent.component?.className)
    }

    @Test
    fun refreshToCloseSendsPackageRestrictedDestroyBroadcast() {
        val controller = create()
        val intent = Intent(REFRESH_TO_CLOSE)
        controller.newIntent(intent)
        val host = controller.get()
        val broadcast = host.broadcasts.single()
        assertEquals(DESTROY_REDIRECT_RECEIVING_ACTIVITY_ACTION, broadcast.action)
        assertEquals(host.packageName, broadcast.`package`)
        assertTrue(host.isFinishing)
        assertSame(intent, host.intent)
    }

    private fun create(intent: Intent = Intent().putExtra("synthetic", true), state: Bundle? = null) =
        Robolectric.buildActivity(Host::class.java, intent).create(state).also { controllers += it }

    /** Keeps Android lifecycle real while replacing only resource-dependent presentation. */
    class Host : CurrentTaskAuthorizationActivity() {
        var installed: Fragment? = null
        val receivers = mutableListOf<BroadcastReceiver>()
        val unregistered = mutableListOf<BroadcastReceiver>()
        val launches = mutableListOf<Intent>()
        val broadcasts = mutableListOf<Intent>()

        override fun getThemeResId() = android.R.style.Theme_Material_Light
        override fun setEdgeToEdge() = Unit
        override fun setFragment(fragment: Fragment) { installed = fragment }
        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?): Intent? {
            if (receiver != null) receivers += receiver
            return null
        }
        override fun unregisterReceiver(receiver: BroadcastReceiver) { unregistered += receiver }
        override fun startActivity(intent: Intent) { launches += intent }
        override fun sendBroadcast(intent: Intent) { broadcasts += intent }
    }
}
