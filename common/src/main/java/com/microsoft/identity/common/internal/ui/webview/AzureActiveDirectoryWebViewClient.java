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
package com.microsoft.identity.common.internal.ui.webview;

import com.microsoft.identity.common.internal.ui.webview.authux.AuthUxBridgeTelemetry;
import com.microsoft.identity.common.internal.ui.webview.authux.AuthUxBridgeMeasurements;
import com.microsoft.identity.common.internal.ui.webview.authux.AuthUxTransportMode;
import com.microsoft.identity.common.internal.ui.webview.authux.AuthUxMeasurementObserver.BridgeAttribute;
import com.microsoft.identity.common.internal.ui.webview.authux.AuthUxMeasurementObserver.Value;
import com.microsoft.identity.common.internal.ui.webview.authux.AuthUxMeasurementObserver.BridgeCounter;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.webkit.ClientCertRequest;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.AnyThread;
import androidx.annotation.MainThread;
import androidx.annotation.RequiresApi;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.ViewTreeLifecycleOwner;

import com.microsoft.identity.common.adal.internal.AuthenticationConstants;
import com.microsoft.identity.common.adal.internal.util.StringExtensions;
import com.microsoft.identity.common.internal.broker.BrokerData;
import com.microsoft.identity.common.internal.broker.BrokerValidator;
import com.microsoft.identity.common.internal.broker.AuthUxTelemetrySink;
import com.microsoft.identity.common.internal.ui.webview.authux.AuthUxBridgeSession;
import com.microsoft.identity.common.internal.broker.PackageHelper;
import com.microsoft.identity.common.internal.fido.FidoChallenge;
import com.microsoft.identity.common.internal.fido.AuthFidoChallengeHandler;
import com.microsoft.identity.common.internal.fido.PasskeyEndpointPolicy;
import com.microsoft.identity.common.internal.fido.IFidoManager;
import com.microsoft.identity.common.internal.fido.LegacyFido2ApiManager;
import com.microsoft.identity.common.internal.fido.FidoManagerFactory;
import com.microsoft.identity.common.java.logging.DiagnosticContext;
import com.microsoft.identity.common.internal.providers.oauth2.AuthorizationActivity;
import com.microsoft.identity.common.internal.providers.oauth2.PasskeyOriginRulesManager;
import com.microsoft.identity.common.internal.providers.oauth2.WebViewAuthorizationFragment;
import com.microsoft.identity.common.internal.ui.webview.DeviceCaUrlLaunchTelemetryProperties.DeviceCaUrlRoutingOutcome;
import com.microsoft.identity.common.internal.ui.webview.certbasedauth.AbstractSmartcardCertBasedAuthChallengeHandler;
import com.microsoft.identity.common.internal.ui.webview.certbasedauth.AbstractCertBasedAuthChallengeHandler;
import com.microsoft.identity.common.internal.ui.webview.certbasedauth.CertBasedAuthFactory;
import com.microsoft.identity.common.internal.ui.webview.challengehandlers.ReAttachPrtHeaderHandler;
import com.microsoft.identity.common.internal.ui.webview.switchbrowser.SwitchBrowserProtocolCoordinator;
import com.microsoft.identity.common.internal.ui.webview.challengehandlers.NonceRedirectHandler;
import com.microsoft.identity.common.java.authorities.Authority;
import com.microsoft.identity.common.java.broker.CommonTenantInfoProvider;
import com.microsoft.identity.common.java.constants.FidoConstants;
import com.microsoft.identity.common.java.exception.IErrorInformation;
import com.microsoft.identity.common.java.flighting.CommonFlight;
import com.microsoft.identity.common.java.flighting.CommonFlightsManager;
import com.microsoft.identity.common.java.flighting.IFlightsProvider;
import com.microsoft.identity.common.java.opentelemetry.AttributeName;
import com.microsoft.identity.common.java.opentelemetry.BaggageExtension;
import com.microsoft.identity.common.java.opentelemetry.OTelUtility;
import com.microsoft.identity.common.java.opentelemetry.SpanExtension;
import com.microsoft.identity.common.java.opentelemetry.SpanName;
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectory;
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectoryCloud;
import com.microsoft.identity.common.java.telemetry.OnboardingBlockingErrorParser;
import com.microsoft.identity.common.java.ui.webview.authorization.IAuthorizationCompletionCallback;
import com.microsoft.identity.common.java.challengehandlers.PKeyAuthChallenge;
import com.microsoft.identity.common.java.challengehandlers.PKeyAuthChallengeFactory;
import com.microsoft.identity.common.internal.telemetry.OnboardingTelemetryRecorder;
import com.microsoft.identity.common.internal.authapp.AuthAppLocalHeader;
import com.microsoft.identity.common.internal.ui.webview.challengehandlers.PKeyAuthChallengeHandler;
import com.microsoft.identity.common.java.WarningType;
import com.microsoft.identity.common.java.exception.ClientException;
import com.microsoft.identity.common.java.exception.ErrorStrings;
import com.microsoft.identity.common.java.providers.MamInstallReferrerBuilder;
import com.microsoft.identity.common.java.providers.RawAuthorizationResult;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.AUTH_UX_ERROR_BROKER_REQUIRED;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.AUTH_UX_ERROR_DEVICE_NOT_COMPLIANT;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.AUTH_UX_ERROR_DEVICE_NOT_COMPLIANT_ALTERNATE;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.AUTH_UX_ERROR_DEVICE_REGISTRATION_REQUIRED;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.AUTH_UX_ERROR_DEVICE_REGISTRATION_REQUIRED_ALTERNATE;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.AUTH_UX_ERROR_MAM_BROKER_REQUIRED;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.AUTH_UX_ERROR_MDM_ENROLLMENT_REQUIRED;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.AUTH_UX_ERROR_MDM_ENROLLMENT_REQUIRED_ALTERNATE;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.AUTH_UX_ERROR_STRONG_AUTH_SETUP_REQUIRED;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.STEP_AUTHENTICATOR_MFA_LINKING_STARTED;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.STEP_BROKER_INSTALLATION_TRIGGERED;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.STEP_BROKER_INSTALL_PROMPTED;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.STEP_BROKER_INSTALL_PROMPTED_FOR_MAM;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.STEP_COMPANY_PORTAL_LAUNCHED;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.STEP_DEVICE_NOT_COMPLIANT;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.STEP_DEVICE_REGISTRATION_REQUIRED;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.STEP_GOOGLE_ENROLLMENT_STARTED;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.STEP_MDM_ENROLLMENT_REQUIRED;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.STEP_STRONG_AUTH_SETUP_STARTED;
import static com.microsoft.identity.common.java.telemetry.OnboardingTelemetryConstants.STEP_WEB_CP_ENROLLMENT_STARTED;
import com.microsoft.identity.common.java.util.StringUtil;
import com.microsoft.identity.common.logging.Logger;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.security.Principal;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import android.webkit.WebResourceError;

import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.AMAZON_APP_REDIRECT_PREFIX;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.AZURE_AUTHENTICATOR_APP_PACKAGE_NAME;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.COMPANY_PORTAL_APP_PACKAGE_NAME;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.IPPHONE_APP_PACKAGE_NAME;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.IPPHONE_APP_SHA512_RELEASE_SIGNATURE;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.INTUNE_APP_PACKAGE_NAME;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.PLAY_STORE_INSTALL_APP_PREFIX;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.PLAY_STORE_INSTALL_PREFIX;
import static com.microsoft.identity.common.java.AuthenticationConstants.AAD.APP_LINK_KEY;
import static com.microsoft.identity.common.java.exception.ClientException.UNKNOWN_ERROR;
import static com.microsoft.identity.common.java.flighting.CommonFlight.ENABLE_BROKER_INSTALL_INTENT_VALIDATION;
import static com.microsoft.identity.common.java.flighting.CommonFlight.ENABLE_OPEN_ID_VC_REDIRECT;
import static com.microsoft.identity.common.java.flighting.CommonFlight.ENABLE_OPEN_ID_VC_RETURN_TO_CALLER;
import static com.microsoft.identity.common.java.flighting.CommonFlight.ENABLE_PLAYSTORE_URL_LAUNCH;
import static com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectoryCloud.CHINA_CLOUD_LEGACY_HOST;
import static com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectoryCloud.PUBLIC_CLOUD_HOST;
import static com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectoryCloud.US_GOV_CLOUD_HOST;

import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

/**
 * For web view client, we do not distinguish V1 from V2.
 * Thus we name V1 and V2 webview client as AADWebViewClient, synced with the naming in the iOS common library.
 * <p>
 * The only differences between V1 and V2 is
 * 1. on the start url construction, which is handled in the Authorization request classes.
 * 2. the auth result is handled in the Authorization result classes.
 */
public class AzureActiveDirectoryWebViewClient extends OAuth2WebViewClient {
    private static final String TAG = AzureActiveDirectoryWebViewClient.class.getSimpleName();
    private static final String TELEMETRY_OUTCOME_FAILED = "failed";

    /**
     * Package name of the Google Play Store, the legitimate launch target for a broker-install
     * {@code intent://} request.
     */
    private static final String GOOGLE_PLAY_STORE_PACKAGE_NAME = "com.android.vending";
    private static final String DEVICE_CA_QUERY_PARAMETER = "ismdmurl";
    private static final String DEVICE_CA_QUERY_PARAMETER_VALUE = "1";
    private static final String HTTPS_URL_PREFIX = "https://";

    // The two canonical shapes of a Play Store app listing: https://play.google.com/store/apps/details
    // and market://details, both keyed by an "id" query parameter.
    private static final String HTTPS_SCHEME = "https";
    private static final String GOOGLE_PLAY_STORE_HOST = "play.google.com";
    private static final String GOOGLE_PLAY_STORE_DETAILS_PATH = "/store/apps/details";
    private static final String MARKET_SCHEME = "market";
    private static final String MARKET_DETAILS_AUTHORITY = "details";
    private static final String PLAY_STORE_APP_ID_QUERY_PARAM = "id";

    public static final String ERROR = "error";
    public static final String ERROR_DESCRIPTION = "error_description";
    private static final String DEVICE_CERT_ISSUER = "CN=MS-Organization-Access";
    // 3 secs wait for the intent to be launched and the current flow is killed for smooth transition.
    private static final int THREAD_SLEEP_FOR_INTENT_LAUNCH_MS = 3;
    @NonNull
    private final String mRedirectUrl;
    private final CertBasedAuthFactory mCertBasedAuthFactory;
    private AbstractCertBasedAuthChallengeHandler mCertBasedAuthChallengeHandler;
    private final SwitchBrowserProtocolCoordinator mSwitchBrowserProtocolCoordinator;
    private HashMap<String, String> mRequestHeaders;
    private String mRequestUrl;
    private boolean mInWebCpFlow = false;

    /** Handles compliance remediation for the active authorization request. */
    @Nullable
    private volatile ComplianceRemediationHandler mComplianceRemediationHandler;
    private volatile boolean mComplianceRemediationRequestClosed;
    private volatile ComplianceRemediationTelemetry mComplianceRemediationTelemetry;

    /**
     * The most recent {@code https} main-frame URL observed by this WebView, used as the trusted
     * same-origin reference when validating a PKeyAuth challenge's attacker-controlled
     * {@code SubmitUrl} (CWE-918 / AB#3706623). Only {@code https} URLs are recorded: a cleartext
     * {@code http} page must never become a trusted challenging origin, and if an https flow briefly
     * detours through http this field correctly retains the last https origin. {@link #onPageStarted}
     * is the sole writer, on every API level: it fires for main-frame navigations only (by the Android
     * contract), so a subframe can never poison the origin. All recording is gated on
     * {@link CommonFlight#ENABLE_PKEYAUTH_SUBMIT_URL_ORIGIN_VALIDATION}. Preferred over
     * {@link WebView#getUrl()} because {@code onPageStarted} fires when a main-frame load <em>starts</em>,
     * whereas {@code getUrl()} only advances to a page once it has <em>committed</em>; a PKeyAuth
     * challenge delivered mid-load, before the challenging document commits, is therefore visible here
     * but not yet reflected by {@code getUrl()}, which is retained only as a defensive fallback. Read
     * and written only on the UI thread, so no synchronization is required.
     */
    @Nullable
    private String mLastCommittedRequestUrl;
    // Determines whether to handle WebCP requests in the WebView in brokerless scenarios.
    private final boolean mIsWebViewWebCpEnabledInBrokerlessCase;
    // Whether the host opted in to MAM-CA install-referrer tagging for this request.
    private final boolean mMamCaInstallReferrerEnabled;
    private final SpanContext mSpanContext;
    private final String mUtid;
    private final String mCorrelationId;

    private String mPasskeyRegistrationScript;

    /**
     * Optional onboarding telemetry recorder. Set via {@link #setOnboardingTelemetryRecorder}
     * after this client is constructed (the recorder is created by the host fragment/activity
     * when a seed JSON arrives, which is typically later than WebView construction).
     * When non-null, key URL transitions (broker install, MDM enrollment, Company Portal
     * launch, etc.) and {@code lastLoadedDomain} are recorded for the onboarding telemetry blob.
     */
    @Nullable
    private OnboardingTelemetryRecorder mOnboardingTelemetryRecorder;

    /**
     * Callback for tracking URL load events.
     */
    private final IUrlLoadTracker mUrlLoadTracker;

    public AzureActiveDirectoryWebViewClient(@NonNull final Activity activity,
                                             @NonNull final IAuthorizationCompletionCallback completionCallback,
                                             @NonNull final OnPageLoadedCallback pageLoadedCallback,
                                             @NonNull final String redirectUrl,
                                             @NonNull final SwitchBrowserProtocolCoordinator switchBrowserProtocolCoordinator,
                                             @Nullable final String utid,
                                             final boolean isWebViewWebCpEnabledInBrokerlessCase,
                                             final boolean mamCaInstallReferrerEnabled,
                                             @Nullable final IUrlLoadTracker urlLoadTracker,
                                             @Nullable final String correlationId) {
        super(activity, completionCallback, pageLoadedCallback);
        mRedirectUrl = redirectUrl;
        mCertBasedAuthFactory = new CertBasedAuthFactory(activity);
        mSwitchBrowserProtocolCoordinator = switchBrowserProtocolCoordinator;
        mUtid = utid;
        mCorrelationId = correlationId;
        mSpanContext = activity instanceof AuthorizationActivity ? ((AuthorizationActivity) getActivity()).getSpanContext() : null;
        mIsWebViewWebCpEnabledInBrokerlessCase = isWebViewWebCpEnabledInBrokerlessCase;
        mMamCaInstallReferrerEnabled = mamCaInstallReferrerEnabled;
        mUrlLoadTracker = urlLoadTracker;
    }

    @NonNull
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    DeviceCaRequestRouter createDeviceCaRequestRouter() {
        return new DeviceCaRequestRouter(new DeviceCaRequestRouter.Host() {
            @NonNull
            @Override
            public Activity activity() {
                return getActivity();
            }

            @Override
            public boolean isRunningOnAuthService() {
                return ProcessUtil.isRunningOnAuthService(getActivity().getApplicationContext());
            }

            @Override
            public boolean isFlightEnabled(@NonNull final CommonFlight flight) {
                return CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(flight);
            }

            @Override
            public void launchCompanyPortal() {
                AzureActiveDirectoryWebViewClient.this.launchCompanyPortal();
            }

            @Override
            public boolean isWebCpInWebViewEnabled(@NonNull final String url) {
                return isWebCpInWebviewFeatureEnabled(url);
            }

            @Override
            public void openLinkInBrowser(@NonNull final String url) {
                AzureActiveDirectoryWebViewClient.this.openLinkInBrowser(url);
            }

            @Override
            public void returnMdmFlow() {
                returnResult(RawAuthorizationResult.ResultCode.MDM_FLOW);
            }

            @Override
            public void recordOnboardingStep(@NonNull final String stepId) {
                AzureActiveDirectoryWebViewClient.this.recordOnboardingStep(stepId);
            }

            @Override
            public void markWebCpFlowStarted() {
                mInWebCpFlow = true;
            }

            @Override
            public void loadUrlWithRequestHeaders(@NonNull final WebView view,
                                                   @NonNull final String url) {
                view.loadUrl(url, mRequestHeaders);
            }
        });
    }

    @VisibleForTesting
    public AzureActiveDirectoryWebViewClient(@NonNull final Activity activity,
                                             @NonNull final IAuthorizationCompletionCallback completionCallback,
                                             @NonNull final OnPageLoadedCallback pageLoadedCallback,
                                             @NonNull final String redirectUrl,
                                             @NonNull final SwitchBrowserProtocolCoordinator switchBrowserProtocolCoordinator,
                                             @Nullable final String utid,
                                             final boolean isWebViewWebCpEnabledInBrokerlessCase,
                                             @Nullable final IUrlLoadTracker urlLoadTracker) {
        this(activity, completionCallback, pageLoadedCallback, redirectUrl, switchBrowserProtocolCoordinator, utid, isWebViewWebCpEnabledInBrokerlessCase, false, urlLoadTracker, null);
    }

