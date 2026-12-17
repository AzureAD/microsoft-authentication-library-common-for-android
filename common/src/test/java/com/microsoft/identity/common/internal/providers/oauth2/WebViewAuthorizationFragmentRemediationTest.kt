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

import android.content.Intent
import android.app.Activity
import android.os.Build
import android.os.Looper
import androidx.activity.result.ActivityResultLauncher
import com.microsoft.identity.common.internal.ui.webview.AzureActiveDirectoryWebViewClient
import com.microsoft.identity.common.internal.ui.webview.ComplianceRemediationHandler
import com.microsoft.identity.common.internal.ui.webview.ComplianceRemediationTelemetry
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserProtocolCoordinator
import com.microsoft.identity.common.java.AuthenticationConstants.LocalBroadcasterAliases.RETURN_AUTHORIZATION_REQUEST_RESULT
import com.microsoft.identity.common.java.opentelemetry.DefaultOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.IOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import com.microsoft.identity.common.java.providers.RawAuthorizationResult
import com.microsoft.identity.common.java.util.ported.LocalBroadcaster
import com.microsoft.identity.common.java.util.ported.PropertyBag
import io.opentelemetry.api.trace.Span
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.timeout
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
@LooperMode(LooperMode.Mode.PAUSED)
class WebViewAuthorizationFragmentRemediationTest {
    private val fragment = CancellationCapturingFragment()
    private val handler = mock<ComplianceRemediationHandler>()
    private val launcher = mock<ActivityResultLauncher<Intent>>()
    private val client = spy(AzureActiveDirectoryWebViewClient(
        Robolectric.buildActivity(Activity::class.java).get(), mock(), {},
        "msauth://synthetic.app/redirect", mock<SwitchBrowserProtocolCoordinator>(), null, false))

    init {
        setField("mAADWebViewClient", client)
    }

    private fun attachHandoff() {
        setField("mComplianceRemediationHandler", handler)
        setField("mComplianceRemediationLauncher", launcher)
        client.setComplianceRemediationHandler(handler)
        clearInvocations(client)
    }

    private fun setField(name: String, value: Any?) {
        WebViewAuthorizationFragment::class.java.getDeclaredField(name).apply {
            isAccessible = true
            set(fragment, value)
        }
    }

