// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.ui.browser

import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsServiceConnection
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Covers custom-tab service connection, disconnection, and idempotent cleanup. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class CustomTabsManagerBindingTest {
    private val context = mock<Context>()
    private val client = mock<CustomTabsClient>()
    private val manager = CustomTabsManager(context)
    private val component = ComponentName("synthetic.browser", "synthetic.browser.TabsService")
    private lateinit var clients: MockedStatic<CustomTabsClient>
    private lateinit var connection: CustomTabsServiceConnection

    @Before
    fun setUp() {
        clients = Mockito.mockStatic(CustomTabsClient::class.java)
    }

    @After
    fun tearDown() {
        clients.close()
        Thread.interrupted()
    }

    @Test
    fun missingContextDoesNotAttemptToBindOrBuildAnIntent() {
        assertFalse(manager.bind(null, "synthetic.browser"))

        assertNull(manager.customTabsIntent)
        clients.verifyNoInteractions()
    }

    @Test
    fun rejectedServiceBindingDoesNotBuildAnIntentOrUnbindAnUnownedService() {
        assertFalse(manager.bind(context, "synthetic.browser"))
        manager.unbind()

        assertNull(manager.customTabsIntent)
        verify(context, never()).unbindService(any())
    }

    @Test
    fun connectedServiceWarmsBrowserAndBuildsIntentEvenIfSessionCreationIsUnavailable() {
        connectDuringBind()

        assertTrue(manager.bind(context, "synthetic.browser"))

        verify(client).warmup(0)
        verify(client).newSession(null)
        assertNotNull(manager.customTabsIntent)
        assertEquals(CustomTabsIntent.SHOW_PAGE_TITLE,
            manager.customTabsIntent.intent.getIntExtra(CustomTabsIntent.EXTRA_TITLE_VISIBILITY_STATE, -1))
    }

    @Test
    fun disconnectionBeforeSessionCreationFallsBackToIntentWithoutClient() {
        clients.`when`<Boolean> {
            CustomTabsClient.bindCustomTabsService(eq(context), eq("synthetic.browser"), any())
        }.thenAnswer {
            connection = it.getArgument(2)
            connection.onServiceDisconnected(component)
            true
        }

        assertTrue(manager.bind(context, "synthetic.browser"))
        assertNotNull(manager.customTabsIntent)
        verifyNoInteractions(client)
    }

    @Test
    fun repeatedUnbindReleasesOwnedServiceExactlyOnce() {
        connectDuringBind()
        assertTrue(manager.bind(context, "synthetic.browser"))

        manager.unbind()
        manager.unbind()

        verify(context, times(1)).unbindService(connection)
    }

    @Test
    fun unbindBeforeAnyBindingDoesNotCallContext() {
        manager.unbind()

        verifyNoInteractions(context)
    }

    @Test
    fun serviceDisconnectionClearsOwnershipBeforeUnbind() {
        connectDuringBind()
        assertTrue(manager.bind(context, "synthetic.browser"))

        connection.onServiceDisconnected(component)
        manager.unbind()

        verify(context, never()).unbindService(any())
    }

    @Test
    fun alreadyRemovedServiceDoesNotPreventIdempotentManagerCleanup() {
        connectDuringBind()
        assertTrue(manager.bind(context, "synthetic.browser"))
        doThrow(IllegalArgumentException("synthetic service already removed"))
            .whenever(context).unbindService(connection)

        manager.unbind()
        manager.unbind()

        verify(context, times(1)).unbindService(connection)
    }

    @Test
    fun interruptedConnectionWaitCanStillBuildFallbackCustomTabIntent() {
        clients.`when`<Boolean> {
            CustomTabsClient.bindCustomTabsService(eq(context), eq("synthetic.browser"), any())
        }.thenReturn(true)
        Thread.currentThread().interrupt()

        assertTrue(manager.bind(context, "synthetic.browser"))

        assertNotNull(manager.customTabsIntent)
        verifyNoInteractions(client)
    }

    private fun connectDuringBind() {
        clients.`when`<Boolean> {
            CustomTabsClient.bindCustomTabsService(eq(context), eq("synthetic.browser"), any())
        }.thenAnswer {
            connection = it.getArgument(2)
            connection.onCustomTabsServiceConnected(component, client)
            true
        }
    }
}