    @VisibleForTesting
    public AzureActiveDirectoryWebViewClient(@NonNull final Activity activity,
                                             @NonNull final IAuthorizationCompletionCallback completionCallback,
                                             @NonNull final OnPageLoadedCallback pageLoadedCallback,
                                             @NonNull final String redirectUrl,
                                             @NonNull final SwitchBrowserProtocolCoordinator switchBrowserProtocolCoordinator,
                                             @Nullable final String utid,
                                             final boolean isWebViewWebCpEnabledInBrokerlessCase) {
        this(activity, completionCallback, pageLoadedCallback, redirectUrl, switchBrowserProtocolCoordinator, utid, isWebViewWebCpEnabledInBrokerlessCase, false, null, null);
    }

    /**
     * Selects and initializes one request-owned Auth UX messaging transport before navigation.
     * Broker requests capture bridge enablement and the default-off WebMessageListener flight.
     * Non-Broker requests use recorder presence without consulting either Broker flight.
     * The selected mode is retained until the session is closed or replaced.
     */
    public void initializeAuthUxJavaScriptApi(@NonNull final WebView view, final String url) {
        replaceAuthUxBridgeSession(() -> {
            final String methodTag = TAG + ":initializeAuthUxJavaScriptApi";
            final boolean isBrokerAuthProcess =
                    ProcessUtil.isRunningOnAuthService(getActivity().getApplicationContext());
            final AuthUxBridgeTelemetry bridgeTelemetry = isBrokerAuthProcess
                    ? startAuthUxBridgeMeasurements() : AuthUxBridgeTelemetry.NONE;
            boolean completed = false;
            boolean retained = false;
            try {
                final AuthUxTelemetrySink telemetrySink = createAuthUxTelemetrySink(bridgeTelemetry);
                final boolean brokerAuthUxBridgeEnabled;
                final boolean preferWebMessageListener;
                if (isBrokerAuthProcess) {
                    final IFlightsProvider flightsProvider;
                    try {
                        flightsProvider = CommonFlightsManager.INSTANCE.getFlightsProvider();
                        brokerAuthUxBridgeEnabled =
                                flightsProvider.isFlightEnabled(CommonFlight.ENABLE_JS_API_FOR_AUTHUX);
                        bridgeTelemetry.state(BridgeAttribute.AUTH_UX_BRIDGE_FLIGHT, brokerAuthUxBridgeEnabled ? Value.ON : Value.OFF);
                    } catch (final Throwable exception) {
                        bridgeTelemetry.state(BridgeAttribute.AUTH_UX_BRIDGE_FLIGHT, Value.LOOKUP_FAILED);
                        bridgeTelemetry.state(BridgeAttribute.WEB_MESSAGE_LISTENER_FLIGHT, Value.NOT_EVALUATED);
                        throw exception;
                    }
                    // A disabled bridge must not depend on the transport flight lookup succeeding.
                    preferWebMessageListener = brokerAuthUxBridgeEnabled
                            && safelyResolveAuthUxTransportFlight(flightsProvider, bridgeTelemetry);
                    if (!brokerAuthUxBridgeEnabled) {
                        bridgeTelemetry.state(BridgeAttribute.WEB_MESSAGE_LISTENER_FLIGHT, Value.NOT_EVALUATED);
                    }
                } else {
                    // Broker gate is not applied; recorder presence controls non-Broker eligibility.
                    brokerAuthUxBridgeEnabled = true;
                    preferWebMessageListener = telemetrySink != null;
                }
                Logger.info(
                        methodTag,
                        "Initializing the Auth UX bridge session. isBrokerAuthProcess=["
                                + isBrokerAuthProcess
                                + "], hasTelemetrySink=["
                                + (telemetrySink != null)
                                + "], brokerAuthUxBridgeEnabled=["
                                + brokerAuthUxBridgeEnabled
                                + "], brokerAuthUxBridgeGateApplied=["
                                + isBrokerAuthProcess
                                + "], preferWebMessageListener=["
                                + preferWebMessageListener
                                + "]."
                );
                final AuthUxBridgeSession session = AuthUxBridgeSession.createWithTelemetry(
                        view,
                        url,
                        isBrokerAuthProcess,
                        telemetrySink,
                        brokerAuthUxBridgeEnabled,
                        preferWebMessageListener,
                        bridgeTelemetry
                );
                // Completion means selection returned normally, including a disabled selection.
                completed = true;
                retained = session.getMode() != AuthUxTransportMode.DISABLED;
                return session;
            } finally {
                if (!completed) {
                    bridgeTelemetry.count(BridgeCounter.SETUP_FAILED);
                    bridgeTelemetry.state(BridgeAttribute.TRANSPORT_SELECTION_REASON, Value.BRIDGE_SETUP_FAILED);
                }
                bridgeTelemetry.setupFinished(retained);
            }
        });
    }

    /**
     * Starts a bridge observation using the authorization Activity's carried request context.
     * The caller must first check that this is the Broker auth process.
     *
     * <p>The parent span context identifies the trace but does not contain caller metadata.
     * Read the calling package from the Activity's baggage, not the UI thread's ambient context,
     * so it is available when the span's sampling decision is made. Missing Activity context uses
     * empty baggage rather than potentially unrelated ambient baggage.
     * Correlation precedence is the captured request ID, carried baggage, then the existing
     * diagnostic-context fallback. The request tenant is supplied separately for export routing.
     *
     * @return a lifecycle-owned observation, or a no-op handle if instrumentation initialization
     * fails; instrumentation failures must not prevent functional bridge setup.
     */
    private AuthUxBridgeTelemetry startAuthUxBridgeMeasurements() {
        try {
            final Context context = getActivity() instanceof AuthorizationActivity
                    ? ((AuthorizationActivity) getActivity()).getOtelContext() : null;
            final Baggage baggage = context == null ? Baggage.empty() : BaggageExtension.fromContext(context);
            final String callingPackageName = baggage.getEntryValue(AttributeName.calling_package_name.name());
            String correlationId = mCorrelationId;
            if (StringUtil.isNullOrEmpty(correlationId)) {
                correlationId = baggage.getEntryValue(AttributeName.correlation_id.name());
            }
            if (StringUtil.isNullOrEmpty(correlationId)) {
                correlationId = getFlowCorrelationId();
            }
            return AuthUxBridgeMeasurements.start(mSpanContext, mUtid, correlationId, callingPackageName);
        } catch (final Throwable exception) {
            try {
                Logger.warn(TAG + ":startAuthUxBridgeMeasurements", "Unable to read bridge request context.");
            } catch (final Throwable loggingFailure) {
                // Instrumentation, including its diagnostics, must not change authentication.
            }
            return AuthUxBridgeTelemetry.NONE;
        }
    }

    private static boolean safelyResolveAuthUxTransportFlight(
            @NonNull final IFlightsProvider flightsProvider,
            @NonNull final AuthUxBridgeTelemetry bridgeTelemetry) {
        try {
            final boolean enabled = flightsProvider.isFlightEnabled(
                    CommonFlight.ENABLE_AUTHUX_WEB_MESSAGE_LISTENER_TRANSPORT);
            bridgeTelemetry.state(BridgeAttribute.WEB_MESSAGE_LISTENER_FLIGHT, enabled ? Value.ON : Value.OFF);
            return enabled;
        } catch (final RuntimeException exception) {
            bridgeTelemetry.state(BridgeAttribute.WEB_MESSAGE_LISTENER_FLIGHT, Value.LOOKUP_FAILED);
            Logger.warn(TAG, "Auth UX transport flight lookup failed; selecting addJavascriptInterface.");
            return false;
        } catch (final Error error) {
            bridgeTelemetry.state(BridgeAttribute.WEB_MESSAGE_LISTENER_FLIGHT, Value.LOOKUP_FAILED);
            throw error;
        }
    }

    @Nullable
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    AuthUxTelemetrySink createAuthUxTelemetrySink() {
        return createAuthUxTelemetrySink(AuthUxBridgeTelemetry.NONE);
    }

    private AuthUxTelemetrySink createAuthUxTelemetrySink(final AuthUxBridgeTelemetry bridgeTelemetry) {
        final String methodTag = TAG + ":createAuthUxTelemetrySink";
        final OnboardingTelemetryRecorder recorder = mOnboardingTelemetryRecorder;
        if (recorder == null) {
            Logger.info(
                    methodTag,
                    "No onboarding telemetry recorder is attached; the Auth UX telemetry sink "
                            + "will not be created."
            );
            return null;
        }
        Logger.info(
                methodTag,
                "Creating an Auth UX telemetry sink backed by the request onboarding recorder."
        );
        return event -> {
            // Bind page-reported errors to this host request before mutating its onboarding blob.
            // Use the captured ID, not mutable thread-local context or the recorder's seed ID,
            // so an unrelated request's error cannot be attributed to this request.
            if (StringUtil.isNullOrEmpty(mCorrelationId)
                    || DiagnosticContext.UNSET_CORRELATION_ID.equals(mCorrelationId)) {
                bridgeTelemetry.count(BridgeCounter.RECORDER_EXCLUDED_CID);
                Logger.info(
                        methodTag,
                        "Auth UX telemetry occurrence was excluded because the host request "
                                + "correlation ID is unavailable."
                );
                return true;
            }
            if (!mCorrelationId.equals(event.getCorrelationId())) {
                bridgeTelemetry.count(BridgeCounter.RECORDER_EXCLUDED_CID);
                Logger.info(
                        methodTag,
                        "Auth UX telemetry occurrence was excluded because its correlation ID "
                                + "does not match the host request."
                );
                return true;
            }
            final String blockingError =
                    OnboardingBlockingErrorParser.qualifyBlockingError(event.getErrorCode());
            if (blockingError == null) {
                bridgeTelemetry.count(BridgeCounter.RECORDER_EXCLUDED_POLICY);
                Logger.info(
                        methodTag,
                        event.getCorrelationId(),
                        "Auth UX telemetry occurrence was excluded by onboarding policy."
                );
                return true;
            }
            Logger.info(
                    methodTag,
                    event.getCorrelationId(),
                    "Forwarding a qualified Auth UX telemetry occurrence to the onboarding recorder."
            );
            boolean appended = false;
            boolean written = false;
            try {
                recorder.addBlockingError(blockingError);
                appended = true;
                final String onboardingStep = getAuthUxOnboardingStep(blockingError);
                if (onboardingStep != null) {
                    recorder.addStep(onboardingStep);
                }
                written = true;
                return true;
            } finally {
                bridgeTelemetry.count(written ? BridgeCounter.RECORDER_WRITTEN
                        : appended ? BridgeCounter.RECORDER_PARTIAL : BridgeCounter.RECORDER_FAILED);
            }
        };
    }

    /**
     * Maps Auth UX errors to occurrence labels, not confirmed UI actions or completed remediation.
     */
    @Nullable
    private static String getAuthUxOnboardingStep(@NonNull final String errorCode) {
        switch (errorCode) {
            case AUTH_UX_ERROR_MAM_BROKER_REQUIRED:
                return STEP_BROKER_INSTALL_PROMPTED_FOR_MAM;
            case AUTH_UX_ERROR_BROKER_REQUIRED:
                return STEP_BROKER_INSTALL_PROMPTED;
            case AUTH_UX_ERROR_DEVICE_REGISTRATION_REQUIRED:
            case AUTH_UX_ERROR_DEVICE_REGISTRATION_REQUIRED_ALTERNATE:
                return STEP_DEVICE_REGISTRATION_REQUIRED;
            case AUTH_UX_ERROR_STRONG_AUTH_SETUP_REQUIRED:
                return STEP_STRONG_AUTH_SETUP_STARTED;
            case AUTH_UX_ERROR_MDM_ENROLLMENT_REQUIRED:
            case AUTH_UX_ERROR_MDM_ENROLLMENT_REQUIRED_ALTERNATE:
                return STEP_MDM_ENROLLMENT_REQUIRED;
            case AUTH_UX_ERROR_DEVICE_NOT_COMPLIANT:
            case AUTH_UX_ERROR_DEVICE_NOT_COMPLIANT_ALTERNATE:
                return STEP_DEVICE_NOT_COMPLIANT;
            default:
                Logger.verbose(TAG + ":getAuthUxOnboardingStep",
                        "No onboarding step mapping exists for Auth UX error code: " + errorCode);
                return null;
        }
    }

    /**
     * Attach an onboarding telemetry recorder so subsequent WebView page transitions
     * (broker install prompts, MDM enrollment redirects, Company Portal launches, etc.)
     * and correlated Auth UX error-derived step occurrences are recorded into the onboarding
     * telemetry blob.
     *
     * Recorder is owned by the host fragment / activity (e.g. OneAuthNavigationFragment
     * on the OneAuth side, AuthorizationActivity on the broker side). May be null when
     * no seed JSON is available — in which case all hooks become no-ops.
     */
    public void setOnboardingTelemetryRecorder(
            @Nullable final OnboardingTelemetryRecorder recorder) {
        mOnboardingTelemetryRecorder = recorder;
    }

    @Override
    public void onPageFinished(final WebView view,
                               final String url) {
        super.onPageFinished(view, url);

        // Onboarding telemetry: record domain navigation (best-effort, no-op if no recorder).
        recordLastLoadedDomain(url);

    }

    /**
     * Give the host application a chance to take over the control when a new url is about to be loaded in the current WebView.
     * This method was deprecated in API level 24.
     *
     * @param view The WebView that is initiating the callback.
     * @param url  The url to be loaded.
     * @return return true means the host application handles the url, while return false means the current WebView handles the url.
     */
    // Suppressing deprecation warnings due to deprecated method shouldOverrideUrlLoading. There is already an existing issue for this: https://github.com/AzureAD/microsoft-authentication-library-common-for-android/issues/866
    @SuppressWarnings(WarningType.deprecation_warning)
    @Override
    public boolean shouldOverrideUrlLoading(final WebView view, final String url) {
        if (StringUtil.isNullOrEmpty(url)) {
            throw new IllegalArgumentException("Redirect to empty url in web view.");
        }
        // This pre-API-24 overload carries no frame information, so it cannot tell a main-frame
        // navigation from a subframe one. Recording a subframe URL as the challenging origin would
        // poison the PKeyAuth same-origin check (AB#3706623), so we never record from here and pass
        // isForMainFrame=false; on these API levels the origin is captured by onPageStarted instead,
        // which is main-frame-only by the Android contract.
        return handleUrl(view, url, false);
    }

    /**
     * Give the host application a chance to take over the control when a new url is about to be loaded in the current WebView.
     * This method is added in API level 24.
     *
     * @param view    The WebView that is initiating the callback.
     * @param request Object containing the details of the request.
     * @return return true means the host application handles the url, while return false means the current WebView handles the url.
     */
    @Override
    @TargetApi(Build.VERSION_CODES.N)
    @RequiresApi(Build.VERSION_CODES.N)
    public boolean shouldOverrideUrlLoading(final WebView view, final WebResourceRequest request) {
        final Uri requestUrl = request.getUrl();
        return handleUrl(view, requestUrl.toString(), request.isForMainFrame());
    }

    public void setRequestHeaders(final HashMap<String, String> requestHeaders) {
        mRequestHeaders = AuthAppLocalHeader.reusableHeaders(requestHeaders);
    }

    public void setRequestUrl(final String requestUrl) {
        mRequestUrl = requestUrl;
    }

    /**
     * Attaches or detaches the authorization Fragment's flight-enabled remediation handler.
     * Detaching an attached handler permanently closes remediation on this client.
     *
     * @param handler the request-owned handoff handler, or null to detach it.
     */
    public void setComplianceRemediationHandler(@Nullable final ComplianceRemediationHandler handler) {
        if (handler == null && mComplianceRemediationHandler != null) {
            mComplianceRemediationRequestClosed = true;
        }
        mComplianceRemediationHandler = handler;
    }

    /** Initializes the request's lazy attempt coordinator, shared with the optional handoff handler. */
    @MainThread
    @NonNull
    public ComplianceRemediationTelemetry initializeComplianceRemediationTelemetry() {
        if (mComplianceRemediationTelemetry == null) {
            mComplianceRemediationTelemetry = new ComplianceRemediationTelemetry(
                    getActivity(), mCorrelationId, mUtid);
        }
        return mComplianceRemediationTelemetry;
    }

    @VisibleForTesting
    public void setComplianceRemediationTelemetry(@NonNull final ComplianceRemediationTelemetry telemetry) {
        mComplianceRemediationTelemetry = telemetry;
    }

