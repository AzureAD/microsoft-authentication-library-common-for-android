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
package com.microsoft.identity.common.internal.providers.oauth2;

import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentKey.AUTH_INTENT;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentKey.POST_PAGE_LOADED_URL;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentKey.REDIRECT_URI;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentKey.REQUEST_HEADERS;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentKey.REQUEST_URL;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentKey.SKIP_ONBOARDING_RECORDER_LOOKUP;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentKey.WEB_VIEW_ZOOM_CONTROLS_ENABLED;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentKey.WEB_VIEW_ZOOM_ENABLED;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.AuthorizationIntentKey.WEB_VIEW_WEB_CP_ENABLED;
import static com.microsoft.identity.common.java.AuthenticationConstants.SdkPlatformFields.PRODUCT;
import static com.microsoft.identity.common.java.AuthenticationConstants.SdkPlatformFields.VERSION;
import static com.microsoft.identity.common.java.AuthenticationConstants.LocalBroadcasterFields.IS_SWITCH_BROWSER_FLOW;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ProgressBar;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.fragment.app.FragmentActivity;

import com.microsoft.identity.common.R;
import com.microsoft.identity.common.adal.internal.AuthenticationConstants;
import com.microsoft.identity.common.adal.internal.util.StringExtensions;
import com.microsoft.identity.common.internal.fido.LegacyFido2ApiObject;
import com.microsoft.identity.common.internal.fido.LegacyFidoActivityResultContract;
import com.microsoft.identity.common.internal.telemetry.OnboardingRecorderRegistry;
import com.microsoft.identity.common.internal.telemetry.OnboardingTelemetryRecorder;
import com.microsoft.identity.common.internal.authapp.AuthAppLocalHeader;
import com.microsoft.identity.common.internal.ui.webview.AzureActiveDirectoryWebViewClient;
import com.microsoft.identity.common.internal.ui.webview.ComplianceRemediationHandler;
import com.microsoft.identity.common.internal.ui.webview.ComplianceRemediationTelemetry;
import com.microsoft.identity.common.internal.ui.webview.ISendResultCallback;
import com.microsoft.identity.common.internal.ui.webview.IUrlLoadTracker;
import com.microsoft.identity.common.internal.ui.webview.OnPageLoadedCallback;
import com.microsoft.identity.common.internal.ui.webview.ProcessUtil;
import com.microsoft.identity.common.internal.ui.webview.WebViewUtil;
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserStatusCallback;
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserProtocolCoordinator;
import com.microsoft.identity.common.java.WarningType;
import com.microsoft.identity.common.java.constants.FidoConstants;
import com.microsoft.identity.common.java.exception.ClientException;
import com.microsoft.identity.common.java.flighting.CommonFlight;
import com.microsoft.identity.common.java.flighting.CommonFlightsManager;
import com.microsoft.identity.common.java.providers.RawAuthorizationResult;
import com.microsoft.identity.common.java.ui.webview.authorization.IAuthorizationCompletionCallback;
import com.microsoft.identity.common.java.util.ClientExtraSku;
import com.microsoft.identity.common.java.util.StringUtil;
import com.microsoft.identity.common.java.util.ported.PropertyBag;
import com.microsoft.identity.common.logging.Logger;

import com.microsoft.identity.common.java.opentelemetry.AttributeName;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static com.microsoft.identity.common.java.AuthenticationConstants.OAuth2.UTID;

import com.microsoft.identity.common.java.opentelemetry.OTelUtility;
import com.microsoft.identity.common.java.opentelemetry.SpanExtension;
import com.microsoft.identity.common.java.opentelemetry.SpanName;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;

/**
 * Authorization fragment with embedded webview.
 */
public class WebViewAuthorizationFragment extends AuthorizationFragment {

    private static final String TAG = WebViewAuthorizationFragment.class.getSimpleName();

    @VisibleForTesting
    private static final String PKEYAUTH_STATUS = "pkeyAuthStatus";

    private WebView mWebView;
    private final Set<WebView> mInterceptorWebViews = new HashSet<>();

    private boolean mPasskeyWebListenerHooked;

    private volatile AzureActiveDirectoryWebViewClient mAADWebViewClient;

    private ProgressBar mProgressBar;

    private Intent mAuthIntent;

    private boolean mPkeyAuthStatus = false;

    private String mAuthorizationRequestUrl;

    private String mRedirectUri;

    private HashMap<String, String> mRequestHeaders;

    private AuthAppLocalHeader mAuthAppLocalHeader;

    // For MSAL CPP test cases only
    private String mPostPageLoadedJavascript;

    private boolean webViewZoomControlsEnabled;

    private boolean webViewZoomEnabled;

    private boolean isWebViewWebcpEnabledInBrokerlessCase;

    /**
     * Suppresses correlation-ID-based onboarding recorder lookup for this invocation.
     * Hosts can opt out when recorder registration fails or collides, preventing this
     * WebView from borrowing another invocation's recorder without changing the
     * authentication correlation ID. Defaults to false for existing callers and is
     * preserved across fragment recreation. This flag only controls recorder lookup;
     * it does not select the Auth UX bridge transport or alter authentication routing.
     */
    private boolean mSkipOnboardingRecorderLookup;

    private String mUtid;

    private final CameraPermissionRequestHandler mCameraPermissionRequestHandler = new CameraPermissionRequestHandler(this);

    /**
     * Callback for file chooser requests from the WebView.
     * This is set when {@link WebChromeClient#onShowFileChooser} is invoked and
     * must be called back with the selected file URI(s) or null if cancelled.
     */
    private ValueCallback<Uri[]> mFileUploadCallback;

    /**
     * Span covering the file chooser request through its terminal result.
     */
    private Span mFileUploadSpan;

    /**
     * Launcher for the file chooser activity, registered in {@link #onCreate}.
     * Handles the result of the file selection and passes it back to the WebView.
     */
    private ActivityResultLauncher<Intent> mFileChooserLauncher;

    /**
     * Launches the management app and receives its return result.
     * Uses an Activity Result contract for the launch and return.
     */
    @Nullable
    private volatile ActivityResultLauncher<Intent> mComplianceRemediationLauncher;

    /**
     * Coordinates the management-app handoff, return handling and eSTS re-check
     * for the active authorization request.
     */
    @Nullable
    private volatile ComplianceRemediationHandler mComplianceRemediationHandler;
    private volatile boolean mComplianceRemediationClosed;

    // This is used by LegacyFido2ApiManager to launch a PendingIntent received by the legacy API.
    private ActivityResultLauncher<LegacyFido2ApiObject> mFidoLauncher;
    // The handler that owns the entire switch_browser flow (challenge dispatch + resume).
    private volatile SwitchBrowserProtocolCoordinator mSwitchBrowserProtocolCoordinator = null;

