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
package com.microsoft.identity.common.java.opentelemetry;

/**
 * Names of Open Telemetry Span Attributes we want to capture for broker's Spans.
 * NOTE : Any changes to this enum should also be made in the corresponding enum in Broker.
 */
public enum AttributeName {
    /**
     * Supplied redirect URI. Native caller diagnostics emit only package/certificate-form URIs.
     */
    redirect_uri,

    /**
     * Exact native redirect URI constructed by the platform for the installed caller.
     */
    expected_redirect_uri,

    /**
     * Native comparison result: match, broker_redirect_match, bypassed, missing_redirect, expected_redirect_unavailable,
     * scheme_mismatch, package_component_mismatch, certificate_component_mismatch,
     * unexpected_uri_components, or representation_mismatch. Does not change validation.
     */
    redirect_validation_result,

    /**
     * Whether the supplied URI was omitted from native diagnostics because it was not safe to emit.
     */
    redirect_uri_redacted,

    /**
     * The length of the response body returned from network request.
     */
    response_body_length,
    /**
     * Indicates if the JWT returned by eSTS is a valid JWT.
     */
    jwt_valid,
    /**
     * Indicates the algorithm for the JWE returned by eSTS.
     */
    jwt_alg,

    /**
     * Indicates name of the parent span.
     */
    parent_span_name,

    /**
     * Indicates the controller for crypto operation (in FIPS flows).
     */
    crypto_controller,

    /**
     * Indicates the crypto operation.
     */
    crypto_operation,

    /**
     * Indicates the stack trace from an crypto operation exception.
     */
    crypto_exception_stack_trace,

    /**
     * Indicates the request id value for cached credential service (if used) on server side
     */
    ccs_request_id,

    /**
     * Indicates which CertBasedAuthChallengeHandler was handling the CBA flow.
     */
    cert_based_auth_challenge_handler,

    /**
     * Indicates if PivProvider (part of YubiKit) was already present in the
     * Security static list prior to adding a new PivProvider.
     */
    cert_based_auth_existing_piv_provider_present,

    /**
     * Indicates which CBA flow the user intended to select.
     */
    cert_based_auth_user_choice,

    /**
     * Indicates the public key algorithm type of the selected certificate.
     */
    cert_based_auth_public_key_algo_type,

    /**
     * The type of the error. Generally the class name of an exception.
     */
    error_type,

    /**
     * An error code.
     */
    error_code,

    /**
     * The IPC strategy being used.
     */
    ipc_strategy,

    /**
     * The API ID of an MSAL PCA method.
     */
    public_api_id,

    /**
     * The name of the controller being used to process the request.
     */
    controller_name,

    /**
     * The name of the application making the request.
     */
    application_name,

    /**
     * The preferred authentication method requested by the caller (e.g. "qrpin" for QR + PIN,
     * "none" when unset), taken from the interactive request parameters.
     */
    preferred_auth_method,

    /**
     * The decision path taken for a WebView camera permission request. One of:
     * "qrpin_silent_grant", "qrpin_rationale", "qrpin_os_prompt",
     * "default_silent_grant", "default_os_prompt".
     */
    camera_permission_flow,

    /**
     * Whether the device has any camera hardware (FEATURE_CAMERA_ANY). Recorded on the camera
     * permission span; does not affect handling.
     */
    has_camera_hardware,

    /**
     * Outcome of a WebView camera permission request: "granted" or "denied" (OK),
     * "superseded", "error", or "abandoned" (ERROR).
     */
    camera_permission_result,

    /**
     * Outcome of a WebView file upload request: "selected", "cancelled", or "no_data" (OK);
     * "launch_error", "superseded", or "abandoned" (ERROR).
     */
    webview_file_upload_result,

    /**
     * Privacy-safe bucket for the number of files returned by the system picker:
     * "0", "1", "2-5", or "6+".
     */
    webview_file_upload_file_count_bucket,

    /**
     * The correlation id sent from client app
     */
    correlation_id,

    /**
     * The correlation id sent from client app.
     * This is a second attribute name to denote EUDB compliance.
     * We will only emit this value when we have a tenant id, or when we are in unauthenticated scenarios.
     */
    correlation_id_v2,

    /**
     * Indicates if token was return from token cache
     */
    is_serviced_from_cache,

    /**
     * The message accompanying an Exception.
     */
    error_message,

    /**
     * Indicates if device id claims were requested
     */
    is_device_id_claims_requested,

    /**
     * The content type of the response returned by eSTS for the request.
     */
    response_content_type,

    /**
     * The http status code of the operation.
     */
    http_status_code,