    /**
     * Revokes remediation ownership immediately, then finalizes and detaches it on main.
     * The closed observation is retained so late navigation cannot start another span.
     */
    @AnyThread
    @SuppressLint("WrongThread") // The main-looper check guards synchronous finalization.
    public void closeComplianceRemediation(@NonNull final String reason) {
        final String methodTag = TAG + ":closeComplianceRemediation";
        final ComplianceRemediationTelemetry telemetry = mComplianceRemediationTelemetry;
        final ComplianceRemediationHandler handler = mComplianceRemediationHandler;
        if (telemetry == null && handler == null) {
            return;
        }
        if (handler != null) {
            mComplianceRemediationRequestClosed = true;
        }
        if (telemetry != null) {
            telemetry.invalidate();
        }
        if (handler != null) {
            handler.invalidate(reason);
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            if (!new Handler(Looper.getMainLooper()).post(this::finishComplianceRemediation)) {
                Logger.error(methodTag, "Cannot dispatch compliance remediation cleanup to the main thread.", null);
            }
            return;
        }
        finishComplianceRemediation();
    }

    @MainThread
    private void finishComplianceRemediation() {
        final ComplianceRemediationTelemetry telemetry = mComplianceRemediationTelemetry;
        final ComplianceRemediationHandler handler = mComplianceRemediationHandler;
        if (handler != null) {
            handler.finishTelemetry();
            setComplianceRemediationHandler(null);
        }
        if (telemetry != null) {
            telemetry.finish();
        }
    }

