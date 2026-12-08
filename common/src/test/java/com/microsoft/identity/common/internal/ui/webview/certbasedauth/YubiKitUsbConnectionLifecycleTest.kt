// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.ui.webview.certbasedauth

import android.app.Activity
import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import com.microsoft.identity.common.internal.ui.webview.certbasedauth.AbstractSmartcardCertBasedAuthManager.ISessionCallback
import com.microsoft.identity.common.java.opentelemetry.ICertBasedAuthTelemetryHelper
import com.yubico.yubikit.android.transport.usb.*
import com.yubico.yubikit.android.transport.usb.connection.UsbSmartCardConnection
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

/** Exercises USB discovery, card insertion/removal, session creation, and hardware failures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class YubiKitUsbConnectionLifecycleTest {
    private val context = mock<Context>()
    private val usb = mock<UsbManager>()
    private val activity = mock<Activity>()
    private val device = mock<UsbYubiKeyDevice>()
    private val sessionCallback = mock<ISessionCallback>()
    private lateinit var hardware: MockedConstruction<UsbYubiKeyManager>
    private lateinit var manager: YubiKitUsbSmartcardCertBasedAuthManager
    private lateinit var discovery: Callback<UsbYubiKeyDevice>

    @Before
    fun setUp() {
        whenever(context.applicationContext).thenReturn(context)
        whenever(context.getSystemService(Context.USB_SERVICE)).thenReturn(usb)
        whenever(usb.deviceList).thenReturn(hashMapOf())
        hardware = Mockito.mockConstruction(UsbYubiKeyManager::class.java) { deviceManager, _ ->
            doAnswer {
                discovery = it.getArgument(1)
                null
            }.whenever(deviceManager).enable(any(), any())
        }
        manager = YubiKitUsbSmartcardCertBasedAuthManager(context)
    }

    @After
    fun tearDown() {
        hardware.close()
    }

    @Test
    fun startupRecognizesOnlyYubicoVendorAsInitiallyPluggedIn() {
        val other = mock<UsbDevice>()
        whenever(other.vendorId).thenReturn(12)
        whenever(usb.deviceList).thenReturn(hashMapOf("other" to other))
        assertFalse(YubiKitUsbSmartcardCertBasedAuthManager(context).isUsbDeviceInitiallyPluggedIn)
        val yubikey = mock<UsbDevice>()
        whenever(yubikey.vendorId).thenReturn(YubiKitUsbSmartcardCertBasedAuthManager.YUBICO_VENDOR_ID)
        whenever(usb.deviceList).thenReturn(hashMapOf("yubikey" to yubikey))
        assertTrue(YubiKitUsbSmartcardCertBasedAuthManager(context).isUsbDeviceInitiallyPluggedIn)
    }

    @Test
    fun discoveryNotifiesInsertionAndRemovalClearsCardAndProvider() {
        val connected = mock<IConnectionCallback>()
        val disconnected = mock<IDisconnectionCallback>()
        manager.setConnectionCallback(connected)
        manager.setDisconnectionCallback(disconnected)
        assertTrue(manager.startDiscovery(activity))
        discovery.invoke(device)
        assertTrue(manager.isDeviceConnected)
        verify(connected).onCreateConnection()
        val removal = argumentCaptor<Runnable>()
        verify(device).setOnClosed(removal.capture())
        Mockito.mockStatic(YubiKeyPivProviderManager::class.java).use { providers ->
            removal.firstValue.run()
            assertFalse(manager.isDeviceConnected)
            verify(disconnected).onClosedConnection()
            providers.verify { YubiKeyPivProviderManager.removePivProvider() }
        }
    }

    @Test
    fun clearedCallbacksDoNotReceiveHardwareEvents() {
        val connected = mock<IConnectionCallback>()
        val disconnected = mock<IDisconnectionCallback>()
        manager.setConnectionCallback(connected)
        manager.setDisconnectionCallback(disconnected)
        manager.clearConnectionCallback()
        manager.clearDisconnectionCallback()
        manager.startDiscovery(activity)
        discovery.invoke(device)
        val removal = argumentCaptor<Runnable>()
        verify(device).setOnClosed(removal.capture())
        Mockito.mockStatic(YubiKeyPivProviderManager::class.java).use {
            removal.firstValue.run()
        }
        verifyNoInteractions(connected, disconnected)
    }

    @Test
    fun stopDiscoveryReleasesDeviceAndDisablesUsbManager() {
        manager.startDiscovery(activity)
        discovery.invoke(device)
        manager.stopDiscovery(activity)
        assertFalse(manager.isDeviceConnected)
        verify(hardware.constructed().single()).disable()
    }

    @Test
    fun destructionStopsDiscovery() {
        manager.startDiscovery(activity)
        discovery.invoke(device)
        manager.onDestroy(activity)
        assertFalse(manager.isDeviceConnected)
        verify(hardware.constructed().single()).disable()
    }

    @Test
    fun missingDeviceReportsFailureInsteadOfSession() {
        manager.requestDeviceSession(sessionCallback)
        verify(sessionCallback).onException(any())
        verify(sessionCallback, never()).onGetSession(any())
    }

    @Test
    fun connectionFailureIsDeliveredUnchanged() {
        val failure = IOException("synthetic USB removal")
        respond(Result.failure(failure))
        manager.requestDeviceSession(sessionCallback)
        verify(sessionCallback).onException(failure)
        verify(sessionCallback, never()).onGetSession(any())
    }

    @Test
    fun successfulConnectionCreatesSmartcardSession() {
        respond(Result.success(mock<UsbSmartCardConnection>()))
        Mockito.mockConstruction(PivSession::class.java).use { sessions ->
            manager.requestDeviceSession(sessionCallback)
            verify(sessionCallback).onGetSession(isA<YubiKitSmartcardSession>())
            verify(sessionCallback, never()).onException(any())
            assertEquals(1, sessions.constructed().size)
        }
    }

    @Test
    fun sessionConsumerFailureIsRoutedToExceptionCallback() {
        respond(Result.success(mock<UsbSmartCardConnection>()))
        val failure = IOException("synthetic certificate enumeration failure")
        doThrow(failure).whenever(sessionCallback).onGetSession(any())
        Mockito.mockConstruction(PivSession::class.java).use {
            manager.requestDeviceSession(sessionCallback)
        }
        verify(sessionCallback).onException(failure)
    }

    @Test
    fun providerCallbackWithoutDeviceReportsMissingUsbConnection() {
        val callback = mock<Callback<Result<PivSession, Exception>>>()
        manager.pivProviderCallback.invoke(callback)
        val result = argumentCaptor<Result<PivSession, Exception>>()
        verify(callback).invoke(result.capture())
        val failure = assertThrows(Exception::class.java) { result.firstValue.value }
        assertEquals("No USB device is currently connected.", failure.message)
    }

    @Test
    fun providerCallbackReturnsTransportFailure() {
        val failure = IOException("synthetic USB provider failure")
        respond(Result.failure(failure))
        val callback = mock<Callback<Result<PivSession, Exception>>>()
        manager.pivProviderCallback.invoke(callback)
        val result = argumentCaptor<Result<PivSession, Exception>>()
        verify(callback).invoke(result.capture())
        assertSame(failure, assertThrows(IOException::class.java) { result.firstValue.value })
    }

    @Test
    fun providerCallbackCreatesPivSessionUsingConnectedDevice() {
        respond(Result.success(mock<UsbSmartCardConnection>()))
        Mockito.mockConstruction(PivSession::class.java).use { sessions ->
            val callback = mock<Callback<Result<PivSession, Exception>>>()
            manager.pivProviderCallback.invoke(callback)
            val result = argumentCaptor<Result<PivSession, Exception>>()
            verify(callback).invoke(result.capture())
            assertSame(sessions.constructed().single(), result.firstValue.value)
        }
    }

    @Test
    fun requestPreparationRegistersProviderWithTelemetry() {
        val telemetry = mock<ICertBasedAuthTelemetryHelper>()
        Mockito.mockStatic(YubiKeyPivProviderManager::class.java).use { providers ->
            manager.initBeforeProceedingWithRequest(telemetry)
            providers.verify { YubiKeyPivProviderManager.addPivProvider(eq(telemetry), any()) }
        }
    }

    private fun respond(result: Result<UsbSmartCardConnection, IOException>) {
        doAnswer {
            it.getArgument<Callback<Result<UsbSmartCardConnection, IOException>>>(1).invoke(result)
            null
        }.whenever(device).requestConnection(eq(UsbSmartCardConnection::class.java), any())
        manager.startDiscovery(activity)
        discovery.invoke(device)
    }
}