    /**
     * The number of unique cacheable silent requests currently being tracked in the executing command map.
     * This represents deduplicated commands that are either executing or waiting in the thread pool queue.
     */
    num_concurrent_silent_requests,

    /**
     * The number of tasks waiting in the silent request thread pool queue to be executed.
     * This does not include tasks currently being executed by worker threads.
     */
    silent_requests_queue_size,
    /**
     * The size of the silent request executor pool.
     */
    silent_executor_pool_size,

    /**
     * The outcome of cancellation signal processing for a timed-out ATS request.
     * Only emitted when the cancellation flight is enabled and a timeout triggers cancellation.
     */
    cancellation_outcome,

    /**
     * The time (in milliseconds) spent in executing the save method in OAuth2TokenCache.
     */
    elapsed_time_cache_save,

    /**
     * The time (in milliseconds) spent in executing the load method in OAuth2TokenCache.
     */
    elapsed_time_cache_load,

    /**
     * The time (in milliseconds) spent in executing the loadAggregatedAccountData method in OAuth2TokenCache.
     */
    elapsed_time_cache_load_aggregated_account_data,

    /**
     * The time (in milliseconds) spent in executing the loadWithAggregatedAccountData method in OAuth2TokenCache.
     */
    elapsed_time_cache_load_with_aggregated_account_data,

    /**
     * The time (in milliseconds) spent in executing the optimized saveAndLoadAggregatedAccountData method in OAuth2TokenCache.
     */
    elapsed_time_cache_save_and_load_aggregated_account_data,

    /**
     * The time (in milliseconds) spent in executing the deleteAccessTokensWithIntersectingScopes method in MsalOAuth2TokenCache.
     */
    elapsed_time_cache_delete_access_tokens_with_intersecting_scopes,

    /**
     * The time (in milliseconds) spent in executing the removeCredential method in OAuth2TokenCache.
     */
    elapsed_time_cache_remove_credential,

    /**
     * The time (in milliseconds) spent in executing the get account method in OAuth2TokenCache.
     */
    elapsed_time_cache_get_account,

    /**
     * The time (in milliseconds) spent in executing the getAccountWithAggregatedAccountData method in OAuth2TokenCache.
     */
    elapsed_time_cache_get_accounts_with_aggregated_account_data,

    /**
     * The time (in milliseconds) spent in executing the getAccountByLocalAccountId method in OAuth2TokenCache.
     */
    elapsed_time_cache_get_account_by_local_account_id,

    /**
     * The time (in milliseconds) spent in executing the getAccountWithAggregatedAccountDataByLocalAccountId method in OAuth2TokenCache.
     */
    elapsed_time_cache_get_account_with_aggregated_account_data_by_local_account_id,

    /**
     * The time (in milliseconds) spent in executing the getAccounts method in OAuth2TokenCache.
     */
    elapsed_time_cache_get_accounts,

    /**
     * The time (in milliseconds) spent in executing the getAllTenantAccountsForAccountByClientId method in OAuth2TokenCache.
     */
    elapsed_time_cache_get_all_tenant_accounts_for_account_by_client_id,

    /**
     * The time (in milliseconds) spent in executing the getIdTokensForAccountRecord method in OAuth2TokenCache.
     */
    elapsed_time_cache_get_id_tokens_for_account_record,

    /**
     * The time (in milliseconds) spent in executing the getAccountByHomeAccountId method in OAuth2TokenCache.
     */
    elapsed_time_cache_get_account_by_home_account_id,

    /**
     * The time (in milliseconds) spent in executing the removeAccount method in OAuth2TokenCache.
     */
    elapsed_time_cache_remove_account,

    /**
     * The time (in milliseconds) spent in executing the clearAll method in OAuth2TokenCache.
     */
    elapsed_time_cache_clear_all,

    /**
     * The time (in milliseconds) spent in executing the getAllClientIds method in OAuth2TokenCache.
     */
    elapsed_time_cache_get_all_client_ids,

    /**
     * The total number of account records in the in-memory cache at the time of the request.
     */
    number_of_accounts_in_cache,

    /**
     * The total number of credential records in the in-memory cache at the time of the request.
     */
    number_of_credentials_in_cache,

    /**
     * The time (in milliseconds) spent on network when acquiring PRT.
     */
    elapsed_time_network_acquire_prt,

    /**
     * The time (in milliseconds) spent on network when acquiring nonce.
     */
    elapsed_time_network_acquire_nonce,

    /**
     * The time (in milliseconds) spent on network when acquiring AT.
     */
    elapsed_time_network_acquire_at,

