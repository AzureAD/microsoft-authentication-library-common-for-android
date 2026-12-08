// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.broker

import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.microsoft.identity.common.java.AuthenticationConstants.BrokerResponse.*
import com.microsoft.identity.common.java.AuthenticationConstants.LocalBroadcasterAliases.RETURN_BROKER_INTERACTIVE_ACQUIRE_TOKEN_RESULT
import com.microsoft.identity.common.java.AuthenticationConstants.LocalBroadcasterFields.*
import com.microsoft.identity.common.java.AuthenticationConstants.UIRequest.BROKER_FLOW
import com.microsoft.identity.common.java.util.ported.LocalBroadcaster
import com.microsoft.identity.common.java.util.ported.PropertyBag
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner

/** Covers interactive activity launch, restored state, terminal results, and process-loss cancellation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class BrokerActivityLifecycleTest {
    private val results = mutableListOf<PropertyBag>()
    private val controllers = mutableListOf<ActivityController<BrokerActivity>>()
    private val target = Intent("synthetic.BROKER_AUTH")

    @Before
    fun setUp() {
        LocalBroadcaster.INSTANCE.registerCallback(RETURN_BROKER_INTERACTIVE_ACQUIRE_TOKEN_RESULT) {
            results += it
        }
    }

    @After
    fun tearDown() {
        controllers.forEach { it.destroy() }
        awaitQueuedBroadcasts()
        LocalBroadcaster.INSTANCE.unregisterCallback(RETURN_BROKER_INTERACTIVE_ACQUIRE_TOKEN_RESULT)
    }

    @Test
    fun firstResumeLaunchesNestedBrokerIntentExactlyOnce() {
        val controller = create()
        controller.start().resume().pause().resume()
        val shadow = shadowOf(controller.get())
        val launch = shadow.nextStartedActivityForResult
        assertEquals(target.action, launch.intent.action)
        assertEquals(BrokerActivity.BROKER_INTENT_REQUEST_CODE, launch.requestCode)
        assertNull(shadow.nextStartedActivityForResult)
    }

    @Test
    fun restoredStartedStateDoesNotLaunchBrokerAgain() {
        val controller = create().start().resume()
        val state = Bundle()
        controller.saveInstanceState(state)
        assertTrue(state.getBoolean(BrokerActivity.BROKER_INTENT_STARTED))
        assertNotNull(shadowOf(controller.get()).nextStartedActivityForResult)
        val restored = create(state).start().resume()
        assertNull(shadowOf(restored.get()).nextStartedActivityForResult)
    }

    @Test
    fun restoredNotStartedStateLaunchesSavedIntent() {
        val state = Bundle().apply {
            putParcelable(BrokerActivity.BROKER_INTENT, target)
            putBoolean(BrokerActivity.BROKER_INTENT_STARTED, false)
        }
        val controller = create(state).start().resume()
        assertEquals(target.action, shadowOf(controller.get()).nextStartedActivityForResult.intent.action)
    }

    @Test
    fun successResultIncludesBrokerPayloadAndRoutingFields() = assertResult(BROKER_SUCCESS_RESPONSE)

    @Test
    fun errorResultIncludesBrokerPayloadAndRoutingFields() = assertResult(BROKER_ERROR_RESPONSE)

    @Test
    fun cancellationResultIncludesBrokerPayloadAndRoutingFields() = assertResult(BROKER_OPERATION_CANCELLED)

    @Test
    fun unexpectedResultBecomesCancellationAndDoesNotRequireData() {
        val controller = create()
        controller.get().onActivityResult(BrokerActivity.BROKER_INTENT_REQUEST_CODE, 0, null)
        awaitQueuedBroadcasts()
        assertEquals(BROKER_OPERATION_CANCELLED, results.single().get<Int>(RESULT_CODE))
        assertEquals(BROKER_FLOW, results.single().get<Int>(REQUEST_CODE))
        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun destructionWithoutBrokerResponseNotifiesWaitingCaller() {
        val controller = create()
        controller.destroy()
        controllers.remove(controller)
        awaitQueuedBroadcasts()
        assertEquals(BROKER_OPERATION_CANCELLED, results.single().get<Int>(RESULT_CODE))
    }

    @Test
    fun destructionAfterResultDoesNotEmitSecondCancellation() {
        val controller = create()
        controller.get().onActivityResult(1001, BROKER_SUCCESS_RESPONSE, Intent().putExtra("payload", "value"))
        controller.destroy()
        controllers.remove(controller)
        awaitQueuedBroadcasts()
        assertEquals(1, results.size)
        assertEquals(BROKER_SUCCESS_RESPONSE, results.single().get<Int>(RESULT_CODE))
    }

    @Test
    fun absentLaunchExtrasStillNotifiesCallerOnDestruction() {
        val controller = Robolectric.buildActivity(BrokerActivity::class.java, Intent()).create()
        controller.destroy()
        awaitQueuedBroadcasts()
        assertEquals(BROKER_OPERATION_CANCELLED, results.single().get<Int>(RESULT_CODE))
    }

    private fun assertResult(code: Int) {
        val controller = create()
        controller.get().onActivityResult(1001, code, Intent().putExtra("payload", "synthetic-result"))
        awaitQueuedBroadcasts()
        val result = results.single()
        assertEquals("synthetic-result", result.get<String>("payload"))
        assertEquals(code, result.get<Int>(RESULT_CODE))
        assertEquals(BROKER_FLOW, result.get<Int>(REQUEST_CODE))
        assertTrue(controller.get().isFinishing)
    }

    private fun create(state: Bundle? = null): ActivityController<BrokerActivity> =
        Robolectric.buildActivity(BrokerActivity::class.java,
            Intent().putExtra(BrokerActivity.BROKER_INTENT, target)).create(state).also { controllers += it }
}
