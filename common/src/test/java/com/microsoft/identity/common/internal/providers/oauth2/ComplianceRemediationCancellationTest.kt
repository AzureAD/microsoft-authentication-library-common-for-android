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

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.activity.result.ActivityResultLauncher
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.COMPANY_PORTAL_APP_PACKAGE_NAME
import com.microsoft.identity.common.internal.broker.BrokerValidator
import com.microsoft.identity.common.internal.broker.PackageHelper
import com.microsoft.identity.common.internal.ui.webview.AzureActiveDirectoryWebViewClient
import com.microsoft.identity.common.internal.ui.webview.ComplianceRemediationHandler
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserProtocolCoordinator
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.logging.DiagnosticContext
import com.microsoft.identity.common.java.providers.RawAuthorizationResult
import com.microsoft.identity.common.java.ui.webview.authorization.IAuthorizationCompletionCallback
import com.microsoft.identity.common.java.util.ported.LocalBroadcaster
import com.microsoft.identity.common.java.util.ported.PropertyBag
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
@LooperMode(LooperMode.Mode.PAUSED)
class ComplianceRemediationCancellationTest {
    private val activity = spy(Robolectric.buildActivity(Activity::class.java).get())
    private val packages = mock<PackageManager>()
    private val policies = mock<DevicePolicyManager>()
    private val launcher = mock<ActivityResultLauncher<Intent>>()
    private val webView = mock<WebView>()
    private val fragment = CapturingFragment()
    private val flights = mock<IFlightsProvider>()
    private val target = ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
            packageName = COMPANY_PORTAL_APP_PACKAGE_NAME
            name = "synthetic.RemediationActivity"
            applicationInfo = ApplicationInfo().apply { packageName = COMPANY_PORTAL_APP_PACKAGE_NAME }
        }
    }
    private lateinit var client: RecordingClient
    private lateinit var handoff: ComplianceRemediationHandler
    private lateinit var helpers: MockedConstruction<PackageHelper>
    private lateinit var validators: MockedConstruction<BrokerValidator>
    private var active = true
    private val portal = "browser://portal.manage-beta.microsoft.com/?portalAction=Compliance"
    private val complianceRedirect = "msauth://compliance?intuneRedirectUrl=" +
        Uri.encode("https://example.test/continue")
    private val executor = Executors.newSingleThreadExecutor()

    @Before
    fun setUp() {
        whenever(flights.isFlightEnabled(CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN)).thenReturn(true)
        whenever(flights.isFlightEnabled(CommonFlight.ENABLE_MSAUTH_COMPLIANCE_REMEDIATION_RETURN))
            .thenReturn(true)
        val manager = mock<IFlightsManager>()
        whenever(manager.getFlightsProvider(any())).thenReturn(flights)
        CommonFlightsManager.initializeCommonFlightsManager(manager)
        doReturn(packages).whenever(activity).packageManager
        doReturn(policies).whenever(activity).getSystemService(Activity.DEVICE_POLICY_SERVICE)
        whenever(policies.isProfileOwnerApp(COMPANY_PORTAL_APP_PACKAGE_NAME)).thenReturn(true)
        whenever(packages.resolveActivity(any<Intent>(), any<Int>())).thenReturn(target)
        helpers = Mockito.mockConstruction(PackageHelper::class.java) { helper, _ ->
            whenever(helper.isPackageInstalledAndEnabled(COMPANY_PORTAL_APP_PACKAGE_NAME)).thenReturn(true)
        }
        validators = Mockito.mockConstruction(BrokerValidator::class.java) { validator, _ ->
            whenever(validator.isSignedByKnownKeys(eq(COMPANY_PORTAL_APP_PACKAGE_NAME), any())).thenReturn(true)
        }
        client = RecordingClient(activity, fragment.AuthorizationCompletionCallback())
        val telemetry = client.initializeComplianceRemediationTelemetry()
        handoff = ComplianceRemediationHandler(activity, launcher, { if (active) webView else null },
            { webView.loadUrl("https://login.example.test/original") }, {}, telemetry)
        setField("mComplianceRemediationHandler", handoff)
        setField("mComplianceRemediationLauncher", launcher)
        setField("mAADWebViewClient", client)
        client.setComplianceRemediationHandler(handoff)
    }

    @After
    fun tearDown() {
        handoff.invalidate()
        shadowOf(Looper.getMainLooper()).idle()
        handoff.finishTelemetry()
        validators.close()
        helpers.close()
        executor.shutdownNow()
        CommonFlightsManager.resetFlightsManager()
        DiagnosticContext.INSTANCE.clear()
    }

    @Test
    fun cancellationDuringResolutionConsumesBrowserComplianceNavigation() {
        cancelDuringResolution(portal, target)
    }

    @Test
    fun cancellationDuringResolutionConsumesCustomComplianceNavigation() {
        cancelDuringResolution(complianceRedirect, target)
    }

    @Test
    fun cancellationThenUnresolvedTargetCannotFallBackToWebsite() {
        cancelDuringResolution(portal, null)
    }

    @Test
    fun cancellationThenResolutionSecurityExceptionCannotFallBackToWebsite() {
        cancelDuringResolution(portal, target, SecurityException("synthetic resolution denial"))
    }

    @Test
    fun cancellationThenLaunchNotFoundCannotFallBackToWebsite() {
        doAnswer {
            cancelAuthorization(onMain = true)
            throw ActivityNotFoundException("synthetic launch disappearance")
        }.whenever(launcher).launch(any())

        assertTrue(client.shouldOverrideUrlLoading(webView, navigation(portal)))

        assertNoContinuationAfterCancellation()
        verify(launcher).launch(any())
    }

    @Test
    fun cancellationThenLaunchSecurityExceptionCannotFallBackToWebsite() {
        doAnswer {
            cancelAuthorization(onMain = true)
            throw SecurityException("synthetic launch denial")
        }.whenever(launcher).launch(any())

        assertTrue(client.shouldOverrideUrlLoading(webView, navigation(portal)))

        assertNoContinuationAfterCancellation()
        verify(launcher).launch(any())
    }

    @Test
    fun cancellationBeforeNavigationConsumesTheNavigation() {
        cancelAuthorization()

        assertTrue(client.shouldOverrideUrlLoading(webView, navigation(portal)))

        assertNoContinuationAfterCancellation()
        verify(launcher, never()).launch(any())
    }

    @Test
    fun cancellationBeforeCleanupConsumesBrowserComplianceNavigationWithMasterFlightDisabled() {
        assertPreCleanupNavigationConsumed(portal, CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN)
    }

    @Test
    fun cancellationBeforeCleanupConsumesCustomComplianceNavigationWithMasterFlightDisabled() {
        assertPreCleanupNavigationConsumed(
            complianceRedirect, CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN)
    }

    @Test
    fun cancellationBeforeCleanupConsumesCustomComplianceNavigationWithSubFlightDisabled() {
        assertPreCleanupNavigationConsumed(
            complianceRedirect, CommonFlight.ENABLE_MSAUTH_COMPLIANCE_REMEDIATION_RETURN)
    }

    @Test
    fun cancellationAfterCleanupConsumesBrowserComplianceNavigation() {
        assertPostCleanupNavigationConsumed(portal)
    }

    @Test
    fun cancellationAfterCleanupConsumesCustomComplianceNavigation() {
        assertPostCleanupNavigationConsumed(complianceRedirect)
    }

    @Test
    fun cancellationAfterCleanupConsumesBrowserComplianceNavigationWithMasterFlightDisabled() {
        assertPostCleanupNavigationConsumed(portal, CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN)
    }

    @Test
    fun cancellationAfterCleanupConsumesCustomComplianceNavigationWithMasterFlightDisabled() {
        assertPostCleanupNavigationConsumed(
            complianceRedirect, CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN)
    }

    @Test
    fun cancellationAfterCleanupConsumesCustomComplianceNavigationWithSubFlightDisabled() {
        assertPostCleanupNavigationConsumed(
            complianceRedirect, CommonFlight.ENABLE_MSAUTH_COMPLIANCE_REMEDIATION_RETURN)
    }

    @Test
    fun cancellationBetweenHandlerDecisionAndBrowserFallbackConsumesTheNavigation() {
        cancelBeforeFallback(portal)
    }

    @Test
    fun cancellationBetweenHandlerDecisionAndCustomRedirectFallbackConsumesTheNavigation() {
        cancelBeforeFallback(complianceRedirect)
    }

    @Test
    fun inactiveAuthorizationDoesNotLaunchManagementAppOrWebsite() {
        active = false

        assertTrue(client.shouldOverrideUrlLoading(webView, navigation(portal)))

        verify(launcher, never()).launch(any())
        assertTrue(client.browserAttempts.isEmpty())
        assertTrue(fragment.results.isEmpty())
    }

    @Test
    fun authorizationBecomingInactiveDuringResolutionCannotDispatch() {
        whenever(packages.resolveActivity(any<Intent>(), any<Int>())).thenAnswer {
            active = false
            target
        }

        assertTrue(client.shouldOverrideUrlLoading(webView, navigation(portal)))

        verify(launcher, never()).launch(any())
        assertTrue(client.browserAttempts.isEmpty())
        assertTrue(fragment.results.isEmpty())
    }

    @Test
    fun liveUnresolvedTargetStillUsesWebsiteFallback() {
        whenever(packages.resolveActivity(any<Intent>(), any<Int>())).thenReturn(null)
        assertLiveFallback()
        verify(launcher, never()).launch(any())
    }

    @Test
    fun liveResolutionSecurityExceptionStillUsesWebsiteFallback() {
        whenever(packages.resolveActivity(any<Intent>(), any<Int>()))
            .thenThrow(SecurityException("synthetic resolution denial"))
        assertLiveFallback()
    }

    @Test
    fun liveLaunchNotFoundStillUsesWebsiteFallback() {
        doThrow(ActivityNotFoundException("synthetic launch disappearance"))
            .whenever(launcher).launch(any())
        assertLiveFallback()
    }

    @Test
    fun liveLaunchSecurityExceptionStillUsesWebsiteFallback() {
        doThrow(SecurityException("synthetic launch denial")).whenever(launcher).launch(any())
        assertLiveFallback()
    }

    @Test
    fun unexpectedLaunchFailureStillPropagates() {
        val failure = IllegalStateException("synthetic unexpected launch failure")
        doThrow(failure).whenever(launcher).launch(any())

        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            client.shouldOverrideUrlLoading(webView, navigation(portal))
        })

        assertTrue(client.browserAttempts.isEmpty())
        assertTrue(fragment.results.isEmpty())
    }

    private fun assertPreCleanupNavigationConsumed(url: String, disabledFlight: CommonFlight) {
        cancelAuthorization()
        verify(launcher, never()).unregister()
        whenever(flights.isFlightEnabled(disabledFlight)).thenReturn(false)

        assertTrue(client.shouldOverrideUrlLoading(webView, navigation(url)))

        assertNoContinuationAfterCancellation()
        verify(launcher, never()).launch(any())
    }

    private fun assertPostCleanupNavigationConsumed(url: String, disabledFlight: CommonFlight? = null) {
        cancelAuthorization()
        shadowOf(Looper.getMainLooper()).idle()
        verify(launcher).unregister()
        disabledFlight?.let { whenever(flights.isFlightEnabled(it)).thenReturn(false) }

        assertTrue(client.shouldOverrideUrlLoading(webView, navigation(url)))

        assertNoContinuationAfterCancellation()
        verify(launcher, never()).launch(any())
    }

    private fun cancelBeforeFallback(url: String) {
        whenever(packages.resolveActivity(any<Intent>(), any<Int>())).thenReturn(null)
        handoff = spy(handoff)
        setField("mComplianceRemediationHandler", handoff)
        client.setComplianceRemediationHandler(handoff)
        doAnswer {
            val consumed = it.callRealMethod() as Boolean
            cancelAuthorization()
            consumed
        }.whenever(handoff).tryLaunch()

        assertTrue(client.shouldOverrideUrlLoading(webView, navigation(url)))

        assertNoContinuationAfterCancellation()
    }

    private fun cancelDuringResolution(url: String, result: ResolveInfo?, failure: RuntimeException? = null) {
        whenever(packages.resolveActivity(any<Intent>(), any<Int>())).thenAnswer {
            cancelAuthorization()
            verify(launcher, never()).unregister()
            if (failure != null) throw failure
            result
        }

        assertTrue(client.shouldOverrideUrlLoading(webView, navigation(url)))

        assertNoContinuationAfterCancellation()
        verify(launcher, never()).launch(any())
    }

    private fun assertLiveFallback() {
        assertTrue(client.shouldOverrideUrlLoading(webView, navigation(portal)))
        assertEquals(listOf(portal), client.browserAttempts)
        assertEquals(listOf(RawAuthorizationResult.ResultCode.CANCELLED), fragment.results.map { it.resultCode })
    }

    private fun cancelAuthorization(onMain: Boolean = false) {
        val receiver = AuthorizationFragment::class.java.getDeclaredField("mCancelRequestReceiver").run {
            isAccessible = true
            get(fragment) as LocalBroadcaster.IReceiverCallback
        }
        if (onMain) {
            receiver.onReceive(PropertyBag())
        } else {
            executor.submit { receiver.onReceive(PropertyBag()) }.get(5, TimeUnit.SECONDS)
        }
    }

    private fun assertNoContinuationAfterCancellation() {
        assertTrue(client.browserAttempts.isEmpty())
        assertEquals(listOf(RawAuthorizationResult.ResultCode.SDK_CANCELLED), fragment.results.map { it.resultCode })
        verify(webView, never()).loadUrl(any<String>())
    }

    private fun navigation(url: String) = mock<WebResourceRequest> {
        on { this.url } doReturn Uri.parse(url)
        on { isForMainFrame } doReturn true
    }

    private fun setField(name: String, value: Any?) {
        WebViewAuthorizationFragment::class.java.getDeclaredField(name).apply {
            isAccessible = true
            set(fragment, value)
        }
    }

    class CapturingFragment : WebViewAuthorizationFragment() {
        val results = mutableListOf<RawAuthorizationResult>()
        public override fun propertyBagFromAuthorizationResult(result: RawAuthorizationResult): PropertyBag {
            val bag = super.propertyBagFromAuthorizationResult(result)
            results += result
            return bag
        }
        override fun finish() = Unit
    }

    class RecordingClient(
        activity: Activity,
        callback: IAuthorizationCompletionCallback,
    ) : AzureActiveDirectoryWebViewClient(activity, callback, {}, "msauth://synthetic.app/redirect",
        mock<SwitchBrowserProtocolCoordinator>(), null, false) {
        val browserAttempts = mutableListOf<String>()
        override fun openLinkInBrowser(url: String) {
            browserAttempts += url
        }
    }
}