    /**
     * The broker operation name.
     */
    broker_operation_name,

    /**
     * Fido challenge handler type.
     */
    fido_challenge_handler,

    /**
     * Fido manager type.
     */
    fido_manager,

    /**
     * Indicates the request sequence used by cached credential service (if used) on server side
     */
    ccs_request_sequence,

    /**
     * Indicates names of the backup ipc that might be used in a given flow.
     */
    backup_ipc_used,

    /**
     * Indicates the package name of the app making the request to the broker.
     */
    calling_package_name,

    /**
     * Indicates the requested cloud in the request made to broker.
     */
    requested_cloud_name,

    /**
     * Indicates the prt's home authority.
     */
    home_cloud_name,

    /**
     * Specify the result (or error stack trace) when determining if RT should be returned with AT response.
     */
    stop_returning_rt_result,

    /**
     * Indicates the operation name for Android KeyStore.
     */
    keystore_operation,

    /**
     * Indicates the stack trace from a Android KeyStore operation exception.
     */
    keystore_exception_stack_trace,

    /**
     * Indicates the exception message from a Android KeyStore operation exception.
     */
    keystore_exception_message,

    /**
     * Indicates the error code from a Android KeyStore operation exception.
     */
    keystore_numeric_error_code,

    /**
     * Indicates the new nonce found in the eSTS request.
     */
    is_sso_nonce_found_in_ests_request,

    /**
     * Indicates the new refresh token credential header attached in the eSTS request.
     */
    is_new_refresh_token_cred_header_attached,

    /**
     * Indicates whether the sso_nonce redirect target was a trusted host (HTTPS + validated AAD
     * cloud host) eligible to receive the PRT credential header. Boolean, non-PII (no host emitted).
     */
    nonce_redirect_host_trusted,

    /**
     * Indicates whether the PRT credential header(s) were stripped before loading the sso_nonce
     * redirect because the target was untrusted while validation enforcement was on. Boolean,
     * non-PII.
     */
    nonce_redirect_credential_header_stripped,

    /**
     * Indicates whether the nonce-redirect credential-header validation flight
     * (EnableNonceRedirectCredentialHeaderValidation) was enabled when the redirect was processed.
     * Boolean, non-PII.
     */
    nonce_redirect_validation_flight_enabled,

    /**
     * The time (in milliseconds) spent on generating a keypair.
     */
    elapsed_time_keypair_generation,

    /**
     * Indicates the successful method used to generate a keypair.
     */
    key_pair_gen_successful_method,

    /**
     * Indicates the exception in generating a keypair.
     */
    keypair_gen_exception,

    /**
     * Records the stacktrace for an out-of-memory exception.
     */
    out_of_memory_exception_stacktrace,

    /**
     * Records if current flow is a mam flow.
     */
    is_mam_flow,

    /**
     * Records if current flow is a switch browser protocol.
     */
    is_switch_browser_protocol,

    /**
     * Records the browser package name.
     */
    browser_package_name,

    /**
     * Records the if browser package name supports custom tabs.
     */
    is_custom_tabs_supported,

    /**
     * Records the if the broker handled a switch browser request,
     */
    is_switch_browser_request_handled,

    /**
     * Records the if the broker handled a switch browser resume,
     */
    is_switch_browser_resume_handled,

    /**
     * Records if the Auth Tab was used in the switch browser flow (boolean).
     */
    auth_tab_used,

    /**
     * Records the Android Activity result code returned by the Auth Tab in the switch browser flow (integer).
     */
    auth_tab_result_code,

    /**
     * Records if Auth Tab is supported for the switch browser flow (boolean).
     */
    is_auth_tab_supported,

    /**
     * Records if the Auth Tab fell back to custom tabs in the switch browser flow (boolean).
     */
    auth_tab_fallback_to_custom_tabs,

    /**
     * Records the version of the browser package handling the switch browser flow.
     */
    browser_version,

    /**
     * The tenant id for the home tenant of the account for which PRT is required.
     */
    tenant_id,

    /**
     * Indicates the type of account such as AAD or MSA.
     */
    account_type,

    /**
     * Indicates the broker app that emits the event.
     * The broker is not necessarily the active broker.
     * e.g. An inactive broker app might be invoked during OnUpgrade.
     * (It should be renamed, but that would mess up the dashboard)
     */
    active_broker_package_name,

    /**
     * Indicates the current broker package name processing the request.
     */
    current_broker_package_name,

    /**
     * Records if the webcp is enabled in webview.
     */
    is_webcp_in_webview_enabled,

    /**
     * Records whether authorize-only Device-CA credential forwarding is enabled.
     */
    device_ca_authorize_only_forwarding_enabled,

