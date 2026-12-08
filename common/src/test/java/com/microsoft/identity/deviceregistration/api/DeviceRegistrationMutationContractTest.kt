// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.deviceregistration.api

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.microsoft.identity.common.internal.activebrokerdiscovery.IBrokerDiscoveryClient
import com.microsoft.identity.common.internal.broker.BrokerData
import com.microsoft.identity.common.internal.broker.IInstallCertCallback
import com.microsoft.identity.common.internal.broker.InstallCertActivityLauncher
import com.microsoft.identity.common.internal.broker.ipc.BrokerOperationBundle
import com.microsoft.identity.common.internal.broker.ipc.IIpcStrategy
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.interfaces.IStorageSupplier
import com.microsoft.identity.deviceregistration.AndroidDeviceRegistrationProtocolPacker
import com.microsoft.identity.deviceregistration.DeviceRegistrationIpcStrategiesProvider
import com.microsoft.identity.deviceregistration.java.DrsDiscoveryEndpoint
import com.microsoft.identity.deviceregistration.java.api.DeviceRegistrationRecord
import com.microsoft.identity.deviceregistration.java.protocol.parameters.*
import com.microsoft.identity.deviceregistration.java.protocol.response.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/** Exercises registration mutations through real protocol serialization and controller IPC packing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class DeviceRegistrationMutationContractTest {
    private val correlationId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val record = DeviceRegistrationRecord("synthetic-tenant", null, "synthetic-device", true, false)
    private val strategy = mock<IIpcStrategy>()
    private val packer = AndroidDeviceRegistrationProtocolPacker()

    @Test
    fun registeringWithTokensPreservesCredentialsSharedDeviceAndDiscoveryEnvironment() {
        val app = application(packer.pack(DeviceRegistrationWithTokensV0Response(correlationId, record)))

        val result = app.deviceRegistrationWithTokens("synthetic-id", "synthetic-access",
            "synthetic-refresh", true, correlationId, DrsDiscoveryEndpoint.PPE)

        val sent = DeviceRegistrationWithTokensV0Parameters.create(sentParameters())
        assertEquals(correlationId, sent.correlationId)
        assertEquals("synthetic-id", sent.idToken)
        assertEquals("synthetic-access", sent.accessToken)
        assertEquals("synthetic-refresh", sent.refreshToken)
        assertEquals("PPE", sent.discoveryEndpointName)
        assertTrue(sent.isRegisterAsSharedDevice)
        assertEquals(record.deviceId, result.deviceId)
    }

    @Test
    fun defaultRegistrationOverloadUsesTheProductionDiscoveryEnvironment() {
        val app = application(packer.pack(DeviceRegistrationWithTokensV0Response(correlationId, record)))

        app.deviceRegistrationWithTokens("synthetic-id", "synthetic-access", "synthetic-refresh", false, correlationId)

        val sent = DeviceRegistrationWithTokensV0Parameters.create(sentParameters())
        assertEquals("PROD", sent.discoveryEndpointName)
        assertFalse(sent.isRegisterAsSharedDevice)
    }

    @Test
    fun encryptedPreauthorizationCannotBeMistakenForAnUnencryptedChallenge() {
        val app = application(packer.pack(DeviceRegistrationPreAuthorizedV0Response(correlationId, record)))

        val result = app.registerWithEncryptedPreAuthorizedToken("synthetic-tenant", "synthetic-encrypted",
            true, correlationId, DrsDiscoveryEndpoint.PPE)

        val sent = DeviceRegistrationPreAuthorizedV0Parameters.create(sentParameters())
        assertTrue(sent.isChallengeEncrypted)
        assertTrue(sent.isRegisterAsSharedDevice)
        assertEquals("PPE", sent.discoveryEndpointName)
        assertEquals("synthetic-encrypted", sent.preAuthorizedJoinChallenge)
        assertEquals(record.deviceId, result.deviceId)
    }

    @Test
    fun unencryptedPreauthorizationPreservesItsChallengeAndDefaultEnvironment() {
        val app = application(packer.pack(DeviceRegistrationPreAuthorizedV0Response(correlationId, record)))

        app.registerWithPreAuthorizedToken("synthetic-tenant", "synthetic-challenge", false, correlationId)

        val sent = DeviceRegistrationPreAuthorizedV0Parameters.create(sentParameters())
        assertFalse(sent.isChallengeEncrypted)
        assertEquals("synthetic-challenge", sent.preAuthorizedJoinChallenge)
        assertEquals("synthetic-tenant", sent.tenantId)
        assertEquals("PROD", sent.discoveryEndpointName)
    }

    @Test
    fun leavingARegistrationSendsTheExactRegistrationIdentity() {
        val app = application(packer.pack(UnregisterDeviceV0Response(correlationId)))

        app.leave(record, correlationId)

        val sent = UnregisterDeviceV0Parameters.create(sentParameters())
        assertEquals(correlationId, sent.correlationId)
        assertEquals(record.deviceId, sent.deviceRegistrationRecord.deviceId)
        assertEquals(record.tenantId, sent.deviceRegistrationRecord.tenantId)
    }

    @Test
    fun silentCertificateInstallationReturnsTheActualBrokerResult() {
        for (installed in listOf(true, false)) {
            val localStrategy = mock<IIpcStrategy>()
            val app = application(packer.pack(InstallCertificateSilentlyV0Response(correlationId, installed)), localStrategy)

            assertEquals(installed, app.installCertSilently(record, correlationId))
            val sent = InstallCertificateSilentlyV0Parameters.create(sentParameters(localStrategy))
            assertEquals(record.deviceId, sent.deviceRegistrationRecord.deviceId)
        }
    }

    @Test
    fun interactiveCertificateInstallationBuildsAnExplicitBrokerIntentWithItsExtras() {
        val response = GetInstallWpjCertificateIntentRequestV0Response(correlationId,
            "synthetic.broker.CertificateActivity", "synthetic.broker", "synthetic-result",
            "synthetic-error", mapOf("synthetic-key" to "synthetic-value"))
        val app = application(packer.pack(response))
        val activity = mock<Activity>()
        val callback = mock<IInstallCertCallback>()

        Mockito.mockStatic(InstallCertActivityLauncher::class.java).use { launcher ->
            app.installCert(record, activity, callback, correlationId)

            launcher.verify {
                InstallCertActivityLauncher.installCertificate(eq(activity),
                    argThat<Intent> {
                        component?.packageName == "synthetic.broker" &&
                            component?.className == "synthetic.broker.CertificateActivity" &&
                            getStringExtra("synthetic-key") == "synthetic-value"
                    }, eq(callback), eq("synthetic-result"), eq("synthetic-error"))
            }
        }
        verifyNoInteractions(callback)
    }

    @Test
    fun malformedCertificateIntentResponseIsReturnedThroughTheErrorCallback() {
        val app = application(Bundle())
        val callback = mock<IInstallCertCallback>()

        app.installCert(record, mock(), callback, correlationId)

        verify(callback).onError(any())
        verify(callback, never()).onSuccess(any())
    }

    private fun application(response: Bundle, ipc: IIpcStrategy = strategy): DeviceRegistrationClientApplication {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = mock<IStorageSupplier>(defaultAnswer = Mockito.RETURNS_DEEP_STUBS)
        val components = mock<IPlatformComponents>()
        whenever(components.storageSupplier).thenReturn(storage)
        val discovery = mock<IBrokerDiscoveryClient>()
        whenever(discovery.getActiveBroker(false)).thenReturn(BrokerData("synthetic.broker", "synthetic-signature"))
        whenever(ipc.getType()).thenReturn(IIpcStrategy.Type.CONTENT_PROVIDER)
        whenever(ipc.communicateToBroker(any())).thenReturn(response)
        val provider = object : DeviceRegistrationIpcStrategiesProvider(false) {
            override fun getStrategies(context: Context, components: IPlatformComponents,
                activeBrokerPackageName: String): MutableList<IIpcStrategy> = mutableListOf(ipc)
        }
        return DeviceRegistrationClientApplication(context, components, discovery, provider)
    }

    private fun sentParameters(ipc: IIpcStrategy = strategy): ByteArray {
        val request = argumentCaptor<BrokerOperationBundle>()
        verify(ipc).communicateToBroker(request.capture())
        return requireNotNull(request.firstValue.bundle!!.getByteArray("protocol.data"))
    }
}
