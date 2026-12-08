// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.ui.webview.certbasedauth

import android.app.Activity
import android.content.Context
import android.nfc.Tag
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.microsoft.identity.common.internal.ui.webview.certbasedauth.AbstractSmartcardCertBasedAuthManager.ISessionCallback
import com.microsoft.identity.common.java.opentelemetry.ICertBasedAuthTelemetryHelper
import com.yubico.yubikit.android.transport.nfc.*
import com.yubico.yubikit.core.util.Callback
import com.yubico.yubikit.core.util.Result
import com.yubico.yubikit.piv.PivSession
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
import java.io.IOException

/** Exercises NFC discovery, card replacement, session failures, and explicit disconnection. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class YubiKitNfcConnectionLifecycleTest {
    private val activity = mock<Activity>()
    private lateinit var hardware: MockedConstruction<NfcYubiKeyManager>
    private lateinit var manager: YubiKitNfcSmartcardCertBasedAuthManager
    private lateinit var discovery: Callback<NfcYubiKeyDevice>
    private val sessionCallback = mock<ISessionCallback>()

    @Before
    fun setUp() {
        hardware = Mockito.mockConstruction(NfcYubiKeyManager::class.java) { deviceManager, _ ->
            doAnswer {
                discovery = it.getArgument(2)
                null
            }.whenever(deviceManager).enable(any(), any(), any())
        }
        manager = YubiKitNfcSmartcardCertBasedAuthManager(
            ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun tearDown() {
        hardware.close()
    }

    @Test
    fun discoveredCardNotifiesConnectionAndTracksReplacementByTagId() {
        val connected = mock<IConnectionCallback>()
        manager.setConnectionCallback(connected)
        assertFalse(manager.startDiscovery(activity))
        discovery.invoke(device(byteArrayOf(1)))
        assertTrue(manager.isDeviceConnected)
        assertFalse(manager.isDeviceChanged)
        discovery.invoke(device(byteArrayOf(1)))
        assertFalse(manager.isDeviceChanged)
        discovery.invoke(device(byteArrayOf(2)))
        assertTrue(manager.isDeviceChanged)
        verify(connected, times(3)).onCreateConnection()
    }

    @Test
    fun clearingConnectionCallbackDoesNotStopDiscovery() {
        val connected = mock<IConnectionCallback>()
        manager.setConnectionCallback(connected)
        manager.clearConnectionCallback()
        manager.startDiscovery(activity)
        discovery.invoke(device(byteArrayOf(1)))
        assertTrue(manager.isDeviceConnected)
        verifyNoInteractions(connected)
    }

    @Test
    fun disabledNfcRequestsUserReminder() {
        doThrow(mock<NfcNotAvailable>()).whenever(hardware.constructed().single())
            .enable(any(), any(), any())
        assertTrue(manager.startDiscovery(activity))
        assertFalse(manager.isDeviceConnected)
    }

    @Test
    fun stopDiscoveryDiscardsCardAndDisablesReader() {
        manager.startDiscovery(activity)
        discovery.invoke(device(byteArrayOf(1)))
        manager.stopDiscovery(activity)
        assertFalse(manager.isDeviceConnected)
        verify(hardware.constructed().single()).disable(activity)
        manager.requestDeviceSession(sessionCallback)
        verify(sessionCallback).onException(any())
        verify(sessionCallback, never()).onGetSession(any())
    }

    @Test
    fun missingCardCannotCreateSession() {
        manager.requestDeviceSession(sessionCallback)
        verify(sessionCallback).onException(any())
        verify(sessionCallback, never()).onGetSession(any())
    }

    @Test
    fun transportFailureReachesSessionCallbackUnchanged() {
        val failure = IOException("synthetic disconnected card")
        val device = device(byteArrayOf(1))
        doAnswer {
            it.getArgument<Callback<Result<NfcSmartCardConnection, IOException>>>(1)
                .invoke(Result.failure(failure))
            null
        }.whenever(device).requestConnection(eq(NfcSmartCardConnection::class.java), any())
        manager.startDiscovery(activity)
        discovery.invoke(device)
        manager.requestDeviceSession(sessionCallback)
        verify(sessionCallback).onException(failure)
        verify(sessionCallback, never()).onGetSession(any())
    }

    @Test
    fun successfulConnectionCreatesSmartcardSession() {
        val device = device(byteArrayOf(1))
        val connection = mock<NfcSmartCardConnection>()
        doAnswer {
            it.getArgument<Callback<Result<NfcSmartCardConnection, IOException>>>(1)
                .invoke(Result.success(connection))
            null
        }.whenever(device).requestConnection(eq(NfcSmartCardConnection::class.java), any())
        Mockito.mockConstruction(PivSession::class.java).use { sessions ->
            manager.startDiscovery(activity)
            discovery.invoke(device)
            manager.requestDeviceSession(sessionCallback)
            verify(sessionCallback).onGetSession(isA<YubiKitSmartcardSession>())
            verify(sessionCallback, never()).onException(any())
            assertEquals(1, sessions.constructed().size)
        }
    }

    @Test
    fun consumerSessionFailureIsDeliveredToErrorCallback() {
        val device = device(byteArrayOf(1))
        val connection = mock<NfcSmartCardConnection>()
        val failure = IOException("synthetic session processing failure")
        doThrow(failure).whenever(sessionCallback).onGetSession(any())
        doAnswer {
            it.getArgument<Callback<Result<NfcSmartCardConnection, IOException>>>(1)
                .invoke(Result.success(connection))
            null
        }.whenever(device).requestConnection(eq(NfcSmartCardConnection::class.java), any())
        Mockito.mockConstruction(PivSession::class.java).use {
            manager.startDiscovery(activity)
            discovery.invoke(device)
            manager.requestDeviceSession(sessionCallback)
        }
        verify(sessionCallback).onException(failure)
    }

    @Test
    fun providerCallbackWithoutCardContainsExplicitFailure() {
        val callback = mock<Callback<Result<PivSession, Exception>>>()
        manager.pivProviderCallback.invoke(callback)
        val result = argumentCaptor<Result<PivSession, Exception>>()
        verify(callback).invoke(result.capture())
        val failure = assertThrows(Exception::class.java) { result.firstValue.value }
        assertEquals("No NFC device is currently connected.", failure.message)
    }

    @Test
    fun providerCallbackPropagatesConnectionFailure() {
        val failure = IOException("synthetic provider connection failure")
        val device = device(byteArrayOf(1))
        doAnswer {
            it.getArgument<Callback<Result<NfcSmartCardConnection, IOException>>>(1)
                .invoke(Result.failure(failure))
            null
        }.whenever(device).requestConnection(eq(NfcSmartCardConnection::class.java), any())
        manager.startDiscovery(activity)
        discovery.invoke(device)
        val callback = mock<Callback<Result<PivSession, Exception>>>()
        manager.pivProviderCallback.invoke(callback)
        val result = argumentCaptor<Result<PivSession, Exception>>()
        verify(callback).invoke(result.capture())
        assertSame(failure, assertThrows(IOException::class.java) { result.firstValue.value })
    }

    @Test
    fun providerCallbackCreatesFreshPivSessionForConnectedCard() {
        val device = device(byteArrayOf(1))
        val connection = mock<NfcSmartCardConnection>()
        doAnswer {
            it.getArgument<Callback<Result<NfcSmartCardConnection, IOException>>>(1)
                .invoke(Result.success(connection))
            null
        }.whenever(device).requestConnection(eq(NfcSmartCardConnection::class.java), any())
        Mockito.mockConstruction(PivSession::class.java).use { sessions ->
            manager.startDiscovery(activity)
            discovery.invoke(device)
            val callback = mock<Callback<Result<PivSession, Exception>>>()
            manager.pivProviderCallback.invoke(callback)
            val result = argumentCaptor<Result<PivSession, Exception>>()
            verify(callback).invoke(result.capture())
            assertSame(sessions.constructed().single(), result.firstValue.value)
        }
    }

    @Test
    fun explicitDisconnectWaitsForHardwareRemovalBeforeNotifying() {
        val device = device(byteArrayOf(1))
        val disconnected = mock<IDisconnectionCallback>()
        manager.startDiscovery(activity)
        discovery.invoke(device)
        manager.disconnect(disconnected)
        verifyNoInteractions(disconnected)
        val removal = argumentCaptor<Runnable>()
        verify(device).remove(removal.capture())
        removal.firstValue.run()
        assertFalse(manager.isDeviceConnected)
        verify(disconnected).onClosedConnection()
    }

    @Test
    fun noCardDisconnectDoesNotInventRemovalEvent() {
        val disconnected = mock<IDisconnectionCallback>()
        manager.disconnect(disconnected)
        verifyNoInteractions(disconnected)
    }

    @Test
    fun requestPreparationAndDestructionManagePivProvider() {
        val telemetry = mock<ICertBasedAuthTelemetryHelper>()
        Mockito.mockStatic(YubiKeyPivProviderManager::class.java).use { providers ->
            manager.initBeforeProceedingWithRequest(telemetry)
            providers.verify { YubiKeyPivProviderManager.addPivProvider(eq(telemetry), any()) }
            manager.onDestroy(activity)
            providers.verify { YubiKeyPivProviderManager.removePivProvider() }
        }
    }

    private fun device(id: ByteArray): NfcYubiKeyDevice {
        val tag = mock<Tag>()
        whenever(tag.id).thenReturn(id)
        return mock { on { getTag() } doReturn tag }
    }
}