    /**
     * Records whether the original request headers were withheld from a Device-CA load.
     */
    device_ca_request_headers_skipped,

    /**
     * Indicates whether native Device-CA management-app handoff routing is enabled.
     */
    is_native_device_ca_management_app_handoff_enabled,

    /**
     * Records the management owner detected for Device-CA routing.
     */
    device_ca_management_owner,

    /**
     * Records the terminal Device-CA routing outcome.
     */
    device_ca_routing_outcome,

    /**
     * Records whether Device-CA marker detection fell back to the legacy substring parser.
     */
    device_ca_legacy_marker_parser_fallback_used,

    /**
     * Records whether the package-targeted management-app HTTPS App Link had no handler, launched, or failed.
     */
    device_ca_management_app_link_outcome,

    /**
     * Records whether the generic Device-CA HTTPS fallback had no handler, launched, or failed.
     */
    device_ca_generic_https_launch_outcome,

    /**
     * Records whether the Device-CA URL was accepted by WebView or failed to load.
     */
    device_ca_webview_load_outcome,

    /**
     * Records the if webview received an SSL error and
     * corresponding primary error code.
     */
    web_view_ssl_primary_error_code,

    /**
     * Record action name from Webview JavaScript Payload
     */
    authux_js_action_name,

    /**
     * Record action component from Webview JavaScript Payload
     */
    authux_js_action_component,

    /**
     * Record operation name from Webview JavaScript Payload
     */
    authux_js_operation,

    /**
     * Record the Auth UX server error code forwarded by the {@code log_telemetry} bridge action, so
     * the telemetry path is queryable in android_spans without waiting for the onboarding blob to
     * land.
     *
     * <p>Set only when the telemetry sink consumes an error code. If multiple codes are consumed
     * during a flow, this attribute contains the last consumed code.
     *
     * <p>"Consumed" means the sink took responsibility for the code, which includes deliberately
     * dropping it by its own policy — so this reflects what the page reported and the sink accepted,
     * not necessarily what the onboarding blob ultimately stores. Do not treat it as a mirror of
     * {@code blocking_errors}.
     */
    authux_js_error_code,

    // AuthUxBridge describes one bridge initialization/lifetime, not an authentication request.
    // Its counters include zero and saturate at Long.MAX_VALUE; absent fields are not zero.
    // These names are wire contracts and must match the separately maintained Broker allowlist.

    /**
     * Captured {@code EnableJsApiForAuthUx} decision for an AuthUxBridge span.
     * String: {@code on}, {@code off}, {@code not_evaluated} or {@code lookup_failed}.
     * Observing this value does not reread the flight.
     */
    authux_bridge_flight,

    /**
     * Captured {@code EnableAuthUxWebMessageListenerTransport} decision.
     * String: {@code on}, {@code off}, {@code not_evaluated} or {@code lookup_failed}.
     * The bridge gate can skip this lookup; {@code on} does not guarantee modern installation.
     */
    authux_web_message_listener_flight,

    /**
     * Actual selection. String: {@code web_message_listener}, {@code javascript_interface},
     * {@code disabled} or {@code not_selected}. JavaScript Interface selection may precede
     * installation when the initial URL is ineligible; it is not proof of a usable bridge.
     */
    authux_transport,

    /**
     * Latest selection/setup explanation. String: {@code not_evaluated},
     * {@code javascript_interface_requested}, {@code web_message_listener_prerequisites_not_met},
     * {@code web_message_listener_installed}, {@code bridge_not_enabled},
     * {@code web_message_listener_rolled_back}, {@code web_message_listener_rollback_incomplete}
     * or {@code bridge_setup_failed}. Incomplete rollback disables the bridge. A later setup
     * exception can overwrite a successful rollback reason; {@link #authux_rollback_complete}
     * retains that earlier outcome.
     */
    authux_transport_selection_reason,

    /**
     * Long: initialization exited exceptionally ({@code 1}) or returned normally ({@code 0}).
     * A normal return includes disabled selection, so {@code 1 - authux_setup_failed}
     * measures normal initialization return, not successful transport installation.
     */
    authux_setup_failed,

    /**
     * Long count of installation attempts across both transports: one attempt for combined
     * WebMessageListener and document-start script setup, or one per {@code addJavascriptInterface}
     * call, including later navigation installations. Not a count of individual WebKit calls.
     */
    authux_install_attempts,

    /**
     * Long count of exceptions from the WebMessageListener setup block or an
     * {@code addJavascriptInterface} call, even if subsequent rollback and fallback succeeded.
     * The modern setup block includes post-registration work, not only registration-API calls.
     */
    authux_install_failed,

