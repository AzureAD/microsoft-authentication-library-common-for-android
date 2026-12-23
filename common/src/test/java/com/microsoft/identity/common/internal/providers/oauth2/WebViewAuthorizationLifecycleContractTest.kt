// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.providers.oauth2

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import androidx.fragment.app.FragmentActivity
import androidx.activity.result.ActivityResultLauncher
import com.microsoft.identity.common.R
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentKey.*
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.COMPANY_PORTAL_APP_PACKAGE_NAME
import com.microsoft.identity.common.internal.authapp.AuthAppLocalHeader
import com.microsoft.identity.common.internal.broker.BrokerValidator
import com.microsoft.identity.common.internal.broker.PackageHelper
import com.microsoft.identity.common.internal.ui.webview.AzureActiveDirectoryWebViewClient
import com.microsoft.identity.common.internal.ui.webview.ComplianceRemediationHandler
import com.microsoft.identity.common.internal.ui.webview.ComplianceRemediationTelemetry
import com.microsoft.identity.common.internal.ui.webview.OnPageLoadedCallback
import com.microsoft.identity.common.internal.fido.FidoManagerFactory
import com.microsoft.identity.common.internal.fido.IFidoManagerProvider
import com.microsoft.identity.common.internal.ui.webview.ProcessUtil
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserProtocolCoordinator
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserStatusCallback
import com.microsoft.identity.common.java.constants.FidoConstants
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightConfig
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.logging.DiagnosticContext
import com.microsoft.identity.common.java.opentelemetry.DefaultOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.IOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import com.microsoft.identity.common.java.providers.RawAuthorizationResult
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