    @Test
    fun terminalResultInvalidatesAndDetachesHandoffExactlyOnce() {
        attachHandoff()
        val result = RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED)
        fragment.sendResult(result)
        fragment.sendResult(result)
        verify(handler, times(1)).invalidate("CANCELLED")
        verify(handler).finishTelemetry()
        verify(launcher, times(1)).unregister()
        verify(client, times(1)).setComplianceRemediationHandler(null)
    }

    @Test
    fun propertyBagConstructionDoesNotReleaseRemediationResources() {
        attachHandoff()
        val telemetry = mock<ComplianceRemediationTelemetry>()
        client.setComplianceRemediationTelemetry(telemetry)
        clearInvocations(client)
        val result = RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED)

        assertNotNull(fragment.propertyBagFromAuthorizationResult(result))

        verifyNoInteractions(handler, launcher, client, telemetry)
    }

    @Test
    fun terminalResultReleasesRemediationResourcesBeforeBroadcastDelivery() {
        attachHandoff()
        val receiver = mock<LocalBroadcaster.IReceiverCallback>()
        LocalBroadcaster.resetBroadcast()
        LocalBroadcaster.INSTANCE.registerCallback(RETURN_AUTHORIZATION_REQUEST_RESULT, receiver)
        try {
            fragment.sendResult(RawAuthorizationResult.ResultCode.CANCELLED)

            verify(receiver, timeout(5000)).onReceive(any())
            inOrder(handler, launcher, client, receiver) {
                verify(handler).invalidate("CANCELLED")
                verify(handler).finishTelemetry()
                verify(client).setComplianceRemediationHandler(null)
                verify(launcher).unregister()
                verify(receiver).onReceive(any())
            }
        } finally {
            LocalBroadcaster.INSTANCE.unregisterCallback(RETURN_AUTHORIZATION_REQUEST_RESULT)
        }
    }

    @Test
    fun disabledCohortWithoutHandlerClosesOnceAndCannotReopenAfterTeardown() {
        val span = mock<Span>()
        val factory = mock<IOTelSpanFactory>()
        whenever(factory.createSpanFromParent(any(), anyOrNull(), any())).thenReturn(span)
        OTelUtility.setSpanFactory(factory)
        try {
            val telemetry = client.initializeComplianceRemediationTelemetry()
            telemetry.recordNavigation(false, false, "browser_compliance")
            verify(span, never()).end()

            fragment.sendResult(
                RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED))
            fragment.onDestroyView()
            telemetry.recordNavigation(true, true, "msauth_compliance")

            verify(span).end()
            verify(factory).createSpanFromParent(eq("ComplianceRemediation"), anyOrNull(), eq(""))
            verifyNoInteractions(handler, launcher)
        } finally {
            OTelUtility.setSpanFactory(DefaultOTelSpanFactory())
        }
    }

    @Test
    fun backgroundCompletionInvalidatesDisabledObservationBeforeMainThreadFinalization() {
        val telemetry = mock<ComplianceRemediationTelemetry>()
        client.setComplianceRemediationTelemetry(telemetry)
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit {
                fragment.sendResult(
                    RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.SDK_CANCELLED))
            }.get(5, TimeUnit.SECONDS)

            verify(telemetry).invalidate()
            verify(telemetry, never()).finish()
            shadowOf(Looper.getMainLooper()).idle()
            verify(telemetry).finish()
            verifyNoInteractions(handler, launcher)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun viewDestructionInvalidatesPendingReturn() {
        attachHandoff()
        fragment.onDestroyView()
        verify(handler).invalidate("view_destroyed")
        verify(launcher).unregister()
        verify(client).setComplianceRemediationHandler(null)
    }

    @Test
    fun fragmentDestructionInvalidatesPendingReturn() {
        attachHandoff()
        fragment.onDestroy()
        verify(handler).invalidate("fragment_destroyed")
        verify(launcher).unregister()
    }

    @Test
    fun backgroundTerminalResultNeverUnregistersLauncherOffMainThread() {
        attachHandoff()
        doAnswer {
            assertSame("Telemetry finalization must run on main", Looper.getMainLooper().thread, Thread.currentThread())
            null
        }.whenever(handler).finishTelemetry()
        doAnswer {
            assertSame("Activity Result cleanup must run on main", Looper.getMainLooper().thread, Thread.currentThread())
            null
        }.whenever(launcher).unregister()
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit {
                fragment.sendResult(
                    RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.SDK_CANCELLED))
            }.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            verify(handler, atLeastOnce()).invalidate("SDK_CANCELLED")
            verify(handler).finishTelemetry()
            verify(launcher).unregister()
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun replacementCancellationReceiverInvalidatesHandoffBeforeUiCleanup() {
        attachHandoff()
        val receiver = AuthorizationFragment::class.java.getDeclaredField("mCancelRequestReceiver").run {
            isAccessible = true
            get(fragment) as LocalBroadcaster.IReceiverCallback
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit { receiver.onReceive(PropertyBag()) }.get(5, TimeUnit.SECONDS)
            assertEquals(RawAuthorizationResult.ResultCode.SDK_CANCELLED, fragment.result!!.resultCode)
            verify(handler).invalidate("SDK_CANCELLED")
            verify(handler, never()).finishTelemetry()
            verify(launcher, never()).unregister()
            shadowOf(Looper.getMainLooper()).idle()
            verify(handler).finishTelemetry()
            verify(launcher).unregister()
            verify(client).setComplianceRemediationHandler(null)
        } finally {
            executor.shutdownNow()
        }
    }

    class CancellationCapturingFragment : WebViewAuthorizationFragment() {
        var result: RawAuthorizationResult? = null

        public override fun propertyBagFromAuthorizationResult(result: RawAuthorizationResult): PropertyBag {
            this.result = result
            return super.propertyBagFromAuthorizationResult(result)
        }

        override fun finish() = Unit
    }
}