    /**
     * Long count of failed modern setups that were fully rolled back, permitting fallback.
     * Retained even if subsequent legacy installation fails and changes the selection reason.
     */
    authux_rollback_complete,

    /**
     * Long count of successful {@code addJavascriptInterface} calls, including later navigation
     * installations. Unlike transport selection, this records actual installation.
     */
    authux_legacy_installed,

    /**
     * Long count of physical native callbacks admitted before the observation's finish cutoff,
     * counted once across validation and processing. Does not detect messages that never reached
     * native code. After draining, processed = received - sum of the seven rejected counters,
     * provided all fields are present and no counters saturated.
     */
    authux_received,

    /**
     * Long count of admitted callbacks that reached an already-closed processor. Callbacks arriving
     * after the observation cutoff retain their functional behavior but are not counted here.
     */
    authux_rejected_closed,

    /** Long count of native callbacks rejected by the existing origin or main-frame policy. */
    authux_rejected_origin,

    /** Long count of native callbacks rejected because the WebMessage data type was not a string. */
    authux_rejected_type,

    /**
     * Long count of callbacks classified as missing data, malformed payloads or invalid required
     * telemetry fields. Includes exceptions caught during deserialization, not exceptions from
     * later processing. This classification is not conclusive evidence of a page defect.
     * Contains no payload or raw validation input.
     */
    authux_rejected_malformed,

    /** Long count of parsed callbacks whose action/operation did not match a supported route. */
    authux_rejected_unsupported,

    /** Long count of callbacks whose identified operation was not permitted by request capabilities. */
    authux_rejected_capability,

    /**
     * Long count of callback processing failures outside the other rejection categories, including
     * post-parse exceptions regardless of their type, and escaping errors.
     * Does not establish whether earlier side effects occurred before failure.
     */
    authux_rejected_processing,

    /**
     * Long count of parsed {@code number_matching} messages, excluding {@code log_telemetry}
     * routing precedence. Counted before fallible legacy telemetry writes and capability checks;
     * not proof of a store attempt, accepted parameters, later retrieval or MFA completion.
     */
    authux_number_match_identified,

    /**
     * Long count of deliveries whose applicable in-memory onboarding recorder writes completed.
     * Does not prove final blob delivery, caller receipt or downstream ingestion.
     */
    authux_recorder_written,

    /**
     * Long count of sink deliveries excluded by missing or mismatched host correlation ID.
     * Records only the disposition, never the correlation ID itself.
     */
    authux_recorder_excluded_cid,

    /** Long count of sink deliveries excluded by the existing error-qualification policy. */
    authux_recorder_excluded_policy,

    /** Long count of recorder deliveries for which the blocking-error append did not complete. */
    authux_recorder_failed,

    /**
     * Long count of recorder deliveries whose blocking-error append completed but a subsequent step
     * write failed. The earlier mutation remains; this does not imply rollback or final blob delivery.
     */
    authux_recorder_partial,

    /**
     * Record whether or not the request stored a number match entry.
     */
    stored_number_match_entry,

    /**
     * Records the time (in milliseconds) spent on flight check for webcp.
     */
    web_cp_flight_get_time,

    /**
     * Indicates the OpenID issuer returned in the discovery document.
     */
    openid_issuer,

    /**
     * Indicates the reason for an invalid OpenID issuer.
     */
    openid_issuer_invalid_reason,

    /**
     * Indicates the authority used to make the OpenID configuration request.
     */
    openid_config_request_authority,

    /**
     * Indicates if the request is a redirect to playstore launch from webcp.
     */
    is_redirect_to_playstore_launch_from_webcp,

    /**
     * Records if current flow is in webcp flow.
     */
    is_in_web_cp_flow,

    /**
     * Indicates whether a desync was detected between the in-memory cache and SharedPreferences
     * during removeCredential(). True means the key was found in SharedPreferences
     * (via keySet()) but not in the in-memory map.
     */
    cache_key_in_storage_but_not_in_memory,

    /**
     * Elapsed time (in milliseconds) spent in executing the load() method in BrokerOAuth2TokenCache for in memory cache.
     */
    elapsed_time_in_memory_cache_load,

    /**
     * Passkey operation type (e.g., registration, authentication).
     */
    passkey_operation_type,

    /** Whether both endpoint inventories are configured. Boolean. DataClassification: SystemMetadata. */
    passkey_endpoint_policy_configured,

    /** Original-request endpoint verdict (PasskeyEndpointPolicy.Result). DataClassification: SystemMetadata. */
    passkey_incoming_endpoint_result,