    @VisibleForTesting
    void setSwitchBrowserProtocolCoordinator(@Nullable final SwitchBrowserProtocolCoordinator coordinator) {
        mSwitchBrowserProtocolCoordinator = coordinator;
    }

    private boolean isBrokerRequest = false;

    private static final AtomicReference<Bundle> sSwitchBrowserBundle = new AtomicReference<>();

    public static void setSwitchBrowserBundle(@Nullable final Bundle bundle) {
        sSwitchBrowserBundle.set(bundle);
    }

    public static void clearSwitchBrowserBundle() {
        sSwitchBrowserBundle.set(null);
    }

    private static @Nullable Bundle consumeSwitchBrowserBundle() {
        return sSwitchBrowserBundle.getAndSet(null);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final String methodTag = TAG + ":onCreate";
        Logger.verbose(methodTag, "WebViewAuthorizationFragment onCreate");
        final FragmentActivity activity = getActivity();
        if (activity != null) {
            WebViewUtil.setDataDirectorySuffix(activity.getApplicationContext());
        }

        // Register file chooser launcher for WebView file upload support.
        if (CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_WEBVIEW_FILE_UPLOAD)) {
            mFileChooserLauncher = registerForActivityResult(
                    new ActivityResultContracts.StartActivityForResult(),
                    result -> handleFileUploadResult(result.getResultCode(), result.getData())
            );
        }
        if (CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_LEGACY_FIDO_SECURITY_KEY_LOGIC)
                && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mFidoLauncher = registerForActivityResult(
                    new LegacyFidoActivityResultContract(),
                    result -> {
                        Logger.info(methodTag, "Legacy FIDO2 API result received.");
                    }
            );
        }
        if (isBrokerRequest && CommonFlightsManager.INSTANCE.getFlightsProvider()
                .isFlightEnabled(CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN)) {
            // Register return handling for flight-enabled Broker requests and forward results to the active remediation handler.
            mComplianceRemediationLauncher = registerForActivityResult(
                    new ActivityResultContracts.StartActivityForResult(),
                    result -> onComplianceRemediationResult(result.getResultCode()));
        }
    }

    private void onComplianceRemediationResult(final int resultCode) {
        final String methodTag = TAG + ":onComplianceRemediationResult";
        Logger.info(methodTag,
                "Received management-app activity result. Result code: " + resultCode);
        final ComplianceRemediationHandler handler = mComplianceRemediationHandler;
        if (handler != null) {
            handler.onRemediationActivityResult(resultCode);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        Logger.verbose(TAG + ":onResume", "WebViewAuthorizationFragment onResume");
        if (getSwitchBrowserCoordinator().isExpectingSwitchBrowserResume()) {
            resumeSwitchBrowser();
        } else {
            clearSwitchBrowserBundle();
        }
    }

    /**
     * Resume the switch browser protocol flow.
     */
    private void resumeSwitchBrowser() {
        final String methodTag = TAG + ":resumeSwitchBrowser";
        final Bundle switchBrowserBundle;
        try {
            switchBrowserBundle = consumeSwitchBrowserBundle();
            if (switchBrowserBundle == null) {
                throw new ClientException(
                        ClientException.NULL_OBJECT,
                        "No switch browser bundle found to resume the flow."
                );
            }
        } catch (final ClientException e) {
            Logger.error(methodTag, "Error preparing switch browser resume", e);
            sendResult(RawAuthorizationResult.fromException(e));
            finish();
            return;
        }
        Logger.info(methodTag, "Resuming switch browser flow");
        // buildResumeUri may hit the network (cold cache); the coordinator reports status to the callback.
        getSwitchBrowserCoordinator().processSwitchBrowserResumeAsync(
                mAuthorizationRequestUrl,
                switchBrowserBundle);
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putParcelable(AUTH_INTENT, mAuthIntent);
        outState.putBoolean(PKEYAUTH_STATUS, mPkeyAuthStatus);
        outState.putString(REDIRECT_URI, mRedirectUri);
        outState.putString(REQUEST_URL, mAuthorizationRequestUrl);
        outState.putSerializable(REQUEST_HEADERS, mRequestHeaders);
        outState.putSerializable(POST_PAGE_LOADED_URL, mPostPageLoadedJavascript);
        outState.putBoolean(WEB_VIEW_ZOOM_CONTROLS_ENABLED, webViewZoomControlsEnabled);
        outState.putBoolean(WEB_VIEW_ZOOM_ENABLED, webViewZoomEnabled);
        outState.putBoolean(WEB_VIEW_WEB_CP_ENABLED, isWebViewWebcpEnabledInBrokerlessCase);
        outState.putBoolean(SKIP_ONBOARDING_RECORDER_LOOKUP, mSkipOnboardingRecorderLookup);
        outState.putString(UTID, mUtid);
    }

    @Override
    void extractState(@NonNull final Bundle state) {
        super.extractState(state);
        mAuthIntent = state.getParcelable(AUTH_INTENT);
        mPkeyAuthStatus = state.getBoolean(PKEYAUTH_STATUS, false);
        mAuthorizationRequestUrl = state.getString(REQUEST_URL);
        final Context context = getContext();
        if (context != null) {
            isBrokerRequest = ProcessUtil.isRunningOnAuthService(context);
        }
        mRedirectUri = state.getString(REDIRECT_URI);
        mRequestHeaders = AuthAppLocalHeader.reusableHeaders(getRequestHeaders(state));
        mAuthAppLocalHeader = AuthAppLocalHeader.from(state);
        mPostPageLoadedJavascript = state.getString(POST_PAGE_LOADED_URL);
        webViewZoomEnabled = state.getBoolean(WEB_VIEW_ZOOM_ENABLED, true);
        webViewZoomControlsEnabled = state.getBoolean(WEB_VIEW_ZOOM_CONTROLS_ENABLED, true);
        isWebViewWebcpEnabledInBrokerlessCase = state.getBoolean(WEB_VIEW_WEB_CP_ENABLED, false);
        mSkipOnboardingRecorderLookup = state.getBoolean(SKIP_ONBOARDING_RECORDER_LOOKUP, false);
        mUtid = state.getString(UTID);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        final View view = inflater.inflate(R.layout.common_activity_authentication, container, false);
        mProgressBar = view.findViewById(R.id.common_auth_webview_progressbar);

        final FragmentActivity activity = getActivity();
        if (activity == null) {
            return null;
        }
        mAADWebViewClient = createAADWebViewClient(activity);
        final ActivityResultLauncher<Intent> remediationLauncher = mComplianceRemediationLauncher;
        final ComplianceRemediationTelemetry telemetry = isBrokerRequest || remediationLauncher != null
                ? mAADWebViewClient.initializeComplianceRemediationTelemetry() : null;
        if (remediationLauncher != null) {
            mComplianceRemediationHandler = new ComplianceRemediationHandler(
                    activity,
                    remediationLauncher,
                    this::getActiveComplianceRemediationWebView,
                    this::recheckComplianceAuthorization,
                    error -> new AuthorizationCompletionCallback()
                            .onChallengeResponseReceived(RawAuthorizationResult.fromThrowable(error)),
                    telemetry,
                    getCorrelationId());
            mAADWebViewClient.setComplianceRemediationHandler(mComplianceRemediationHandler);
        }
        if (mComplianceRemediationClosed) {
            mAADWebViewClient.closeComplianceRemediation("authorization_closed");
        }
        setUpWebView(view, mAADWebViewClient);
        initializeAuthUxJavaScriptApi(mAADWebViewClient, mWebView, mAuthorizationRequestUrl);
        launchWebView(mAuthorizationRequestUrl, mRequestHeaders);
        return view;
    }

    /**
     * Supplies the request-owned WebView only while authorization is pending and its UI is usable.
     * Called on the main thread before a remediation handoff or return-triggered recheck.
     *
     * @return the active WebView, or null after result delivery, detachment or UI teardown.
     */
    @Nullable
    private WebView getActiveComplianceRemediationWebView() {
        final String methodTag = TAG + ":getActiveComplianceRemediationWebView";
        final FragmentActivity activity = getActivity();
        if (mAuthResultSent || !isAdded() || activity == null || activity.isFinishing()
                || activity.isDestroyed() || getView() == null || mWebView == null
                || mAADWebViewClient == null) {
            Logger.info(methodTag,
                    "Authorization is complete or its UI is unavailable; no remediation WebView.");
            return null;
        }
        return mWebView;
    }

    /**
     * Replays the original authorization URL and headers on the existing WebView after remediation.
     * Restores client request metadata and the loading indicator without creating a new auth request;
     * the normal redirect handling, not the companion's result code, determines the outcome.
     *
     * @param webView the request-owned WebView validated by the handler on the main thread.
     */
    private void recheckComplianceAuthorization(@NonNull final WebView webView) {
        final String methodTag = TAG + ":recheckComplianceAuthorization";
        mAADWebViewClient.setRequestHeaders(mRequestHeaders);
        mAADWebViewClient.setRequestUrl(mAuthorizationRequestUrl);
        mProgressBar.setVisibility(View.VISIBLE);
        Logger.info(methodTag,
                "Reloading the original authorization request after remediation.");
        webView.loadUrl(mAuthorizationRequestUrl, mRequestHeaders);
    }

    /**
     * Resolves and attaches the request-owned recorder before immutable Auth UX capability
     * selection and transport initialization.
     */
    @VisibleForTesting
    void initializeAuthUxJavaScriptApi(
            @NonNull final AzureActiveDirectoryWebViewClient webViewClient,
            @NonNull final WebView webView,
            @Nullable final String authorizationRequestUrl) {
        final OnboardingTelemetryRecorder recorder =
                mSkipOnboardingRecorderLookup ? null : OnboardingRecorderRegistry.get(getCorrelationId());
        webViewClient.setOnboardingTelemetryRecorder(recorder);
        webViewClient.initializeAuthUxJavaScriptApi(webView, authorizationRequestUrl);
    }

    /**
     * Builds the WebView client this fragment drives the sign-in page with.
     * <p>
     * Split out of {@link #onCreateView} so the state this fragment restored - notably the host's
     * MAM-CA install-referrer opt-in - can be verified to actually reach the client without
     * inflating a layout, which this module's unit tests cannot do.
     * <p>
     * The returned client's page-loaded callback touches view state that only {@link #onCreateView}
     * establishes, so a caller that skips it must not drive a page load.
     *
     * @param activity the hosting activity, already null-checked by the caller.
     */
    @VisibleForTesting
    @NonNull
    AzureActiveDirectoryWebViewClient createAADWebViewClient(@NonNull final FragmentActivity activity) {
        final String methodTag = TAG + ":createAADWebViewClient";
        return new AzureActiveDirectoryWebViewClient(
                activity,
                new AuthorizationCompletionCallback(),
                new OnPageLoadedCallback() {
                    @Override
                    public void onPageLoaded(final String url) {
                        final String[] javascriptToExecute = new String[1];
                        mProgressBar.setVisibility(View.INVISIBLE);
                        try {
                            javascriptToExecute[0] = String.format("window.expectedUrl = '%s';%n%s",
                                    URLEncoder.encode(url, "UTF-8"),
                                    mPostPageLoadedJavascript);
                        } catch (final UnsupportedEncodingException e) {
                            // Encode url component failed, fallback.
                            Logger.warn(methodTag, "Inject expectedUrl failed.");
                        }
                        // Inject the javascript string from testing. This should only be evaluated if we haven't sent
                        // an auth result already.
                        if (!mAuthResultSent && !StringExtensions.isNullOrBlank(javascriptToExecute[0])) {
                            mWebView.evaluateJavascript(javascriptToExecute[0], null);
                        }

                        // Enable target="_blank" interception for all pages when flighted.
                        if (CommonFlightsManager.INSTANCE.getFlightsProvider()
                                .isFlightEnabled(CommonFlight.ENABLE_WEBVIEW_MULTIPLE_WINDOWS)) {
                            mWebView.getSettings().setSupportMultipleWindows(true);
                        }
                    }
                },
                mRedirectUri,
                getSwitchBrowserCoordinator(),
                mUtid,
                isWebViewWebcpEnabledInBrokerlessCase,
                mMamCaInstallReferrerEnabled,
                new IUrlLoadTracker() {
                    @Override
                    public void trackNewUrlStatus(final String url, final String loadingError, final String authError) {
                        WebViewAuthorizationFragment.this.trackUrlStatus(url, loadingError, authError);
                    }

                    @Override
                    public void updateLatestUrlStatus(final String loadingError, final String authError) {
                        WebViewAuthorizationFragment.this.updateLatestUrlStatus(loadingError, authError);
                    }

                    @Override
                    public Map<Integer, UrlStatus> getUrlStatusMap() {
                        return WebViewAuthorizationFragment.this.getUrlLoadTracker();
                    }
                },
                getCorrelationId()
        );
    }

    @Override
    public void handleBackButtonPressed() {
        final String methodTag = TAG + ":handleBackButtonPressed";
        Logger.info(methodTag, "Back button is pressed");

        if (mWebView.canGoBack()) {
            mWebView.goBack();
        } else {
            cancelAuthorization(true);
        }
    }

    /**
     * Set up the web view configurations.
     * Popup window creation is logged; navigation telemetry starts only when a URL is intercepted.
     *
     * @param view          View
     * @param webViewClient AzureActiveDirectoryWebViewClient
     */
    @SuppressLint({"SetJavaScriptEnabled", "ClickableViewAccessibility"})
    private void setUpWebView(@NonNull final View view,
                              @NonNull final AzureActiveDirectoryWebViewClient webViewClient) {
        final String methodTag = TAG + ":setUpWebView";

        // Create the Web View to show the page
        mWebView = view.findViewById(R.id.common_auth_webview);
        final WebSettings webSettings = mWebView.getSettings();
        final String userAgent = webSettings.getUserAgentString();
        webSettings.setUserAgentString(
                userAgent + AuthenticationConstants.Broker.CLIENT_TLS_NOT_SUPPORTED);
        webSettings.setJavaScriptEnabled(true);

        // Security settings to prevent unauthorized access - controlled by flight
        if (CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_WEBVIEW_SECURITY_SETTINGS)) {
            webSettings.setAllowFileAccess(false);
            webSettings.setAllowContentAccess(false);
            webSettings.setAllowFileAccessFromFileURLs(false);
            webSettings.setAllowUniversalAccessFromFileURLs(false);
            webSettings.setGeolocationEnabled(false);
        }

        mWebView.requestFocus(View.FOCUS_DOWN);

        // Set focus to the view for touch event
        mWebView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(final View view, final MotionEvent event) {
                int action = event.getAction();
                if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) && !view.hasFocus()) {
                    view.requestFocus();
                }
                return false;
            }
        });

        mWebView.getSettings().setLoadWithOverviewMode(true);
        mWebView.getSettings().setDomStorageEnabled(true);
        mWebView.getSettings().setUseWideViewPort(true);
        mWebView.getSettings().setBuiltInZoomControls(webViewZoomControlsEnabled);
        mWebView.getSettings().setSupportZoom(webViewZoomEnabled);

        mWebView.setVisibility(View.INVISIBLE);
        mWebView.setWebViewClient(webViewClient);
        mWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                requireActivity().runOnUiThread(() -> {
                    // Log the permission request
                    Logger.info(methodTag,
                            "Permission requested from:" + request.getOrigin() +
                                    " for resources:" + Arrays.toString(request.getResources())
                    );
                    mCameraPermissionRequestHandler.handle(request, requireContext());
                });
            }

            @Override
            public boolean onShowFileChooser(
                    final WebView webView,
                    final ValueCallback<Uri[]> filePathCallback,
                    final FileChooserParams fileChooserParams) {
                final FragmentActivity host = getActivity();
                final SpanContext parentSpanContext = host instanceof AuthorizationActivity
                        ? ((AuthorizationActivity) host).getSpanContext() : null;
                return handleFileUploadRequest(filePathCallback, fileChooserParams, parentSpanContext);
            }

            @Override
            public Bitmap getDefaultVideoPoster() {
                // When not playing, video elements are represented by a 'poster' image.
                // The image to use can be specified by the poster attribute of the video tag in HTML.
                // If the attribute is absent, then a default poster will be used.
                // This method allows the ChromeClient to provide that default image.
                // We will return a 10x10 empty image, instead of the default grey playback image. #2424
                return Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);
            }

            @Override
            public boolean onCreateWindow(final WebView view, boolean isDialog,
                                          boolean isUserGesture, final Message resultMsg) {
                final FragmentActivity host = getActivity();
                final SpanContext parentSpanContext = host instanceof AuthorizationActivity
                        ? ((AuthorizationActivity) host).getSpanContext() : null;
                boolean windowHandled = false;
                WebView interceptorWebView = null;
                try {
                    if (host == null) {
                        Logger.error(methodTag, "onCreateWindow: authorization host is unavailable.", null);
                        return false;
                    }
                    if (resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) {
                        Logger.error(methodTag, "onCreateWindow: missing or invalid WebView transport.", null);
                        return false;
                    }
                    Logger.info(methodTag, "onCreateWindow: intercepting target=_blank navigation.");
                    interceptorWebView = new WebView(view.getContext());
                    mInterceptorWebViews.add(interceptorWebView);
                    interceptorWebView.setWebChromeClient(this);
                    interceptorWebView.setWebViewClient(new WebViewClient() {
                        private boolean mNavigationHandled;

                        @Override
                        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                            if (mNavigationHandled || !mInterceptorWebViews.contains(v)) {
                                return true;
                            }
                            mNavigationHandled = true;
                            boolean handlerStarted = false;
                            try {
                                final Span navigationSpan = OTelUtility.createSpanFromParent(
                                        SpanName.WebViewTargetBlankNavigation.name(), parentSpanContext);
                                handlerStarted = true;
                                handleInterceptedUrlFromNewWindow(view, v, request, navigationSpan, isUserGesture);
                            } finally {
                                if (!handlerStarted) {
                                    scheduleInterceptorWebViewCleanup(v);
                                }
                            }
                            return true;
                        }
                    });
                    final WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                    transport.setWebView(interceptorWebView);
                    resultMsg.sendToTarget();
                    windowHandled = true;
                } catch (@NonNull final Exception e) {
                    Logger.error(methodTag, "Error handling target=_blank navigation.", e);
                } finally {
                    if (!windowHandled && interceptorWebView != null) {
                        destroyInterceptorWebView(interceptorWebView);
                    }
                }
                return windowHandled;
            }

            @Override
            public void onCloseWindow(final WebView window) {
                destroyInterceptorWebView(window);
            }
        });
        setupPasskeyWebListener(mWebView, webViewClient);
    }

    private void scheduleInterceptorWebViewCleanup(@NonNull final WebView interceptorWebView) {
        if (mInterceptorWebViews.contains(interceptorWebView)
                && !interceptorWebView.post(() -> destroyInterceptorWebView(interceptorWebView))) {
            Logger.warn(TAG, "Unable to post popup cleanup; destroying the interceptor immediately.");
            destroyInterceptorWebView(interceptorWebView);
        }
    }

    private void destroyInterceptorWebView(@NonNull final WebView interceptorWebView) {
        if (mInterceptorWebViews.remove(interceptorWebView)) {
            interceptorWebView.destroy();
        }
    }

    private void destroyInterceptorWebViews() {
        for (final WebView interceptorWebView : new ArrayList<>(mInterceptorWebViews)) {
            destroyInterceptorWebView(interceptorWebView);
        }
    }

    /**
     * Handles the URL intercepted from a target=_blank navigation (onCreateWindow).
     * User-initiated OpenID VC targets are delegated to the authentication WebView so its
     * WebViewClient can launch the wallet. User-initiated HTTPS URLs open in the external browser
     * without navigating the authentication WebView away from its current page. HTTPS URLs from
     * non-user-initiated popups are loaded inline; other schemes are refused. If browser dispatch
     * throws, HTTPS URLs are loaded inline. Wallet failures remain authentication errors, without
     * inline fallback.
     *
     * @param mainWebView        The main authentication WebView.
     * @param interceptorWebView The temporary interceptor WebView. Cleanup is posted after handling;
     *                           window close or fragment teardown also releases it if still outstanding.
     * @param request            The intercepted URL request.
     * @param span               The telemetry span to record which routing path is taken.
     * @param isUserGesture      Whether the popup was initiated by a user gesture (e.g. a click).
     */
    @VisibleForTesting
    void handleInterceptedUrlFromNewWindow(@NonNull final WebView mainWebView,
                                                   @NonNull final WebView interceptorWebView,
                                                   @NonNull final WebResourceRequest request,
                                                   @NonNull final Span span,
                                                   final boolean isUserGesture) {
        final String methodTag = TAG + ":handleInterceptedUrlFromNewWindow";
        mInterceptorWebViews.add(interceptorWebView);
        try {
            span.setAttribute(AttributeName.target_blank_navigation_is_user_gesture.name(), isUserGesture);
            final String correlationId = getCorrelationId();
            if (!StringUtil.isNullOrEmpty(correlationId)) {
                span.setAttribute(AttributeName.correlation_id.name(), correlationId);
            }
            final Uri targetUri = request.getUrl();
            if (targetUri == null || StringUtil.isNullOrEmpty(targetUri.toString())) {
                span.setAttribute(AttributeName.target_blank_navigation_route.name(), AuthenticationConstants.Broker.WEBVIEW_TARGET_BLANK_ROUTE_NULL_URL);
                span.setStatus(StatusCode.ERROR, "Missing popup destination");
                Logger.error(methodTag, "onCreateWindow: popup destination is missing.", null);
                return;
            }
            final String targetUrl = targetUri.toString();
            final String destinationHost = targetUri.getHost();
            final boolean isHttpsDestination =
                    AuthenticationConstants.Broker.HTTPS_SCHEME.equalsIgnoreCase(targetUri.getScheme())
                            && !StringUtil.isNullOrEmpty(destinationHost);
            if (!StringUtil.isNullOrEmpty(destinationHost)) {
                span.setAttribute(
                        AttributeName.target_blank_navigation_destination_host.name(),
                        destinationHost);
            }

            if (!isUserGesture) {
                span.setAttribute(AttributeName.target_blank_navigation_route.name(), AuthenticationConstants.Broker.WEBVIEW_TARGET_BLANK_ROUTE_NO_USER_GESTURE);
                if (!isHttpsDestination) {
                    span.setStatus(StatusCode.ERROR);
                    Logger.warn(methodTag, "onCreateWindow: refusing invalid HTTPS destination without user gesture.");
                    return;
                }
                Logger.warn(methodTag, "onCreateWindow: popup not initiated by user gesture, loading HTTPS URL inline.");
                mainWebView.loadUrl(targetUrl);
                span.setStatus(StatusCode.OK);
            } else if (AuthenticationConstants.Broker.OPENID_VC_SCHEME.equalsIgnoreCase(targetUri.getScheme())) {
                dispatchPopupToWallet(mainWebView, targetUrl, span);
            } else if (!isHttpsDestination) {
                span.setAttribute(AttributeName.target_blank_navigation_route.name(), AuthenticationConstants.Broker.WEBVIEW_TARGET_BLANK_ROUTE_NON_SSL);
                span.setStatus(StatusCode.ERROR);
                Logger.error(methodTag, "onCreateWindow: URL is not a valid HTTPS destination, refusing to open.", null);
            } else {
                dispatchPopupToBrowser(mainWebView, targetUrl, span, methodTag);
            }
        } catch (final Exception e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            Logger.error(methodTag, "Error handling target=_blank URL.", e);
        } finally {
            try {
                span.end();
            } finally {
                scheduleInterceptorWebViewCleanup(interceptorWebView);
            }
        }
    }

    private void dispatchPopupToWallet(@NonNull final WebView mainWebView,
                                       @NonNull final String targetUrl,
                                       @NonNull final Span span) {
        span.setAttribute(
                AttributeName.target_blank_navigation_route.name(),
                AuthenticationConstants.Broker.WEBVIEW_TARGET_BLANK_ROUTE_OPENID_VC);
        if (mAADWebViewClient != null) {
            mAADWebViewClient.processOpenIdVcRequest(mainWebView, targetUrl, span);
        } else {
            throw new IllegalStateException("Authentication WebView client is unavailable.");
        }
    }

    private void dispatchPopupToBrowser(@NonNull final WebView mainWebView,
                                        @NonNull final String targetUrl,
                                        @NonNull final Span span,
                                        @NonNull final String methodTag) {
        span.setAttribute(
                AttributeName.target_blank_navigation_route.name(),
                AuthenticationConstants.Broker.WEBVIEW_TARGET_BLANK_ROUTE_BROWSER);
        Logger.info(methodTag, "onCreateWindow: delegating user-initiated HTTPS URL to system browser.");
        final Intent browserIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl));
        final Context context = mainWebView.getContext();
        try {
            context.startActivity(browserIntent);
        } catch (final Exception e) {
            final String exceptionType = e.getClass().getSimpleName();
            SpanExtension.recordOutcome(span, "browser_launch", "failed", exceptionType);
            span.setAttribute(AttributeName.target_blank_navigation_route.name(), AuthenticationConstants.Broker.WEBVIEW_TARGET_BLANK_ROUTE_BROWSER_FALLBACK);
            Logger.warn(methodTag, "onCreateWindow: browser dispatch failed ("
                    + exceptionType + "); requesting HTTPS inline fallback.");
            try {
                mainWebView.loadUrl(targetUrl);
            } catch (final Exception fallbackException) {
                SpanExtension.recordOutcome(span, "browser_fallback", "failed",
                        fallbackException.getClass().getSimpleName());
                throw fallbackException;
            }
            SpanExtension.recordOutcome(span, "browser_fallback", "inline_fallback_requested");
            span.setStatus(StatusCode.OK);
            return;
        }
        span.setStatus(StatusCode.OK);
    }

    /**
     * Handles a file chooser request from the WebView. Creates a telemetry span,
     * manages the file upload callback, and launches the system file picker.
     *
     * @param filePathCallback  The callback to deliver file selection results to the WebView.
     * @param fileChooserParams Parameters describing the file chooser request.
     * @param parentSpanContext The parent span context for telemetry, or null.
     * @return {@code true} if the file chooser was launched, {@code false} otherwise.
     */
    @VisibleForTesting
    boolean handleFileUploadRequest(
            @NonNull final ValueCallback<Uri[]> filePathCallback,
            @NonNull final WebChromeClient.FileChooserParams fileChooserParams,
            @Nullable final SpanContext parentSpanContext) {
        final String methodTag = TAG + ":handleFileUploadRequest";

        if (!CommonFlightsManager.INSTANCE.getFlightsProvider()
                .isFlightEnabled(CommonFlight.ENABLE_WEBVIEW_FILE_UPLOAD)) {
            Logger.info(methodTag, "ENABLE_WEBVIEW_FILE_UPLOAD flight is disabled.");
            return false;
        }

        // Complete any prior request before replacing its span and callback.
        if (mFileUploadCallback != null || mFileUploadSpan != null) {
            final ValueCallback<Uri[]> previousCallback = mFileUploadCallback;
            mFileUploadCallback = null;
            completeFileUploadSpan("superseded", StatusCode.ERROR, 0);
            if (previousCallback != null) {
                try {
                    previousCallback.onReceiveValue(null);
                } catch (final RuntimeException e) {
                    Logger.error(methodTag, "Failed to cancel superseded file upload callback.", e);
                }
            }
        }

        final Span span = OTelUtility.createSpanFromParent(
                SpanName.WebViewFileUpload.name(), parentSpanContext);
        mFileUploadSpan = span;

        try (final Scope scope = SpanExtension.makeCurrentSpan(span)) {
            // Ensure the file chooser launcher is initialized before attempting to launch.
            if (mFileChooserLauncher == null) {
                Logger.error(methodTag,
                        "File chooser launcher is not initialized. Cannot handle file upload request.",
                        null);
                // Notify the caller that no file was selected/returned.
                filePathCallback.onReceiveValue(null);
                completeFileUploadSpan("launch_error", StatusCode.ERROR, 0);
                return false;
            }

            // At this point we have a valid launcher; store the callback for the result.
            mFileUploadCallback = filePathCallback;

            final Intent intent = fileChooserParams.createIntent();
            Logger.info(methodTag, "Launching file chooser for WebView file upload.");
            mFileChooserLauncher.launch(intent);
            return true;
        } catch (final Exception e) {
            Logger.error(methodTag, "Failed to launch file chooser.", e);
            span.recordException(e);
            completeFileUploadSpan("launch_error", StatusCode.ERROR, 0);
            if (mFileUploadCallback != null) {
                mFileUploadCallback.onReceiveValue(null);
                mFileUploadCallback = null;
            }
            return false;
        }
    }

    @VisibleForTesting
    void handleFileUploadResult(final int resultCode, @Nullable final Intent data) {
        final String methodTag = TAG + ":handleFileUploadResult";
        if (mFileUploadCallback == null) {
            Logger.warn(methodTag, "File upload callback is null, ignoring result.");
            completeFileUploadSpan("abandoned", StatusCode.ERROR, 0);
            return;
        }

        Uri[] resultUris = null;
        String result = "cancelled";
        if (resultCode == FragmentActivity.RESULT_OK) {
            result = "no_data";
            if (data != null && data.getClipData() != null) {
                final int count = data.getClipData().getItemCount();
                if (count > 0) {
                    resultUris = new Uri[count];
                    for (int i = 0; i < count; i++) {
                        resultUris[i] = data.getClipData().getItemAt(i).getUri();
                    }
                    result = "selected";
                }
            } else if (data != null && data.getData() != null) {
                resultUris = new Uri[]{data.getData()};
                result = "selected";
            }
        }

        final int fileCount = resultUris == null ? 0 : resultUris.length;
        Logger.info(methodTag, "File chooser completed with result " + result
                + " and file count bucket " + getFileCountBucket(fileCount) + ".");

        final ValueCallback<Uri[]> callback = mFileUploadCallback;
        mFileUploadCallback = null;
        completeFileUploadSpan(result, StatusCode.OK, fileCount);
        callback.onReceiveValue(resultUris);
    }

    private void completeFileUploadSpan(@NonNull final String result,
                                        @NonNull final StatusCode statusCode,
                                        final int fileCount) {
        if (mFileUploadSpan == null) {
            return;
        }

        mFileUploadSpan.setAttribute(AttributeName.webview_file_upload_result.name(), result);
        mFileUploadSpan.setAttribute(
                AttributeName.webview_file_upload_file_count_bucket.name(),
                getFileCountBucket(fileCount));
        mFileUploadSpan.setStatus(statusCode);
        mFileUploadSpan.end();
        mFileUploadSpan = null;
    }

    @NonNull
    private String getFileCountBucket(final int fileCount) {
        if (fileCount <= 0) {
            return "0";
        }
        if (fileCount == 1) {
            return "1";
        }
        if (fileCount <= 5) {
            return "2-5";
        }
        return "6+";
    }

    @VisibleForTesting
    void setFileUploadCallback(@Nullable final ValueCallback<Uri[]> callback) {
        mFileUploadCallback = callback;
    }

    @VisibleForTesting
    void setFileUploadSpan(@Nullable final Span span) {
        mFileUploadSpan = span;
    }

    @VisibleForTesting
    ValueCallback<Uri[]> getFileUploadCallback() {
        return mFileUploadCallback;
    }

    @VisibleForTesting
    void setFileChooserLauncher(@Nullable final ActivityResultLauncher<Intent> launcher) {
        mFileChooserLauncher = launcher;
    }

    /**
     * Loads starting authorization request url into WebView.
     */
    private void launchWebView(@NonNull final String authorizationRequestUrl,
                               @NonNull final HashMap<String, String> requestHeaders) {
        final String methodTag = TAG + ":launchWebView";
        mWebView.post(new Runnable() {
            @Override
            public void run() {
                Logger.info(methodTag, "Launching embedded WebView for acquiring auth code.");
                Logger.infoPII(methodTag, "The start url is " + authorizationRequestUrl);

                mAADWebViewClient.setRequestHeaders(requestHeaders);
                mAADWebViewClient.setRequestUrl(authorizationRequestUrl);
                final AuthAppLocalHeader localHeader = mAuthAppLocalHeader;
                mAuthAppLocalHeader = null;
                if (localHeader == null) {
                    mWebView.loadUrl(authorizationRequestUrl, requestHeaders);
                } else {
                    AuthAppLocalHeader.loadInitial(
                            mWebView,
                            authorizationRequestUrl,
                            requestHeaders,
                            localHeader
                    );
                }

                // The first page load could take time, and we do not want to just show a blank page.
                // Therefore, we'll show a spinner here, and hides it when mAuthorizationRequestUrl is successfully loaded.
                // After that, progress bar will be displayed by MSA/AAD.
                mProgressBar.setVisibility(View.VISIBLE);
            }
        });
    }

    // For CertBasedAuthChallengeHandler within AADWebViewClient,
    // the smartcard manager needs to stop discovering Usb devices upon fragment destroy.
    @Override
    public void onDestroy() {
        clearComplianceRemediation("fragment_destroyed");
        destroyInterceptorWebViews();
        super.onDestroy();
        final String methodTag = TAG + ":onDestroy";
        // Cancel any in-flight switch-browser async work so its continuation does not resume
        // against this destroyed fragment (touching mWebView / mProgressBar / sendResult).
        if (mSwitchBrowserProtocolCoordinator != null) {
            mSwitchBrowserProtocolCoordinator.cancel();
        }
        mCameraPermissionRequestHandler.cancel();
        if (mAADWebViewClient != null) {
            mAADWebViewClient.onDestroy();
        } else {
            Logger.error(methodTag, "Fragment destroyed, but smartcard usb discovery was unable to be stopped.", null);
        }
        if (CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_LEGACY_FIDO_SECURITY_KEY_LOGIC)
                && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                && mFidoLauncher != null) {
            // Note: mFidoLauncher shouldn't be null (based on the OS version check),
            // but we should still have a check here just to be safe.
            mFidoLauncher.unregister();
        }
        // Clean up file upload callback to prevent memory leaks.
        if (mFileUploadCallback != null) {
            mFileUploadCallback.onReceiveValue(null);
            mFileUploadCallback = null;
        }
        completeFileUploadSpan("abandoned", StatusCode.ERROR, 0);
        if (mFileChooserLauncher != null) {
            mFileChooserLauncher.unregister();
        }
    }

    @Override
    public void onDestroyView() {
        clearComplianceRemediation("view_destroyed");
        destroyInterceptorWebViews();
        if (mAADWebViewClient != null) {
            mAADWebViewClient.closeAuthUxBridgeSession();
        }
        if (mPasskeyWebListenerHooked && mWebView != null) {
            PasskeyWebListener.unhook(mWebView);
            mPasskeyWebListenerHooked = false;
        }
        super.onDestroyView();
    }

    /**
     * Notifies the client before result delivery or teardown, then releases the Fragment-owned
     * handler reference and launcher on main. The client invalidates synchronously before posting
     * telemetry finalization and handler detachment.
     * Does not close the management app or itself complete authorization.
     *
     * @param reason the termination reason; the handler retains the first reason it receives.
     */
    private void clearComplianceRemediation(@NonNull final String reason) {
        final String methodTag = TAG + ":clearComplianceRemediation";
        final ComplianceRemediationHandler handler = mComplianceRemediationHandler;
        final ActivityResultLauncher<Intent> launcher = mComplianceRemediationLauncher;
        final AzureActiveDirectoryWebViewClient client = mAADWebViewClient;
        if (isBrokerRequest || handler != null || launcher != null) {
            // Preserve terminal ownership if this Fragment later creates a replacement client.
            mComplianceRemediationClosed = true;
        }
        if (client != null) {
            client.closeComplianceRemediation(reason);
        }
        if (handler == null && launcher == null) {
            return;
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            if (!new Handler(Looper.getMainLooper()).post(() -> clearComplianceRemediation(reason))) {
                Logger.error(methodTag, "Cannot dispatch compliance remediation cleanup to the main thread.", null);
            }
            return;
        }
        if (handler != null || launcher != null) {
            Logger.info(methodTag,
                    "Clearing compliance remediation. Reason: " + reason);
        }
        if (handler != null) {
            mComplianceRemediationHandler = null;
        }
        if (launcher != null) {
            launcher.unregister();
            mComplianceRemediationLauncher = null;
        }
    }

    /**
     * Extracts request headers from the given bundle object.
     */
    private HashMap<String, String> getRequestHeaders(final Bundle state) {
        try {
            // Suppressing unchecked warnings due to casting of serializable String to HashMap<String, String>
            @SuppressWarnings(WarningType.unchecked_warning) final HashMap<String, String> requestHeaders = (HashMap<String, String>) state.getSerializable(REQUEST_HEADERS);
            final HashMap<String, String> headers = requestHeaders != null ? requestHeaders : new HashMap<>();
            // Attach client extras header for ESTS telemetry. Only done for broker requests
            if (isBrokerRequest) {
                final ClientExtraSku clientExtraSku = ClientExtraSku.builder()
                        .srcSku(state.getString(PRODUCT))
                        .srcSkuVer(state.getString(VERSION))
                        .build();
                headers.put(com.microsoft.identity.common.java.AuthenticationConstants.SdkPlatformFields.CLIENT_EXTRA_SKU, clientExtraSku.toString());
            }
            injectPasskeyProtocolHeader(headers);
            return headers;
        } catch (Exception e) {
            return new HashMap<>();
        }
    }

    @Nullable
    public ActivityResultLauncher<LegacyFido2ApiObject> getFidoLauncher() {
        return mFidoLauncher;
    }

    class AuthorizationCompletionCallback implements IAuthorizationCompletionCallback {
        @Nullable
        @Override
        public String getOriginalAuthorizationRequestUrl() {
            return mAuthorizationRequestUrl;
        }

        @Override
        public void onChallengeResponseReceived(@NonNull final RawAuthorizationResult response) {
            final String methodTag = TAG + ":onChallengeResponseReceived";
            Logger.info(methodTag, null, "onChallengeResponseReceived:" + response.getResultCode());
            if (mAADWebViewClient != null) {
                //Callback will be run regardless of CBA occurring.
                mAADWebViewClient.finalizeBeforeSendingResult(response, new ISendResultCallback() {
                    @Override
                    public void onResultReady() {
                        sendResult(response);
                        finish();
                    }
                });
                return;
            }
            sendResult(response);
            finish();
        }

        @Override
        public void setPKeyAuthStatus(final boolean status) {
            final String methodTag = TAG + ":setPKeyAuthStatus";
            mPkeyAuthStatus = status;
            Logger.info(methodTag, null, "setPKeyAuthStatus:" + status);
        }
    }

    private SwitchBrowserProtocolCoordinator getSwitchBrowserCoordinator() {
        if (mSwitchBrowserProtocolCoordinator == null) {
            final SpanContext spanContext = requireActivity() instanceof AuthorizationActivity ? ((AuthorizationActivity) requireActivity()).getSpanContext() : null;
            // Coordinator reports switch_browser status; the fragment reacts (UI + terminal result).
            mSwitchBrowserProtocolCoordinator = new SwitchBrowserProtocolCoordinator(
                    requireActivity(),
                    new SwitchBrowserStatusCallback() {
                        @Override
                        public void onSwitchBrowserStarted() {
                            // The coordinator's async continuation resumes on the main thread; if the
                            // fragment has since detached, its views are gone. Short-circuit to avoid
                            // touching a dead UI.
                            if (!isAdded()) {
                                return;
                            }
                            mWebView.setEnabled(false);
                            mProgressBar.setVisibility(View.VISIBLE);
                        }

                        @Override
                        public void onSwitchBrowserResumed() {
                            if (!isAdded()) {
                                return;
                            }
                            mWebView.setEnabled(false);
                            mProgressBar.setVisibility(View.VISIBLE);
                        }

                        @Override
                        public void onSwitchBrowserCompleted(@NonNull final Uri uri,
                                                             @NonNull final HashMap<String, String> headers) {
                            if (!isAdded()) {
                                return;
                            }
                            mWebView.setEnabled(true);
                            // Do not hide the progress bar here (unlike the error path): launchWebView
                            // re-shows it and onPageLoaded hides it once the resumed page loads.
                            // Hiding it now would only cause a flicker.
                            launchWebView(uri.toString(), headers);
                        }

                        @Override
                        public void onSwitchBrowserFailed(@NonNull final Throwable error) {
                            final String methodTag = TAG + ":onSwitchBrowserFailed";
                            Logger.error(methodTag, "Switch browser flow failed.", error);
                            if (!isAdded()) {
                                // Fragment is gone — there is no UI to update and no host to deliver
                                // the result to. The failure has already been logged above.
                                Logger.warn(methodTag, "Fragment no longer attached; skipping result delivery.");
                                return;
                            }
                            mWebView.setEnabled(true);
                            mProgressBar.setVisibility(View.INVISIBLE);
                            sendResult(RawAuthorizationResult.fromThrowable(error));
                            finish();
                        }
                    },
                    spanContext);
        }
        return mSwitchBrowserProtocolCoordinator;
    }

    @Override
    void sendResult(@NonNull final RawAuthorizationResult result) {
        clearComplianceRemediation(result.getResultCode().name());
        super.sendResult(result);
    }

    @NonNull
    @Override
    protected PropertyBag propertyBagFromAuthorizationResult(@NonNull final RawAuthorizationResult result) {
        final PropertyBag propertyBag = super.propertyBagFromAuthorizationResult(result);
        if (mSwitchBrowserProtocolCoordinator != null
                && mSwitchBrowserProtocolCoordinator.getWasSwitchBrowserFlowInitiated()) {
            propertyBag.put(IS_SWITCH_BROWSER_FLOW, true);
        }
        return propertyBag;
    }

    /**
     * Sets up the PasskeyWebListener if the request headers indicate that both authentication and registration
     * are supported. If the hook fails, it downgrades to authentication only.
     * Called during WebView setup.
     */
    private void setupPasskeyWebListener(@NonNull final WebView webView,
                                         @NonNull final AzureActiveDirectoryWebViewClient webViewClient) {
        final String methodTag = TAG + ":setupPasskeyWebListener";
        final String passkeyProtocolHeader = mRequestHeaders.get(FidoConstants.PASSKEY_PROTOCOL_HEADER_NAME);
        if (FidoConstants.PASSKEY_PROTOCOL_HEADER_AUTH_AND_REG.equals(passkeyProtocolHeader)) {
            mPasskeyWebListenerHooked = PasskeyWebListener.hook(webView, requireActivity(), webViewClient);
            if (!mPasskeyWebListenerHooked) {
                Logger.warn(methodTag, "PasskeyWebListener hook failed, Downgrading to auth only.");
                // Downgrade to auth only
                mRequestHeaders.put(FidoConstants.PASSKEY_PROTOCOL_HEADER_NAME, FidoConstants.PASSKEY_PROTOCOL_HEADER_AUTH_ONLY);
            }
        } else {
            Logger.warn(methodTag, "Passkey protocol header not found or not for both auth and reg." +
                    " Not hooking the PasskeyWebListener.");
        }
    }

    /**
     * Injects the Passkey protocol header into the request headers if the WebAuthN query parameter is present.
     * If the header already exists, it will not be modified. If the request is from broker and the Passkey registration flight is enabled,
     * the header will indicate support for both authentication and registration.
     *
     * @param requestHeaders The request headers to modify.
     */
    private void injectPasskeyProtocolHeader(@NonNull final HashMap<String, String> requestHeaders) {
        final String methodTag = TAG + ":injectPasskeyProtocolHeader";
        final Uri authRequestUri = Uri.parse(mAuthorizationRequestUrl);
        final String webAuthNQueryParameter = authRequestUri.getQueryParameter(FidoConstants.WEBAUTHN_QUERY_PARAMETER_FIELD);

        if (StringUtil.isNullOrEmpty(webAuthNQueryParameter)) {
            return;
        }

        if (isBrokerRequest) {
            final String passkeyProtocolHeaderValue = CommonFlightsManager.INSTANCE
                    .getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_PASSKEY_REGISTRATION)
                    ? FidoConstants.PASSKEY_PROTOCOL_HEADER_AUTH_AND_REG
                    : FidoConstants.PASSKEY_PROTOCOL_HEADER_AUTH_ONLY;
            Logger.verbose(methodTag, "Injecting Passkey protocol header for broker request: "
                    + passkeyProtocolHeaderValue);
            requestHeaders.put(FidoConstants.PASSKEY_PROTOCOL_HEADER_NAME, passkeyProtocolHeaderValue);
        } else {
            if (requestHeaders.containsKey(FidoConstants.PASSKEY_PROTOCOL_HEADER_NAME)) {
                Logger.verbose(methodTag, "Passkey protocol header already exists in request headers  "
                        + requestHeaders.get(FidoConstants.PASSKEY_PROTOCOL_HEADER_NAME));
            } else {
                Logger.verbose(methodTag, "Injecting Passkey protocol header for auth only.");
                requestHeaders.put(FidoConstants.PASSKEY_PROTOCOL_HEADER_NAME, FidoConstants.PASSKEY_PROTOCOL_HEADER_AUTH_ONLY);
            }
        }

    }
}
