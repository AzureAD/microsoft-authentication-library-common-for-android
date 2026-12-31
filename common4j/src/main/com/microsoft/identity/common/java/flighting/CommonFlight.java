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

package com.microsoft.identity.common.java.flighting;

import static com.microsoft.identity.common.java.commands.SilentTokenCommand.ACQUIRE_TOKEN_SILENT_DEFAULT_TIMEOUT_MILLISECONDS;
import static com.microsoft.identity.common.java.net.UrlConnectionHttpClient.DEFAULT_CONNECT_TIME_OUT_MS;
import static com.microsoft.identity.common.java.net.UrlConnectionHttpClient.DEFAULT_READ_TIME_OUT_MS;

import lombok.NonNull;

/**
 * List of Active Common flights.
 * <p>
 * {@link CommonFlightsManager} is initialized by the broker only, so in an MSAL or OneAuth app
 * process these resolve to the compile-time defaults below and no ECS entry can change them. Code
 * running in the app process should take the decision from the host SDK instead.
 */
public enum CommonFlight implements IFlightConfig {
    /**
     * Allows registered Island production browser identities to request Browser SSO headers.
     * Disabled by default; the Broker Browser SSO entry point also requires its global SSO flight.
     */
    @FlightMeta(
            owner = "shjameel",
            type = FlagType.RELEASE)
    ENABLE_ISLAND_BROWSER_SSO("EnableIslandBrowserSso", false),

    /**
     * Allows registered Samsung Internet Browser signing identities to request Browser SSO headers.
     * Disabled by default; the Broker Browser SSO entry point also requires its global SSO flight.
     */
    @FlightMeta(
            owner = "shjameel",
            type = FlagType.RELEASE)
    ENABLE_SAMSUNG_BROWSER_SSO("EnableSamsungBrowserSso", false),

    /**
     * Flight to control whether or not to use Network capability for performing network check.
     */
    @FlightMeta(
            owner = "androididentity",
            type = FlagType.RELEASE)
    USE_NETWORK_CAPABILITY_FOR_NETWORK_CHECK("UseNetworkCapabilityForNetworkCheck", false),
    /**
     * Flight to control whether to expose the CCS (CachedCredService) request sequence in TokenResponse.
     * This flight is default-on 
     */
    @FlightMeta(
            owner = "androididentity",
            type = FlagType.RELEASE)
    EXPOSE_CCS_REQUEST_SEQUENCE_IN_TOKENRESPONSE("ExposeCcsRequestSequenceInTokenResponse", true),

    /**
     * Flight to control the timeout duration for Acquire Token Silent Calls
     * The default value is set to ACQUIRE_TOKEN_SILENT_DEFAULT_TIMEOUT_MILLISECONDS.
     */
    @FlightMeta(
            owner = "melissaahn",
            type = FlagType.CONFIG)
    ACQUIRE_TOKEN_SILENT_TIMEOUT_MILLISECONDS("AcquireTokenSilentTimeoutMilliSeconds", ACQUIRE_TOKEN_SILENT_DEFAULT_TIMEOUT_MILLISECONDS),

    /**
     * Flight to enable passkey registration feature.
     */
    @FlightMeta(
            owner = "pedroro",
            type = FlagType.RELEASE)
    ENABLE_PASSKEY_REGISTRATION("EnablePasskeyRegistration", true),

    /**
     * Flight to control the timeout duration for UrlConnection connect timeout.
     */
    @FlightMeta(
            owner = "melissaahn",
            type = FlagType.CONFIG)
    URL_CONNECTION_CONNECT_TIME_OUT("UrlConnectionConnectTimeOut", DEFAULT_CONNECT_TIME_OUT_MS),

    /**
     * Flight to control the timeout duration for UrlConnection read timeout.
     */
    @FlightMeta(
            owner = "rapong",
            type = FlagType.CONFIG)
    URL_CONNECTION_READ_TIME_OUT("UrlConnectionReadTimeOut", DEFAULT_READ_TIME_OUT_MS),