    /** Response endpoint verdict (PasskeyEndpointPolicy.Result). DataClassification: SystemMetadata. */
    passkey_submit_endpoint_result,

    /** AAD_CLOUD, OTHER or UNAVAILABLE; never a host name. DataClassification: SystemMetadata. */
    passkey_incoming_host_class,

    /** AAD_CLOUD, OTHER or UNAVAILABLE; never a host name. DataClassification: SystemMetadata. */
    passkey_submit_host_class,

    /** CREDENTIAL, OTHER or UNAVAILABLE; never a raw path. DataClassification: SystemMetadata. */
    passkey_submit_route_class,

    /** Effective enforcement at admission. Boolean. DataClassification: SystemMetadata. */
    passkey_endpoint_policy_enforced,

    /** ALLOW, WOULD_REJECT or BLOCK. DataClassification: SystemMetadata. */
    passkey_endpoint_policy_action,

    /**
     * Passkey DOM exception name (if any).
     */
    passkey_dom_exception_name,

    /**
     * Origin extracted from the WebAuthn clientDataJSON response.
     */
    passkey_origin,

    /**
     * AAGUID of the authenticator, extracted from the attestation authenticatorData (create flow only).
     */
    passkey_aaguid,

    /**
     *  Elapsed time (in milliseconds) spent in executing the save() method in BrokerOAuth2TokenCache.
     */
    elapsed_time_save_aggregated_account_data,

    /**
     *  Elapsed time (in milliseconds) spent in executing the loadAggregatedAccountData() method in BrokerOAuth2TokenCache.
     */
    elapsed_time_load_aggregated_account_data,

    /**
     * Indicates if account aggregation is skipped during saveTokenResult() call.
     */
    is_account_aggregation_skipped,

    /**
     * Indicates if the redirect URL in webview is opened in browser.
     */
    is_redirect_url_opened_in_browser,

    /**
     * Number of PRT accounts for which SSO token generation succeeded in a Browser SSO request.
     * DataClassification: SystemMetadata.
     */
    browser_sso_success_count,

    /**
     * Number of PRT accounts for which SSO token generation failed in a Browser SSO request.
     * DataClassification: SystemMetadata.
     */
    browser_sso_failure_count,

    /**
     * Indicates the number of retry attempts made in DRS discovery when the retry policy is enabled.
     */
    drs_discovery_retry_number,

    /**
     * Indicates the number of retry attempts made in TLS connection when the retry policy is enabled.
     */
    client_tls_retry_number,

    /** Whether the request is assigned to bounded network retries. SystemMetadata. */
    network_retry_enabled,
    /** Whether the bounded policy started an additional HTTP attempt. SystemMetadata. */
    network_request_retried,
    /** HTTP success of a completed additional attempt; absent otherwise. SystemMetadata. */
    network_retry_succeeded,

    //region KeyPair generation

    /**
     * Describes the keypair generation operation.
     */
    key_pair_gen_description,

    /**
     * Indicates the algorithm used to generate a keypair.
     */
    key_pair_gen_algorithm,

    /**
     * Indicates the encryption paddings used to generate a keypair.
     */
    key_pair_gen_encryption_paddings,

    /**
     * Indicates the history of key generation failures with details of each failed attempt.
     */
    key_pair_gen_failure_history,

    /**
     * The time (in nanoseconds) spent on generating a keypair.
     */
    key_pair_gen_elapsed_time,

    /**
     * Indicates whether the conservative key generation spec for legacy devices (API &lt;= 30)
     * flight is enabled. Used to validate the rollout/effectiveness of the legacy-device fix.
     */
    key_pair_gen_conservative_spec_flight_enabled,

    //endregion

    //region Secret Key Wrapping

    /**
     * Indicates the supported paddings for key pair in the device.
     */
    key_pair_supported_paddings,

    /**
     * Records the prioritized list of cipher specifications used for secret key wrapping/unwrapping.
     */
    available_transformation_list,

    /**
     * Records the full Cipher transformation string (e.g., "AES/GCM/NoPadding").
     */
    elected_cipher_transformation,

    /**
     * Indicates the transformation used for wrapping/unwrapping the secret key.
     */
    secret_key_transformation,

    /**
     * Indicates the algorithm used for wrapping/unwrapping the secret key.
     */
    secret_key_algorithm,

    /**
     * Indicates the wrapped secret key serializer id.
     */
    secret_key_wrapping_serializer_id,

    /**
     * The size (in bits) of the secret key.
     */
    secret_key_size,

