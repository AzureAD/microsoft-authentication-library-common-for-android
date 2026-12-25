package com.microsoft.identity.common.java.opentelemetry;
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

public enum SpanName {
    AcquirePrtUsingBrt,
    AcquireTokenInteractive,
    /** One compliance routing/remediation attempt under authorization; not token-success latency. */
    ComplianceRemediation,
    AcquireTokenSilent,
    SetScopeForDMAgentForFoci,
    GetAccounts,
    FociCallerAccessDecision,
    RemoveAccount,
    WorkplaceJoin,
    ATIInteractively,
    ATISilently,
    WorkplaceLeave,
    DeviceState,
    CertBasedAuth,
    MSAL_PerformIpcStrategy,
    DeviceRegistrationApi,
    DeviceRegistrationIpc,
    WorkplaceJoinApi,
    AcquireTokenDcf,
    AcquireTokenDcfAuthRequest,
    AcquireTokenDcfFetchToken,
    EncryptionManager,
    Passthrough,
    BrokerOperationRequestDispatcher,
    BrokerDiscoveryManagerPerformDiscoveryProcess,
    Fido,
    BrokerAccountServiceRemoveAccounts,
    AcquirePrtUsingTransferToken,
    AcquireTransferTokenUsingPrt,
    SaveTransferTokenToBlockstore,
    GetBackedUpMsaAccounts,
    RefreshTransferToken,
    IsLtwPreInstalled,
    DeleteTransferToken,
    RestoreMsaAccounts,
    OnUpgradeReceiver,
    UpgradeDeviceRegistration,
    RemoveBrokerAccount,
    ProcessNonceFromEstsRedirect,
    DataStoreCorruptionException,
    KeyPairGeneration,
    ProcessCrossCloudRedirect,
    SwitchBrowserResume,
    SwitchBrowserProcess,
    WrappedKeyAlgorithmIdentifier,
    ProcessWebCpRedirects,
    ProcessDeviceCaRequest,
    ProvisionResourceAccount,
    ProcessWebsiteRequest,
    GetAllSsoTokens,
    PersistToStorageAsync,
    ProcessWebCpEnrollmentRedirect,
    ProcessWebCpAuthorizeUrlRedirect,
    ProcessOpenIdVcRequest,
    PasskeyWebListener,
    InstallCertOnWpj,

    /**
     * Span name for a launch of the broker's exported {@code InstallCertActivity}, covering caller
     * validation through to the terminal outcome. Distinct from {@link #InstallCertOnWpj}, which
     * covers the DRS request that installs the certificate rather than the activity that hosts it.
     */
    InstallCertActivity,

    /**
     * Span name for caller attribution at the legacy install-certificate deep-link route.
     */
    InstallCertDeepLinkActivity,

    /**
     * Span name for fetching initial ECS flight configurations.
     */
    EcsFlightsFetchConfigs,
    DevicePopMintSignedAccessToken,
    /**
     * Span name for DRS (Device Registration Service) nonce request operations.
     */
    DRSNonceRequest,
    /**
     * DRS endpoint discovery, including the HTTP request and metadata deserialization.
     */
    DRSDiscoveryRequest,
    /**
     * Span name for Device POP crypto operations.
     */
    DevicePopCryptoOperation,
    /**
     * Span name for web apps API execute requests.
     */
    ExecuteWebAppsRequest,
    /**
     * Span name for the Browser SSO header generation operation.
     */
    GetBrowserSsoHeaders,
    /**
     * Span name for secret key generation operations.
     */
    SecretKeyGeneration,
    /**
     * Span name for secret key retrieval operations.
     */
    SecretKeyRetrieval,
    /**
     * Span name for WebView target="_blank" navigation interception.
     */
    WebViewTargetBlankNavigation,
    /**
     * Span name for WebView file upload (onShowFileChooser) operations.
     */
    WebViewFileUpload,
    /**
     * Span name for a WebView camera permission request (e.g. QR + PIN scanning).
     */
    CameraPermissionRequest,
    /**
     * Span name for switching browser flow operations.
     */
    SwitchBrowserFlow,

    /**
     * Span name for the battery optimization exemption prompt.
     */
    BatteryOptimizationExemption,

    /**
     * Span name for rendering the request-origin row in the HTTP authentication dialog. Emitted only
     * when the {@code EnableHttpAuthOriginDisplay} flight is on; used to confirm the flighted path is
     * executing successfully in dashboards after the flight is ramped.
     */
    HttpAuthOriginDisplay,

    /**
     * Span name for processing a PKeyAuth challenge delivered via a WebView redirect
     * ({@code urn:http-auth:PKeyAuth}). Wraps SubmitUrl origin validation so its telemetry — whether
     * the challenge arrived on the main frame, where the challenging origin was derived from, and the
     * origin-validation verdict — attaches to a real recording span instead of the non-recording
     * default span. Emitted only when the {@code EnablePKeyAuthSubmitUrlOriginValidation} flight is
     * on (AB#3706623).
     */
    ProcessPKeyAuthChallenge,

    /** Native PassKey endpoint-policy evaluation, not provider or authentication outcome. */
    ProcessPasskeyEndpointPolicy,

    /**
     * Span name for original-caller assessment during legacy broker account enumeration.
     */
    LegacyBrokerUsersCallerEvaluation,

    /**
     * Broker Auth UX bridge lifetime guardrails, not authentication outcome or latency.
     */
    AuthUxBridge,

    /**
     * Span name for client-side active broker discovery invocations in {@code BrokerDiscoveryClient}
     * (covering in-memory cache, persistent cache, IPC query, AccountManager backoff/fallback, and
     * forced rediscovery). Emitted only when {@code EnableBrokerDiscoveryLatencyTelemetry} is
     * enabled.
     */
    BrokerDiscoveryClientGetActiveBroker,

    /**
     * Span name for broker-side cache hit or AccountManager-backoff short-circuit paths in
     * {@code BrokerDiscoveryManager#getActiveBroker}. Distinct from
     * {@link #BrokerDiscoveryManagerPerformDiscoveryProcess}, which covers full broker discovery
     * elections. Emitted only when {@code EnableBrokerDiscoveryLatencyTelemetry} is enabled.
     */
    BrokerDiscoveryManagerGetActiveBroker
}