/** Drives the fragment's public view lifecycle with real state and mocked Android view boundaries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class WebViewAuthorizationLifecycleContractTest {
    private val host = Robolectric.buildActivity(FragmentActivity::class.java).setup()
    private val activity = host.get()
    private val fragment = spy(ResultCapturingFragment())
    private val coordinator = mock<SwitchBrowserProtocolCoordinator>()
    private val webView = mock<WebView>()
    private val settings = mock<WebSettings>()
    private val progress = mock<ProgressBar>()
    private val root = mock<View>()
    private val inflater = mock<LayoutInflater>()
    private val flights = mock<IFlightsProvider>()
    private lateinit var clients: MockedConstruction<AzureActiveDirectoryWebViewClient>
    private lateinit var pageLoaded: OnPageLoadedCallback
    private val requestUrl = "https://login.example.test/tenant/authorize?client_id=synthetic"
    private val headers = hashMapOf("synthetic-header" to "synthetic-value")

    @Before
    fun setUp() {
        whenever(flights.getIntValue(any())).thenAnswer {
            it.getArgument<IFlightConfig>(0).defaultValue as Int
        }
        val manager = mock<IFlightsManager>()
        whenever(manager.getFlightsProvider(any())).thenReturn(flights)
        CommonFlightsManager.initializeCommonFlightsManager(manager)
        clients = Mockito.mockConstruction(AzureActiveDirectoryWebViewClient::class.java) { client, context ->
            pageLoaded = context.arguments()[2] as OnPageLoadedCallback
            whenever(client.initializeComplianceRemediationTelemetry()).thenReturn(
                ComplianceRemediationTelemetry(activity, null, null))
        }
        doReturn(activity).whenever(fragment).activity
        doReturn(activity).whenever(fragment).context
        fragment.setSwitchBrowserProtocolCoordinator(coordinator)
        whenever(webView.settings).thenReturn(settings)
        whenever(settings.userAgentString).thenReturn("synthetic-agent")
        whenever(root.findViewById<WebView>(R.id.common_auth_webview)).thenReturn(webView)
        whenever(root.findViewById<ProgressBar>(R.id.common_auth_webview_progressbar)).thenReturn(progress)
        whenever(inflater.inflate(R.layout.common_activity_authentication, null, false)).thenReturn(root)
        whenever(webView.post(any())).thenAnswer {
            it.getArgument<Runnable>(0).run()
            true
        }
        fragment.extractState(state())
    }

    @After
    fun tearDown() {
        WebViewAuthorizationFragment.clearSwitchBrowserBundle()
        clients.closeOnDemand()
        CommonFlightsManager.resetFlightsManager()
        DiagnosticContext.INSTANCE.clear()
        host.pause().stop().destroy()
    }

    @Test
    fun creatingViewLoadsAuthorizationUrlAndPreservesRequestHeaders() {
        assertSame(root, fragment.onCreateView(inflater, null, null))

        verify(webView).loadUrl(requestUrl, headers)
        verify(clients.constructed().single()).setRequestUrl(requestUrl)
        verify(clients.constructed().single()).setRequestHeaders(headers)
        verify(progress).visibility = View.VISIBLE
    }

    @Test
    fun disabledRemediationDoesNotAttachHandoffHandlerForBroker() {
        val telemetry = mock<IOTelSpanFactory>()
        OTelUtility.setSpanFactory(telemetry)
        try {
            Mockito.mockStatic(ProcessUtil::class.java).use { process ->
                process.`when`<Boolean> { ProcessUtil.isRunningOnAuthService(activity) }.thenReturn(true)
                val attached = attachFragmentWithoutView()
                attached.onCreateView(inflater, null, null)
                verify(clients.constructed().single(), never()).setComplianceRemediationHandler(anyOrNull())
                verify(clients.constructed().single()).initializeComplianceRemediationTelemetry()
                verifyNoInteractions(telemetry)
            }
        } finally {
            OTelUtility.setSpanFactory(DefaultOTelSpanFactory())
        }
    }

    @Test
    fun recreatedBrokerViewClosesReplacementObservationBeforeLoadingAuthorization() {
        Mockito.mockStatic(ProcessUtil::class.java).use { process ->
            process.`when`<Boolean> { ProcessUtil.isRunningOnAuthService(activity) }.thenReturn(true)
            val attached = attachFragmentWithoutView()
            attached.onCreateView(inflater, null, null)
            attached.onDestroyView()

            attached.onCreateView(inflater, null, null)

            val replacement = clients.constructed().last()
            inOrder(replacement) {
                verify(replacement).initializeComplianceRemediationTelemetry()
                verify(replacement).closeComplianceRemediation("authorization_closed")
                verify(replacement).setRequestUrl(requestUrl)
            }
        }
    }

    @Test
    fun enabledRemediationAttachesHandoffOnlyForBroker() {
        whenever(flights.isFlightEnabled(CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN)).thenReturn(true)
        Mockito.mockStatic(ProcessUtil::class.java).use { process ->
            process.`when`<Boolean> { ProcessUtil.isRunningOnAuthService(activity) }.thenReturn(true)
            val attached = attachFragmentWithoutView()
            attached.onCreateView(inflater, null, null)
            verify(clients.constructed().single()).setComplianceRemediationHandler(any())
            attached.onDestroyView()
            verify(clients.constructed().single()).closeComplianceRemediation("view_destroyed")
        }
    }

    @Test
    fun enabledRemediationDoesNotAttachHandoffForNonBroker() {
        whenever(flights.isFlightEnabled(CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN)).thenReturn(true)
        val attached = attachFragmentWithoutView()
        attached.onCreateView(inflater, null, null)
        verify(clients.constructed().single(), never()).setComplianceRemediationHandler(anyOrNull())
    }

    @Test
    fun registeredRemediationResultsReachHandlerOnlyBeforeCleanup() {
        whenever(flights.isFlightEnabled(CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN)).thenReturn(true)
        Mockito.mockStatic(ProcessUtil::class.java).use { process ->
            process.`when`<Boolean> { ProcessUtil.isRunningOnAuthService(activity) }.thenReturn(true)
            val attached = attachFragmentWithoutView()
            attached.onCreateView(inflater, null, null)
            val handoff = mock<ComplianceRemediationHandler>()
            WebViewAuthorizationFragment::class.java.getDeclaredField("mComplianceRemediationHandler").apply {
                isAccessible = true
                set(attached, handoff)
            }
            val launcher = WebViewAuthorizationFragment::class.java
                .getDeclaredField("mComplianceRemediationLauncher").run {
                    isAccessible = true
                    @Suppress("UNCHECKED_CAST")
                    get(attached) as ActivityResultLauncher<Intent>
                }
            launcher.launch(Intent("synthetic.COMPLIANCE_REMEDIATION"))
            val firstRequest = shadowOf(activity).nextStartedActivityForResult

            assertTrue(activity.activityResultRegistry.dispatchResult(
                firstRequest.requestCode, Activity.RESULT_CANCELED, Intent()))

            verify(handoff).onRemediationActivityResult(Activity.RESULT_CANCELED)
            verifyNoMoreInteractions(handoff)

            launcher.launch(Intent("synthetic.COMPLIANCE_REMEDIATION"))
            val pendingRequest = shadowOf(activity).nextStartedActivityForResult
            attached.onDestroyView()
            verify(clients.constructed().single()).closeComplianceRemediation("view_destroyed")
            Mockito.clearInvocations(handoff)

            activity.activityResultRegistry.dispatchResult(
                pendingRequest.requestCode, Activity.RESULT_OK, Intent())

            verifyNoInteractions(handoff)
        }
    }

    @Test
    fun remediationReturnDirectlyReplaysOriginalUrlAndHeadersAfterFlightDisabled() {
        whenever(flights.isFlightEnabled(CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN)).thenReturn(true)
        whenever(flights.isFlightEnabled(CommonFlight.ENABLE_AUTH_APP_AVAILABILITY_CONSUMER)).thenReturn(true)
        val brokerActivity = mock<FragmentActivity>()
        val packages = mock<PackageManager>()
        val policies = mock<DevicePolicyManager>()
        val launcher = mock<ActivityResultLauncher<Intent>>()
        whenever(brokerActivity.packageManager).thenReturn(packages)
        whenever(brokerActivity.getSystemService(Context.DEVICE_POLICY_SERVICE)).thenReturn(policies)
        whenever(policies.isProfileOwnerApp(COMPANY_PORTAL_APP_PACKAGE_NAME)).thenReturn(true)
        whenever(packages.resolveActivity(any<Intent>(), any<Int>())).thenReturn(ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = COMPANY_PORTAL_APP_PACKAGE_NAME
                name = "synthetic.RemediationActivity"
                applicationInfo = ApplicationInfo().apply { packageName = COMPANY_PORTAL_APP_PACKAGE_NAME }
            }
        })
        doReturn(brokerActivity).whenever(fragment).activity
        doReturn(true).whenever(fragment).isAdded
        doReturn(root).whenever(fragment).view
        WebViewAuthorizationFragment::class.java.getDeclaredField("mComplianceRemediationLauncher").apply {
            isAccessible = true
            set(fragment, launcher)
        }
        Mockito.mockConstruction(PackageHelper::class.java) { helper, _ ->
            whenever(helper.isPackageInstalledAndEnabled(COMPANY_PORTAL_APP_PACKAGE_NAME)).thenReturn(true)
        }.use {
            Mockito.mockConstruction(BrokerValidator::class.java) { validator, _ ->
                whenever(validator.isSignedByKnownKeys(eq(COMPANY_PORTAL_APP_PACKAGE_NAME), any())).thenReturn(true)
            }.use {
                fragment.extractState(stateWithLocalHeader())
                DiagnosticContext.INSTANCE.requestContext[DiagnosticContext.CORRELATION_ID] = "unrelated-correlation"
                fragment.onCreateView(inflater, null, null)
                val client = clients.constructed().single()
                val handoff = argumentCaptor<ComplianceRemediationHandler>()
                verify(client).setComplianceRemediationHandler(handoff.capture())
                val originalHeaders = argumentCaptor<HashMap<String, String>>()
                verify(webView).loadUrl(eq(requestUrl), originalHeaders.capture())
                assertEquals("\"user%40contoso.com\"", originalHeaders.firstValue["x-ms-authapp-local"])
                val reusableHeaders = argumentCaptor<HashMap<String, String>>()
                verify(client).setRequestHeaders(reusableHeaders.capture())
                assertFalse(reusableHeaders.firstValue.containsKey("x-ms-authapp-local"))
                assertTrue(handoff.firstValue.tryLaunch())
                verify(launcher).launch(argThat {
                    getStringExtra("correlation_id") ==
                        state().getString(DiagnosticContext.CORRELATION_ID)
                })
                client.setRequestUrl("https://synthetic.example/remediation")
                client.setRequestHeaders(hashMapOf("different-header" to "different-value"))
                Mockito.clearInvocations(webView, client, progress)
                whenever(flights.isFlightEnabled(CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN)).thenReturn(false)

                handoff.firstValue.onRemediationActivityResult()
                handoff.firstValue.onRemediationActivityResult()

                val replayHeaders = argumentCaptor<HashMap<String, String>>()
                verify(webView).loadUrl(eq(requestUrl), replayHeaders.capture())
                assertFalse(replayHeaders.firstValue.containsKey("x-ms-authapp-local"))
                assertEquals(headers, replayHeaders.firstValue)
                verify(webView, never()).post(any())
                verify(client).setRequestUrl(requestUrl)
                verify(client).setRequestHeaders(same(replayHeaders.firstValue))
                verify(progress).visibility = View.VISIBLE
                assertNull(fragment.result)
            }
        }
        fragment.onDestroyView()
    }

    private fun attachFragmentWithoutView(): AttachedFragment {
        val attached = AttachedFragment()
        attached.setInstanceState(state())
        attached.setSwitchBrowserProtocolCoordinator(coordinator)
        activity.supportFragmentManager.beginTransaction().add(attached, "authorization").commitNow()
        attached.createView = true
        return attached
    }

    class AttachedFragment : WebViewAuthorizationFragment() {
        var createView = false

        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View? =
            if (createView) super.onCreateView(inflater, container, state) else null
    }

    @Test
    fun viewSetupEnablesWebAuthenticationFeaturesAndUsesRestoredZoomSettings() {
        fragment.extractState(state().apply {
            putBoolean(WEB_VIEW_ZOOM_ENABLED, false)
            putBoolean(WEB_VIEW_ZOOM_CONTROLS_ENABLED, false)
        })

        fragment.onCreateView(inflater, null, null)

        verify(settings).javaScriptEnabled = true
        verify(settings).domStorageEnabled = true
        verify(settings).loadWithOverviewMode = true
        verify(settings).useWideViewPort = true
        verify(settings).builtInZoomControls = false
        verify(settings).setSupportZoom(false)
        verify(settings).userAgentString = argThat { startsWith("synthetic-agent") }
        verify(webView).setWebViewClient(clients.constructed().single())
    }

    @Test
    fun securityFlightDisablesFileContentAndGeolocationAccess() {
        whenever(flights.isFlightEnabled(CommonFlight.ENABLE_WEBVIEW_SECURITY_SETTINGS)).thenReturn(true)

        fragment.onCreateView(inflater, null, null)

        verify(settings).allowFileAccess = false
        verify(settings).allowContentAccess = false
        verify(settings).allowFileAccessFromFileURLs = false
        verify(settings).allowUniversalAccessFromFileURLs = false
        verify(settings).setGeolocationEnabled(false)
    }

    @Test
    fun defaultZoomSettingsRemainEnabledWhenNotPresentInSavedState() {
        fragment.onCreateView(inflater, null, null)

        verify(settings).builtInZoomControls = true
        verify(settings).setSupportZoom(true)
    }

    @Test
    fun completedPageHidesSpinnerAndInjectsTheExpectedUrlAndPostLoadScript() {
        fragment.extractState(state().apply { putString(POST_PAGE_LOADED_URL, "syntheticPostLoad();") })
        fragment.onCreateView(inflater, null, null)

        pageLoaded.onPageLoaded("https://login.example.test/page?x=one two")

        verify(progress).visibility = View.INVISIBLE
        verify(webView).evaluateJavascript(
            argThat { contains("https%3A%2F%2Flogin.example.test%2Fpage%3Fx%3Done+two") && contains("syntheticPostLoad();") },
            isNull()
        )
    }

    @Test
    fun pageLoadedAfterTerminalResultDoesNotInjectJavascriptAgain() {
        fragment.onCreateView(inflater, null, null)
        fragment.sendResult(RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED))

        pageLoaded.onPageLoaded(requestUrl)

        verify(webView, never()).evaluateJavascript(any(), anyOrNull())
    }

    @Test
    fun multiWindowSupportIsEnabledOnlyAfterThePageLoadsWhenFlighted() {
        whenever(flights.isFlightEnabled(CommonFlight.ENABLE_WEBVIEW_MULTIPLE_WINDOWS)).thenReturn(true)
        fragment.onCreateView(inflater, null, null)
        verify(settings, never()).setSupportMultipleWindows(any())

        pageLoaded.onPageLoaded(requestUrl)

        verify(settings).setSupportMultipleWindows(true)
    }

    @Test
    fun backNavigationUsesWebHistoryWithoutCancellingAuthorization() {
        fragment.onCreateView(inflater, null, null)
        whenever(webView.canGoBack()).thenReturn(true)

        fragment.handleBackButtonPressed()

        verify(webView).goBack()
        assertNull(fragment.result)
        assertFalse(fragment.finished)
    }

    @Test
    fun backWithoutWebHistoryCancelsAndFinishesTheAuthorization() {
        fragment.onCreateView(inflater, null, null)

        fragment.handleBackButtonPressed()

        assertEquals(RawAuthorizationResult.ResultCode.CANCELLED, fragment.result!!.resultCode)
        assertTrue(fragment.finished)
        verify(webView, never()).goBack()
    }

    @Test
    fun localAvailabilityHandleIsUsedOnlyByInitialViewAndNotSavedForRecreation() {
        whenever(flights.isFlightEnabled(CommonFlight.ENABLE_AUTH_APP_AVAILABILITY_CONSUMER)).thenReturn(true)
        fragment.extractState(stateWithLocalHeader())

        fragment.onCreateView(inflater, null, null)

        val initialHeaders = argumentCaptor<HashMap<String, String>>()
        verify(webView).loadUrl(eq(requestUrl), initialHeaders.capture())
        assertEquals("\"user%40contoso.com\"", initialHeaders.firstValue["x-ms-authapp-local"])

        val saved = Bundle()
        fragment.onSaveInstanceState(saved)
        assertNull(AuthAppLocalHeader.from(saved))
        @Suppress("UNCHECKED_CAST")
        val savedHeaders = saved.getSerializable(REQUEST_HEADERS) as HashMap<String, String>
        assertEquals(headers, savedHeaders)
        assertFalse(savedHeaders.containsKey("x-ms-authapp-local"))

        fragment.onDestroyView()
        Mockito.clearInvocations(webView)
        fragment.extractState(saved)
        fragment.onCreateView(inflater, null, null)

        verify(webView).loadUrl(requestUrl, headers)
        verify(webView, never()).loadUrl(eq(requestUrl), argThat {
            containsKey("x-ms-authapp-local")
        })
    }

    @Test
    fun stateRoundTripPreservesAuthorizationAndBrowserSettings() {
        val authIntent = Intent("synthetic.authorization")
        val input = state().apply {
            putParcelable(AUTH_INTENT, authIntent)
            putBoolean("pkeyAuthStatus", true)
            putBoolean(WEB_VIEW_ZOOM_ENABLED, false)
            putBoolean(WEB_VIEW_ZOOM_CONTROLS_ENABLED, false)
            putBoolean(WEB_VIEW_WEB_CP_ENABLED, true)
            putBoolean(SKIP_ONBOARDING_RECORDER_LOOKUP, true)
            putString(POST_PAGE_LOADED_URL, "syntheticPostLoad();")
        }
        fragment.extractState(input)

        val saved = Bundle()
        fragment.onSaveInstanceState(saved)

        assertEquals(requestUrl, saved.getString(REQUEST_URL))
        assertEquals("msauth://synthetic.app/redirect", saved.getString(REDIRECT_URI))
        assertEquals(authIntent, saved.getParcelable<Intent>(AUTH_INTENT))
        assertEquals(headers, saved.getSerializable(REQUEST_HEADERS))
        assertEquals("syntheticPostLoad();", saved.getString(POST_PAGE_LOADED_URL))
        for (flag in listOf("pkeyAuthStatus", WEB_VIEW_WEB_CP_ENABLED, SKIP_ONBOARDING_RECORDER_LOOKUP)) {
            assertTrue(flag, saved.getBoolean(flag))
        }
        assertFalse(saved.getBoolean(WEB_VIEW_ZOOM_ENABLED))
        assertFalse(saved.getBoolean(WEB_VIEW_ZOOM_CONTROLS_ENABLED))
    }

    @Test
    fun malformedSerializableHeadersFallBackToAnEmptyHeaderMap() {
        fragment.extractState(state().apply { putSerializable(REQUEST_HEADERS, "not-a-header-map") })

        fragment.onCreateView(inflater, null, null)

        verify(webView).loadUrl(requestUrl, hashMapOf())
    }

    @Test
    fun missingHeadersBecomeAnEmptyMapInsteadOfPreventingThePageLoad() {
        fragment.extractState(state().apply { remove(REQUEST_HEADERS) })

        fragment.onCreateView(inflater, null, null)

        verify(webView).loadUrl(requestUrl, hashMapOf())
    }

    @Test
    fun switchBrowserResumeConsumesThePendingBundleExactlyOnce() {
        whenever(coordinator.isExpectingSwitchBrowserResume()).thenReturn(true)
        val resume = Bundle().apply { putString("synthetic-resume", "value") }
        WebViewAuthorizationFragment.setSwitchBrowserBundle(resume)

        fragment.onResume()
        fragment.onResume()

        verify(coordinator, times(1)).processSwitchBrowserResumeAsync(requestUrl, resume)
        assertNotNull(fragment.result!!.exception)
        assertTrue(fragment.finished)
    }

    @Test
    fun restoredRequestStillBlocksAfterSwitchBrowserCompletionLoadsAnAllowedUrl() {
        clients.close()
        whenever(flights.isFlightEnabled(CommonFlight.ENABLE_PASSKEY_ENDPOINT_POLICY_OBSERVATION))
            .thenReturn(true)
        whenever(flights.isFlightEnabled(CommonFlight.ENFORCE_PASSKEY_ENDPOINT_POLICY))
            .thenReturn(true)
        val saved = Bundle()
        fragment.onSaveInstanceState(saved)
        val restored = spy(ResultCapturingFragment())
        doReturn(activity).whenever(restored).activity
        doReturn(activity).whenever(restored).context
        doReturn(true).whenever(restored).isAdded
        doNothing().whenever(restored).initializeAuthUxJavaScriptApi(any(), any(), anyOrNull())
        restored.extractState(saved)

        val provider = mock<IFidoManagerProvider>()
        whenever(provider.getFidoManager(any())).thenThrow(
            AssertionError("Rejected original must not reach passkey provider selection")
        )
        val originalBrokerCheck = FidoManagerFactory.isBrokerHosted
        FidoManagerFactory.isBrokerHosted = { true }
        assertTrue(FidoManagerFactory.setProvider(activity, provider))
        try {
            lateinit var completion: SwitchBrowserStatusCallback
            Mockito.mockConstruction(SwitchBrowserProtocolCoordinator::class.java) { _, context ->
                completion = context.arguments().filterIsInstance<SwitchBrowserStatusCallback>().single()
            }.use {
                restored.onCreateView(inflater, null, null)
                val resumed = Uri.parse("https://login.microsoftonline.com/switchbrowser/resume")
                val resumeHeaders = hashMapOf("Authorization" to "Bearer synthetic-code")

                completion.onSwitchBrowserCompleted(resumed, resumeHeaders)

                verify(webView).loadUrl(requestUrl, headers)
                verify(webView).loadUrl(resumed.toString(), resumeHeaders)
                val client = argumentCaptor<WebViewClient>()
                verify(webView).setWebViewClient(client.capture())
                val submit = "https://login.microsoftonline.com/common/credential"
                val query = Uri.Builder()
                    .appendQueryParameter("challenge", "synthetic-challenge")
                    .appendQueryParameter("version", "1.0")
                    .appendQueryParameter("submitUrl", submit)
                    .appendQueryParameter("context", "synthetic-context")
                    .appendQueryParameter("relyingPartyIdentifier", "login.microsoft.com")
                    .build().encodedQuery
                assertTrue(client.firstValue.shouldOverrideUrlLoading(
                    webView, "${FidoConstants.PASSKEY_PROTOCOL_REDIRECT}?$query"
                ))

                val exception = requireNotNull(restored.result?.exception)
                assertEquals(ClientException.PASSKEY_PROTOCOL_REQUEST_PARSING_ERROR, exception.errorCode)
                assertTrue(exception.message.orEmpty().contains("incoming=HOST_NOT_ALLOWED"))
                assertTrue(restored.finished)
                verify(provider, never()).getFidoManager(any())
                verify(webView, never()).loadUrl(eq(submit), any())
                verify(webView).stopLoading()
            }
        } finally {
            FidoManagerFactory.setProvider(activity, null)
            FidoManagerFactory.isBrokerHosted = originalBrokerCheck
        }
    }

    @Test
    fun destroyingViewsClosesTheAuthUxBridgeSession() {
        fragment.onCreateView(inflater, null, null)

        fragment.onDestroyView()

        verify(clients.constructed().single()).closeAuthUxBridgeSession()
    }

    @Test
    fun destroyingFragmentCancelsSwitchBrowserWorkAndCertificateDiscovery() {
        fragment.onCreateView(inflater, null, null)

        fragment.onDestroy()

        verify(coordinator).cancel()
        verify(clients.constructed().single()).onDestroy()
    }

    @Test
    fun webChromeClientSuppliesATransparentVideoPoster() {
        fragment.onCreateView(inflater, null, null)
        val chrome = argumentCaptor<WebChromeClient>()
        verify(webView).webChromeClient = chrome.capture()

        val poster = chrome.firstValue.defaultVideoPoster!!

        assertEquals(10, poster.width)
        assertEquals(10, poster.height)
        assertEquals(0, poster.getPixel(0, 0))
    }

    private fun state() = Bundle().apply {
        putString(DiagnosticContext.CORRELATION_ID, "00000000-0000-0000-0000-000000000001")
        putString(REQUEST_URL, requestUrl)
        putString(REDIRECT_URI, "msauth://synthetic.app/redirect")
        putSerializable(REQUEST_HEADERS, HashMap(headers))
    }

    private fun stateWithLocalHeader(): Bundle {
        val handle = AuthAppLocalHeader(requestUrl, "\"user%40contoso.com\"", null)
        val carrier = Intent()
        assertTrue(AuthAppLocalHeader.attach(carrier, handle))
        return state().apply { putAll(carrier.extras!!) }
    }

    /** Captures the fragment-to-host boundary while preserving cancellation and result state. */
    class ResultCapturingFragment : WebViewAuthorizationFragment() {
        var result: RawAuthorizationResult? = null
        var finished = false

        public override fun sendResult(result: RawAuthorizationResult) {
            this.result = result
            mAuthResultSent = true
        }

        override fun finish() {
            finished = true
        }
    }
}