    /**
     * Interpret and take action on a redirect url.
     * This function will return true in every case save 1.  That is, when the URL is none of:
     * <ul><li>A urn containing an authorization challenge (starts with "urn:http-auth:PKeyAuth")</li>
     * <li>A url that starts with the same prefix as the tenant's redirect url</li>
     * <li>An explicit request to open the browser (starts with "browser://")</li>
     * <li>A request to install the auth broker (starts with "msauth://")</li>
     * <li>A request from WebCP (starts with "companyportal://")</li>
     * <li>It is a request that has the intent of starting the broker and the url starts with "browser://"</li>
     * <li>It <strong>does not</strong> begin with "https://".</li></ul>
     *
     * @param view The WebView that is initiating the callback.
     * @param url  The string representation of the url.
     * @return false if we will not take action on the url.
     */
    private boolean handleUrl(final WebView view, final String url, final boolean isForMainFrame) {
        final String methodTag = TAG + ":handleUrl";
        final String formattedURL = url.toLowerCase(Locale.US);

        try {
            if (isPkeyAuthUrl(formattedURL)) {
                Logger.info(methodTag,"WebView detected request for pkeyauth challenge.");
                if (isPKeyAuthSubmitUrlOriginValidationEnabled()) {
                    handlePKeyAuthChallengeWithOriginValidation(view, url, isForMainFrame);
                } else {
                    // Master switch OFF: a true end-to-end no-op relative to pre-fix behavior. No span,
                    // no telemetry; the factory receives a null origin and skips origin validation.
                    dispatchPKeyAuthChallenge(view, url, null);
                }
            } else if (isPasskeyUrl(formattedURL)) {
                Logger.info(methodTag,"WebView detected request for passkey protocol.");
                final FidoChallenge challenge = FidoChallenge.createFromRedirectUri(url);
                if (CommonFlightsManager.INSTANCE.getFlightsProvider()
                        .isFlightEnabled(CommonFlight.ENABLE_PASSKEY_ENDPOINT_POLICY_OBSERVATION)) {
                    evaluatePasskeyEndpointPolicy(challenge);
                }
                final Activity currentActivity = getActivity();
                final Context oTelContext = currentActivity instanceof AuthorizationActivity ? ((AuthorizationActivity)currentActivity).getOtelContext() : null;
                // The legacyManager should only be getting added if the device is on Android 13 or lower and the library is MSAL/OneAuth with fragment or dialog mode.
                // The legacyManager logic should be removed once a larger majority of users are on Android 14+.
                final IFidoManager legacyManager =
                        currentActivity instanceof AuthorizationActivity
                                && ((AuthorizationActivity) currentActivity).getFragment() instanceof WebViewAuthorizationFragment
                                && CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_LEGACY_FIDO_SECURITY_KEY_LOGIC)
                                && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                                ? new LegacyFido2ApiManager(view.getContext(), (WebViewAuthorizationFragment)((AuthorizationActivity)currentActivity).getFragment())
                                : null;
                final IFidoManager fidoManager =
                        FidoManagerFactory.getFidoManager(currentActivity, legacyManager);
                final AuthFidoChallengeHandler challengeHandler = new AuthFidoChallengeHandler(
                        fidoManager,
                        view,
                        oTelContext,
                        ViewTreeLifecycleOwner.get(view),
                        getFlowCorrelationId());
                challengeHandler.processChallenge(challenge);
            } else if (CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_ATTACH_NEW_PRT_HEADER_WHEN_NONCE_EXPIRED)
                    && isNonceRedirect(formattedURL)
                    && isNonceRedirectSchemeAllowed(formattedURL)) {
                Logger.info(methodTag,"Navigation contains new nonce within the redirect uri.");
                processNonceAndReAttachHeaders(view, url);
            }
            // A switch_browser request arrives as {redirectUrl}/switch_browser?code=...&action_uri=...,
            // whose path no longer equals the registered redirect URI under strict matching. Detect it
            // here explicitly instead of nesting it behind isRedirectUrl; otherwise it would fall through
            // to isInstallRequestUrl/processInstallRequest and the switch_browser continuation code would
            // be delivered to the completion callback as if it were the final auth code.
            else if (mSwitchBrowserProtocolCoordinator.isSwitchBrowserRequest(formattedURL, mRedirectUrl)) {
                Logger.info(methodTag,"Request to switch browser.");
                processSwitchBrowserRequest(url);
            } else if (isRedirectUrl(formattedURL)) {
                Logger.info(methodTag,"Navigation starts with the redirect uri. It is a redirect request.");
                processRedirectUrl(view, url);
            } else if (isWebsiteRequestUrl(formattedURL)) {
                // Only eligible main-frame compliance links may interrupt authorization.
                final ComplianceRemediationHandler handler = mComplianceRemediationHandler;
                final boolean isComplianceLink = isForMainFrame && ComplianceRemediationUrl.isSupported(url);
                if (isComplianceLink && mComplianceRemediationRequestClosed) {
                    Logger.info(methodTag,
                            "Consuming compliance navigation for a closed authorization request.");
                    return true;
                }
                final boolean remediationEnabled = isComplianceLink && CommonFlightsManager.INSTANCE
                        .getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN);
                if (isComplianceLink) {
                    recordComplianceRemediationFlight(
                            remediationEnabled, "browser_compliance", remediationEnabled, null);
                }
                if (handler != null && remediationEnabled) {
                    if (!handler.tryLaunch()) {
                        // If the management app cannot be launched, use website handling only while this request still owns authorization.
                        handler.runWebsiteFallback(() -> processWebsiteRequest(view, url));
                    }
                    return true;
                }
                Logger.info(methodTag,"It is an external website request");
                // Preserve existing website handling when the remediation handoff does not apply.
                if (isComplianceLink) {
                    runLegacyComplianceNavigation(() -> processWebsiteRequest(view, url));
                } else {
                    processWebsiteRequest(view, url);
                }
            } else if (isInstallRequestUrl(formattedURL)) {
                if (isForMainFrame && ComplianceRemediationUrl.isComplianceRedirect(url)) {
                    if (mComplianceRemediationRequestClosed) {
                        Logger.info(methodTag,
                                "Consuming compliance navigation for a closed authorization request.");
                        return true;
                    }
                    final boolean masterEnabled = CommonFlightsManager.INSTANCE.getFlightsProvider()
                            .isFlightEnabled(CommonFlight.ENABLE_COMPLIANCE_REMEDIATION_RETURN);
                    final boolean msauthEnabled = CommonFlightsManager.INSTANCE.getFlightsProvider()
                            .isFlightEnabled(CommonFlight.ENABLE_MSAUTH_COMPLIANCE_REMEDIATION_RETURN);
                    final boolean remediationEnabled = masterEnabled && msauthEnabled;
                    recordComplianceRemediationFlight(
                            remediationEnabled, "msauth_compliance", masterEnabled, msauthEnabled);
                    if (mComplianceRemediationHandler != null && remediationEnabled) {
                        Logger.info(methodTag, "It is a compliance remediation redirect request.");
                        // Route msauth compliance links to remediation or their website, not app installation.
                        processComplianceRemediationRequest(view, url);
                        return true;
                    }
                    Logger.info(methodTag,"It is an install request");
                    runLegacyComplianceNavigation(() -> processInstallRequest(view, url));
                    return true;
                }
                Logger.info(methodTag,"It is an install request");
                processInstallRequest(view, url);
            } else if (isWebCpUrl(formattedURL)) {
                Logger.info(methodTag,"It is a request from WebCP");
                processWebCpRequest(view, url);
            } else if (isPlayStoreUrl(formattedURL)) {
                Logger.info(methodTag,"Request to open PlayStore.");
                return processPlayStoreURL(view, url);
            } else if(CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(ENABLE_PLAYSTORE_URL_LAUNCH) && isPlaystoreUrlToInstallBrokerApp(formattedURL)) {
                Logger.info(methodTag,"Request to open PlayStore for broker app install.");
                return processPlayStoreURLForBrokerApps(view, url);
            } else if (isAuthAppMFAUrl(formattedURL)) {
                Logger.info(methodTag,"Request to link account with Authenticator.");
                processAuthAppMFAUrl(url);
            } else if (isAuthenticatorActivationAppLink(formattedURL)) {
                Logger.info(methodTag,"Request to open Authenticator via activation app link.");
                processAuthenticatorActivationAppLink(view, url);
            } else if (isAmazonAppRedirect(formattedURL)) {
                Logger.info(methodTag, "It is an Amazon app request");
                processAmazonAppUri(url);
            } else if (CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(ENABLE_OPEN_ID_VC_REDIRECT) && isOpenIdVcUrl(formattedURL)) {
                Logger.info(methodTag, "It is an OpenID Verifiable Credentials request.");
                processOpenIdVcRequest(view, url);
            } else if (isInvalidRedirectUri(url)) {
                Logger.info(methodTag,"Check for Redirect Uri.");
                processInvalidRedirectUri(view, url);
            } else if (isBlankPageRequest(formattedURL)) {
                Logger.info(methodTag,"It is an blank page request");
            } else if (isIntentRequestToInstallBrokerApp(formattedURL)) {
                 Logger.info(methodTag, "It is an intent request");
                // Intent URI format is case sensitive, so we need to provide the original URI.
                processIntentToInstallBrokerApp(view, url);
            } else if (!isUriSSLProtected(formattedURL)) {
                Logger.info(methodTag,"Check for SSL protection");
                processSSLProtectionCheck(view, url);
            } else if (isBrokerExternalBrowserRedirect(url)) {
                Logger.info(methodTag, "Broker WebView received an external-browser redirect.");
                return processBrokerExternalBrowserRedirect(view, url);
            } else if (isHeaderForwardingRequiredUri(url)) {
                processHeaderForwardingRequiredUri(view, url);
            } else if (CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_ATTACH_PRT_HEADER_WHEN_CROSS_CLOUD) && isCrossCloudRedirect(url)) {
                Logger.info(methodTag,"Navigation contains cross cloud redirect.");
                processCrossCloudRedirect(view, url);
            } else if (mInWebCpFlow && isWebCpEnrollmentUrl(url)) {
                Logger.info(methodTag,"Navigation contains web cp enrollment url.");
                processWebCpEnrollmentUrl(view, url);
            } else if (mInWebCpFlow && isWebCpAuthorizeUrl(url)) {
                processWebCpAuthorize(view, url);
            }  else if (isDeviceCaRequest(url) && isHttpsScheme(url) && isWebCpInWebviewFeatureEnabled(url)) {
                // Special handling for device CA requests due to a corner case in eSTS for webapps/confidential clients.
                Logger.info(methodTag, "Navigation contains device CA request with https scheme.");
                processDeviceCaRequest(view, url);
            } else {
                Logger.info(methodTag,"This maybe a valid URI, but no special handling for this mentioned URI, hence deferring to WebView for loading.");
                processInvalidUrl(url);
                return false;
            }
        } catch (final ClientException exception) {
            Logger.error(methodTag,exception.getErrorCode(), null);
            Logger.errorPII(methodTag,exception.getMessage(), exception);
            returnError(exception.getErrorCode(), exception.getMessage());
            view.stopLoading();
        }
        return true;
    }


    /**
     * Evaluates the original authorization-request URL and challenge submit endpoint before
     * passkey provider selection, recording the policy results in a dedicated span.
     * The request-owned callback supplies the original URL independently of mutable navigation
     * state, including switch-browser continuations.
     * <p>
     * The caller gates this method on {@link CommonFlight#ENABLE_PASSKEY_ENDPOINT_POLICY_OBSERVATION}.
     * When {@link CommonFlight#ENFORCE_PASSKEY_ENDPOINT_POLICY} is disabled, policy mismatches are
     * observed without changing challenge processing. When enabled, mismatches throw before any
     * provider is selected or challenge response is sent. The span is always ended.
     *
     * @param challenge the parsed passkey challenge whose submit endpoint is evaluated
     * @throws ClientException if enforcement is enabled and either endpoint violates the policy
     */
    private void evaluatePasskeyEndpointPolicy(@NonNull final FidoChallenge challenge) throws ClientException {
        final boolean enforced = CommonFlightsManager.INSTANCE.getFlightsProvider()
                .isFlightEnabled(CommonFlight.ENFORCE_PASSKEY_ENDPOINT_POLICY);
        final Span span = createSpanWithAttributesFromParent(SpanName.ProcessPasskeyEndpointPolicy.name());
        try {
            PasskeyEndpointPolicy.DEFAULT.evaluateAndRecord(
                    getCompletionCallback().getOriginalAuthorizationRequestUrl(),
                    challenge, span, enforced);
            span.setStatus(StatusCode.OK);
        } catch (final ClientException exception) {
            span.recordException(exception);
            span.setStatus(StatusCode.ERROR);
            throw exception;
        } finally {
            span.end();
        }
    }

    /**
     * Returns the correlation id to run the passkey ceremony under.
     *
     * Prefers the id this flow was started with, captured when the fragment was created, because
     * DiagnosticContext is mutable thread local state that another flow on the UI thread can replace
     * and that fragment restoration can drop. A wrong or missing value here silently breaks the join
     * between our telemetry and the passkey provider's.
     *
     * @return the correlation id, or null when neither source has one.
     */
    @Nullable
    @VisibleForTesting
    String getFlowCorrelationId() {
        if (!StringUtil.isNullOrEmpty(mCorrelationId)) {
            return mCorrelationId;
        }
        return DiagnosticContext.INSTANCE.getRequestContext().get(DiagnosticContext.CORRELATION_ID);
    }

    private boolean isUriSSLProtected(@NonNull final String url) {
        return url.startsWith(AuthenticationConstants.Broker.REDIRECT_SSL_PREFIX);
    }

    @VisibleForTesting
    boolean isBrokerExternalBrowserRedirect(@NonNull final String url) {
        return CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(
                CommonFlight.ENABLE_BROKER_WEBVIEW_EXTERNAL_BROWSER_REDIRECT)
                && BrokerWebViewExternalBrowserRedirect.isMarked(url);
    }

    private boolean processBrokerExternalBrowserRedirect(
            @NonNull final WebView view,
            @NonNull final String url) {
        final Span span = createSpanWithAttributesFromParent(SpanName.ProcessWebsiteRequest.name());
        try (final Scope scope = SpanExtension.makeCurrentSpan(span)) {
            if (BrokerWebViewExternalBrowserRedirect.launch(getActivity(), url)) {
                view.stopLoading();
                span.setAttribute(AttributeName.is_redirect_url_opened_in_browser.name(), true);
                span.setAttribute(
                        AttributeName.operation_outcome.name(),
                        "broker_external_browser_launched");
                span.setStatus(StatusCode.OK);
                return true;
            } else {
                span.setAttribute(AttributeName.is_redirect_url_opened_in_browser.name(), false);
                span.setAttribute(
                        AttributeName.operation_outcome.name(),
                        "broker_external_browser_launch_failed");
                span.setStatus(StatusCode.ERROR);
                return false;
            }
        } finally {
            span.end();
        }
    }

    private boolean isBlankPageRequest(@NonNull final String url) {
        return "about:blank".equals(url);
    }

    private boolean isInvalidRedirectUri(@NonNull final String url) {
        return isBrokerRequest(getActivity().getIntent())
                && url.startsWith(AuthenticationConstants.Broker.REDIRECT_PREFIX);
    }

    private boolean isAuthAppMFAUrl(@NonNull final String url) {
        return url.startsWith(AuthenticationConstants.Broker.AUTHENTICATOR_MFA_LINKING_PREFIX);
    }

    /**
     * Checks if the URL is an Authenticator app activation Android App Link.
     * These are HTTPS URLs from trusted AAD hosts with the activation path,
     * e.g., https://login.microsoftonline.com/authenticatorApp/activateAccount?...
     *
     * Unlike Chrome, WebView does not resolve Android App Links automatically.
     * We must intercept them and dispatch via Intent.ACTION_VIEW.
     *
     * @param url The lowercased URL to check.
     * @return true if the URL is an Authenticator activation app link.
     */
    boolean isAuthenticatorActivationAppLink(@NonNull final String url) {
        if (!isUriSSLProtected(url)) {
            return false;
        }
        final Uri uri = Uri.parse(url);
        final String host = uri.getHost();
        final String path = uri.getPath();
        if (host == null || path == null) {
            return false;
        }
        final boolean isTrustedHost = host.equalsIgnoreCase(PUBLIC_CLOUD_HOST)
                || host.equalsIgnoreCase(US_GOV_CLOUD_HOST)
                || host.equalsIgnoreCase(CHINA_CLOUD_LEGACY_HOST);
        final boolean isActivationPath = path.equalsIgnoreCase(
                AuthenticationConstants.Broker.AUTHENTICATOR_APP_LINK_ACTIVATION_PATH);
        return isTrustedHost && isActivationPath;
    }

    private boolean isPlayStoreUrl(@NonNull final String url) {
        return url.startsWith(PLAY_STORE_INSTALL_PREFIX);
    }

    private boolean isPlaystoreUrlToInstallBrokerApp(@NonNull final String url) {
        if (url.startsWith(PLAY_STORE_INSTALL_APP_PREFIX)) {
            // Check if the url query parameter is for a broker app.
            for (final BrokerData brokerData : BrokerData.getAllBrokers()) {
                if (url.contains("id=" + brokerData.getPackageName())) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isPkeyAuthUrl(@NonNull final String url) {
        return url.startsWith(AuthenticationConstants.Broker.PKEYAUTH_REDIRECT.toLowerCase(Locale.ROOT));
    }

    /**
     * Handles a PKeyAuth WebView-redirect challenge on the origin-validation-on path: dispatches the
     * challenge inside a real recording span so its telemetry actually exports.
     *
     * <p>Both telemetry sites for this feature attach to {@link SpanExtension#current()} — the
     * navigation context recorded here ({@link #recordPKeyAuthChallengeContext}) and the
     * origin-validation verdict emitted deep in the common4j factory. {@link #handleUrl}'s two callers
     * (the {@code shouldOverrideUrlLoading} overloads) open no scope, so without this span those
     * attributes would land on the non-recording default span and never export. The factory call is
     * synchronous on this thread inside the scope, so its {@link SpanExtension#current()} resolves to
     * this same span (AB#3706623).
     *
     * <p>A validation failure surfaces as a {@link ClientException}: it is recorded on the span and
     * rethrown so {@link #handleUrl}'s outer {@code ClientException} catch runs {@code returnError(...)}
     * + {@code view.stopLoading()} exactly as before. It is never swallowed here.
     *
     * @param view           the WebView handling the challenge.
     * @param url            the raw (non-lowercased) challenge redirect URI.
     * @param isForMainFrame whether the challenge navigation targeted the main frame; recorded as
     *                       telemetry. {@code handleUrl} also runs for subframe navigations, so a
     *                       PKeyAuth challenge delivered in an iframe is validated against the
     *                       MAIN-FRAME origin. We deliberately do NOT relax validation for subframes —
     *                       a PASS is safe (the assertion can only go to the legitimate main-frame
     *                       origin) and a FAIL may be a false-reject of a legitimate cross-origin
     *                       iframe challenge, which is exactly what this flag measures before we decide
     *                       whether to special-case it.
     * @throws ClientException if the challenge is malformed or its {@code SubmitUrl} fails origin
     *                         validation.
     */
    private void handlePKeyAuthChallengeWithOriginValidation(@NonNull final WebView view,
                                                             @NonNull final String url,
                                                             final boolean isForMainFrame) throws ClientException {
        final Span span = createSpanWithAttributesFromParent(SpanName.ProcessPKeyAuthChallenge.name());
        try (final Scope scope = SpanExtension.makeCurrentSpan(span)) {
            // getChallengingOrigin() reads the recorded origin / view.getUrl().
            final String challengingOrigin = getChallengingOrigin(view);
            recordPKeyAuthChallengeContext(isForMainFrame, challengingOrigin);
            dispatchPKeyAuthChallenge(view, url, challengingOrigin);
            span.setStatus(StatusCode.OK);
        } catch (final ClientException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            throw e;
        } finally {
            span.end();
        }
    }

    /**
     * Builds the PKeyAuth challenge from a WebView-redirect {@code urn:http-auth:PKeyAuth} URI and
     * hands it to {@link PKeyAuthChallengeHandler}. Shared by both the origin-validation-on and -off
     * branches of {@link #handleUrl} so the two paths cannot drift.
     *
     * @param view              the WebView handling the challenge.
     * @param url               the raw (non-lowercased) challenge redirect URI.
     * @param challengingOrigin the trusted origin to validate {@code SubmitUrl} against, or
     *                          {@code null} on the flight-off path (the factory then skips origin
     *                          validation entirely, preserving pre-fix behavior).
     * @throws ClientException if the challenge is malformed or (when enforcement is on) its
     *                         {@code SubmitUrl} fails origin validation.
     */
    private void dispatchPKeyAuthChallenge(@NonNull final WebView view,
                                           @NonNull final String url,
                                           @Nullable final String challengingOrigin) throws ClientException {
        final PKeyAuthChallengeFactory factory = new PKeyAuthChallengeFactory();
        final PKeyAuthChallenge pKeyAuthChallenge = factory.getPKeyAuthChallengeFromWebViewRedirect(url, challengingOrigin);
        final PKeyAuthChallengeHandler pKeyAuthChallengeHandler = new PKeyAuthChallengeHandler(view, getCompletionCallback());
        pKeyAuthChallengeHandler.processChallenge(pKeyAuthChallenge);
    }

    /**
     * Records {@code url} as the most recent {@code https} main-frame URL when it uses the
     * {@code https} scheme. Non-https navigations (cleartext {@code http}, the {@code urn:http-auth:}
     * PKeyAuth challenge itself, {@code msauth://}, {@code browser://}) are ignored so
     * {@link #mLastCommittedRequestUrl} keeps pointing at the {@code https} origin that issued such a
     * challenge. Recording https only means a cleartext page can never become the trusted origin used
     * to authorize a PKeyAuth {@code SubmitUrl}.
     *
     * <p>The whole recording path is gated on the
     * {@link CommonFlight#ENABLE_PKEYAUTH_SUBMIT_URL_ORIGIN_VALIDATION} kill-switch so that, with the
     * flight off, this is a complete no-op and the client behaves exactly as it did before
     * AB#3706623. The sole caller is {@link #onPageStarted}, which the Android framework invokes only
     * for main-frame page loads, so the main-frame constraint holds by contract without an explicit
     * check here; this method only enforces the https-scheme and flight gates.
     *
     * @param url the URL from a navigation callback; may be {@code null}.
     */
    private void recordLastCommittedHttpsRequestUrl(@Nullable final String url) {
        if (!isPKeyAuthSubmitUrlOriginValidationEnabled()) {
            return;
        }
        if (url == null) {
            return;
        }
        if (url.toLowerCase(Locale.US).startsWith(AuthenticationConstants.Broker.HTTPS_SCHEME + "://")) {
            mLastCommittedRequestUrl = url;
        }
    }

    /**
     * @return {@code true} when the PKeyAuth SubmitUrl origin-validation kill-switch
     * ({@link CommonFlight#ENABLE_PKEYAUTH_SUBMIT_URL_ORIGIN_VALIDATION}) is enabled. All new
     * origin-tracking code added for AB#3706623 — recording the challenging origin and deriving it at
     * challenge dispatch — is gated on this so that, with the flight off, the WebView client is a
     * true end-to-end no-op relative to its pre-fix behavior.
     */
    private boolean isPKeyAuthSubmitUrlOriginValidationEnabled() {
        return CommonFlightsManager.INSTANCE.getFlightsProvider()
                .isFlightEnabled(CommonFlight.ENABLE_PKEYAUTH_SUBMIT_URL_ORIGIN_VALIDATION);
    }

    /**
     * Returns the trusted origin to validate a PKeyAuth challenge's {@code SubmitUrl} against.
     * Prefers {@link #mLastCommittedRequestUrl} (the last https main-frame URL, which tracks
     * redirect-delivered challenges correctly) and falls back to {@link WebView#getUrl()}.
     *
     * @param view the WebView handling the challenge.
     * @return the challenging origin URL, or {@code null} if none could be determined (the factory
     *         then rejects the challenge, failing closed).
     */
    @Nullable
    private String getChallengingOrigin(@NonNull final WebView view) {
        if (!StringUtil.isNullOrEmpty(mLastCommittedRequestUrl)) {
            return mLastCommittedRequestUrl;
        }
        return view.getUrl();
    }

    /**
     * Emits navigation-context telemetry for a PKeyAuth challenge onto the current span: whether the
     * challenge arrived on the main frame, and where its challenging origin was derived from
     * ({@code recorded} last-committed https URL, a {@code webview_url} fallback to
     * {@link WebView#getUrl()}, or {@code none}). These are the facts only the WebView client knows;
     * the common4j factory emits the validation verdict itself. Writes to
     * {@link SpanExtension#current()}; {@link #handleUrl} establishes a recording
     * {@link SpanName#ProcessPKeyAuthChallenge} span as current before calling this, so the
     * attributes land on an exported span. All attributes are
     * non-PII (a boolean and a small enum-like source label); no hostname or URL is emitted. Callers
     * must gate this on {@link #isPKeyAuthSubmitUrlOriginValidationEnabled()} so it is a no-op when
     * the feature flight is off.
     *
     * @param isForMainFrame  whether the challenge navigation targeted the main frame. On the
     *                        pre-API-24 {@code shouldOverrideUrlLoading(WebView, String)} overload
     *                        this frame information is unavailable and is passed as {@code false}.
     * @param challengingOrigin the origin resolved by {@link #getChallengingOrigin(WebView)}.
     */
    private void recordPKeyAuthChallengeContext(final boolean isForMainFrame,
                                                @Nullable final String challengingOrigin) {
        final String source;
        if (!StringUtil.isNullOrEmpty(mLastCommittedRequestUrl)) {
            source = "recorded";
        } else if (!StringUtil.isNullOrEmpty(challengingOrigin)) {
            source = "webview_url";
        } else {
            source = "none";
        }
        final Span span = SpanExtension.current();
        span.setAttribute(AttributeName.pkeyauth_challenge_is_main_frame.name(), isForMainFrame);
        span.setAttribute(AttributeName.pkeyauth_challenging_origin_source.name(), source);
    }

    private boolean isPasskeyUrl(@NonNull final String url) {
        return url.startsWith(FidoConstants.PASSKEY_PROTOCOL_REDIRECT.toLowerCase(Locale.ROOT));
    }

    /**
     * Returns true if {@code url} is the OAuth2 redirect carrying the auth code
     * back to the configured redirect URI.
     * <p>
     * Matches scheme + authority + path exactly (query/fragment ignored — they
     * carry the code/state). Replaces a prior {@code String#startsWith} prefix
     * match that let attacker-controlled path suffixes through
     * (FireWatch c1bf88bd / IcM 31000000624712); defense-in-depth, since eSTS
     * already validates the redirect URI exactly server-side.
     *
     * @param url lowercased URL from {@link #handleUrl}; comparison is
     *            case-insensitive so mixed-case registered URIs still match.
     */
    private boolean isRedirectUrl(@NonNull final String url) {
        // mRedirectUrl is @NonNull (set from a @NonNull constructor arg), so only the empty
        // case needs guarding here.
        if (mRedirectUrl.isEmpty()) {
            return false;
        }

        // Kill switch: revert to the prior prefix match if disabled via ECS.
        final boolean strictMatchingEnabled = CommonFlightsManager.INSTANCE
                .getFlightsProvider()
                .isFlightEnabled(CommonFlight.ENABLE_STRICT_REDIRECT_URI_MATCHING);
        if (!strictMatchingEnabled) {
            return url.startsWith(mRedirectUrl.toLowerCase(Locale.US));
        }

        // Compare scheme + authority + path explicitly rather than
        // Uri#buildUpon().clearQuery().fragment(null) + Uri#equals(). Uri#equals is exact and
        // case-sensitive, so it would reject a legitimate single trailing-slash difference and a
        // mixed-case registered URI; and for opaque urn: redirects clearQuery() does not strip the
        // auth code (it lives in the scheme-specific part, not the query), which would collapse the
        // check to a scheme-only match and reopen the prefix-confusion hole for urn: redirects.
        try {
            final Uri actual = Uri.parse(url);
            final Uri expected = Uri.parse(mRedirectUrl);
            final String expectedScheme = expected.getScheme();

            // Scheme-less configured URI: fall back to strict equality after stripping any
            // query/fragment from the incoming URL (it still carries ?code=...). Mirrors the
            // scheme-less branch of the Kotlin isSwitchBrowserRedirectUrl so both matchers agree.
            if (expectedScheme == null || expectedScheme.isEmpty()) {
                return stripQueryAndFragment(url).equalsIgnoreCase(mRedirectUrl);
            }
            if (!expectedScheme.equalsIgnoreCase(actual.getScheme())) {
                return false;
            }

            // Opaque URIs (e.g. the broker OOB redirect urn:ietf:wg:oauth:2.0:oob)
            // have null authority/path, so the hierarchical comparison below would
            // degenerate to scheme-only and accept any same-scheme URI. Compare the
            // scheme-specific part instead, minus any appended query/fragment.
            if (expected.isOpaque() || actual.isOpaque()) {
                if (expected.isOpaque() != actual.isOpaque()) {
                    return false;
                }
                return stripQueryAndFragment(actual.getSchemeSpecificPart())
                        .equalsIgnoreCase(stripQueryAndFragment(expected.getSchemeSpecificPart()));
            }

            if (!equalsIgnoreCaseNullSafe(actual.getAuthority(), expected.getAuthority())) {
                return false;
            }
            // Single trailing slash is normalized so "/auth" matches "/auth/".
            return normalizePath(actual.getPath())
                    .equalsIgnoreCase(normalizePath(expected.getPath()));
        } catch (final Throwable t) {
            // Fail closed on unparseable URLs. Log only the exception type — its
            // message could embed the URL (and thus the auth code).
            Logger.warn(TAG, "Failed to parse URL for redirect URI comparison: "
                    + t.getClass().getSimpleName());
            return false;
        }
    }

    private static boolean equalsIgnoreCaseNullSafe(@Nullable final String a,
                                                    @Nullable final String b) {
        if (a == null) {
            return b == null;
        }
        return a.equalsIgnoreCase(b);
    }

    private static String nullToEmpty(@Nullable final String s) {
        return s == null ? "" : s;
    }

    /** Strips a trailing {@code ?query} and/or {@code #fragment} from {@code s}. */
    private static String stripQueryAndFragment(@Nullable final String s) {
        String r = nullToEmpty(s);
        final int q = r.indexOf('?');
        if (q >= 0) {
            r = r.substring(0, q);
        }
        final int h = r.indexOf('#');
        if (h >= 0) {
            r = r.substring(0, h);
        }
        return r;
    }

    /**
     * Removes a single trailing slash so "/auth" and "/auth/" compare equal. The empty
     * path (path-less redirect URI) and root "/" also normalize to the same value, so a
     * path-less registered URI still matches an incoming redirect with a trailing slash.
     */
    private static String normalizePath(@Nullable final String path) {
        final String p = nullToEmpty(path);
        if (p.endsWith("/")) {
            return p.substring(0, p.length() - 1);
        }
        return p;
    }

    private boolean isNonceRedirect(@NonNull final String url) {
        return url.contains(AuthenticationConstants.Broker.SSO_NONCE_PARAMETER);
    }

    /**
     * SECURITY (CWE-918): decides whether the {@code sso_nonce} redirect branch in
     * {@link #handleUrl(WebView, String)} may be taken for the given, already-lowercased URL.
     * <p>
     * The nonce branch is evaluated before the {@link #isUriSSLProtected(String)} hard block, and
     * {@link #isNonceRedirect(String)} is a bare substring match, so without this gate a cleartext
     * URL merely containing {@code sso_nonce} would take the nonce branch and never reach the SSL
     * block. When enforcement is on we therefore require the target to be HTTPS; a non-HTTPS nonce
     * URL falls through to {@link #processSSLProtectionCheck(WebView, String)} and is rejected.
     * <p>
     * Gated behind the same kill-switch as the credential-header validation
     * ({@link CommonFlight#ENABLE_NONCE_REDIRECT_CREDENTIAL_HEADER_VALIDATION}, default on). The
     * flight read is the left operand of the {@code ||} and Java short-circuits, so when the
     * kill-switch is off {@link #isUriSSLProtected(String)} is never evaluated and this returns
     * {@code true}, reducing the branch condition to exactly the pre-fix
     * {@code ENABLE_ATTACH_NEW_PRT_HEADER_WHEN_NONCE_EXPIRED && isNonceRedirect(formattedURL)}. Do
     * not reorder these operands.
     *
     * @param formattedUrl the lowercased navigation URL.
     * @return {@code true} if the nonce branch may be taken; {@code false} to fall through to the
     * SSL protection check.
     */
    private boolean isNonceRedirectSchemeAllowed(@NonNull final String formattedUrl) {
        return !CommonFlightsManager.INSTANCE.getFlightsProvider()
                .isFlightEnabled(CommonFlight.ENABLE_NONCE_REDIRECT_CREDENTIAL_HEADER_VALIDATION)
                || isUriSSLProtected(formattedUrl);
    }

    /**
     * Determines if the provided URL is a valid request to install a broker app.
     * <p>
     * This method checks if the URL starts with the intent prefix, is targeting the Google Play Store app,
     * and is associated with a broker app. It ensures that only valid intent requests are processed.
     * <p>
     * This is a routing check only; what actually gets launched is decided by
     * {@link #buildBrokerInstallIntent(Intent)} against the parsed intent.
     *
     * @param url The URL to evaluate.
     * @return {@code true} if the URL is a permitted intent request, {@code false} otherwise.
     */
    private boolean isIntentRequestToInstallBrokerApp(@NonNull final String url) {
        // Check if the URL is an intent request
        if (!url.startsWith(AuthenticationConstants.Broker.INTENT_PREFIX)) {
            return false;
        }
        // Check if the intent request is for the google play store app. Build the match off the
        // shared package constant so this gate and the allow-list check cannot drift apart.
        if (!url.contains(";package=" + GOOGLE_PLAY_STORE_PACKAGE_NAME + ";")) {
            return false;
        }
        // Check if the url query parameter is for a broker app.
        for (final BrokerData brokerData : BrokerData.getAllBrokers()) {
            if (url.contains("id=" + brokerData.getPackageName())) {
                return true;
            }
        }
        return false;
    }

    private boolean isCrossCloudRedirect(@NonNull final String destination) {
        try {
            final boolean validate = CommonFlightsManager.INSTANCE.getFlightsProvider()
                    .isFlightEnabled(CommonFlight.VALIDATE_CROSS_CLOUD_REDIRECT);
            final String url = validate ? destination : destination.toLowerCase(Locale.US);
            // Detection is by cloud host only. ReAttachPrtHeaderHandler.forCrossCloud applies the
            // stricter destination policy, so a rejected destination loads without credential headers
            // instead of falling through to a later branch that attaches them.
            final URL currentUrl = new URL(url);
            final URL startUrl = new URL(mRequestUrl);
            if (AzureActiveDirectory.isValidCloudHost(currentUrl)
                    && AzureActiveDirectory.isValidCloudHost(startUrl)) {
                if (validate) {
                    // Compare hosts directly: authority parsing rejects destinations without a path.
                    final boolean crossCloud = !getCanonicalCloudHost(startUrl)
                            .equalsIgnoreCase(getCanonicalCloudHost(currentUrl));
                    if (crossCloud) {
                        Logger.info(TAG, "Detected a cross cloud redirect.");
                    }
                    return crossCloud;
                }
                final Authority startUrlAuthority = Authority.getAuthorityFromAuthorityUrl(mRequestUrl);
                final Authority currentLoadedUrlAuthority = Authority.getAuthorityFromAuthorityUrl(url);
                if (!startUrlAuthority.getAuthorityURL().getHost().equalsIgnoreCase(currentLoadedUrlAuthority.getAuthorityURL().getHost())) {
                    Logger.info(TAG, "Detected a cross cloud redirect.");
                    return true;
                }
            }
        } catch (final Throwable throwable) {
            // No op. If it fails, let it fail silently because this is not blocking the user.
            Logger.warn(TAG, "Failure in detecting if it is a cross cloud redirect url." + throwable);
        }
        return false;
    }

    /**
     * Returns the preferred network host of the cloud that owns the URL's host, so that aliases of the
     * same cloud compare as equal. Falls back to the URL's own host when no preferred host is known.
     */
    @NonNull
    private static String getCanonicalCloudHost(@NonNull final URL url) {
        final AzureActiveDirectoryCloud cloud = AzureActiveDirectory.getAzureActiveDirectoryCloud(url);
        final String preferredHost = cloud == null ? null : cloud.getPreferredNetworkHostName();
        return preferredHost == null ? url.getHost() : preferredHost;
    }

    private boolean isWebsiteRequestUrl(@NonNull final String url) {
        return url.startsWith(AuthenticationConstants.Broker.BROWSER_EXT_PREFIX);
    }

    private boolean isInstallRequestUrl(@NonNull final String url) {
        return url.startsWith(AuthenticationConstants.Broker.BROWSER_EXT_INSTALL_PREFIX);
    }

    private boolean isBrokerRequest(final Intent callingIntent) {
        // Intent should have a flag and activity is hosted inside broker
        return callingIntent != null
                && !StringExtensions.isNullOrBlank(callingIntent
                .getStringExtra(AuthenticationConstants.Broker.BROKER_REQUEST));
    }

    private boolean isWebCpUrl(@NonNull final String url) {
        return url.startsWith(AuthenticationConstants.Broker.BROWSER_EXT_WEB_CP);
    }

    private boolean isAmazonAppRedirect(@NonNull final String url) {
        return url.startsWith(AMAZON_APP_REDIRECT_PREFIX);
    }

    /**
     * Checks if the URL uses the openid-vc:// custom scheme.
     * This scheme is used by OpenID Verifiable Credentials flows and must be
     * intercepted so a registered wallet app can handle it.
     *
     * @param url The URL to check.
     * @return true if the parsed scheme is openid-vc, ignoring case.
     */
    private boolean isOpenIdVcUrl(@NonNull final String url) {
        return AuthenticationConstants.Broker.OPENID_VC_SCHEME.equalsIgnoreCase(Uri.parse(url).getScheme());
    }

    private boolean isWebCpEnrollmentUrl(@NonNull final String url) {
        return url.startsWith(AuthenticationConstants.Broker.WEBCP_ENROLLMENT_URL);
    }

    private boolean isWebCpAuthorizeUrl(@NonNull final String url) {
        // URL should be for authorize request for webcp.
        final String methodTag = TAG + ":isWebCpAuthorizeUrl";
        try {
            final URI uri = new URI(url);
            final String host = uri.getHost();
            final String path = uri.getPath();

            if (host == null || path == null) {
                Logger.verbose(methodTag, "URL missing host or path");
                return false;
            }

            if (!AzureActiveDirectory.isValidCloudHost(new URL(url))) {
                Logger.info(methodTag, "URL host is not a valid Azure cloud host");
                return false;
            }

            if (!path.contains("/authorize")) {
                Logger.info(methodTag, "URL path does not contain /authorize");
                return false;
            }

            final Map<String, String> queryParams = StringExtensions.getUrlParameters(url);
            final String clientId = queryParams.get(AuthenticationConstants.OAuth2.CLIENT_ID);

            if (StringUtil.isNullOrEmpty(clientId)) {
                Logger.info(methodTag, "Authorize URL does not contain client_id");
                return false;
            }

            final boolean isWebCpClient = AuthenticationConstants.Broker.WEBCP_CLIENT_ID.equalsIgnoreCase(clientId);
            Logger.info(methodTag, isWebCpClient
                    ? "WebCP authorize URL contains valid WebCP client_id."
                    : "Not running WebCP flow as client_id in authorize is not webcp client_id");
            return isWebCpClient;
        } catch (final URISyntaxException | MalformedURLException e) {
            Logger.info(methodTag, "Invalid URL: " + e.getMessage());
            return false;
        }
    }

    private boolean isHeaderForwardingRequiredUri(@NonNull final String url) {
        // MSAL makes MSA requests first to login.microsoftonline.com, and then gets redirected to login.live.com.
        // This drops all the headers, which can have credentials useful for SSO and correlationIds useful for
        // investigations.
        // Old Chromium versions <88 did this behavior by default, but it was removed in more recent versions.
        // For now, reproduce this only for MSA, and consider adding more trusted ESTS endpoints in the future.
        final boolean urlIsTrustedToReceiveHeaders =  url.startsWith("https://login.live.com/");
        final boolean originalRequestHasHeaders = mRequestHeaders != null && !mRequestHeaders.isEmpty();
        return urlIsTrustedToReceiveHeaders && originalRequestHasHeaders;
    }

    // This function is only called when the client received a redirect that starts with the apps
    // redirect uri.
    private void processRedirectUrl(@NonNull final WebView view, @NonNull final String url) {
        final String methodTag = TAG + ":processRedirectUrl";

        Logger.info(methodTag, "It is pointing to redirect. Final url can be processed to get the code or error.");
        final RawAuthorizationResult data = RawAuthorizationResult.fromRedirectUri(url);
        getCompletionCallback().onChallengeResponseReceived(data);
        view.stopLoading();
        //the TokenTask should be processed at after the authorization process in the upper calling layer.
    }

    /**
     * Launch the browser with the given action URI and code. Disables the WebView until the
     * async handler resolves so the user cannot interact with a page that is about to be
     * replaced by SwitchBrowserActivity.
     *
     * @param view The WebView delivering the switch_browser redirect.
     * @param url  The URL to be opened in the browser.
     */
    private void processSwitchBrowserRequest(@NonNull final String url) {
        // The coordinator reports UI status + the terminal result to the fragment's listener.
        mSwitchBrowserProtocolCoordinator.processSwitchBrowserRedirectAsync(url, mRequestUrl, mRedirectUrl);
    }

    /** Completes only the attempt when legacy compliance routing returns. */
    private void runLegacyComplianceNavigation(@NonNull final Runnable action) {
        if (mComplianceRemediationTelemetry == null) {
            action.run();
        } else {
            final ComplianceRemediationHandler handler = mComplianceRemediationHandler;
            mComplianceRemediationTelemetry.runLegacyNavigation(
                    handler == null || !handler.isAwaitingRemediationResult(), action);
        }
    }

    /** Observes admitted navigation without changing routing. */
    private void recordComplianceRemediationFlight(
            final boolean enabled,
            @NonNull final String redirectType,
            final boolean masterEnabled,
            @Nullable final Boolean msauthEnabled) {
        final String methodTag = TAG + ":recordComplianceRemediationFlight";
        try {
            if (mComplianceRemediationTelemetry == null
                    || !ProcessUtil.isRunningOnAuthService(getActivity())) {
                return;
            }
            mComplianceRemediationTelemetry.recordNavigation(
                    enabled, mComplianceRemediationHandler != null, redirectType,
                    masterEnabled, msauthEnabled);
        } catch (final RuntimeException exception) {
            Logger.warn(methodTag,
                    "Cannot record compliance remediation flight status: " + exception.getClass().getSimpleName());
        }
    }

    /**
     * Owns an enabled msauth compliance redirect, including website continuation and invalid input.
     * Validates the website destination only when the management-app handoff is unavailable.
     * Never lets a declined handoff fall through to generic broker-install handling.
     */
    private void processComplianceRemediationRequest(@NonNull final WebView view, @NonNull final String url) {
        final String methodTag = TAG + ":processComplianceRemediationRequest";
        final ComplianceRemediationHandler handler = mComplianceRemediationHandler;
        if (handler != null && handler.tryLaunch()) {
            return;
        }

        final Runnable websiteFallback = () -> {
            final String websiteUrl = ComplianceRemediationUrl.getWebsiteUrl(url);
            if (websiteUrl == null) {
                Logger.warn(methodTag, "Compliance redirect has no valid website destination.");
                if (handler != null) {
                    handler.recordInvalidWebsiteDestination();
                }
                view.stopLoading();
                returnError(ErrorStrings.WEBCP_URI_INVALID, "Compliance redirect has no valid website destination.");
                return;
            }
            processWebsiteRequest(view, websiteUrl);
        };

        if (handler == null) {
            websiteFallback.run();
        } else {
            handler.runWebsiteFallback(websiteFallback);
        }
    }

    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    protected void processWebsiteRequest(@NonNull final WebView view, @NonNull final String url) {
        final String methodTag = TAG + ":processWebsiteRequest";
        view.stopLoading();
        final Span span = createSpanWithAttributesFromParent(SpanName.ProcessWebsiteRequest.name());
        span.setAttribute(AttributeName.is_in_web_cp_flow.name(), mInWebCpFlow);
        try (final Scope scope = SpanExtension.makeCurrentSpan(span)) {
            if (isDeviceCaRequest(url)) {
                Logger.info(methodTag, "Website request is device CA; entering processDeviceCaRequest.");
                span.setStatus(processDeviceCaRequest(view, url)
                        ? StatusCode.OK
                        : StatusCode.ERROR);
                return;
            }

            if (isRedirectToPlaystoreToInstallCp(url) && mInWebCpFlow) {
                Logger.info(methodTag, "Website request is a WebCP Play Store redirect.");
                handlePlaystoreLaunchUrlFromWebCp(url);
                span.setStatus(StatusCode.OK);
                return;
            }

            // Default case: redirect to browser
            Logger.info(methodTag, "Website request is neither device CA nor a WebCP Play Store redirect; using browser redirect.");
            handleBrowserRedirect(methodTag, url);
            span.setStatus(StatusCode.OK);
        } catch (final Throwable throwable) {
            Logger.error(methodTag, "Failed to open link in browser.", throwable);
            span.recordException(throwable);
            span.setStatus(StatusCode.ERROR);
            returnError(ErrorStrings.UNEXPECTED_ERROR, "No browser found to open the link.");
        } finally {
            span.end();
        }
    }

    /**
     * Handles the default browser redirect case for website requests.
     * @param methodTag The method tag for logging
     * @param url The URL to open in browser
     */
    private void handleBrowserRedirect(@NonNull final String methodTag, @NonNull final String url) {
        Logger.info(methodTag, "Not a device CA request. Redirecting to browser.");
        SpanExtension.current().setAttribute(AttributeName.is_redirect_url_opened_in_browser.name(), true);
        openLinkInBrowser(url);
        final RawAuthorizationResult.ResultCode resultCode = mInWebCpFlow
                ? RawAuthorizationResult.ResultCode.MDM_FLOW
                : RawAuthorizationResult.ResultCode.CANCELLED;

        Logger.info(methodTag, "Returning result code: " + resultCode);
        returnResult(resultCode);
    }

    // Handles Playstore launch URLs originating from WebCP, specifically for installing the Company Portal app.
    private void handlePlaystoreLaunchUrlFromWebCp(@NonNull final String url) {
        final String methodTag = TAG + ":handlePlaystoreLaunchUrlFromWebCp";
        Logger.info(methodTag, "Handling playstore launch URL from WebCP.");
        SpanExtension.current().setAttribute(AttributeName.is_redirect_to_playstore_launch_from_webcp.name(), true);
        openLinkInBrowser(url);
        returnResult(RawAuthorizationResult.ResultCode.MDM_FLOW);
    }

    /**
     * Checks if it is a redirect to Playstore to install Company Portal app.
     * @param url The URL to check.
     * @return true if it is a redirect to Playstore to install Company Portal app.
     */
    private boolean isRedirectToPlaystoreToInstallCp(@NonNull final String url) {
       if (url.contains(PLAY_STORE_INSTALL_APP_PREFIX + COMPANY_PORTAL_APP_PACKAGE_NAME)) {
           Logger.info(TAG, "Redirect to Playstore to install Company Portal app.");
           return true;
       }
       return false;
    }

    /**
     * Processed device CA requests detected in the web flow.
     * @param view The {@link WebView} instance in which the request originated.
     * @param url  The URL representing the device CA request.
     */
    private boolean processDeviceCaRequest(@NonNull final WebView view, @NonNull final String url) {
        final Span span = createSpanWithAttributesFromParent(SpanName.ProcessDeviceCaRequest.name());
        try (final Scope scope = SpanExtension.makeCurrentSpan(span)) {
            final DeviceCaRequestRouter.RoutingResult routingResult =
                    createDeviceCaRequestRouter().route(view, url);
            final boolean succeeded = routingResult instanceof
                    DeviceCaRequestRouter.RoutingResult.Completed;
            span.setStatus(succeeded ? StatusCode.OK : StatusCode.ERROR);
            if (routingResult instanceof DeviceCaRequestRouter.RoutingResult.Failed) {
                final Throwable throwable =
                        ((DeviceCaRequestRouter.RoutingResult.Failed) routingResult).getThrowable();
                completeDeviceCaRequestWithError(view, throwable.getMessage());
            }
            return succeeded;
        } catch (final Throwable throwable) {
            Logger.error(TAG + ":processDeviceCaRequest",
                    "Unexpected failure while routing device CA request.", throwable);
            span.recordException(throwable);
            span.setAttribute(AttributeName.device_ca_routing_outcome.name(),
                    DeviceCaUrlRoutingOutcome.UNEXPECTED_ROUTING_FAILURE.getTelemetryValue());
            span.setStatus(StatusCode.ERROR);
            final String errorMessage = throwable.getMessage();
            completeDeviceCaRequestWithError(view,
                    errorMessage != null ? errorMessage : throwable.toString());
            return false;
        } finally {
            span.end();
        }
    }

    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    protected boolean isDeviceCaRequest(@NonNull final String url) {
        final String methodTag = TAG + ":isDeviceCaRequest";
        try {
            final boolean isDeviceCaRequest = DEVICE_CA_QUERY_PARAMETER_VALUE.equals(
                Uri.parse(toHttpsUrl(url)).getQueryParameter(DEVICE_CA_QUERY_PARAMETER));
            Logger.info(methodTag, "Parsed device CA marker check result: " + isDeviceCaRequest);
            return isDeviceCaRequest;
        } catch (final RuntimeException exception) {
            Logger.warn(methodTag,
                "Device CA marker query parsing failed; using the legacy substring parser."
                    + " Exception: " + exception.getClass().getSimpleName());
            SpanExtension.current().setAttribute(
                AttributeName.device_ca_legacy_marker_parser_fallback_used.name(), true);
            return url.contains(
                AuthenticationConstants.Broker.BROWSER_DEVICE_CA_URL_QUERY_STRING_PARAMETER);
        }
    }

    @NonNull
    private String toHttpsUrl(@NonNull final String url) {
        return url.replace(AuthenticationConstants.Broker.BROWSER_EXT_PREFIX, HTTPS_URL_PREFIX);
    }

    private boolean isHttpsScheme(@NonNull final String url) {
        return url.startsWith(AuthenticationConstants.Broker.HTTPS_SCHEME);
    }

    private void completeDeviceCaRequestWithError(@NonNull final WebView view,
                                                  @Nullable final String message) {
        view.stopLoading();
        returnError(UNKNOWN_ERROR, message);
    }

    // Method to decide if the WebView should load the WebCP URL based on the flights.
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    protected boolean isWebCpInWebviewFeatureEnabled(@NonNull final String originalUrl) {
        final String methodTag = TAG + ":isWebCpInWebviewFeatureEnabled";
        try {
            if (!ProcessUtil.isRunningOnAuthService(getActivity().getApplicationContext())) {
                mInWebCpFlow = mIsWebViewWebCpEnabledInBrokerlessCase;
                Logger.info(methodTag, "Not running on AuthService, WebCP in WebView feature enabled? "+ mIsWebViewWebCpEnabledInBrokerlessCase);
                return mInWebCpFlow;
            }

            final String homeTenantId = !StringUtil.isNullOrEmpty(mUtid)? mUtid : getHomeTenantIdFromUrl(originalUrl);
            if (StringUtil.isNullOrEmpty(homeTenantId)) {
                Logger.info(methodTag, "Home tenantId is empty");
                return false;
            }

            final long webCpGetFlightStartTime = System.currentTimeMillis();
            final int waitForFlightsTimeOut = CommonFlightsManager.INSTANCE.getFlightsProvider().getIntValue(CommonFlight.WEB_CP_WAIT_TIMEOUT_FOR_FLIGHTS);
            final boolean isWebCpFlightEnabled = CommonFlightsManager.INSTANCE.getFlightsProviderForTenant(homeTenantId, waitForFlightsTimeOut).isFlightEnabled(CommonFlight.ENABLE_WEB_CP_IN_WEBVIEW);
            SpanExtension.current().setAttribute(AttributeName.web_cp_flight_get_time.name(), (System.currentTimeMillis() - webCpGetFlightStartTime));
            SpanExtension.current().setAttribute(AttributeName.tenant_id.name(), homeTenantId);
            if (isWebCpFlightEnabled) {
                // Directly enabled via flight rollout.
                Logger.info(methodTag, "WebCP in WebView feature is enabled.");
                mInWebCpFlow = true;
                return true;
            }

            return false;
        } catch (final Throwable throwable) {
            // Catching any unexpected exceptions to avoid breaking the flow. We will anyway remove this block once the feature is fully rolled out.
            Logger.error(methodTag, "Failed to check if WebCP in WebView feature is enabled.", throwable);
            return false;
        }
    }

    private String getHomeTenantIdFromUrl(@NonNull final String url) {
        final String username = StringExtensions.getUrlParameters(url).get(AuthenticationConstants.AAD.LOGIN_HINT);
        if (StringUtil.isNullOrEmpty(username)) {
            return null;
        }
        return CommonTenantInfoProvider.INSTANCE.getHomeTenantId(username);
    }

    // WebCP enrollment URL is a guided enrollment page showing instructions on how to enroll within the productivity app.
    // This is a special case where the enrollment is not done in the WebView, but rather in the browser.
    private void processWebCpEnrollmentUrl(@NonNull final WebView view, @NonNull final String url) {
        final String methodTag = TAG + ":processWebCpEnrollmentUrl";
        // Onboarding telemetry: WebCP enrollment is a distinct enrollment path.
        recordOnboardingStep(STEP_WEB_CP_ENROLLMENT_STARTED);
        final Span span = createSpanWithAttributesFromParent(SpanName.ProcessWebCpEnrollmentRedirect.name());
        try (final Scope scope = SpanExtension.makeCurrentSpan(span)) {
            view.stopLoading();
            Logger.info(methodTag, "Loading WebCP enrollment url in browser.");
            // This is a WebCP enrollment URL, so we need to open it in the browser (it does not work in WebView as google enrollment is enforced to be done in browser).
            openGoogleEnrollmentUrl(url);
            // We need to return MDM_FLOW result code as the enrollment is done in browser. But this may sometimes take a few seconds to launch the intent due to slowness on the device.
            // So we will wait for a few seconds before returning the result so that the current page in webview does not get closed immediately.
            new Handler().postDelayed(new Runnable() {
                @Override
                public void run() {
                    returnResult(RawAuthorizationResult.ResultCode.MDM_FLOW);
                }
            }, TimeUnit.SECONDS.toMillis(THREAD_SLEEP_FOR_INTENT_LAUNCH_MS));
            span.setStatus(StatusCode.OK);
        } catch (final Throwable throwable) {
            Logger.error(methodTag, "Failed to process WebCP enrollment URL.", throwable);
            span.recordException(throwable);
            span.setStatus(StatusCode.ERROR);
            returnError(UNKNOWN_ERROR, throwable.getMessage());
        } finally {
            span.end();
        }
    }

    // Opens the Google enrollment URL in the browser or the default intent handler (like DPC)
    private void openGoogleEnrollmentUrl(@NonNull final String url) {
        final String methodTag = TAG + ":openGoogleEnrollmentUrl";
        // Onboarding telemetry: Google enrollment redirect is a distinct enrollment path.
        recordOnboardingStep(STEP_GOOGLE_ENROLLMENT_STARTED);
        Logger.info(methodTag, "Opening Google enrollment URL");
        try {
            final Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            // Add flags to ensure the activity is launched in a new task and clears the current task stack.
            // Important for the enrollment flow to work correctly.
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            getActivity().startActivity(intent);
        } catch (final ActivityNotFoundException e) {
            Logger.error(methodTag,"Failed to open the intent for google enrollment.", e);
            throw e;
        }
    }

    private boolean processPlayStoreURL(@NonNull final WebView view, @NonNull final String url) {
        final String methodTag = TAG + ":processPlayStoreURL";

        view.stopLoading();
        if (!(url.startsWith(PLAY_STORE_INSTALL_PREFIX + COMPANY_PORTAL_APP_PACKAGE_NAME))
                && !(url.startsWith(PLAY_STORE_INSTALL_PREFIX + AZURE_AUTHENTICATOR_APP_PACKAGE_NAME))) {
            Logger.info(methodTag, "The URI is either trying to open an unknown application or contains unknown query parameters");
            return false;
        }
        final String appPackageName = getBrokerAppPackageNameFromUrl(url);
        Logger.info(methodTag, "Request to open PlayStore to install package : '" + appPackageName + "'");
        recordOnboardingStep(STEP_BROKER_INSTALLATION_TRIGGERED);

        try {
            final Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(PLAY_STORE_INSTALL_PREFIX + appPackageName));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            getActivity().startActivity(intent);
        } catch (android.content.ActivityNotFoundException e) {
            //if GooglePlay is not present on the device.
            Logger.error(methodTag, "PlayStore is not present on the device", e);
        }

        return true;
    }

    // This method processes the Play Store URL for broker apps. We check if the URL is for installing the Company Portal app or the Azure Authenticator app.
    private boolean processPlayStoreURLForBrokerApps(@NonNull final WebView view, @NonNull final String url) {
        final String methodTag = TAG + ":processPlayStoreURL";

        final String appPackageName = getBrokerAppPackageNameFromUrl(url);
        Logger.info(methodTag, "Request to open PlayStore to install package : '" + appPackageName + "'");
        recordOnboardingStep(STEP_BROKER_INSTALLATION_TRIGGERED);

        try {
            final Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(PLAY_STORE_INSTALL_APP_PREFIX + appPackageName));
            getActivity().startActivity(intent);
            view.stopLoading();
            return true;
        } catch (final ActivityNotFoundException e) {
            //if GooglePlay is not present on the device.
            Logger.error(methodTag, "PlayStore is not present on the device", e);
        } catch(final Exception e) {
            Logger.error(methodTag, "Failed to intercept install broker playstore URL and launch the intent", e);
        }

        return false;
    }

    private void processAuthAppMFAUrl(String url) {
        final String methodTag = TAG + ":processAuthAppMFAUrl";
        // Onboarding telemetry: redirect to Authenticator for MFA linking.
        recordOnboardingStep(STEP_AUTHENTICATOR_MFA_LINKING_STARTED);
        Logger.verbose(methodTag, "Linking Account in Broker for MFA.");
        try {
            final Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getActivity().startActivity(intent);
        } catch (android.content.ActivityNotFoundException e) {
            Logger.error(methodTag,"Failed to open the Authenticator application.", e);
        }
    }

    /**
     * Handles Authenticator activation Android App Links.
     * WebView does not resolve Android App Links automatically (unlike Chrome).
     * This method intercepts the HTTPS activation URL and dispatches it via
     * Intent.ACTION_VIEW so the system can route it to the Authenticator app.
     *
     * @param view The WebView that intercepted the navigation.
     * @param url  The original (non-lowercased) activation URL.
     */
    void processAuthenticatorActivationAppLink(@NonNull final WebView view,
                                               @NonNull final String url) {
        final String methodTag = TAG + ":processAuthenticatorActivationAppLink";
        view.stopLoading();
        try {
            final Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (intent.resolveActivity(getActivity().getPackageManager()) != null) {
                getActivity().startActivity(intent);
                Logger.info(methodTag, "Launched Authenticator via activation app link.");
            } else {
                Logger.warn(methodTag, "No application found to handle activation app link. Opening in browser.");
                // Browser automatically redirects user to playstore.
                openLinkInBrowser(url);
            }
        } catch (final ActivityNotFoundException e) {
            Logger.error(methodTag, "Failed to launch Authenticator via activation app link.", e);
            // Browser automatically redirects user to playstore.
            openLinkInBrowser(url);
        }
    }

    private void launchCompanyPortal() {
        final String methodTag = TAG + ":launchCompanyPortal";

        // Onboarding telemetry: Company Portal launch is a discrete onboarding step.
        recordOnboardingStep(STEP_COMPANY_PORTAL_LAUNCHED);

        Logger.verbose(methodTag, "Sending intent to launch the CompanyPortal.");
        final Intent intent = new Intent();
        intent.setComponent(new ComponentName(
                COMPANY_PORTAL_APP_PACKAGE_NAME,
                AuthenticationConstants.Broker.COMPANY_PORTAL_APP_LAUNCH_ACTIVITY_NAME));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        getActivity().startActivity(intent);

        returnResult(RawAuthorizationResult.ResultCode.MDM_FLOW);
    }

    private void processAmazonAppUri(@NonNull final String url) {
        final String methodTag = TAG + ":processAmazonAppUri";

        final Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        getActivity().startActivity(intent);
        Logger.info(methodTag, "Sent Intent to launch Amazon app");
    }

    /**
     * Handles an openid-vc:// URL by stopping the WebView and launching an
     * {@link Intent#ACTION_VIEW} intent so the system can route it to the
     * registered wallet application.
     *
     * @param view The WebView that intercepted the navigation.
     * @param url  The original (non-lowercased) openid-vc:// URL.
     */
    public boolean processOpenIdVcRequest(@NonNull final WebView view, @NonNull final String url) {
        final Span span = createSpanWithAttributesFromParent(SpanName.ProcessOpenIdVcRequest.name());
        try {
            return processOpenIdVcRequest(view, url, span);
        } finally {
            span.end();
        }
    }

    /**
     * Handles an OpenID VC request using the caller-owned span.
     *
     * Dispatch exceptions are delivered through the authorization error callback.
     * Fatal errors and telemetry failures propagate without invoking that callback.
     *
     * @param view the authentication WebView associated with the request.
     * @param url the original OpenID VC URL.
     * @param span the caller-owned span, which the caller must end.
     * @return whether Android accepted wallet dispatch.
     */
    public boolean processOpenIdVcRequest(@NonNull final WebView view,
                                        @NonNull final String url,
                                        @NonNull final Span span) {
        final String methodTag = TAG + ":processOpenIdVcRequest";
        String errorCode;
        String errorMessage;
        try (final Scope scope = SpanExtension.makeCurrentSpan(span)) {
            Boolean handlerFound = null;
            boolean untrustedHandler = false;
            Exception dispatchFailure = null;
            try {
                view.stopLoading();
                final Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

                // Resolve after any pinning so the handler check matches the final intent we will launch.
                final android.content.pm.PackageManager pm = getActivity().getPackageManager();

                // Return-to-caller is wired ONLY for the brokered flow, i.e. when this WebView is
                // hosted in the broker's auth-service process (Authenticator / Company Portal / Link to
                // Windows). In the brokerless/embedded case we fall back to the pre-existing behavior
                // (launch the openid-vc handler without a return PendingIntent) - identical to
                // ENABLE_OPEN_ID_VC_RETURN_TO_CALLER being off - as the embedded return path is not
                // validated. It is also gated by its own flight so it can be rolled back entirely.
                if (CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(ENABLE_OPEN_ID_VC_RETURN_TO_CALLER)
                        && ProcessUtil.isRunningOnAuthService(getActivity().getApplicationContext())) {
                    // The Microsoft VID CA-block flow can only be completed by Microsoft Authenticator,
                    // so target it explicitly when it is an installed openid-vc:// handler. We do NOT
                    // rely on resolveActivity() here: when more than one app claims the scheme it returns
                    // the system chooser (package "android"), which would drop the return PendingIntent
                    // even if the user then picked Authenticator. Pinning to a verified Authenticator
                    // fixes that and avoids showing a wallet chooser for a request only it can fulfill.
                    if (isAuthenticatorOpenIdVcHandler(intent)
                            && isTrustedVcWalletPackage(AuthenticationConstants.Broker.AZURE_AUTHENTICATOR_APP_PACKAGE_NAME)) {
                        intent.setPackage(AuthenticationConstants.Broker.AZURE_AUTHENTICATOR_APP_PACKAGE_NAME);
                        attachReturnPendingIntent(intent, methodTag);
                    } else {
                        // Authenticator is not an installed/verified openid-vc handler: preserve the
                        // existing dispatch behavior but do NOT attach a return PendingIntent.
                        untrustedHandler = true;
                    }
                }

                final ComponentName resolved = intent.resolveActivity(pm);
                handlerFound = resolved != null;
                if (resolved != null) {
                    getActivity().startActivity(intent);
                }
            } catch (final Exception e) {
                dispatchFailure = e;
            }
            if (untrustedHandler) {
                Logger.warn(methodTag, "Microsoft Authenticator is not the verified openid-vc handler; launching without return PendingIntent.");
                SpanExtension.recordOutcome(span, "return_to_caller", "untrusted_handler");
            }
            if (handlerFound != null) {
                span.setAttribute(AttributeName.is_openid_vc_handler_found.name(), handlerFound.booleanValue());
            }
            if (dispatchFailure != null) {
                Logger.error(methodTag, "Failed to launch handler for openid-vc:// URI.", null);
                SpanExtension.recordOutcome(span, "vc_dispatch", TELEMETRY_OUTCOME_FAILED,
                        dispatchFailure.getClass().getSimpleName());
                span.setStatus(StatusCode.ERROR, "Failed to launch handler for openid-vc:// URI");
                errorCode = dispatchFailure instanceof ActivityNotFoundException ? ErrorStrings.ACTIVITY_NOT_FOUND : ErrorStrings.UNKNOWN_ERROR;
                errorMessage = "Failed to dispatch the OpenID Verifiable Credentials request.";
            } else if (Boolean.TRUE.equals(handlerFound)) {
                Logger.info(methodTag, "Launched external handler for OpenID VC request.");
                span.setStatus(StatusCode.OK);
                return true;
            } else {
                Logger.warn(methodTag, "No application found to handle openid-vc:// URI.");
                span.setStatus(StatusCode.ERROR, "No handler found for openid-vc:// URI");
                errorCode = ErrorStrings.ACTIVITY_NOT_FOUND;
                errorMessage = "No application found to handle the OpenID Verifiable Credentials request.";
            }
        }
        // Callback failures must not be caught as dispatch failures and delivered a second time.
        returnError(errorCode, errorMessage);
        return false;
    }

    /**
     * Attaches the return {@link PendingIntent} to the openid-vc launch intent so the wallet
     * (Authenticator) can bring this auth host's task back to the foreground after the VID
     * hand-off completes.
     *
     * <p>It is an explicit, immutable {@link PendingIntent} targeting
     * {@link com.microsoft.identity.common.internal.ui.OpenIdVcReturnActivity} (manifest-merged
     * into the host app). The PendingIntent is created with the host activity's application
     * context, so it returns to whichever app currently hosts this WebView.</p>
     *
     * <p>It carries no result data and is a navigation signal only; Authenticator never
     * treats its invocation as proof of VID/auth success.</p>
     */
    private void attachReturnPendingIntent(@NonNull final Intent intent, @NonNull final String methodTag) {
        try {
            final android.content.Context context = getActivity().getApplicationContext();

            final Intent returnIntent = new Intent(context,
                    com.microsoft.identity.common.internal.ui.OpenIdVcReturnActivity.class);
            returnIntent.setAction(
                    com.microsoft.identity.common.internal.ui.OpenIdVcReturnActivity.ACTION_RETURN_FROM_VID);
            // NEW_TASK is mandatory for a PendingIntent.getActivity launch fired from another
            // process. The trampoline declares android:taskAffinity="", so this NEW_TASK launch
            // lands in an isolated throwaway task instead of an affinity-matched (forgeable) task;
            // it then finishes itself, letting the broker host's own task surface. NO_ANIMATION
            // keeps it a clean cut.
            returnIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            returnIntent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);

            // ONE_SHOT: the wallet consumes this exactly once, so the framework auto-cancels it
            // after send() and it can never be replayed. IMMUTABLE: the recipient cannot mutate the
            // intent (including the request-state nonce).
            final PendingIntent returnPendingIntent = PendingIntent.getActivity(
                    context,
                    0,
                    returnIntent,
                    PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);

            intent.putExtra(
                    com.microsoft.identity.common.internal.ui.OpenIdVcReturnActivity.RETURN_PENDING_INTENT_EXTRA,
                    returnPendingIntent);
            Logger.info(methodTag, "Attached return PendingIntent to openid-vc intent.");
            SpanExtension.recordOutcome(SpanExtension.current(), "return_to_caller", "attached");
        } catch (final Exception e) {
            // Best-effort: if we cannot build the return PendingIntent, still launch the VID flow without it.
            SpanExtension.recordOutcome(SpanExtension.current(), "return_to_caller", TELEMETRY_OUTCOME_FAILED, e.getClass().getSimpleName());
            Logger.warn(methodTag, "Could not attach return PendingIntent: " + e.getMessage());
        }
    }

    /**
     * Returns true if {@code packageName} is Microsoft Authenticator AND passes signature-pinned
     * verification via {@link BrokerValidator}. The VID wallet is specifically Authenticator, so we
     * restrict to its package name in addition to the certificate check — this prevents any other
     * signed broker (e.g. Company Portal) or a look-alike app that merely claims the openid-vc://
     * scheme from receiving the return PendingIntent.
     */
    private boolean isTrustedVcWalletPackage(@NonNull final String packageName) {
        if (!AuthenticationConstants.Broker.AZURE_AUTHENTICATOR_APP_PACKAGE_NAME.equals(packageName)) {
            return false;
        }
        try {
            final boolean trusted = new BrokerValidator(getActivity().getApplicationContext()).isValidBrokerPackage(packageName);
            SpanExtension.recordOutcome(SpanExtension.current(), "wallet_verification", trusted ? "verified" : "rejected");
            return trusted;
        } catch (final Exception e) {
            SpanExtension.recordOutcome(SpanExtension.current(), "wallet_verification", TELEMETRY_OUTCOME_FAILED, e.getClass().getSimpleName());
            Logger.warn(TAG + ":isTrustedVcWalletPackage", "Wallet verification failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Returns true if Microsoft Authenticator is among the apps that can handle {@code intent}
     * (an openid-vc:// launch intent). Uses {@link android.content.pm.PackageManager#queryIntentActivities}
     * rather than {@code resolveActivity()}, which returns the system chooser (package "android")
     * when multiple apps claim the scheme. Authenticator's package is declared in the manifest
     * {@code <queries>}, so it is visible to the query on API 30+.
     */
    private boolean isAuthenticatorOpenIdVcHandler(@NonNull final Intent intent) {
        final String authenticatorPackage = AuthenticationConstants.Broker.AZURE_AUTHENTICATOR_APP_PACKAGE_NAME;
        try {
            for (final ResolveInfo info : getActivity().getPackageManager().queryIntentActivities(intent, 0)) {
                if (info.activityInfo != null && authenticatorPackage.equals(info.activityInfo.packageName)) {
                    SpanExtension.recordOutcome(SpanExtension.current(), "authenticator_lookup", "found");
                    return true;
                }
            }
        } catch (final Exception e) {
            SpanExtension.recordOutcome(SpanExtension.current(), "authenticator_lookup", TELEMETRY_OUTCOME_FAILED, e.getClass().getSimpleName());
            Logger.warn(TAG + ":isAuthenticatorOpenIdVcHandler", "Handler lookup failed: " + e.getMessage());
            return false;
        }
        SpanExtension.recordOutcome(SpanExtension.current(), "authenticator_lookup", "not_found");
        return false;
    }

    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    protected void openLinkInBrowser(final String url) {
        final String methodTag = TAG + ":openLinkInBrowser";
        Logger.info(methodTag, "Try to open url link in browser");
        final String link = url
                .replace(AuthenticationConstants.Broker.BROWSER_EXT_PREFIX, HTTPS_URL_PREFIX);
        final Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(link));
        if (intent.resolveActivity(getActivity().getPackageManager()) != null) {
            getActivity().startActivity(intent);
        } else {
            Logger.warn(methodTag, "Unable to find an app to resolve the activity.");
        }
    }

    private void processWebCpRequest(@NonNull final WebView view, @NonNull final String url) {

        view.stopLoading();

        if (url.equalsIgnoreCase(AuthenticationConstants.Broker.WEBCP_LAUNCH_COMPANY_PORTAL_URL)) {
            launchCompanyPortal();
            return;
        }

        returnError(ErrorStrings.WEBCP_URI_INVALID,
                "Unexpected URL from WebCP: " + url);
    }

    // i.e. msauth://wpj/?username=idlab1%40msidlab4.onmicrosoft.com&app_link=https%3a%2f%2fplay.google.com%2fstore%2fapps%2fdetails%3fid%3dcom.azure.authenticator%26referrer%3dcom.msft.identity.client.sample.local
    private void processInstallRequest(@NonNull final WebView view, @NonNull final String url) {
        final String methodTag = TAG + ":processInstallRequest";

        final RawAuthorizationResult result = RawAuthorizationResult.fromRedirectUri(url);

        if (result.getResultCode() != RawAuthorizationResult.ResultCode.BROKER_INSTALLATION_TRIGGERED) {
            getCompletionCallback().onChallengeResponseReceived(result);
            view.stopLoading();
            return;
        }

        // This handler also receives registration-only redirects; record only an install request.
        recordOnboardingStep(STEP_BROKER_INSTALLATION_TRIGGERED);

        // Having thread sleep for 1 second for calling activity to receive the result from
        // prepareForBrokerResumeRequest, thus the receiver for listening broker result return
        // can be registered. openLinkInBrowser will launch activity for going to
        // play store and broker app download page which brought the calling activity down
        // in the activity stack.

        final Map<String, String> parameters = StringExtensions.getUrlParameters(url);
        final String appLink = parameters.get(APP_LINK_KEY);

        Logger.info(methodTag,"Launching the link to app:" + appLink);

        // MAM Conditional Access onboarding: tag the Company Portal install launch with the calling
        // app package as the Play install referrer, so Company Portal skips its own sign-in UX and
        // redirects back to us after install. The host opt-in and MAM-CA gates live in
        // MamInstallReferrerBuilder; when they don't apply the link is launched as before.
        //
        // Resolved here rather than inside the delayed Runnable below so the link is built while the
        // redirect parameters are still in hand, leaving the Runnable with nothing to do but launch
        // it.
        //
        // getActivity() is a final field, so it cannot become non-null later; a null here means the
        // link simply is not launched, which is what the Runnable already did in that case.
        final Activity activity = getActivity();
        final String installLink;
        if (activity == null || appLink == null) {
            installLink = null;
        } else {
            installLink = MamInstallReferrerBuilder.decorateAppLinkForMamCaInstall(
                    mMamCaInstallReferrerEnabled,
                    appLink.replace(AuthenticationConstants.Broker.BROWSER_EXT_PREFIX, HTTPS_URL_PREFIX),
                    activity.getPackageName(),
                    parameters);
        }

        getCompletionCallback().onChallengeResponseReceived(result);

        final Handler handler = new Handler();
        final int threadSleepForCallingActivity = 1000;
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                // Deliberately no isFinishing()/isDestroyed() check: the result callback above
                // finishes the AuthorizationActivity, so by the time this fires a second later the
                // Activity is normally already finishing. Skipping the launch in that state would
                // suppress the install in the healthy path, which is the whole feature.
                if (activity == null || installLink == null) {
                    Logger.warn(methodTag,
                            "Activity or app_link no longer available; skipping broker install launch.");
                    view.stopLoading();
                    return;
                }
                final Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(installLink));
                activity.startActivity(intent);
                view.stopLoading();
            }
        }, threadSleepForCallingActivity);

        view.stopLoading();
    }

    private void processInvalidRedirectUri(@NonNull final WebView view,
                                           @NonNull final String url) {
        final String methodTag = TAG + ":processInvalidRedirectUri";

        Logger.error(methodTag, "The RedirectUri is not as expected.", null);
        Logger.errorPII(methodTag, String.format("Received %s and expected %s", url, mRedirectUrl), null);
        returnError(ErrorStrings.DEVELOPER_REDIRECTURI_INVALID,
                String.format("The RedirectUri is not as expected. Received %s and expected %s", url,
                        mRedirectUrl));
        view.stopLoading();
    }

    /**
     * This method is used to process the intent to install the broker app.
     * It parses the intent URI once and launches the validated intent built from it.
     *
     * @param view The WebView that will be used to open the URL.
     * @param intentUrl  The URL to be opened.
     */
    private void processIntentToInstallBrokerApp(@NonNull final WebView view, @NonNull final String intentUrl) {
        final String methodTag = TAG + ":processIntentToInstallBrokerApp";
        // Onboarding telemetry: alternate broker install path (intent-scheme).
        recordOnboardingStep(STEP_BROKER_INSTALLATION_TRIGGERED);
        try {
            final Intent parsedIntent = Intent.parseUri(intentUrl, Intent.URI_INTENT_SCHEME);

            if (!CommonFlightsManager.INSTANCE.getFlightsProvider()
                    .isFlightEnabled(ENABLE_BROKER_INSTALL_INTENT_VALIDATION)) {
                Logger.warn(methodTag, "Broker install intent validation is disabled by flight; "
                        + "launching the unvalidated intent.");
                if (parsedIntent != null && parsedIntent.getPackage() != null) {
                    view.getContext().startActivity(parsedIntent);
                }
                return;
            }

            final Intent intent = buildBrokerInstallIntent(parsedIntent);
            if (intent == null) {
                Logger.warn(methodTag, "Blocking intent request that is not a broker install request.");
                SpanExtension.current().setAttribute(
                        AttributeName.is_broker_install_intent_blocked.name(), true);
                return;
            }
            view.getContext().startActivity(intent);
            Logger.info(methodTag, "Intent request sent to launch the app: " + intent.getPackage());
            SpanExtension.current().setAttribute(
                    AttributeName.is_broker_install_intent_blocked.name(), false);
        } catch (final URISyntaxException e) {
            Logger.error(methodTag, "Failed to parse the intent URI due to invalid syntax.", e);
            returnError(ErrorStrings.URI_SYNTAX_ERROR, e.getMessage());
        } catch (final ActivityNotFoundException e) {
            Logger.error(methodTag, "No activity found to handle the intent.", e);
            returnError(ErrorStrings.ACTIVITY_NOT_FOUND, e.getMessage());
        } catch (final Throwable throwable) {
            Logger.error(methodTag, "An unexpected error occurred while processing the intent URI.", throwable);
            returnError(ErrorStrings.UNEXPECTED_ERROR, throwable.getMessage());
        }
    }

    /** Returns a fresh broker-listing intent, or {@code null} for an unsupported request. */
    @Nullable
    @VisibleForTesting
    Intent buildBrokerInstallIntent(@Nullable final Intent intent) {
        if (intent == null
                || intent.getComponent() != null
                || intent.getSelector() != null
                || !GOOGLE_PLAY_STORE_PACKAGE_NAME.equals(intent.getPackage())
                || !isPlayStoreAppListingUri(intent.getData())
                || !hasSingleAppIdParameter(intent.getData())
                || !isKnownBrokerListing(intent.getData())) {
            return null;
        }

        final Intent installIntent = new Intent(Intent.ACTION_VIEW, intent.getData());
        installIntent.setPackage(GOOGLE_PLAY_STORE_PACKAGE_NAME);
        installIntent.addCategory(Intent.CATEGORY_BROWSABLE);
        return installIntent;
    }

    /**
     * Returns whether {@code uri} is a Play Store app listing. Other {@code market:} operations
     * (e.g. {@code market://search}) are not listings.
     */
    private boolean isPlayStoreAppListingUri(@Nullable final Uri uri) {
        if (uri == null || uri.isOpaque()) {
            return false;
        }
        final String path = uri.getPath();
        final String normalizedPath = path != null && path.endsWith("/")
                ? path.substring(0, path.length() - 1)
                : path;
        // In a market: URI the operation is carried by the authority rather than the path.
        return (HTTPS_SCHEME.equalsIgnoreCase(uri.getScheme())
                    && GOOGLE_PLAY_STORE_HOST.equalsIgnoreCase(uri.getHost())
                    && GOOGLE_PLAY_STORE_DETAILS_PATH.equals(normalizedPath))
                || (MARKET_SCHEME.equalsIgnoreCase(uri.getScheme())
                    && MARKET_DETAILS_AUTHORITY.equalsIgnoreCase(uri.getHost())
                    && StringUtil.isNullOrEmpty(normalizedPath));
    }

    private boolean hasSingleAppIdParameter(@NonNull final Uri uri) {
        final String encodedQuery = uri.getEncodedQuery();
        if (encodedQuery == null) {
            return false;
        }

        // Uri.getQueryParameters matches encoded key bytes, so count decoded names separately.
        int appIdCount = 0;
        for (final String parameter : encodedQuery.split("&")) {
            final int separatorIndex = parameter.indexOf('=');
            final String encodedKey = separatorIndex < 0 ? parameter : parameter.substring(0, separatorIndex);
            if (PLAY_STORE_APP_ID_QUERY_PARAM.equals(Uri.decode(encodedKey))) {
                appIdCount++;
            }
        }
        return appIdCount == 1;
    }

    /** Returns whether an app-listing URI names a known broker app. */
    private boolean isKnownBrokerListing(@NonNull final Uri uri) {
        final String appId = uri.getQueryParameter(PLAY_STORE_APP_ID_QUERY_PARAM);
        if (appId == null) {
            return false;
        }

        for (final BrokerData brokerData : BrokerData.getAllBrokers()) {
            if (brokerData.getPackageName().equals(appId)) {
                return true;
            }
        }
        return false;
    }

    private void processSSLProtectionCheck(@NonNull final WebView view,
                                           @NonNull final String url) {
        final String methodTag = TAG + ":processSSLProtectionCheck";
        final String redactedUrl = removeQueryParametersOrRedact(url);

        Logger.error(methodTag,"The webView was redirected to an unsafe URL: " + redactedUrl, null);
        returnError(ErrorStrings.WEBVIEW_REDIRECTURL_NOT_SSL_PROTECTED, "The webView was redirected to an unsafe URL.");
        view.stopLoading();
    }

    private void processInvalidUrl(@NonNull final String url) {
        final String methodTag = TAG + ":processInvalidUrl";

        Logger.infoPII(methodTag,"We are declining to override loading and redirect to invalid URL: '"
                + removeQueryParametersOrRedact(url) + "' the user's url pattern is '" + mRedirectUrl + "'");
    }

    private void processHeaderForwardingRequiredUri(@NonNull final WebView view, @NonNull final String url) {
        final String methodTag = TAG + ":processHeaderForwardingRequiredUri";

        Logger.infoPII(methodTag,"We are loading this new URL: '"
                + removeQueryParametersOrRedact(url) + "' with original requestHeaders appended.");

        view.loadUrl(url, mRequestHeaders);
    }

    private void processNonceAndReAttachHeaders(@NonNull final WebView view, @NonNull final String url) {
        final String methodTag = TAG + ":processNonceAndReAttachHeaders";

        final HashMap<String, String> queryParams = StringExtensions.getUrlParameters(url);
        final String nonceQueryParam = queryParams.get("sso_nonce");
        SpanExtension.current().setAttribute(
                AttributeName.is_sso_nonce_found_in_ests_request.name(), nonceQueryParam != null
        );
        if (nonceQueryParam != null) {
            final Span span = OTelUtility.createSpanFromParent(SpanName.ProcessNonceFromEstsRedirect.name(), mSpanContext);
            try (final Scope scope = SpanExtension.makeCurrentSpan(span)) {
                final NonceRedirectHandler nonceRedirect = new NonceRedirectHandler(view, mRequestHeaders, span);
                nonceRedirect.processChallenge(new URL(url));
                span.setStatus(StatusCode.OK);
            } catch (MalformedURLException e) {
                // No need to throw the error as we don't want to break the original flow.
                Logger.errorPII(methodTag, "Redirect URI has invalid syntax, unable to parse", e);
                span.setStatus(StatusCode.ERROR, "Redirect URI has invalid syntax, unable to parse");
                span.recordException(e);
            } catch (final Throwable throwable) {
                // No need to throw the error as we don't want to break the original flow.
                Logger.error(methodTag, "Error processing nonce and re-attaching headers", throwable);
                span.setStatus(StatusCode.ERROR, "Error processing nonce and re-attaching headers");
                span.recordException(throwable);
                // SECURITY (CWE-918): mirror the trust gate applied inside NonceRedirectHandler so the
                // fallback navigation cannot forward credential headers to an untrusted or
                // cleartext target. Trusted AAD hosts keep the headers; everything else loads without
                // the credential rather than dead-ending the flow. The kill-switch read and the trust
                // check are owned by NonceRedirectHandler.shouldForwardCredentialHeaders so this
                // fallback and the handler's primary path share one predicate that cannot drift.
                // Flight-off makes that helper return true, reducing this to the pre-fix line
                // view.loadUrl(url, mRequestHeaders).
                if (NonceRedirectHandler.shouldForwardCredentialHeaders(url)) {
                    view.loadUrl(url, mRequestHeaders);
                } else {
                    Logger.warn(methodTag, "Nonce redirect target is not a trusted HTTPS AAD host; "
                            + "loading without credential headers.");
                    view.loadUrl(url, NonceRedirectHandler.withoutCredentialHeaders(mRequestHeaders));
                }
            } finally {
                span.end();
            }
        }
    }

    /**
     * This method is used to process the webcp redirect and re-attach the PRT header to the request.
     */
    private void processWebCpAuthorize(@NonNull final WebView view, @NonNull final String url) {
        final String methodTag = TAG + ":processWebCPAuthorize";
        Logger.info(methodTag, "Processing WebCP authorize request.");
        final Span span = createSpanWithAttributesFromParent(SpanName.ProcessWebCpAuthorizeUrlRedirect.name());
        final ReAttachPrtHeaderHandler reAttachPrtHeaderHandler = new ReAttachPrtHeaderHandler(view, mRequestHeaders, span);
        reAttachPrtHeader(url, reAttachPrtHeaderHandler, view, methodTag, span);
    }

    /**
     * This method is used to process the cross cloud redirect and attach the PRT header to the request.
     */
    private void processCrossCloudRedirect(@NonNull final WebView view, @NonNull final String url) {
        final String methodTag = TAG + ":processCrossCloudRedirect";

        final Span span = createSpanWithAttributesFromParent(SpanName.ProcessCrossCloudRedirect.name());
        final ReAttachPrtHeaderHandler reAttachPrtHeaderHandler = ReAttachPrtHeaderHandler.forCrossCloud(view, mRequestHeaders, span);
        reAttachPrtHeader(url, reAttachPrtHeaderHandler, view, methodTag, span);
    }

    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    public void reAttachPrtHeader(@NonNull final String url, @NonNull final ReAttachPrtHeaderHandler reAttachPrtHandler, @NonNull final WebView view, @NonNull final String methodTag, @NonNull final Span span) {
        try (final Scope scope = SpanExtension.makeCurrentSpan(span)) {
            reAttachPrtHandler.processChallenge(url);
            span.setStatus(StatusCode.OK);
        } catch (final Throwable e) {
            // No op if an exception happens
            Logger.warn(methodTag, "Error attaching PRT header." + e);
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            view.loadUrl(url);
        } finally {
            span.end();
        }
    }

    private String removeQueryParametersOrRedact(@NonNull final String url) {
        final String methodTag = TAG + ":removeQueryParametersOrRedact";
        try {
            return StringExtensions.removeQueryParameterFromUrl(url);
        } catch (final URISyntaxException e) {
            Logger.errorPII(methodTag,"Redirect URI has invalid syntax, unable to parse", e);
            return "redacted";
        }
    }

    private void returnResult(final RawAuthorizationResult.ResultCode resultCode) {
        //TODO log request info
        getCompletionCallback().onChallengeResponseReceived(
                RawAuthorizationResult.fromResultCode(resultCode));
    }

    private void returnError(final String errorCode, final String errorMessage) {
        //TODO log request info
        getCompletionCallback().onChallengeResponseReceived(
                RawAuthorizationResult.fromException(new ClientException(errorCode, errorMessage)));
    }

    @Override
    public void onReceivedClientCertRequest(@NonNull final WebView view,
                                            @NonNull final ClientCertRequest clientCertRequest) {
        final String methodTag = TAG + ":onReceivedClientCertRequest";
        // When server sends null or empty issuers, we'll continue with CBA.
        // In the case where ADFS sends a clientTLS device auth request, we don't handle that in CBA.
        // This type of request will have a particular issuer, so if that issuer is found, we will
        //  immediately cancel the ClientCertRequest.
        final Principal[] acceptableCertIssuers = clientCertRequest.getPrincipals();
        if (acceptableCertIssuers != null) {
            for (final Principal issuer : acceptableCertIssuers) {
                if (issuer.getName().contains(DEVICE_CERT_ISSUER)) {
                    final String message = "Cancelling the TLS request, not responding to TLS challenge triggered by device authentication.";
                    Logger.info(methodTag, message);
                    clientCertRequest.cancel();
                    return;
                }
            }
        }

        if (mCertBasedAuthChallengeHandler != null) {
            mCertBasedAuthChallengeHandler.cleanUp();
        }
        mCertBasedAuthFactory.createCertBasedAuthChallengeHandler(new CertBasedAuthFactory.CertBasedAuthChallengeHandlerCallback() {
            @Override
            public void onReceived(@Nullable final AbstractCertBasedAuthChallengeHandler challengeHandler) {
                mCertBasedAuthChallengeHandler = challengeHandler;
                if (mCertBasedAuthChallengeHandler == null) {
                    //User cancelled out of CBA.
                    clientCertRequest.cancel();
                    return;
                }
                mCertBasedAuthChallengeHandler.processChallenge(clientCertRequest);
            }
        });
    }

    @Override
    public void onPageStarted(final WebView view, final String url, final Bitmap favicon) {
        super.onPageStarted(view, url, favicon);
        // Track the origin of the page currently being loaded. onPageStarted fires for every
        // main-frame load (including server-redirect targets and POST navigations) before the page
        // commits, so this reliably captures the host that issues a redirect-delivered PKeyAuth
        // challenge even when WebView#getUrl() still points at the previous committed page
        // (AB#3706623). Recording is gated on the origin-validation flight inside the callee.
        recordLastCommittedHttpsRequestUrl(url);
        // Track URL load started
        if (mUrlLoadTracker != null) {
            // Initially track as in-progress (success will be updated in onPageFinished or error methods)
            mUrlLoadTracker.trackNewUrlStatus(url, null,null);
        }
        // Evaluate JavaScript for Passkey Registration if script is set and origin is allowed.
        if (mPasskeyRegistrationScript != null && PasskeyOriginRulesManager.isAllowedOrigin(url)) {
            Logger.verbose(TAG, "Executing onPageStarted PasskeyRegistration script for URL: " + url);
            view.evaluateJavascript(mPasskeyRegistrationScript, null);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onReceivedError(final WebView view,
                                final int errorCode,
                                final String description,
                                final String failingUrl) {
        // Track error from server side
        if (mUrlLoadTracker != null) {
            mUrlLoadTracker.updateLatestUrlStatus( "Code:" + errorCode + ", " + description, null);
        }
        super.onReceivedError(view, errorCode, description, failingUrl);
    }

    @Override
    @RequiresApi(api = Build.VERSION_CODES.M)
    public void onReceivedError(@NonNull final WebView view,
                                @NonNull final WebResourceRequest request,
                                @NonNull final WebResourceError error) {
        // Track error from server-side for main frame requests, as onReceivedError can be called for both main frame and sub resource requests,
        // we only want to track for main frame requests to avoid noise in telemetry.
        if (mUrlLoadTracker != null && request.isForMainFrame()) {
            mUrlLoadTracker.updateLatestUrlStatus("Code:" + error.getErrorCode() + ", " + error.getDescription(), null);
        }
        super.onReceivedError(view, request, error);
    }

    @Override
    public void onReceivedSslError(final WebView view,
                                   final SslErrorHandler handler,
                                   final SslError error) {
        if (mUrlLoadTracker != null) {
            // Preserve the Android SSL error prefix for telemetry, but omit the certificate and URL.
            mUrlLoadTracker.updateLatestUrlStatus("primary error: " + error.getPrimaryError(), null);
        }

        super.onReceivedSslError(view, handler, error);
    }

    @Override
    public void onReceivedHttpError(final WebView view,
                                    final WebResourceRequest request,
                                    final WebResourceResponse errorResponse) {
        // Track HTTP error for the URL
        if (mUrlLoadTracker != null && request.isForMainFrame()) {
            mUrlLoadTracker.updateLatestUrlStatus("HTTP Error Code: " + errorResponse.getStatusCode(), null);
        }
    }

    /**
     * Cleanup to be done when host activity is being destroyed.
     */
    public void onDestroy() {
        closeAuthUxBridgeSession();
        if (mCertBasedAuthChallengeHandler != null) {
            mCertBasedAuthChallengeHandler.cleanUp();
        }
        mCertBasedAuthFactory.onDestroy();
    }

    /**
     * Closes the current bridge before creating and storing its replacement.
     * The factory must create a fresh session, not return a pre-created or closed session.
     */
    protected final void replaceAuthUxBridgeSession(
            @NonNull final Supplier<AuthUxBridgeSession> sessionFactory) {
        closeAuthUxBridgeSession();
        mAuthUxBridgeSession = sessionFactory.get();
    }

    /**
     * Closes only the request-owned Auth UX bridge resources.
     */
    public void closeAuthUxBridgeSession() {
        final AuthUxBridgeSession session = mAuthUxBridgeSession;
        if (session != null) {
            try {
                session.close();
            } finally {
                if (mAuthUxBridgeSession == session) {
                    mAuthUxBridgeSession = null;
                }
            }
        }
    }

    /**
     * Call methods to be run before sending auth results.
     * @param response {@link RawAuthorizationResult}
     * @param callback {@link ISendResultCallback}
     */
    public void finalizeBeforeSendingResult(@NonNull final RawAuthorizationResult response,
                                            @NonNull final ISendResultCallback callback) {
        if (mCertBasedAuthChallengeHandler == null) {
            callback.onResultReady();
            return;
        }
        //The challenge handler checks if CBA was proceeded with and emits telemetry.
        mCertBasedAuthChallengeHandler.emitTelemetryForCertBasedAuthResults(response);
        if (!(mCertBasedAuthChallengeHandler instanceof AbstractSmartcardCertBasedAuthChallengeHandler)) {
            callback.onResultReady();
            return;
        }
        //The challenge handler will make sure no smartcard is connected before result is sent.
        ((AbstractSmartcardCertBasedAuthChallengeHandler<?>)mCertBasedAuthChallengeHandler).promptSmartcardRemovalForResult(callback);
    }

    /**
     * Extracts the broker app package name from the given URL.
     * Supports all known broker apps. Returns the first match found.
     * If no known broker app is found, logs a warning and returns an empty string.
     *
     * @param url The URL to inspect.
     * @return The broker app package name, or empty string if not found.
     */
    private String getBrokerAppPackageNameFromUrl(@NonNull final String url) {
        for (final BrokerData brokerData : BrokerData.getAllBrokers()) {
            if (url.contains(brokerData.getPackageName())) {
                return brokerData.getPackageName();
            }
        }
        Logger.warn(TAG + ":getBrokerAppPackageNameFromUrl", "No known broker app package name found in URL: " + url);
        return "";
    }

    /**
     * Create a span with parent span context if available.
     * @param spanName Name of the span to be created.
     * @return Created {@link Span}
     */
    private Span createSpanWithAttributesFromParent(@NonNull final String spanName) {
        final Span span = OTelUtility.createSpanFromParent(spanName, mSpanContext);
        if (mUtid != null) {
            span.setAttribute(AttributeName.tenant_id.name(), mUtid);
        }
        // Populate some of the parent span's attributes to current span.
        final Context oTelContext = getActivity() instanceof AuthorizationActivity ? ((AuthorizationActivity) getActivity()).getOtelContext() : null;
        if (oTelContext != null) {
            final Baggage baggage = BaggageExtension.fromContext(oTelContext);
            final List<AttributeName> parentAttributeNames = Arrays.asList(
                    AttributeName.correlation_id,
                    AttributeName.calling_package_name
            );
            for (AttributeName attributeName : parentAttributeNames) {
                final String value = baggage.getEntryValue(attributeName.name());
                if (value != null) {
                    span.setAttribute(attributeName.name(), value);
                }
            }
        }
        final String flowCorrelationId = getFlowCorrelationId();
        if (!StringUtil.isNullOrEmpty(flowCorrelationId)) {
            span.setAttribute(AttributeName.correlation_id.name(), flowCorrelationId);
        }
        return span;
    }

    /**
     * Add a JavaScript to be executed in onPageStarted.
     * The script will be executed only for URLs that are allowed by {@link PasskeyOriginRulesManager}.
     * @param script JavaScript code to be executed.
     */
    public void addPasskeyRegistrationJsScript(@NonNull final String script) {
        this.mPasskeyRegistrationScript = script;
    }

    /**
     * Best-effort onboarding telemetry hook: records a step on the attached recorder
     * if one is present. No-op when no recorder has been attached. Never throws.
     */
    private void recordOnboardingStep(@NonNull final String stepId) {
        final OnboardingTelemetryRecorder recorder = mOnboardingTelemetryRecorder;
        if (recorder == null) {
            return;
        }
        try {
            recorder.addStep(stepId);
        } catch (final Throwable t) {
            Logger.warn(TAG, "Onboarding telemetry: failed to record step " + stepId + ": " + t.getMessage());
        }
    }

    /**
     * Best-effort onboarding telemetry hook: records the host of the most recently loaded
     * page on the attached recorder. No-op when no recorder is attached or the URL has no
     * extractable host. Never throws.
     */
    private void recordLastLoadedDomain(@NonNull final String url) {
        final OnboardingTelemetryRecorder recorder = mOnboardingTelemetryRecorder;
        if (recorder == null || url.isEmpty()) {
            return;
        }
        try {
            final String host = Uri.parse(url).getHost();
            if (host != null && !host.isEmpty()) {
                recorder.setLastLoadedDomain(host);
            } else {
                Logger.verbose(TAG, "Onboarding telemetry: no host extracted from URL");
            }
        } catch (final Throwable t) {
            Logger.warn(TAG, "Onboarding telemetry: failed to record last loaded domain: " + t.getMessage());
        }
    }
}
