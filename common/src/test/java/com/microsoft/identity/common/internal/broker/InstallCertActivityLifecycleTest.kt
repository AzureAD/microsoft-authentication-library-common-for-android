// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.broker

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatDelegate
import com.microsoft.identity.common.java.util.ported.LocalBroadcaster
import com.microsoft.identity.common.java.util.ported.PropertyBag
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** Covers the certificate-launch activity's saved state, result delivery, and process-loss path. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class InstallCertActivityLifecycleTest {
    private val controllers = mutableListOf<ActivityController<InstallCertActivityLauncher>>()
    private val results = mutableListOf<PropertyBag>()
    private val target = Intent("synthetic.INSTALL_CERT")
    private lateinit var delegates: MockedStatic<AppCompatDelegate>

    @Before
    fun setUp() {
        delegates = Mockito.mockStatic(AppCompatDelegate::class.java)
        val delegate = mock<AppCompatDelegate>()
        delegates.`when`<AppCompatDelegate> {
            AppCompatDelegate.create(any<Activity>(), anyOrNull())
        }.thenReturn(delegate)
        LocalBroadcaster.INSTANCE.registerCallback("install_cert_broadcast_alias") { results += it }
    }

    @After
    fun tearDown() {
        controllers.forEach { it.destroy() }
        awaitQueuedBroadcasts()
        LocalBroadcaster.INSTANCE.unregisterCallback("install_cert_broadcast_alias")
        delegates.close()
    }

    @Test
    fun firstResumeStartsNestedInstallationOnce() {
        val controller = create().start().resume().pause().resume()
        val shadow = shadowOf(controller.get())
        assertEquals(target.action, shadow.nextStartedActivityForResult.intent.action)
        assertNull(shadow.nextStartedActivityForResult)
    }

    @Test
    fun restoredStartedStateDoesNotLaunchInstallationAgain() {
        val controller = create().start().resume()
        assertNotNull(shadowOf(controller.get()).nextStartedActivityForResult)
        val state = Bundle()
        controller.saveInstanceState(state)
        assertTrue(state.getBoolean("broker_intent_started"))
        assertEquals(target.action, state.getParcelable<Intent>("install_cert_intent")?.action)
        val restored = create(state).start().resume()
        assertNull(shadowOf(restored.get()).nextStartedActivityForResult)
    }

    @Test
    fun successfulInstallationResultIsBroadcastAndActivityFinishes() {
        val controller = create().start().resume()
        val launch = shadowOf(controller.get()).nextStartedActivityForResult
        controller.get().activityResultRegistry.dispatchResult(
            launch.requestCode, Activity.RESULT_OK, Intent().putExtra("installed", "true"))
        awaitQueuedBroadcasts()
        assertEquals("true", results.single().get<String>("installed"))
        assertTrue(controller.get().isFinishing)
        controller.destroy()
        controllers.remove(controller)
        awaitQueuedBroadcasts()
        assertEquals(1, results.size)
    }

    @Test
    fun absentResultIntentProducesEmptyResponseAndStillFinishes() {
        assertEmptyResult(null)
    }

    @Test
    fun resultIntentWithoutExtrasProducesEmptyResponse() {
        assertEmptyResult(Intent())
    }

    @Test
    fun destructionBeforeInstallationResultNotifiesWaitingCaller() {
        val controller = create()
        controller.destroy()
        controllers.remove(controller)
        awaitQueuedBroadcasts()
        assertNull(results.single().get<String>("installed"))
    }

    @Test
    fun absentLaunchExtrasStillNotifiesCallerWhenDestroyed() {
        val controller = Robolectric.buildActivity(InstallCertActivityLauncher::class.java, Intent()).create()
        controller.destroy()
        awaitQueuedBroadcasts()
        assertEquals(1, results.size)
    }

    private fun assertEmptyResult(data: Intent?) {
        val controller = create().start().resume()
        val launch = shadowOf(controller.get()).nextStartedActivityForResult
        controller.get().activityResultRegistry.dispatchResult(launch.requestCode, Activity.RESULT_CANCELED, data)
        awaitQueuedBroadcasts()
        assertNull(results.single().get<String>("installed"))
        assertTrue(controller.get().isFinishing)
    }

    private fun create(state: Bundle? = null): ActivityController<InstallCertActivityLauncher> =
        Robolectric.buildActivity(InstallCertActivityLauncher::class.java,
            Intent().putExtra("install_cert_intent", target)).create(state).also { controllers += it }
}