    /**
     * The time (in milliseconds) spent on secret key serialization/deserialization.
     */
    secret_key_serialization_duration,

    /**
     * Indicates which check in the secret-key read path triggered a wipe of existing key material
     * (e.g. an unrecoverable load error, or an orphaned wrapped-key file whose keystore key is gone).
     * Legitimate first-time reads (no keystore key and no wrapped-key file) are intentionally not recorded.
     */
    secret_key_wipe_reason,

    /**
     * The actual root cause (simple class name + message) of the exception that caused a secret-key
     * read failure (e.g. "IOException: /data/.../key (No space left on device)"). This is the
     * underlying failure the ClientException wraps, captured unconditionally so the real reason is
     * never lost behind the generic wrapper message, even for deeply nested cause chains.
     */
    secret_key_read_root_cause,

    /**
     * Whether the KeyStore failure that triggered a secret-key wipe is transient (retry may succeed)
     * or permanent. One of TRANSIENT, NOT_TRANSIENT (API 33+, derived from
     * KeyStoreException.isTransientFailure()), API_TOO_OLD (API < 33, cannot be determined), or
     * NOT_KEYSTORE_ERROR (no KeyStoreException in the cause chain).
     */
    keystore_error_transience,

    /**
     * Indicates if an external handler was found to handle the openid-vc:// URI.
     */
    is_openid_vc_handler_found,

    /**
     * Indicates whether a broker-install {@code intent://} request was blocked because its target
     * package was not the allow-listed store. Set on the current WebView-processing span (emitted
     * only when the broker-install intent validation flight is enabled).
     * <p>
     * Note: this attribute name MUST also be added to the {@code AttributeName} enum in the broker
     * repository ({@code identity-authnz-teams/ad-accounts-for-android}). This is functionally
     * required, not just for consistency: the broker's OpenTelemetry exporter drops any attribute
     * whose name does not resolve in broker's own {@code AttributeName} enum, so if this attribute is
     * ever set on a span emitted from the broker process it will be silently discarded until it is
     * mirrored there.
     */
    is_broker_install_intent_blocked,
    
    //endregion

    //region Device Registration IPC Attributes

    /**
     * Indicates the status of content provider IPC strategy for device registration.
     */
    content_provider_status,

    /**
     * Indicates the status of bound service IPC strategy for device registration.
     */
    bound_service_status,

    /**
     * Indicates the status of Legacy Account Manager IPC strategy for device registration.
     */
    legacy_account_manager_status,

    /**
     * Indicates the name of the device registration protocol being executed.
     */
    device_registration_protocol_name,

    //endregion

    //region WebView target=_blank navigation

    /**
     * Indicates which routing path was taken for a target=_blank URL intercepted
     * by onCreateWindow: null_url, no_user_gesture, openid_vc,
     * non_ssl, browser, or browser_fallback.
     */
    target_blank_navigation_route,

    /**
     * The destination host for a target=_blank URL intercepted by onCreateWindow.
     */
    target_blank_navigation_destination_host,

    /**
     * Whether the popup was initiated by a user gesture.
     */
    target_blank_navigation_is_user_gesture,

    /**
     * Latest operation result. Named span events retain each decision's outcome independently;
     * failures use the existing error_type attribute with an exception class only.
     * Dispatch/load acceptance does not confirm destination completion.
     */
    operation_outcome,

    /** Effective flight at admission, shared by the attempt span and its routing event. */
    compliance_remediation_flight_enabled,

    /** Boolean master flight value at attempt admission; absent when not captured. */
    compliance_remediation_master_flight_enabled,

    /** Boolean msauth sub-flight value at admission; absent for browser redirects or when not captured. */
    compliance_remediation_msauth_flight_enabled,

    /** Admitted attempt's redirect format: browser_compliance or msauth_compliance. */
    compliance_remediation_redirect_type,

    /** Attempt's selected route: management_app or website; does not imply remediation success. */
    compliance_remediation_route,

    /** Bounded selection/failure reason, terminal authorization result code, or view/fragment teardown. */
    compliance_remediation_reason,

    /** Normalized companion result: ok, canceled, or other; not an authentication outcome. */
    compliance_remediation_android_result,

    /** Monotonic milliseconds from successful launch dispatch to callback; absent for synchronous return. */
    compliance_remediation_handoff_duration_ms,

    //endregion

    //region x-ms-clientdata server telemetry attributes

    /**
     * The server-side error code returned in the x-ms-clientdata header or clientdata
     * query parameter from eSTS / MSA.
     */
    server_error,