    /**
     * Flight to disable the network connectivity check.
     */
    @FlightMeta(
            owner = "rapong",
            type = FlagType.KILL_SWITCH)
    DISABLE_NETWORK_CONNECTIVITY_CHECK("DisableNetworkConnectivityCheck", true),

    /**
     * Flight to stop returning AAD RT back to calling apps.
     */
    @FlightMeta(
            owner = "melissaahn",
            type = FlagType.RELEASE)
    STOP_RETURNING_AAD_RT_BACK_TO_CALLING_APP("StopReturningAadRtBackToCallingApp", false),

    /**
     * Flight to enable the legacy FIDO security key additional logic. Default is true for common.
     */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.RELEASE)
    ENABLE_LEGACY_FIDO_SECURITY_KEY_LOGIC("EnableLegacyFidoSecurityKeyLogic", true),

    /**
     * Flight to enable the re-attachment of new PRT header logic. Default is true.
     */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.RELEASE)
    ENABLE_ATTACH_NEW_PRT_HEADER_WHEN_NONCE_EXPIRED("EnableAttachNewPrtHeaderWhenNonceExpired", true),

    /**
     * Flight to enable the new key generation spec for wrap key using PURPOSE_WRAP_KEY in key gen spec. Default is true.
     * This is applicable for API >= 28
     */
    @FlightMeta(
            owner = "mchand",
            type = FlagType.RELEASE)
    ENABLE_NEW_KEY_GEN_SPEC_FOR_WRAP_WITH_PURPOSE_WRAP_KEY("EnableNewKeyGenSpecForWrapWithPurposeWrapKey", true),

    /**
     * Flight to enable the attachment of PRT header in cross cloud requests. Default is true.
     */
    @FlightMeta(
            owner = "pedroro",
            type = FlagType.RELEASE)
    ENABLE_ATTACH_PRT_HEADER_WHEN_CROSS_CLOUD("EnableAttachPrtHeaderWhenCrossCloud", true),

    /**
     * Flight to make the state parameter required for the switch browser protocol. Overridden in Broker (default: false).
     */
    @FlightMeta(
            owner = "mchand",
            type = FlagType.KILL_SWITCH)
    SWITCH_BROWSER_PROTOCOL_REQUIRES_STATE("SwitchBrowserProtocolRequiresState", true),

    /** Flight to enable the new key generation without PURPOSE_WRAP_KEY. Default is true.
     * This is applicable for API >= 23
     */
    @FlightMeta(
            owner = "fadidurah",
            type = FlagType.RELEASE)
    ENABLE_NEW_KEY_GEN_SPEC_FOR_WRAP_WITHOUT_PURPOSE_WRAP_KEY("EnableNewKeyGenSpecForWrapWithoutPurposeWrapKey", true),

    /**
     * Flight to enable exposing the JavaScript API for AuthUx requests
     */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.KILL_SWITCH)
    ENABLE_JS_API_FOR_AUTHUX("EnableJsApiForAuthUx", true),

    /**
     * Enables WebMessageListener transport for eligible Broker Auth UX requests.
     * Defaults to the managed JavaScript-interface transport. ENABLE_JS_API_FOR_AUTHUX remains
     * the independent bridge master gate.
     */
    @FlightMeta(
            owner = "prsaminathan",
            type = FlagType.RELEASE)
    ENABLE_AUTHUX_WEB_MESSAGE_LISTENER_TRANSPORT("EnableAuthUxWebMessageListenerTransport", false),

    /**
     * Flight to enable the new KEK algorithm for encryption/decryption of keys.
     */
    @FlightMeta(
            owner = "pedroro",
            type = FlagType.RELEASE)
    ENABLE_OAEP_WITH_SHA_AND_MGF1_PADDING("EnableOAEPWithSHAAndMGF1Padding", true),

    /**
     * Flight to enable the new KEK algorithm for encryption/decryption of keys.
     */
    @FlightMeta(
            owner = "pedroro",
            type = FlagType.RELEASE)
    ENABLE_KEYSTORE_BACKED_SECRET_KEY_PROVIDER("EnableKeyStoreBackedSecretKeyProvider", true),

    /**
     * Flight to control the WrappedSecretKey serializer version
     */
    @FlightMeta(
            owner = "pedroro",
            type = FlagType.CONFIG)
    WRAPPED_SECRET_KEY_SERIALIZER_VERSION("WrappedSecretKeySerializerVersion", 1),

    /**
     * Flight to enable the Web CP in WebView.
     */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.RELEASE)
    ENABLE_WEB_CP_IN_WEBVIEW("EnableWebCpInWebView", false),

    /**
     * Flight to withhold the original request headers from Device-CA loads so credentials are
     * forwarded only by the validated WebCP authorize path. This is disabled by default for
     * gradual rollout; an explicit {@code true} value enables authorize-only forwarding.
     */
    @FlightMeta(
            owner = "prsaminathan",
            type = FlagType.RELEASE)
    ENABLE_DEVICE_CA_AUTHORIZE_ONLY_CREDENTIAL_FORWARDING(
            "EnableDeviceCaAuthorizeOnlyCredentialForwarding",
            false),

    /**
     * Flight to enable the Playstore URL launch for broker apps.
     */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.RELEASE)
    ENABLE_PLAYSTORE_URL_LAUNCH("EnablePlaystoreUrlLaunch", false),

    /** Enables broker-install intent validation by default, with legacy behavior when disabled. */
    @FlightMeta(
            owner = "mchand",
            type = FlagType.KILL_SWITCH)
    ENABLE_BROKER_INSTALL_INTENT_VALIDATION("EnableBrokerInstallIntentValidation", true),

    /** Flight to enable native Device-CA handoff to the device management app. Default is true. */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.KILL_SWITCH,
            premortem = "docs/premortem/ENABLE_NATIVE_DEVICE_CA_MANAGEMENT_APP_HANDOFF-Premortem.md")
    ENABLE_NATIVE_DEVICE_CA_MANAGEMENT_APP_HANDOFF(
            "EnableNativeDeviceCaManagementAppHandoff",
            true),

    /** Enables return from compliance remediation to pending Broker authorization. */
    @FlightMeta(
            owner = "prsaminathan",
            type = FlagType.RELEASE,
            premortem = "docs/premortem/ENABLE_COMPLIANCE_REMEDIATION_RETURN-Premortem.md")
    ENABLE_COMPLIANCE_REMEDIATION_RETURN("EnableComplianceRemediationReturn", false),

    /** Enables msauth compliance remediation return when the master flight is enabled. */
    @FlightMeta(
            owner = "prsaminathan",
            type = FlagType.RELEASE,
            premortem = "docs/premortem/ENABLE_COMPLIANCE_REMEDIATION_RETURN-Premortem.md")
    ENABLE_MSAUTH_COMPLIANCE_REMEDIATION_RETURN(
            "EnableMsauthComplianceRemediationReturn",
            false),

    /**
     * Flight to enable the WebView flow to not cancel and preserve WebView flow on SSL errors.
     * The web resource running into SSL will itself not be loaded.
     */
    @FlightMeta(
            owner = "mchand",
            type = FlagType.KILL_SWITCH)
    SHOULD_PRESERVE_WEBVIEW_FLOW_ON_SSL_ERROR("ShouldPreserveWebViewFlowOnSslError", true),

    /**
     * Flight to enable adding username field in broker request for UiRequiredException from broker.
     */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.RELEASE)
    ADD_USERNAME_IN_UI_REQUIRED_EXCEPTION_BROKER_RESULT("AddUsernameInUiRequiredExceptionBrokerResult", true),

    /**
     * Flight to control the timeout to wait for tenant based flight in WebCP.
     */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.CONFIG)
    WEB_CP_WAIT_TIMEOUT_FOR_FLIGHTS("WebCpWaitTimeoutForFlights", 3000),

    /**
     * Flight to enable WebView security settings to prevent unauthorized access.
     */
    @FlightMeta(
            owner = "siddhijain",
            type = FlagType.KILL_SWITCH)
    ENABLE_WEBVIEW_SECURITY_SETTINGS("EnableWebViewSecuritySettings", false),

    /**
     * Flight to enable OpenID issuer validation code which validates issuer against the open id well known
     * config endpoint and only reports the failure result.
     */
    @FlightMeta(
            owner = "siddhijain",
            type = FlagType.RELEASE)
    ENABLE_OPENID_ISSUER_VALIDATION_REPORTING("EnableOpenIdIssuerValidationReporting", true),

    /**
     * Flight to disable Web Apps API.
     */
    @FlightMeta(
            owner = "melissaahn",
            type = FlagType.KILL_SWITCH)
    DISABLE_WEB_APPS_API("DisableWebAppsApi", false),

    /**
     * Flight controlling silent-caller validation: when enabled, a silent broker token
     * request whose self-reported caller package is not owned by the kernel-attested calling uid
     * ({@code Binder.getCallingUid()}) fails the platform check with {@code unknown_caller}
     * (AB#3687466). Broker ATS admission returns an {@code ArgumentException} for that failure.
     * Broker applies this gate when admitting the original request, before local execution or
     * passthrough. Disabled by default while rolling out; redirect validation still runs.
     * Token command parameter validation does not repeat this caller check.
     */
    @FlightMeta(
            owner = "pedroro",
            type = FlagType.RELEASE)
    VALIDATE_SILENT_CALLER("ValidateSilentCaller", false),

    /**
     * Flight to control whether or not to use in memory cache for accounts and credentials.
     */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.RELEASE)
    USE_IN_MEMORY_CACHE_FOR_ACCOUNTS_AND_CREDENTIALS("UseInMemoryCacheForAccountsAndCredentials", false),

    /**
     * Flight to disable the unnecessary crypto operation purposes in device pop manager like encrypt, decrypt and wrap.
     */
    @FlightMeta(
            owner = "melissaahn",
            type = FlagType.RELEASE)
    DISABLE_UNNECESSARY_CRYPTO_PURPOSES_FROM_DEVICE_POP_MANAGER ("DisableUnnecessaryCryptoPurposesFromDevicePopManager", false),

    /**
     * Flight to re-enable validating signing certificate chain for broker validation
     * We want to disable the check by default but have the ability to bring it back just in case.
     */
    @FlightMeta(
            owner = "siddhijain",
            type = FlagType.KILL_SWITCH)
    RE_ENABLE_VALIDATE_SIGNING_CERT_CHAIN_BROKER_APPS("ReEnableValidateSigningCertChainBrokerApps", false),

    /**
     * Flight to enable increased thread pool size for silent requests.
     * When true, uses 12 threads. When false, uses legacy 5 threads.
     */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.KILL_SWITCH)
    USE_INCREASED_DEFAULT_SILENT_REQUEST_THREAD_POOL_SIZE("UseIncreasedSilentRequestThreadPoolSize", false),
    
    /**
     * Flight to enable multiple window support in WebView, which allows target="_blank" links
     * to be intercepted via onCreateWindow and opened in an external browser.
     * Defaults off for brokerless consumers; BrokerFlight supplies the broker default.
     */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.RELEASE)
    ENABLE_WEBVIEW_MULTIPLE_WINDOWS("EnableWebViewMultipleWindows", false),

    /**
     * Flight to enable external-browser routing for marked URLs in brokered and brokerless WebViews.
     */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.KILL_SWITCH,
            premortem = "docs/premortem/ENABLE_BROKER_WEBVIEW_EXTERNAL_BROWSER_REDIRECT-Premortem.md")
    ENABLE_BROKER_WEBVIEW_EXTERNAL_BROWSER_REDIRECT(
            "EnableBrokerWebViewExternalBrowserRedirect",
            true),

    /**
     * Flight to enable file upload support in the embedded WebView.
     * When enabled, the WebView will handle file chooser requests from web pages.
     */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.RELEASE)
    ENABLE_WEBVIEW_FILE_UPLOAD("EnableWebViewFileUpload", false),

    /**
     * Flight to enable open-id vc redirect handling in webview.
     */
    @FlightMeta(
            owner = "siddhijain",
            type = FlagType.RELEASE)
    ENABLE_OPEN_ID_VC_REDIRECT("EnableOpenIdVcRedirect", true),

    /**
     * Flight to enable the OpenID-VC return-to-caller PendingIntent. When enabled, the openid-vc
     * launch intent handed to Microsoft Authenticator carries a return PendingIntent that brings
     * the caller's task back to the foreground after the VID flow completes. When disabled, the
     * pre-existing behavior applies: the openid-vc handler is launched without a return PendingIntent.
     */
    @FlightMeta(
            owner = "somalaya",
            type = FlagType.RELEASE)
    ENABLE_OPEN_ID_VC_RETURN_TO_CALLER("EnableOpenIdVcReturnToCaller", true),

    /**
     * Flight to enable sovereign cloud instance discovery routing.
     * When enabled, discovery requests for known sovereign cloud hosts are routed
     * through host of passed in authority if part of known cloud list.
     * Turn off to fall back to global-only discovery, previous behavior.
     */
    @FlightMeta(
            owner = "mchand",
            type = FlagType.KILL_SWITCH)
    ENABLE_SOVEREIGN_CLOUD_INSTANCE_DISCOVERY("EnableSovereignCloudInstanceDiscovery", true),

    /** Validates cloud-specific token endpoints using trusted cloud metadata. */
    @FlightMeta(
            owner = "cesaracosta",
            type = FlagType.KILL_SWITCH,
            premortem = "docs/premortem/VALIDATE_CLOUD_TOKEN_ENDPOINT-Premortem.md")
    VALIDATE_CLOUD_TOKEN_ENDPOINT("ValidateCloudTokenEndpoint", true),

    /**
     * Flight to use getApplicationEnabledSetting() instead of ApplicationInfo.enabled
     * in PackageHelper.isPackageInstalledAndEnabled().
     * This provides a more granular enabled check that distinguishes
     * DISABLED_USER, DISABLED_UNTIL_USED, etc.
     */
    @FlightMeta(
            owner = "fadidurah",
            type = FlagType.RELEASE)
    USE_ENABLED_SETTING_FOR_PACKAGE_CHECK("UseEnabledSettingForPackageCheck", false),

    /**
     * Enables HTTP cancellation on command-level timeout.
     * When true, CommandDispatcher calls CancellationSignal.cancel() on TimeoutException,
     * which disconnects the active HttpURLConnection on the worker thread.
     *
     * Default: false (disabled for safe rollout).
     */
    @FlightMeta(
            owner = "prsaminathan",
            type = FlagType.RELEASE)
    ENABLE_HTTP_CANCELLATION_ON_TIMEOUT("EnableHttpCancellationOnTimeout", false),
    
    /** 
     * Flight to enable server-side client data telemetry from the x-ms-clientdata response
     * header (/token endpoint) and the clientdata redirect query parameter (/authorize endpoint).
     * Enabled by default; can be turned off via ECS if any issues arise in production.
     */
    @FlightMeta(
            owner = "siddhijain",
            type = FlagType.KILL_SWITCH)
    ENABLE_SERVER_CLIENT_DATA_TELEMETRY("EnableServerClientDataTelemetry", true),

    /**
     * Kill switch for strict redirect-URI matching in
     * AzureActiveDirectoryWebViewClient.isRedirectUrl. Default on; turn off via
     * ECS to revert to the historical String#startsWith prefix match
     * (FireWatch c1bf88bd / IcM 31000000624712).
     */
    @FlightMeta(
            owner = "androididentity",
            type = FlagType.KILL_SWITCH)
    ENABLE_STRICT_REDIRECT_URI_MATCHING("EnableStrictRedirectUriMatching", true),

    /**
     * Flight to enable the conservative key generation spec for legacy devices (Android API &lt;= 30).
     * <p>
     * On API &lt;= 30 the hardware keymaster predates Keystore 2.0 and frequently rejects the
     * advanced key generation specs (PURPOSE_WRAP_KEY / SHA-512 / OAEP-MGF1), which causes every
     * key generation attempt to fail and breaks first-time enrollment. When enabled, advanced specs
     * are skipped on API &lt;= 30 in favour of a conservative RSA/PKCS1/SHA-256 spec that legacy
     * keymasters reliably support.
     * <p>
     * Enabled by default; can be turned off via ECS to restore the previous behaviour if needed.
     */
    @FlightMeta(
            owner = "fadidurah",
            type = FlagType.KILL_SWITCH)
    ENABLE_CONSERVATIVE_KEY_GEN_SPEC_FOR_LEGACY_DEVICES("EnableConservativeKeyGenSpecForLegacyDevices", true),

    /**
     * Flight to skip the multiple-app URL scheme validation when running in the broker
     * authentication service process with a valid broker redirect URI.
     * <p>
     * When enabled (default), the check is bypassed for brokered flows (e.g. COBO/COPE/AM API)
     * where a broker app's redirect URI is legitimately handled by multiple installed Microsoft
     * apps. Disable via ECS to force the validation for all flows if needed.
     */
    @FlightMeta(
            owner = "cesaracosta",
            type = FlagType.KILL_SWITCH)
    SKIP_MULTIPLE_APP_VALIDATION_IN_AUTH_SERVICE("SkipMultipleAppValidationInAuthService", true),

    /**
     * Flight to enable request origin display in the HTTP authentication dialog.
     */
    @FlightMeta(
            owner = "shjameel",
            type = FlagType.RELEASE)
    ENABLE_HTTP_AUTH_ORIGIN_DISPLAY("EnableHttpAuthOriginDisplay", false),

    /**
     * Kill switch for validating the redirect target before the PRT credential header
     * ({@code x-ms-RefreshTokenCredential}) is forwarded on an {@code sso_nonce} redirect in
     * {@code NonceRedirectHandler} (CWE-918). When enabled (default), the credential header is
     * stripped unless the target is an HTTPS, validated AAD cloud host; the navigation still
     * proceeds without the credential.
     * Turn off via ECS to revert to the historical behavior of forwarding the header to the
     * redirect target unconditionally (e.g. if instance-discovery ordering causes a legitimate AAD
     * host to be treated as untrusted and silently lose SSO).
     */
    @FlightMeta(
            owner = "shjameel",
            type = FlagType.KILL_SWITCH)
    ENABLE_NONCE_REDIRECT_CREDENTIAL_HEADER_VALIDATION("EnableNonceRedirectCredentialHeaderValidation", true),

    /**
     * Master switch for the CWE-918 / SSRF hardening of a PKeyAuth {@code SubmitUrl} parsed from an
     * untrusted WebView redirect ({@code urn:http-auth:PKeyAuth?...}) (AB#3706623). When enabled
     * (the default) the challenging origin is recorded and derived, the {@code SubmitUrl} is
     * evaluated against it (absolute HTTPS, same scheme/host/port), and the verdict is emitted to
     * telemetry. Whether a rejected verdict actually blocks the challenge is controlled separately by
     * {@link #ENFORCE_PKEYAUTH_SUBMIT_URL_ORIGIN_VALIDATION}: with this flight on but enforcement off
     * the code runs in <em>shadow mode</em> — it measures and reports, but the challenge still
     * proceeds. Turn this flight off via ECS to make the whole feature a true end-to-end no-op (no
     * recording, no origin derivation, no evaluation, no telemetry), reverting to the exact pre-fix
     * behavior.
     * <p>
     * Default is true.
     */
    @FlightMeta(
            owner = "shjameel",
            type = FlagType.KILL_SWITCH,
            premortem = "docs/premortem/ENFORCE_PKEYAUTH_SUBMIT_URL_ORIGIN_VALIDATION-Premortem.md")
    ENABLE_PKEYAUTH_SUBMIT_URL_ORIGIN_VALIDATION("EnablePKeyAuthSubmitUrlOriginValidation", true),

    /**
     * Enforcement switch for PKeyAuth {@code SubmitUrl} same-origin validation (AB#3706623). Gated
     * under {@link #ENABLE_PKEYAUTH_SUBMIT_URL_ORIGIN_VALIDATION}: it takes effect only while the
     * master switch is on. When this flight is enabled a non-{@code ALLOWED} verdict throws and the
     * challenge is abandoned before the device key signs or the response is submitted. When it is
     * disabled (the default) the same evaluation and telemetry run, but a rejected challenge is
     * <em>not</em> blocked — shadow mode — so real-world origin pairs can be measured before
     * enforcement is ramped. This staged rollout exists because a false reject fails the entire
     * authorization request (the {@code handleUrl} catch turns a {@link
     * com.microsoft.identity.common.java.exception.ClientException} into
     * {@code returnError} + {@code stopLoading}), so eSTS/ADFS topologies must be observed first.
     * <p>
     * Default is false.
     */
    @FlightMeta(
            owner = "shjameel",
            type = FlagType.RELEASE,
            premortem = "docs/premortem/ENFORCE_PKEYAUTH_SUBMIT_URL_ORIGIN_VALIDATION-Premortem.md")
    ENFORCE_PKEYAUTH_SUBMIT_URL_ORIGIN_VALIDATION("EnforcePKeyAuthSubmitUrlOriginValidation", false),

    /**
     * Observes native PassKey endpoint policy before provider selection. Default on.
     * When off, skip policy evaluation, telemetry and enforcement entirely.
     */
    @FlightMeta(
            owner = "prsaminathan",
            type = FlagType.KILL_SWITCH,
            premortem = "docs/premortem/PASSKEY_ENDPOINT_POLICY-Premortem.md")
    ENABLE_PASSKEY_ENDPOINT_POLICY_OBSERVATION("EnablePasskeyEndpointPolicyObservation", true),

    /**
     * Rejects unsupported native PassKey endpoints before provider selection. Default off.
     * Only effective while ENABLE_PASSKEY_ENDPOINT_POLICY_OBSERVATION is enabled.
     */
    @FlightMeta(
            owner = "prsaminathan",
            type = FlagType.RELEASE,
            premortem = "docs/premortem/PASSKEY_ENDPOINT_POLICY-Premortem.md")
    ENFORCE_PASSKEY_ENDPOINT_POLICY("EnforcePasskeyEndpointPolicy", false),

    /**
     * Kill switch for omitting refresh token records when serializing account lists into a broker
     * accounts result bundle in {@code MsalBrokerResultAdapter#bundleFromAccounts}. Enabled by
     * default; disable via ECS to restore legacy serialization if needed.
     */
    @FlightMeta(
            owner = "pedroro",
            type = FlagType.KILL_SWITCH,
            premortem = "docs/premortem/OMIT_REFRESH_TOKEN_FROM_BROKER_ACCOUNTS_BUNDLE-Premortem.md")
    OMIT_REFRESH_TOKEN_FROM_BROKER_ACCOUNTS_BUNDLE("OmitRefreshTokenFromBrokerAccountsBundle", true),

    /**
     * Independent default-off master switch for the local Authenticator availability consumer.
     * The selected flow's own decision is also required. Replaces the provisional
     * EnableAuthAppLocalAvailability key; migrate ECS overrides to this exact key.
     */
    @FlightMeta(
            owner = "abhpathak",
            type = FlagType.KILL_SWITCH,
            premortem = "docs/premortem/ENABLE_AUTH_APP_AVAILABILITY_CONSUMER-Premortem.md")
    ENABLE_AUTH_APP_AVAILABILITY_CONSUMER("EnableAuthAppAvailabilityConsumer", false),

    /**
     * TEMPORARY default-off switch for the Authenticator restore-state lookup behind the
     * old-phone guidance shown before an embedded WebView. When off, no Authenticator IPC is
     * performed. Independent of {@link #ENABLE_AUTH_APP_AVAILABILITY_CONSUMER} and of Broker's
     * EnableAuthAppRestoreGuidanceBrokered. Retired when AuthUX PBI 3825572 ships.
     */
    @FlightMeta(
            owner = "abhpathak",
            type = FlagType.RELEASE,
            premortem = "docs/premortem/ENABLE_AUTH_APP_RESTORE_GUIDANCE-Premortem.md")
    ENABLE_AUTH_APP_RESTORE_GUIDANCE("EnableAuthAppRestoreGuidance", false),

    /**
     * Kill switch for the shared destination policy on {@code sso_nonce} redirects in
     * {@code NonceRedirectHandler}. When enabled (default), credential headers are forwarded only to
     * a validated AAD cloud host over HTTPS on the default port (443), with no user info and with
     * {@code java.net.URI} and {@code java.net.URL} agreeing on the destination. Any other target
     * still loads, without credential headers.
     * Turn off via ECS to revert to the previous check, which requires only HTTPS and a validated
     * AAD cloud host. This flight has an effect only while
     * {@link #ENABLE_NONCE_REDIRECT_CREDENTIAL_HEADER_VALIDATION} is enabled.
     */
    @FlightMeta(
            owner = "androididentity",
            type = FlagType.KILL_SWITCH,
            premortem = "docs/premortem/VALIDATE_NONCE_REDIRECT-Premortem.md")
    VALIDATE_NONCE_REDIRECT("ValidateNonceRedirect", true),

    /**
     * Kill switch for the shared destination policy on cross-cloud redirects in
     * {@code ReAttachPrtHeaderHandler}. A redirect is detected as cross-cloud by its validated AAD
     * cloud host. When enabled (default), credential headers are attached only if the destination
     * also uses HTTPS on the default port (443), has no user info, and is read the same way by
     * {@code java.net.URI} and {@code java.net.URL}. Any other cross-cloud destination still loads,
     * without credential headers.
     * Turn off via ECS to revert to the previous behavior of attaching the headers based on the
     * cloud host alone.
     */
    @FlightMeta(
            owner = "androididentity",
            type = FlagType.KILL_SWITCH,
            premortem = "docs/premortem/VALIDATE_CROSS_CLOUD_REDIRECT-Premortem.md")
    VALIDATE_CROSS_CLOUD_REDIRECT("ValidateCrossCloudRedirect", true),

    /**
     * Kill switch for the shared destination policy on the switch-browser action URI in
     * {@code SwitchBrowserUriHelper}. When enabled (default), the action URI must be a validated AAD
     * cloud host over HTTPS on the default port (443), with no user info or fragment, and with
     * {@code java.net.URI} and {@code java.net.URL} agreeing on the destination. Any other action
     * URI fails with {@code ClientException.MALFORMED_URL} before the continuation is built.
     * Turn off via ECS to revert to the previous check, which requires only a parseable URL with a
     * validated AAD cloud host.
     */
    @FlightMeta(
            owner = "androididentity",
            type = FlagType.KILL_SWITCH,
            premortem = "docs/premortem/VALIDATE_SWITCH_BROWSER_ACTION-Premortem.md")
    VALIDATE_SWITCH_BROWSER_ACTION("ValidateSwitchBrowserAction", true);

    private String key;
    private Object defaultValue;
    CommonFlight(@NonNull String key, @NonNull Object defaultValue) {
        this.key = key;
        this.defaultValue = defaultValue;
    }

    @Override
    public String getKey() {
        return this.key;
    }

    @Override
    public Object getDefaultValue() {
        return this.defaultValue;
    }
}
