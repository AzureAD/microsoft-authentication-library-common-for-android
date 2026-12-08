// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.providers.oauth2

import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.ProgressBar
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import com.microsoft.identity.common.R
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentKey.*
import com.microsoft.identity.common.internal.ui.webview.AzureActiveDirectoryWebViewClient
import com.microsoft.identity.common.internal.ui.webview.ISendResultCallback
import com.microsoft.identity.common.internal.ui.webview.WebViewUtil
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserProtocolCoordinator
import com.microsoft.identity.common.java.flighting.*
import com.microsoft.identity.common.java.providers.RawAuthorizationResult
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
import org.robolectric.annotation.Config

/** Covers embedded WebView setup and lifecycle against mocked view/OS boundaries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class WebViewSetupLifecycleContractTest {
    private val host = Robolectric.buildActivity(FragmentActivity::class.java).setup()
    private val fragment = HostFragment()
    private val inflater = mock<LayoutInflater>()
    private val root = mock<View>()
    private val web = mock<WebView>()
    private val settings = mock<WebSettings>()
    private val progress = mock<ProgressBar>()
    private val coordinator = mock<SwitchBrowserProtocolCoordinator>()
    private val flights = mock<IFlightsProvider>()
    private lateinit var webUtil: MockedStatic<WebViewUtil>
    private val url = "https://login.example.test/authorize?state=synthetic"
    private val headers = hashMapOf("synthetic-header" to "preserved")

    @Before
    fun setUp() {
        val manager = mock<IFlightsManager>()
        whenever(manager.getFlightsProvider(any())).thenReturn(flights)
        CommonFlightsManager.initializeCommonFlightsManager(manager)
        webUtil = Mockito.mockStatic(WebViewUtil::class.java)
        whenever(inflater.inflate(eq(R.layout.common_activity_authentication), anyOrNull(), eq(false))).thenReturn(root)
        whenever(root.findViewById<WebView>(R.id.common_auth_webview)).thenReturn(web)
        whenever(root.findViewById<ProgressBar>(R.id.common_auth_webview_progressbar)).thenReturn(progress)
        whenever(web.settings).thenReturn(settings)
        whenever(settings.userAgentString).thenReturn("SyntheticUserAgent")
        whenever(web.post(any())).thenAnswer { it.getArgument<Runnable>(0).run(); true }
        fragment.setSwitchBrowserProtocolCoordinator(coordinator)
        fragment.setInstanceState(Bundle().apply {
            putString(REQUEST_URL, url)
            putString(REDIRECT_URI, "msauth://synthetic/callback")
            putSerializable(REQUEST_HEADERS, headers)
            putBoolean(WEB_VIEW_ZOOM_ENABLED, false)
            putBoolean(WEB_VIEW_ZOOM_CONTROLS_ENABLED, true)
        })
        host.get().supportFragmentManager.beginTransaction().add(fragment, "web")
            .setMaxLifecycle(fragment, Lifecycle.State.CREATED).commitNow()
    }

    @After
    fun tearDown() {
        host.pause().stop().destroy()
        WebViewAuthorizationFragment.clearSwitchBrowserBundle()
        webUtil.close()
        CommonFlightsManager.resetFlightsManager()
    }

    @Test
    fun setupLoadsOriginalUrlAndHeadersAndShowsInitialProgress() {
        assertSame(root, createView())
        verify(web).loadUrl(url, headers)
        verify(fragment.client).setRequestHeaders(headers)
        verify(fragment.client).setRequestUrl(url)
        verify(progress).visibility = View.VISIBLE
        verify(settings).javaScriptEnabled = true
        verify(settings).domStorageEnabled = true
        verify(settings).builtInZoomControls = true
        verify(settings).setSupportZoom(false)
        verify(web).webViewClient = fragment.client
    }

    @Test
    fun securityFlightDisablesFileContentAndGeolocationAccess() {
        whenever(flights.isFlightEnabled(CommonFlight.ENABLE_WEBVIEW_SECURITY_SETTINGS)).thenReturn(true)
        createView()
        verify(settings).allowFileAccess = false
        verify(settings).allowContentAccess = false
        verify(settings).allowFileAccessFromFileURLs = false
        verify(settings).allowUniversalAccessFromFileURLs = false
        verify(settings).setGeolocationEnabled(false)
    }

    @Test
    fun touchFocusIsRequestedOnlyForUnfocusedDownOrUpEvents() {
        createView()
        val listener = argumentCaptor<View.OnTouchListener>()
        verify(web).setOnTouchListener(listener.capture())
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 0f, 0f, 0)
        try {
            assertFalse(listener.firstValue.onTouch(web, down))
            verify(web).requestFocus()
            whenever(web.hasFocus()).thenReturn(true)
            listener.firstValue.onTouch(web, down)
            verify(web, times(1)).requestFocus()
        } finally {
            down.recycle()
        }
    }

    @Test
    fun backNavigationUsesHistoryBeforeCancellingAuthorization() {
        createView()
        whenever(web.canGoBack()).thenReturn(true)
        fragment.handleBackButtonPressed()
        verify(web).goBack()
        assertTrue(fragment.results.isEmpty())
    }

    @Test
    fun backWithoutHistoryReturnsUserCancellation() {
        createView()
        fragment.handleBackButtonPressed()
        assertEquals(RawAuthorizationResult.ResultCode.CANCELLED, fragment.results.single().resultCode)
    }

    @Test
    fun authorizationCompletionWaitsForClientFinalizationBeforeReturningResult() {
        createView()
        val result = RawAuthorizationResult.fromResultCode(RawAuthorizationResult.ResultCode.CANCELLED)
        fragment.AuthorizationCompletionCallback().onChallengeResponseReceived(result)
        assertTrue(fragment.results.isEmpty())
        val callback = argumentCaptor<ISendResultCallback>()
        verify(fragment.client).finalizeBeforeSendingResult(eq(result), callback.capture())
        callback.firstValue.onResultReady()
        assertSame(result, fragment.results.single())
        assertEquals(1, fragment.finishes)
    }

    @Test
    fun pkeyAuthStatusAndRequestStateSurviveSaveRestoreBoundary() {
        fragment.AuthorizationCompletionCallback().setPKeyAuthStatus(true)
        val state = Bundle()
        fragment.onSaveInstanceState(state)
        assertTrue(state.getBoolean("pkeyAuthStatus"))
        assertEquals(url, state.getString(REQUEST_URL))
        assertEquals(headers, state.getSerializable(REQUEST_HEADERS))
        assertFalse(state.getBoolean(WEB_VIEW_ZOOM_ENABLED))
        assertTrue(state.getBoolean(WEB_VIEW_ZOOM_CONTROLS_ENABLED))
    }

    @Test
    fun chromeClientProvidesSmallBlankVideoPoster() {
        createView()
        val chrome = argumentCaptor<WebChromeClient>()
        verify(web).webChromeClient = chrome.capture()
        val poster = requireNotNull(chrome.firstValue.defaultVideoPoster)
        assertEquals(10, poster.width)
        assertEquals(10, poster.height)
    }

    @Test
    fun viewDestructionClosesAuthUxBridgeSession() {
        createView()
        fragment.onDestroyView()
        verify(fragment.client).closeAuthUxBridgeSession()
    }

    @Test
    fun pendingSwitchResumeWithoutBundleReportsFailureInsteadOfHanging() {
        whenever(coordinator.isExpectingSwitchBrowserResume()).thenReturn(true)
        fragment.onResume()
        assertEquals(RawAuthorizationResult.ResultCode.NON_OAUTH_ERROR, fragment.results.single().resultCode)
        assertEquals(1, fragment.finishes)
    }

    @Test
    fun switchResumeConsumesBundleExactlyOnce() {
        whenever(coordinator.isExpectingSwitchBrowserResume()).thenReturn(true)
        val state = Bundle().apply { putString("synthetic", "resume") }
        WebViewAuthorizationFragment.setSwitchBrowserBundle(state)
        fragment.onResume()
        verify(coordinator).processSwitchBrowserResumeAsync(url, state)
        fragment.onResume()
        assertEquals(1, fragment.results.size)
    }

    private fun createView() = fragment.onCreateView(inflater, null, null)

    /** Replaces only the network-facing WebView client and records terminal delivery. */
    class HostFragment : WebViewAuthorizationFragment() {
        val client = mock<AzureActiveDirectoryWebViewClient>()
        val results = mutableListOf<RawAuthorizationResult>()
        var finishes = 0
        public override fun createAADWebViewClient(activity: FragmentActivity) = client
        public override fun sendResult(result: RawAuthorizationResult) { results += result }
        public override fun finish() { finishes++ }
    }
}
