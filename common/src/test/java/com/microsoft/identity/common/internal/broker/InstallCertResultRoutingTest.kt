// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.broker

import android.app.Activity
import android.content.Intent
import android.os.Build
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.util.ported.LocalBroadcaster
import com.microsoft.identity.common.java.util.ported.PropertyBag
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Covers certificate-install response decoding through the public launch API. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class InstallCertResultRoutingTest {
    private val activity = mock<Activity> {
        on { packageName } doReturn "synthetic.app"
    }
    private val callback = mock<IInstallCertCallback>()
    private val target = Intent("synthetic.INSTALL_CERT")

    @After
    fun tearDown() {
        LocalBroadcaster.INSTANCE.unregisterCallback("install_cert_broadcast_alias")
    }

    @Test
    fun launcherPreservesNestedIntentAndUsesInstallationActivity() {
        launch()
        val intent = argumentCaptor<Intent>()
        verify(activity).startActivity(intent.capture())
        assertEquals(InstallCertActivityLauncher::class.java.name, intent.firstValue.component?.className)
        assertSame(target, intent.firstValue.getParcelableExtra<Intent>("install_cert_intent"))
    }

    @Test
    fun successfulInstallationReturnsTrueAndUnregistersCallback() {
        launch()
        complete("TrUe")
        complete("false")
        verify(callback).onSuccess(true)
        verifyNoMoreInteractions(callback)
    }

    @Test
    fun declinedInstallationReturnsFalseWithoutError() {
        launch()
        complete("false")
        verify(callback).onSuccess(false)
        verify(callback, never()).onError(any())
    }

    @Test
    fun explicitErrorTakesPrecedenceOverSuccessfulResult() {
        launch()
        complete("true", "synthetic installation failure")
        val failure = argumentCaptor<ClientException>()
        verify(callback).onError(failure.capture())
        assertEquals(ClientException.INSTALL_CERT_ERROR, failure.firstValue.errorCode)
        assertEquals("synthetic installation failure", failure.firstValue.message)
        verify(callback, never()).onSuccess(any())
    }

    @Test
    fun missingResultProducesExplicitEmptyResponseFailure() {
        launch()
        complete(null)
        val failure = argumentCaptor<ClientException>()
        verify(callback).onError(failure.capture())
        assertEquals(ClientException.INSTALL_CERT_ERROR, failure.firstValue.errorCode)
        assertEquals("Certificate installation failed with an empty response", failure.firstValue.message)
    }

    @Test
    fun emptyErrorDoesNotOverrideInstallationResult() {
        launch()
        complete("true", "")
        verify(callback).onSuccess(true)
    }

    @Test
    fun laterInstallRequestDoesNotNotifyAlreadyCompletedCaller() {
        launch()
        complete("true")
        val second = mock<IInstallCertCallback>()
        InstallCertActivityLauncher.installCertificate(activity, target, second, "installed", "error")
        complete("false")
        verify(callback, times(1)).onSuccess(true)
        verifyNoMoreInteractions(callback)
        verify(second).onSuccess(false)
    }

    private fun launch() =
        InstallCertActivityLauncher.installCertificate(activity, target, callback, "installed", "error")

    private fun complete(result: String?, error: String? = null) {
        val bag = PropertyBag()
        if (result != null) bag.put("installed", result)
        if (error != null) bag.put("error", error)
        LocalBroadcaster.INSTANCE.broadcast("install_cert_broadcast_alias", bag)
        awaitQueuedBroadcasts()
    }
}