    /**
     * The server-side sub-error code returned in the x-ms-clientdata header or clientdata
     * query parameter from eSTS / MSA.
     */
    server_sub_error,

    /**
     * The cloud instance returned in the x-ms-clientdata header or clientdata query
     * parameter from eSTS / MSA (e.g. "public", "usgov").
     */
    server_cloud_instance,

    /**
     * The caller data boundary returned in the x-ms-clientdata header or clientdata
     * query parameter from eSTS / MSA, indicating the data residency boundary.
     */
    server_caller_data_boundary,

    //endregion

    //region PKeyAuth SubmitUrl same-origin validation (CWE-918 / SSRF, AB#3706623)

    /**
     * The verdict of PKeyAuth {@code SubmitUrl} same-origin validation for a challenge parsed from an
     * untrusted WebView redirect. One of {@code ALLOWED}, {@code REJECTED_BACKSLASH_AUTHORITY},
     * {@code REJECTED_SUBMIT_NOT_HTTPS}, {@code REJECTED_ORIGIN_UNRESOLVABLE}, or
     * {@code REJECTED_ORIGIN_MISMATCH}. Emitted on every evaluated challenge (including {@code
     * ALLOWED}) so shadow-mode rejection rates can be measured before enforcement is ramped. Contains
     * no hostname, URL, nonce, or {@code Context}.
     */
    pkeyauth_submit_url_origin_validation_result,

    /**
     * Whether PKeyAuth {@code SubmitUrl} origin validation was enforcing at evaluation time (i.e. a
     * non-{@code ALLOWED} verdict blocked the challenge). {@code false} means shadow mode: the verdict
     * was measured and reported but the challenge still proceeded.
     */
    pkeyauth_submit_url_origin_validation_enforced,

    /**
     * Whether the PKeyAuth {@code SubmitUrl} host is a validated AAD cloud host (per
     * {@code AzureActiveDirectory.isValidCloudHost}). Answers the cross-origin question without
     * logging the hostname itself. {@code false} when the {@code SubmitUrl} could not be safely
     * parsed (e.g. the backslash parser-differential guard fired) or the host is not a known AAD
     * cloud.
     */
    pkeyauth_submit_host_is_aad_cloud,

    /**
     * Whether the PKeyAuth challenging-origin host is a validated AAD cloud host (per
     * {@code AzureActiveDirectory.isValidCloudHost}). Answers the cross-origin question without
     * logging the hostname itself. {@code false} when the challenging origin could not be resolved or
     * is not a known AAD cloud.
     */
    pkeyauth_challenging_host_is_aad_cloud,

    /**
     * Whether the PKeyAuth challenge that was validated arrived on the WebView main frame. A subframe
     * challenge is validated against the main-frame origin; this flag lets a false-reject of a
     * legitimate cross-origin iframe challenge be distinguished in telemetry before deciding whether
     * to special-case it.
     */
    pkeyauth_challenge_is_main_frame,

    /**
     * Where the PKeyAuth challenging origin came from: {@code recorded} (the last https main-frame
     * URL), {@code webview_url} (a fallback to {@code WebView#getUrl()}), or {@code none} (neither was
     * available).
     */
    pkeyauth_challenging_origin_source,

    //endregion

    //region Active broker discovery latency telemetry

    /**
     * Active broker discovery protocol version resolved during discovery (String, non-PII
     * SystemMetadata). Bounded to numeric protocol versions ({@code "0"}, {@code "1"}, {@code "2"},
     * max 4 ASCII digits) or closed sentinels ({@code "cached"}, {@code "account_manager"},
     * {@code "unresolved"}).
     */
    broker_discovery_protocol_version,

    /**
     * Number of installed, signature-validated broker candidate apps evaluated during active broker
     * discovery (Long, non-negative integer {@code >= 0L}, non-PII SystemMetadata). Zero on cache
     * hit or AccountManager-backoff short-circuit paths.
     */
    broker_discovery_candidate_count,

    /**
     * Total monotonic duration of an active broker discovery invocation in milliseconds (Long,
     * non-negative {@code >= 0L}, computed via {@code System.nanoTime()} from pre-lock / pre-cache
     * entry, non-PII SystemMetadata).
     */
    broker_discovery_duration_ms,

    /**
     * Source path that satisfied or terminated active broker discovery (String, non-PII
     * SystemMetadata). Bounded closed set of static literals: {@code "in_memory_cache"},
     * {@code "cache"}, {@code "ipc_query"}, {@code "force_rediscovery"}, {@code "full_discovery"},
     * {@code "account_manager_backoff"}, or {@code "account_manager_fallback"}.
     */
    broker_data_source,

    //endregion
}
