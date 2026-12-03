//  Copyright (c) Microsoft Corporation.
//  All rights reserved.
//
//  This code is licensed under the MIT License.
//
//  Permission is hereby granted, free of charge, to any person obtaining a copy
//  of this software and associated documentation files(the "Software"), to deal
//  in the Software without restriction, including without limitation the rights
//  to use, copy, modify, merge, publish, distribute, sublicense, and / or sell
//  copies of the Software, and to permit persons to whom the Software is
//  furnished to do so, subject to the following conditions :
//
//  The above copyright notice and this permission notice shall be included in
//  all copies or substantial portions of the Software.
//
//  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
//  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
//  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
//  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
//  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
//  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
//  THE SOFTWARE.
package com.microsoft.identity.common.internal.result;

import static com.microsoft.identity.common.java.AuthenticationConstants.Broker.BROKER_REQUEST_RECEIVED_TIMESTAMP;
import static com.microsoft.identity.common.java.AuthenticationConstants.Broker.BROKER_RESPONSE_GENERATION_TIMESTAMP;
import static com.microsoft.identity.common.java.AuthenticationConstants.Broker.BROKER_SILENT_EXECUTOR_POOL_SIZE;
import static com.microsoft.identity.common.java.AuthenticationConstants.Broker.BROKER_IPC_TELEMETRY;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_ACCOUNTS;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_ACCOUNTS_COMPRESSED;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_ACTIVITY_NAME;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_DEVICE_MODE;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_GENERATE_ALL_SSO_TOKENS_RESULT;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_GENERATE_SHR_RESULT;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_GENERATE_SSO_TOKEN_RESULT;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_PACKAGE_NAME;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_RESULT_V2_COMPRESSED;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_WEBAPPS_GET_CONTRACTS_RESULT;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_WEB_APPS_ERROR_RESULT;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_WEB_APPS_SUCCESSFUL_RESULT;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.BROKER_WEB_APPS_SUCCESSFUL_RESULT_COMPRESSED;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.HELLO_ERROR_CODE;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.HELLO_ERROR_MESSAGE;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.NEGOTIATED_BP_VERSION_KEY;
import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.PREFERRED_AUTH_METHOD_CODE;
import static com.microsoft.identity.common.internal.cache.ActiveBrokerCacheUpdater.ACTIVE_BROKER_PACKAGE_NAME_KEY;
import static com.microsoft.identity.common.internal.util.GzipUtil.compressString;
import static com.microsoft.identity.common.java.exception.ClientException.INVALID_BROKER_BUNDLE;
import static com.microsoft.identity.common.java.util.BrokerProtocolVersionUtil.isFirstVersionOlderOrEqual;

import android.accounts.AccountManager;
import android.content.Intent;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.microsoft.identity.common.adal.internal.AuthenticationConstants;
import com.microsoft.identity.common.adal.internal.util.HashMapExtensions;
import com.microsoft.identity.common.adal.internal.util.JsonExtensions;
import com.microsoft.identity.common.internal.broker.BrokerResult;
import com.microsoft.identity.common.internal.request.AuthenticationSchemeTypeAdapter;
import com.microsoft.identity.common.internal.util.GzipUtil;
import com.microsoft.identity.common.internal.util.WebAppsUtil;
import com.microsoft.identity.common.java.authorities.AzureActiveDirectoryAudience;
import com.microsoft.identity.common.java.broker.BrokerPerformanceMetrics;
import com.microsoft.identity.common.java.broker.telemetry.BrokerIpcTelemetry;
import com.microsoft.identity.common.java.cache.CacheRecord;
import com.microsoft.identity.common.java.cache.ICacheRecord;
import com.microsoft.identity.common.java.controllers.CommandDispatcher;
import com.microsoft.identity.common.java.commands.AcquirePrtSsoTokenBatchResult;
import com.microsoft.identity.common.java.commands.AcquirePrtSsoTokenResult;
import com.microsoft.identity.common.java.commands.webapps.WebAppsAccountItem;
import com.microsoft.identity.common.java.commands.webapps.WebAppsGetTokenSubOperationResponse;
import com.microsoft.identity.common.java.constants.OAuth2ErrorCode;
import com.microsoft.identity.common.java.constants.OAuth2SubErrorCode;
import com.microsoft.identity.common.java.dto.AadDeviceIdRecord;
import com.microsoft.identity.common.java.dto.AccessTokenRecord;
import com.microsoft.identity.common.java.dto.IAccountRecord;
import com.microsoft.identity.common.java.exception.ArgumentException;
import com.microsoft.identity.common.java.exception.BaseException;
import com.microsoft.identity.common.java.exception.ClientException;
import com.microsoft.identity.common.java.exception.ErrorStrings;
import com.microsoft.identity.common.java.exception.IntuneAppProtectionPolicyRequiredException;
import com.microsoft.identity.common.java.exception.ServiceException;
import com.microsoft.identity.common.java.exception.UiRequiredException;
import com.microsoft.identity.common.java.exception.UnsupportedBrokerException;
import com.microsoft.identity.common.java.exception.UserCancelException;
import com.microsoft.identity.common.java.flighting.CommonFlight;
import com.microsoft.identity.common.java.flighting.CommonFlightsManager;
import com.microsoft.identity.common.java.opentelemetry.AttributeName;
import com.microsoft.identity.common.java.opentelemetry.OTelUtility;
import com.microsoft.identity.common.java.opentelemetry.SpanExtension;
import com.microsoft.identity.common.java.opentelemetry.SpanName;
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationResult;
import com.microsoft.identity.common.java.providers.oauth2.AuthorizationResult;
import com.microsoft.identity.common.java.request.SdkType;
import com.microsoft.identity.common.java.result.AcquireTokenResult;
import com.microsoft.identity.common.java.result.GenerateShrResult;
import com.microsoft.identity.common.java.result.ILocalAuthenticationResult;
import com.microsoft.identity.common.java.result.LocalAuthenticationResult;
import com.microsoft.identity.common.java.telemetry.ClientDataInfo;
import com.microsoft.identity.common.java.ui.PreferredAuthMethod;
import com.microsoft.identity.common.java.util.BrokerProtocolVersionUtil;
import com.microsoft.identity.common.java.util.HeaderSerializationUtil;
import com.microsoft.identity.common.java.util.ObjectMapper;
import com.microsoft.identity.common.java.util.SchemaUtil;
import com.microsoft.identity.common.java.util.StringUtil;
import com.microsoft.identity.common.java.util.ThrowableUtil;
import com.microsoft.identity.common.logging.Logger;

import org.json.JSONException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;

/**
 * For Broker: constructs result bundle.
 * For MSAL: unpack result bundle.
 */
public class MsalBrokerResultAdapter implements IBrokerResultAdapter {

    private static final String TAG = MsalBrokerResultAdapter.class.getSimpleName();
    public static final Gson GSON = new Gson();
    private static final Gson BROKER_IPC_TELEMETRY_GSON = new GsonBuilder()
            .registerTypeAdapterFactory(new BrokerIpcTelemetryTypeAdapterFactory())
            .create();

    private static final Long INVALID_TIMESTAMP = -1L;
    private static final String DCF_NOT_SUPPORTED_ERROR = "deviceCodeFlowAuthRequest() not supported in BrokerMsalController";
    private static final String WEBAPPS_ENTRY_IS_NULL_ERROR = "WebApps entry in the bundle is null";

    interface IBooleanCallback {
        boolean getResult();
    }

    private final IBooleanCallback mShouldStopReturningRtWithAadResponseCallback;

    public MsalBrokerResultAdapter() {
        mShouldStopReturningRtWithAadResponseCallback = () -> CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.STOP_RETURNING_AAD_RT_BACK_TO_CALLING_APP);
    }

    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    public MsalBrokerResultAdapter(boolean shouldStopReturningRtWithAadResponse){
        mShouldStopReturningRtWithAadResponseCallback = () -> shouldStopReturningRtWithAadResponse;
    }

    @NonNull
    @Override
    public Bundle bundleFromAuthenticationResult(@NonNull final ILocalAuthenticationResult authenticationResult,
                                                 @Nullable final String negotiatedBrokerProtocolVersion) {
        return bundleFromAuthenticationResult(authenticationResult, null, negotiatedBrokerProtocolVersion);
    }

    /**
     * MSAL-only overload that attaches an onboarding telemetry blob (serialized JSON) to the
     * success-path result bundle. The broker uses this to ship the finalized onboarding blob
     * back to the client on a successful interactive token request. Symmetric with
     * {@link #bundleFromBaseException} which carries the blob via {@link BaseException#getOnboardingBlob()}.
     *
     * @param onboardingBlob The finalized onboarding telemetry blob, or null if none.
     */
    @NonNull
    public Bundle bundleFromAuthenticationResult(@NonNull final ILocalAuthenticationResult authenticationResult,
                                                 @Nullable final String onboardingBlob,
                                                 @Nullable final String negotiatedBrokerProtocolVersion) {
        return bundleFromAuthenticationResult(
                authenticationResult,
                onboardingBlob,
                negotiatedBrokerProtocolVersion,
                null
        );
    }

    /**
     * Creates a success bundle with optional Broker battery optimization context.
     *
     * @param powerOptimizationSettings The freshly measured Broker status, or null when disabled.
     */
    @NonNull
    public Bundle bundleFromAuthenticationResult(
            @NonNull final ILocalAuthenticationResult authenticationResult,
            @Nullable final String onboardingBlob,
            @Nullable final String negotiatedBrokerProtocolVersion,
            @Nullable final String powerOptimizationSettings) {
        final String methodTag = TAG + ":bundleFromAuthenticationResult";
        Logger.info(methodTag, "Constructing result bundle from ILocalAuthenticationResult");

        final Bundle resultBundle = bundleFromBrokerResult(
                buildBrokerResultFromAuthenticationResult(
                        authenticationResult,
                        onboardingBlob,
                        negotiatedBrokerProtocolVersion,
                        powerOptimizationSettings
                ),
                negotiatedBrokerProtocolVersion);
        resultBundle.putBoolean(AuthenticationConstants.Broker.BROKER_REQUEST_V2_SUCCESS, true);

        return resultBundle;
    }

    @NonNull
    @Override
    public Bundle bundleFromAuthenticationResultForWebApps(@NonNull final ILocalAuthenticationResult authenticationResult,
                                                           @Nullable final String negotiatedBrokerProtocolVersion,
                                                           @Nullable final String state) throws BaseException {
        final String methodTag = TAG + ":bundleFromAuthenticationResultForWebApps";
        final String errorMessagePrefix = "Received a successful interactive result, but: ";
        Logger.info(methodTag, "Constructing result bundle from ILocalAuthenticationResult");

        final Bundle resultBundle = new Bundle();

        final String homeAccountId = authenticationResult.getUniqueId();
        String clientInfo = authenticationResult.getAccountRecord().getClientInfo();
        if (StringUtil.isNullOrEmpty(clientInfo)) {
            clientInfo = WebAppsUtil.homeAccountIdToClientInfo(homeAccountId);
            if (StringUtil.isNullOrEmpty(clientInfo)) {
                throw new ClientException(
                        ErrorStrings.UNKNOWN_ERROR,
                        errorMessagePrefix + "clientInfo was not present in result and could not be derived from homeAccountId."
                );
            }
        }
        // Some parameters can be null, so double checking.
        final String expiresOn = WebAppsUtil.requireNotNullOrEmpty(authenticationResult.getAccessTokenRecord().getExpiresOn(), WebAppsGetTokenSubOperationResponse.FIELD_EXPIRES_IN);
        final String idToken = WebAppsUtil.requireNotNullOrEmpty(authenticationResult.getIdToken(), WebAppsGetTokenSubOperationResponse.FIELD_ID_TOKEN);
        // When ESTS makes a lookup mode request, id token is set to "none". We have logic to get the username from the account data storage.
        // However, in the case where we don't find the username in the cache (for whatever reason), we won't block the lookup mode response from being sent back.
        final String rawUsername = authenticationResult.getAccountRecord().getUsername();
        final String username = Objects.equals(rawUsername, SchemaUtil.MISSING_FROM_THE_TOKEN_RESPONSE)
                ? null
                : WebAppsUtil.requireNotNullOrEmpty(rawUsername, WebAppsAccountItem.FIELD_USER_NAME);
        final WebAppsAccountItem accountItem = new WebAppsAccountItem(username, homeAccountId, null);

        final WebAppsGetTokenSubOperationResponse getTokenResponse = new WebAppsGetTokenSubOperationResponse(
                state,
                WebAppsUtil.computeRemainingSeconds(expiresOn),
                null, // TODO (AB#3420725): Once design for MATS properties is finalized, populate this field.
                clientInfo,
                accountItem,
                idToken,
                authenticationResult.getAccessToken(),
                String.join(" ", authenticationResult.getScope())
        );
        final String getTokenJsonString = AuthenticationSchemeTypeAdapter.getGsonInstance().toJson(
                getTokenResponse,
                WebAppsGetTokenSubOperationResponse.class
        );
        if (BrokerProtocolVersionUtil.canCompressBrokerPayloads(negotiatedBrokerProtocolVersion)) {
            try {
                byte[] compressedBytes = compressString(getTokenJsonString);
                Logger.info(methodTag, "GetToken Result, raw payload size:"
                        + getTokenJsonString.getBytes(AuthenticationConstants.CHARSET_UTF8).length + " ,compressed bytes " + compressedBytes.length
                );
                resultBundle.putByteArray(
                        BROKER_WEB_APPS_SUCCESSFUL_RESULT_COMPRESSED,
                        compressedBytes
                );
            } catch (IOException e) {
                Logger.error(methodTag, "Failed to compress GetToken  Result, sending as jsonString ", e);
                resultBundle.putString(
                        BROKER_WEB_APPS_SUCCESSFUL_RESULT,
                        getTokenJsonString
                );
            }
        } else {
            Logger.info(methodTag, "Broker protocol version: " + negotiatedBrokerProtocolVersion +
                    " lower than compression changes, sending as string"
            );
            resultBundle.putString(
                    BROKER_WEB_APPS_SUCCESSFUL_RESULT,
                    getTokenJsonString
            );
        }
        return resultBundle;
    }

    /**
     * Constructs a {@link BrokerResult} object from the given {@link ILocalAuthenticationResult}
     * **/
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    @NonNull
    public BrokerResult buildBrokerResultFromAuthenticationResult
            (@NonNull final ILocalAuthenticationResult authenticationResult,
             @Nullable final String negotiatedBrokerProtocolVersion){
        return buildBrokerResultFromAuthenticationResult(authenticationResult, null, negotiatedBrokerProtocolVersion);
    }

    /**
     * Overload that attaches a serialized onboarding telemetry blob to the resulting
     * {@link BrokerResult}. Used by the broker to ship the finalized onboarding blob
     * back to the client on a successful interactive token request.
     *
     * @param onboardingBlob The finalized onboarding telemetry blob, or null if none.
     */
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    @NonNull
    public BrokerResult buildBrokerResultFromAuthenticationResult
            (@NonNull final ILocalAuthenticationResult authenticationResult,
             @Nullable final String onboardingBlob,
             @Nullable final String negotiatedBrokerProtocolVersion){
        return buildBrokerResultFromAuthenticationResult(
                authenticationResult,
                onboardingBlob,
                negotiatedBrokerProtocolVersion,
                null
        );
    }

    @NonNull
    public BrokerResult buildBrokerResultFromAuthenticationResult
            (@NonNull final ILocalAuthenticationResult authenticationResult,
             @Nullable final String onboardingBlob,
             @Nullable final String negotiatedBrokerProtocolVersion,
             @Nullable final String powerOptimizationSettings){

        final IAccountRecord accountRecord = authenticationResult.getAccountRecord();

        final AccessTokenRecord accessTokenRecord = authenticationResult.getAccessTokenRecord();

        final long expiresOn = Long.parseLong(accessTokenRecord.getExpiresOn());

        // eSTS doesn't return Extended Expires On for MSA accounts (ext_expires_on is an optional
        // field). So using same value here as expires on since we need to send something back to
        // MSAL. It seems we have historically passed this optional field from broker to MSAL,
        // however it seems MSAL just ignores ext_expires_on when creating its own version of
        // Authentication Result.
        final long extendedExpiresOn = accessTokenRecord.getExtendedExpiresOn() == null
                ? expiresOn
                : Long.parseLong(accessTokenRecord.getExtendedExpiresOn());

        final BrokerResult.Builder brokerResultBuilder = new BrokerResult.Builder()
                .tenantProfileRecords(authenticationResult.getCacheRecordWithTenantProfileData())
                .accessToken(authenticationResult.getAccessToken())
                .idToken(authenticationResult.getIdToken())
                .homeAccountId(accountRecord.getHomeAccountId())
                .localAccountId(accountRecord.getLocalAccountId())
                .userName(accountRecord.getUsername())
                .tokenType(accessTokenRecord.getAccessTokenType())
                .clientId(accessTokenRecord.getClientId())
                .familyId(authenticationResult.getFamilyId())
                .scope(accessTokenRecord.getTarget())
                .clientInfo(accountRecord.getClientInfo())
                .authority(accessTokenRecord.getAuthority())
                .environment(accessTokenRecord.getEnvironment())
                .tenantId(authenticationResult.getTenantId())
                .expiresOn(expiresOn)
                .extendedExpiresOn(extendedExpiresOn)
                .cachedAt(Long.parseLong(accessTokenRecord.getCachedAt()))
                .speRing(authenticationResult.getSpeRing())
                .powerOptimizationSettings(powerOptimizationSettings)
                .success(true)
                .servicedFromCache(authenticationResult.isServicedFromCache());

        // Serialize ClientDataInfo as raw pipe-delimited string for IPC transfer.
        // The raw field is populated by ClientDataInfo.fromPipeDelimited(), the only
        // path that populates the parsed fields, so it is safe to ship as-is.
        if (CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_SERVER_CLIENT_DATA_TELEMETRY)
                && authenticationResult instanceof LocalAuthenticationResult) {
            final ClientDataInfo clientDataInfo =
                    ((LocalAuthenticationResult) authenticationResult).getClientDataInfo();
            if (clientDataInfo != null) {
                brokerResultBuilder.clientDataInfoRaw(clientDataInfo.getRaw());
            }
        }

        if (shouldRemoveRefreshTokenFromResult(authenticationResult, negotiatedBrokerProtocolVersion)){
            brokerResultBuilder.tenantProfileRecords(
                    removeRefreshTokenFromCacheRecords(
                            authenticationResult.getCacheRecordWithTenantProfileData()
                    ));
        } else {
            brokerResultBuilder
                    .tenantProfileRecords(authenticationResult.getCacheRecordWithTenantProfileData())
                    .refreshToken(authenticationResult.getRefreshToken())
                    .refreshTokenAge(authenticationResult.getRefreshTokenAge());
        }

        // Onboarding telemetry blob (success path) — carried back to the client adapter
        // which attaches it to AcquireTokenResult. Telemetry-only, never affects auth.
        if (!StringUtil.isNullOrEmpty(onboardingBlob)) {
            brokerResultBuilder.onboardingBlob(onboardingBlob);
        }

        return brokerResultBuilder.build();
    }

    /**
     * The Broker-MSAL protocol version which starts supporting AAD RT removal.
     **/
    public static final String REMOVE_RT_FROM_AAD_RESULT_MSAL_PROTOCOL_VERSION = "16.0";

    /**
     * Remove Refresh token from the given {@link ICacheRecord} list.
     **/
    @Nullable
    private List<ICacheRecord> removeRefreshTokenFromCacheRecords(@Nullable final List<ICacheRecord> originalList){
        if (originalList == null){
            return null;
        }

        final List<ICacheRecord> cacheRecordsWithoutRT = new ArrayList<>(originalList.size());
        for (final ICacheRecord record : originalList) {
            if (record == null || record.getRefreshToken() == null) {
                cacheRecordsWithoutRT.add(record);
            } else {
                cacheRecordsWithoutRT.add(
                        CacheRecord.builder()
                                .account(record.getAccount())
                                .idToken(record.getIdToken())
                                .v1IdToken(record.getV1IdToken())
                                .accessToken(record.getAccessToken())
                                .build()
                );
            }
        }

        return cacheRecordsWithoutRT;
    }

    /**
     * Determine if AAD RT should be removed from the response object.
     **/
    private boolean shouldRemoveRefreshTokenFromResult(@NonNull final ILocalAuthenticationResult result,
                                                      @Nullable final String negotiatedBrokerProtocolVersion){
        final String methodTag = TAG + ":shouldRemoveRefreshTokenFromResult";
        if (mShouldStopReturningRtWithAadResponseCallback.getResult()) {
            // We'll only strip RT if both the client side and broker side supports protocol version 16.
            if (!isFirstVersionOlderOrEqual(REMOVE_RT_FROM_AAD_RESULT_MSAL_PROTOCOL_VERSION, negotiatedBrokerProtocolVersion)) {
                SpanExtension.current().setAttribute(
                        AttributeName.stop_returning_rt_result.name(),
                        "protocol_version_too_low");
                return false;
            }

            try {
                // Remove RT if the result is not MSA... by checking the "local" TenantID (realm).
                // (e.g. For the guest account scenario,
                //       if the account's home tenant is A and it's guested in B...
                //       this value will be B.
                if (!StringUtil.isNullOrEmpty(result.getTenantId())){
                    final boolean resultToReturn = !AzureActiveDirectoryAudience.MSA_MEGA_TENANT_ID.equalsIgnoreCase(result.getTenantId());
                    SpanExtension.current().setAttribute(
                            AttributeName.stop_returning_rt_result.name(),
                            Boolean.toString(resultToReturn)
                    );
                    return resultToReturn;
                }

                // If that's empty... check the authority.
                if (!StringUtil.isNullOrEmpty(result.getAccessTokenRecord().getAuthority())){
                    final boolean resultToReturn = !result.getAccessTokenRecord().getAuthority().contains(AzureActiveDirectoryAudience.MSA_MEGA_TENANT_ID) &&
                            !result.getAccessTokenRecord().getAuthority().contains(AzureActiveDirectoryAudience.CONSUMERS);
                    SpanExtension.current().setAttribute(
                            AttributeName.stop_returning_rt_result.name(),
                            Boolean.toString(resultToReturn)
                    );
                    return resultToReturn;
                }

                // Cannot determine if this is AAD or MSA. Do not strip values.
                SpanExtension.current().setAttribute(
                        AttributeName.stop_returning_rt_result.name(),
                        "cannot_determine_account_type"
                );
                return false;
            } catch (final Throwable t) {
                // Best Effort.
                Logger.error(methodTag, "Failed to determine if RT should be removed", t);
                SpanExtension.current().setAttribute(
                        AttributeName.stop_returning_rt_result.name(),
                        ThrowableUtil.getStackTraceAsString(t)
                );
                return false;
            }
        }

        SpanExtension.current().setAttribute(
                AttributeName.stop_returning_rt_result.name(),
                "feature_disabled"
        );
        return false;
    }

    @NonNull
    @Override
    public Bundle bundleFromBaseException(@NonNull final BaseException exception,
                                          @Nullable final String negotiatedBrokerProtocolVersion) {
        final String methodTag = TAG + ":bundleFromBaseException";
        Logger.info(methodTag, "Constructing result bundle from ClientException");

        final BrokerResult.Builder builder = new BrokerResult.Builder()
                .success(false)
                .errorCode(exception.getErrorCode())
                .subErrorCode(exception.getSubErrorCode())
                .errorMessage(exception.getMessage())
                .exceptionType(exception.getExceptionName())
                .correlationId(exception.getCorrelationId())
                .cliTelemErrorCode(exception.getCliTelemErrorCode())
                .cliTelemSubErrorCode(exception.getCliTelemSubErrorCode())
                .speRing(exception.getSpeRing())
                .refreshTokenAge(exception.getRefreshTokenAge())
                .powerOptimizationSettings(exception.getPowerOptimizationSettings());

        // Serialize ClientDataInfo (server telemetry from x-ms-clientdata) so it
        // survives the broker IPC boundary on error paths.
        if (exception.getClientDataInfo() != null
                && CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_SERVER_CLIENT_DATA_TELEMETRY)) {
            builder.clientDataInfoRaw(exception.getClientDataInfo().getRaw());
        }

        // Serialize onboarding telemetry blob so it survives the broker IPC boundary on
        // error paths — symmetric with the success path which carries the blob on
        // BrokerResult. Telemetry-only — never affects auth logic.
        if (!StringUtil.isNullOrEmpty(exception.getOnboardingBlob())) {
            builder.onboardingBlob(exception.getOnboardingBlob());
        }

        if (exception instanceof ServiceException) {
            final ServiceException serviceException = (ServiceException) exception;
            builder.subErrorCode(serviceException.getSubErrorCode())
                    .httpStatusCode(serviceException.getHttpStatusCode())
                    .httpResponseBody(AuthenticationSchemeTypeAdapter.getGsonInstance().toJson(
                            serviceException.getHttpResponseBody()));

            if (serviceException.getHttpResponseHeaders() != null) {
                builder.httpResponseHeaders(
                        HeaderSerializationUtil.toJson((
                                (ServiceException) exception).getHttpResponseHeaders()
                        ));
            }

            if (serviceException.getHttpResponseBody() != null) {
                builder.httpResponseBody(
                        AuthenticationSchemeTypeAdapter.getGsonInstance().toJson(
                                serviceException.getHttpResponseBody()));
            }
        }

        if (CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.ADD_USERNAME_IN_UI_REQUIRED_EXCEPTION_BROKER_RESULT)
                && exception instanceof UiRequiredException
        ) {
            builder.userName(exception.getUsername());
        }

        if (exception instanceof IntuneAppProtectionPolicyRequiredException) {
            // Record MAM flow in telemetry
            SpanExtension.current().setAttribute(AttributeName.is_mam_flow.name(), true);

            builder.userName(((IntuneAppProtectionPolicyRequiredException) exception).getAccountUpn())
                    .localAccountId(((IntuneAppProtectionPolicyRequiredException) exception).getAccountUserId())
                    .authority(((IntuneAppProtectionPolicyRequiredException) exception).getAuthorityUrl())
                    .tenantId(((IntuneAppProtectionPolicyRequiredException) exception).getTenantId());
        }

        final Bundle resultBundle = bundleFromBrokerResult(builder.build(), negotiatedBrokerProtocolVersion);
        resultBundle.putBoolean(AuthenticationConstants.Broker.BROKER_REQUEST_V2_SUCCESS, false);

        return resultBundle;
    }

    @NonNull
    @Override
    public Bundle bundleFromBaseExceptionForWebApps(@NonNull final BaseException exception) {
        final String methodTag = TAG + ":bundleFromBaseExceptionForWebApps";
        Logger.info(methodTag, "Constructing webapps result bundle from ClientException");
        return WebAppsUtil.createErrorResponseBundle(exception, "Error occurred during interactive request");
    }

    @NonNull
    @Override
    public ILocalAuthenticationResult authenticationResultFromBundle(@NonNull final Bundle resultBundle) throws ClientException {
        return authenticationResultFromBrokerResult(brokerResultFromBundle(resultBundle));
    }

    /**
     * Overload that builds the authentication result from an already-deserialized
     * {@link BrokerResult}. Use this when the caller has the [BrokerResult] in hand
     * to avoid a redundant deserialization of the result bundle.
     */
    public ILocalAuthenticationResult authenticationResultFromBrokerResult(@NonNull final BrokerResult brokerResult) throws ClientException {
        final String methodTag = TAG + ":authenticationResultFromBrokerResult";
        Logger.info(methodTag, "Broker Result returned from Bundle, constructing authentication result");

        final List<ICacheRecord> tenantProfileCacheRecords = brokerResult.getTenantProfileData();
        if (tenantProfileCacheRecords == null) {
            Logger.error(methodTag, "getTenantProfileData is null", null);
            throw new ClientException(INVALID_BROKER_BUNDLE, "getTenantProfileData is null.");
        }

        final LocalAuthenticationResult localAuthResult = new LocalAuthenticationResult(
                tenantProfileCacheRecords.get(0),
                tenantProfileCacheRecords,
                SdkType.MSAL,
                brokerResult.isServicedFromCache()
        );

        // Deserialize ClientDataInfo from the broker result if available
        if (CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_SERVER_CLIENT_DATA_TELEMETRY)) {
            final ClientDataInfo clientDataInfo =
                    ClientDataInfo.fromPipeDelimited(brokerResult.getClientDataInfoRaw());
            if (clientDataInfo != null) {
                localAuthResult.setClientDataInfo(clientDataInfo);
            }
        }

        return localAuthResult;
    }

    @NonNull
    @Override
    public BaseException getBaseExceptionFromBundle(@NonNull final Bundle resultBundle) {
        final String methodTag = TAG + ":getBaseExceptionFromBundle";
        Logger.info(methodTag, "Constructing exception from result bundle");

        final BrokerResult brokerResult;
        try {
            brokerResult = brokerResultFromBundle(resultBundle);
        } catch (final ClientException e) {
            return e;
        }

        final String exceptionType = brokerResult.getExceptionType();
        final BrokerPerformanceMetrics metrics = getBrokerPerformanceMetricsFromBundle(resultBundle);
        final BrokerIpcTelemetry brokerIpcTelemetry = getBrokerIpcTelemetryFromBundle(resultBundle);
        final BaseException baseException;

        if (!StringUtil.isNullOrEmpty(exceptionType)) {
            baseException = getBaseExceptionFromExceptionType(exceptionType, brokerResult);
        } else {
            // This code is here for legacy purposes where old versions of broker (3.1.8 or below)
            // wouldn't return exception type in the result.
            Logger.info(methodTag, "Exception type is not returned from the broker, " +
                    "using error codes to transform to the right exception");
            baseException = getBaseExceptionFromErrorCodes(brokerResult);
        }

        // Attach broker performance metrics if available
        if (metrics != null) {
            baseException.setBrokerPerformanceMetrics(metrics);
        }
        // Attach broker IPC telemetry if available
        if (brokerIpcTelemetry != null) {
            baseException.setBrokerIpcTelemetry(brokerIpcTelemetry);
        }

        // Restore ClientDataInfo (server telemetry) from the broker result so callers
        // catching the exception can inspect server-side error context.
        if (!StringUtil.isNullOrEmpty(brokerResult.getClientDataInfoRaw())
                && CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.ENABLE_SERVER_CLIENT_DATA_TELEMETRY)) {
            baseException.setClientDataInfo(
                    ClientDataInfo.fromPipeDelimited(brokerResult.getClientDataInfoRaw())
            );
        }

        // Restore onboarding telemetry blob from the broker result so callers catching
        // the exception (e.g., OneAuth) can include onboarding telemetry for failure
        // outcomes — symmetric with the success path which attaches the blob to
        // AcquireTokenResult. Telemetry-only — never affects auth logic.
        final String onboardingBlob = getOnboardingBlobFromBundle(brokerResult);
        if (!StringUtil.isNullOrEmpty(onboardingBlob)) {
            baseException.setOnboardingBlob(onboardingBlob);
        }
        baseException.setPowerOptimizationSettings(brokerResult.getPowerOptimizationSettings());

        // Set broker app info if available
        if (resultBundle.containsKey(AuthenticationConstants.Broker.BROKER_VERSION)) {
            baseException.setBrokerAppVersion(
                    resultBundle.getString(AuthenticationConstants.Broker.BROKER_VERSION)
            );
        }
        final String brokerPackageName = getBrokerPackageName(resultBundle);
        if (!StringUtil.isNullOrEmpty(brokerPackageName)) {
            baseException.setBrokerAppPackageName(brokerPackageName);
        }

        return baseException;
    }

    /**
     * Extracts broker performance metrics from the result bundle if available.
     *
     * @param resultBundle The result bundle returned from the broker.
     * @return {@link BrokerPerformanceMetrics} if available, null otherwise.
     */
    @Nullable
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    public BrokerPerformanceMetrics getBrokerPerformanceMetricsFromBundle(@NonNull final Bundle resultBundle) {
        final long brokerRequestReceivedTimestamp = resultBundle.getLong(
                BROKER_REQUEST_RECEIVED_TIMESTAMP,
                INVALID_TIMESTAMP
        );
        final long brokerResponseGenerationTimestamp = resultBundle.getLong(
                BROKER_RESPONSE_GENERATION_TIMESTAMP,
                INVALID_TIMESTAMP
        );
        final int silentExecutorPoolSize = resultBundle.getInt(
                BROKER_SILENT_EXECUTOR_POOL_SIZE,
                CommandDispatcher.getDefaultSilentExecutorPoolSize()
        );

        if (brokerRequestReceivedTimestamp != INVALID_TIMESTAMP && brokerResponseGenerationTimestamp != INVALID_TIMESTAMP) {
            return new BrokerPerformanceMetrics(
                    brokerRequestReceivedTimestamp,
                    brokerResponseGenerationTimestamp,
                    silentExecutorPoolSize
            );
        } else {
            Logger.warn(TAG, "Broker performance metrics not found in the result bundle.");
            return null;
        }
    }

    /**
     * Extracts broker IPC telemetry from the result bundle if available and valid.
     * <p>
     * Best-effort by contract: null, empty, malformed, and schema-invalid payloads all
     * degrade to null. This method never throws — it is called on both the success and the
     * error result path, where an escaping exception would respectively fail an auth that
     * already succeeded, or replace the broker's real error with an unrelated parse failure.
     *
     * @param resultBundle The result bundle returned from the broker.
     * @return {@link BrokerIpcTelemetry} if available and valid, null otherwise.
     */
    @Nullable
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    BrokerIpcTelemetry getBrokerIpcTelemetryFromBundle(@NonNull final Bundle resultBundle) {
        final String methodTag = TAG + ":getBrokerIpcTelemetryFromBundle";
        final String telemetryJson = resultBundle.getString(BROKER_IPC_TELEMETRY);
        try {
            return BROKER_IPC_TELEMETRY_GSON.fromJson(telemetryJson, BrokerIpcTelemetry.class);
        } catch (final Exception e) {
            // Deliberately broad: telemetry is diagnostic-only and this method is called on
            // both the success and error result paths, so an escaping exception would either
            // fail an auth that already succeeded or mask the broker's real error. The set of
            // types thrown out of BrokerIpcTelemetryTypeAdapterFactory and the reflective Gson
            // adapters beneath it is not something this method should have to enumerate, and it
            // can widen across Gson upgrades without notice.
            // Errors are not caught — masking OutOfMemoryError does more harm than it prevents.
            Logger.warn(methodTag, "Failed to deserialize broker IPC telemetry: "
                    + e.getClass().getSimpleName() + " - " + e.getMessage());
            return null;
        }
    }

    /**
     * Extracts the onboarding telemetry blob (JSON string) from the result bundle.
     * Best-effort: returns null if the bundle cannot be deserialized into a BrokerResult
     * or if no blob is present. Telemetry failures must never fail an otherwise-successful
     * auth result. Blob contents are not logged (may carry sessionCorrelationId).
     *
     * If the caller has already deserialized the [BrokerResult], prefer the overload
     * [getOnboardingBlobFromBundle(BrokerResult)] to avoid a second deserialization.
     */
    @Nullable
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    public String getOnboardingBlobFromBundle(@NonNull final Bundle resultBundle) {
        final String methodTag = TAG + ":getOnboardingBlobFromBundle";
        try {
            final BrokerResult brokerResult = brokerResultFromBundle(resultBundle);
            return brokerResult.getOnboardingBlob();
        } catch (final ClientException e) {
            Logger.warn(methodTag, "Failed to extract onboarding blob from broker result: " + e.getErrorCode());
            return null;
        }
    }

    /**
     * Overload that reads the onboarding telemetry blob from a {@link BrokerResult}
     * that has already been deserialized by the caller. Use this when you already
     * have a [BrokerResult] in hand to avoid a second deserialization of the bundle.
     */
    @Nullable
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    public String getOnboardingBlobFromBundle(@NonNull final BrokerResult brokerResult) {
        return brokerResult.getOnboardingBlob();
    }

    @NonNull
    @Override
    public AcquirePrtSsoTokenResult getAcquirePrtSsoTokenResultFromBundle(Bundle resultBundle) {
        return GSON.fromJson(resultBundle.getString(BROKER_GENERATE_SSO_TOKEN_RESULT), AcquirePrtSsoTokenResult.class);
    }

    @NonNull
    @Override
    public AcquirePrtSsoTokenBatchResult getAcquirePrtSsoTokenBatchResultFromBundle(Bundle resultBundle) {
        return GSON.fromJson(resultBundle.getString(BROKER_GENERATE_ALL_SSO_TOKENS_RESULT), AcquirePrtSsoTokenBatchResult.class);
    }

    @NonNull
    public Bundle bundleFromBrokerResult(@NonNull final BrokerResult brokerResult,
                                         @Nullable final String negotiatedBrokerProtocolVersion) {
        final String methodTag = TAG + ":bundleFromBrokerResult";
        final Bundle resultBundle = new Bundle();
        final String brokerResultString = AuthenticationSchemeTypeAdapter.getGsonInstance().toJson(
                brokerResult,
                BrokerResult.class
        );
        if (BrokerProtocolVersionUtil.canCompressBrokerPayloads(negotiatedBrokerProtocolVersion)) {
            try {
                byte[] compressedBytes = compressString(brokerResultString);
                Logger.info(methodTag, "Broker Result, raw payload size:"
                        + brokerResultString.getBytes(AuthenticationConstants.CHARSET_UTF8).length + " ,compressed bytes " + compressedBytes.length
                );
                resultBundle.putByteArray(
                        BROKER_RESULT_V2_COMPRESSED,
                        compressedBytes
                );
            } catch (IOException e) {
                Logger.error(methodTag, "Failed to compress Broker Result, sending as jsonString ", e);
                resultBundle.putString(
                        AuthenticationConstants.Broker.BROKER_RESULT_V2,
                        brokerResultString
                );
            }
        } else {
            Logger.info(methodTag, "Broker protocol version: " + negotiatedBrokerProtocolVersion +
                    " lower than compression changes, sending as string"
            );
            resultBundle.putString(
                    AuthenticationConstants.Broker.BROKER_RESULT_V2,
                    brokerResultString
            );
        }
        return resultBundle;
    }

    @NonNull
    public BrokerResult brokerResultFromBundle(@NonNull final Bundle resultBundle) throws ClientException {
        final String methodTag = TAG + ":brokerResultFromBundle";

        String brokerResultString;

        byte[] compressedBytes = resultBundle.getByteArray(BROKER_RESULT_V2_COMPRESSED);
        if (compressedBytes != null) {
            try {
                brokerResultString = GzipUtil.decompressBytesToString(compressedBytes);
            } catch (IOException e) {
                // We should never hit this ideally unless the string/bytes are malformed for some unknown reason.
                // The caller should handle the null broker result
                Logger.error(methodTag, "Failed to decompress broker result :", e);
                throw new ClientException(INVALID_BROKER_BUNDLE, "Failed to decompress broker result", e);
            }
        } else {
            brokerResultString = resultBundle.getString(AuthenticationConstants.Broker.BROKER_RESULT_V2);
        }

        if (StringUtil.isNullOrEmpty(brokerResultString)) {
            Logger.error(methodTag, "Broker Result not returned from Broker", null);
            throw new ClientException(INVALID_BROKER_BUNDLE, "Broker Result not returned from Broker", null);
        }

        return JsonExtensions.getBrokerResultFromJsonString(brokerResultString);
    }

    @NonNull
    private BaseException getBaseExceptionFromExceptionType(@NonNull final String exceptionType,
                                                            @NonNull final BrokerResult brokerResult) {
        final String methodTag = TAG + ":getBaseExceptionFromExceptionType";
        BaseException baseException;

        Logger.warn(methodTag, "Received a " + exceptionType + " from Broker : "
                + brokerResult.getErrorCode()
        );

        if (exceptionType.equalsIgnoreCase(UiRequiredException.sName)) {

            baseException = getUiRequiredException(brokerResult);

        } else if (exceptionType.equalsIgnoreCase(ServiceException.sName)) {

            baseException = getServiceException(brokerResult);

        } else if (exceptionType.equalsIgnoreCase(IntuneAppProtectionPolicyRequiredException.sName)) {

            baseException = getIntuneProtectionRequiredException(brokerResult);

        } else if (exceptionType.equalsIgnoreCase(UserCancelException.sName)) {

            baseException = new UserCancelException();

        } else if (exceptionType.equalsIgnoreCase(ClientException.sName)) {

            baseException = new ClientException(
                    brokerResult.getErrorCode(),
                    brokerResult.getErrorMessage()
            );

        } else if (exceptionType.equalsIgnoreCase(ArgumentException.sName)) {

            baseException = new ArgumentException(
                    ArgumentException.BROKER_TOKEN_REQUEST_OPERATION_NAME,
                    brokerResult.getErrorCode(),
                    brokerResult.getErrorMessage()
            );

        } else {
            // Default to ClientException if null
            Logger.warn(methodTag, " Exception type is unknown : " + exceptionType
                    + brokerResult.getErrorCode() + ", defaulting to Client Exception "
            );
            baseException = new ClientException(
                    brokerResult.getErrorCode(),
                    brokerResult.getErrorMessage()
            );
        }

        baseException.setSubErrorCode(brokerResult.getSubErrorCode());
        baseException.setCliTelemErrorCode(brokerResult.getCliTelemErrorCode());
        baseException.setCliTelemSubErrorCode(brokerResult.getCliTelemSubErrorCode());
        baseException.setCorrelationId(brokerResult.getCorrelationId());
        baseException.setSpeRing(brokerResult.getSpeRing());
        baseException.setRefreshTokenAge(brokerResult.getRefreshTokenAge());

        return baseException;
    }


    /**
     * Method to get the right base exception based on error codes.
     * Note : In newer versions of Broker, exception type will be sent and is used to determine the right exception.
     * <p>
     * This method is to support legacy broker versions (3.1.8 or below)
     *
     * @return {@link BaseException}
     */
    @NonNull
    private BaseException getBaseExceptionFromErrorCodes(@NonNull final BrokerResult brokerResult) {
        final String methodTag = TAG + ":getBaseExceptionFromErrorCodes";
        final String errorCode = brokerResult.getErrorCode();
        final BaseException baseException;

        //INTERACTION_REQUIRED is marked as deprecated
        if (OAuth2ErrorCode.INTERACTION_REQUIRED.equalsIgnoreCase(errorCode) ||
                OAuth2ErrorCode.INVALID_GRANT.equalsIgnoreCase(errorCode) ||
                ErrorStrings.INVALID_BROKER_REFRESH_TOKEN.equalsIgnoreCase(errorCode) ||
                ErrorStrings.NO_ACCOUNT_FOUND.equalsIgnoreCase(errorCode) ||
                ErrorStrings.NO_TOKENS_FOUND.equalsIgnoreCase(errorCode)) {

            Logger.warn(methodTag, "Received a UIRequired exception from Broker : " + errorCode);
            baseException = getUiRequiredException(brokerResult);

        } else if (OAuth2ErrorCode.UNAUTHORIZED_CLIENT.equalsIgnoreCase(errorCode) &&
                OAuth2SubErrorCode.PROTECTION_POLICY_REQUIRED.
                        equalsIgnoreCase(brokerResult.getSubErrorCode())) {

            Logger.warn(
                    methodTag,
                    "Received a IntuneAppProtectionPolicyRequiredException exception from Broker : "
                            + errorCode);
            baseException = getIntuneProtectionRequiredException(brokerResult);

        } else if (ErrorStrings.USER_CANCELLED.equalsIgnoreCase(errorCode)) {

            Logger.warn(methodTag, "Received a User cancelled exception from Broker : " + errorCode);
            baseException = new UserCancelException();

        } else if (ArgumentException.ILLEGAL_ARGUMENT_ERROR_CODE.equalsIgnoreCase(errorCode)) {

            Logger.warn(methodTag, "Received a Argument exception from Broker : " + errorCode);
            baseException = new ArgumentException(
                    ArgumentException.BROKER_TOKEN_REQUEST_OPERATION_NAME,
                    errorCode,
                    brokerResult.getErrorMessage()
            );

        } else if (!StringUtil.isNullOrEmpty(brokerResult.getHttpResponseHeaders()) ||
                !StringUtil.isNullOrEmpty(brokerResult.getHttpResponseBody())) {

            Logger.warn(methodTag, "Received a Service exception from Broker : " + errorCode);
            baseException = getServiceException(brokerResult);

        } else {

            Logger.warn(methodTag, "Received a Client exception from Broker : " + errorCode);
            baseException = new ClientException(
                    brokerResult.getErrorCode(),
                    brokerResult.getErrorMessage()
            );
        }

        baseException.setSubErrorCode(brokerResult.getSubErrorCode());
        baseException.setCliTelemErrorCode(brokerResult.getCliTelemErrorCode());
        baseException.setCliTelemSubErrorCode(brokerResult.getCliTelemSubErrorCode());
        baseException.setCorrelationId(brokerResult.getCorrelationId());
        baseException.setSpeRing(brokerResult.getSpeRing());
        baseException.setRefreshTokenAge(brokerResult.getRefreshTokenAge());

        return baseException;
    }

    /**
     * Helper method to retrieve IntuneAppProtectionPolicyRequiredException from BrokerResult
     */
    @NonNull
    private IntuneAppProtectionPolicyRequiredException getIntuneProtectionRequiredException(
            @NonNull final BrokerResult brokerResult) {
        final String methodTag = TAG + ":getIntuneProtectionRequiredException";
        final IntuneAppProtectionPolicyRequiredException exception =
                new IntuneAppProtectionPolicyRequiredException(
                        brokerResult.getErrorCode(),
                        brokerResult.getErrorMessage()
                );
        exception.setTenantId(brokerResult.getTenantId());
        exception.setAuthorityUrl(brokerResult.getAuthority());
        exception.setAccountUserId(brokerResult.getLocalAccountId());
        exception.setAccountUpn(brokerResult.getUserName());
        exception.setSubErrorCode(brokerResult.getSubErrorCode());
        try {
            exception.setHttpResponseBody(HashMapExtensions.jsonStringAsMap(
                    brokerResult.getHttpResponseBody())
            );
            if (brokerResult.getHttpResponseHeaders() != null) {
                exception.setHttpResponseHeaders(
                        HeaderSerializationUtil.fromJson(
                                brokerResult.getHttpResponseHeaders())
                );
            }
        } catch (JSONException e) {
            Logger.warn(methodTag, "Unable to parse json");
        }
        return exception;
    }

    /**
     * Helper method to retrieve ServiceException from BrokerResult
     */
    @NonNull
    private ServiceException getServiceException(@NonNull final BrokerResult brokerResult) {
        final String methodTag = TAG + ":getServiceException";
        final ServiceException serviceException = new ServiceException(
                brokerResult.getErrorCode(),
                brokerResult.getErrorMessage(),
                null
        );

        try {
            serviceException.setHttpResponseBody(
                    brokerResult.getHttpResponseBody() != null ?
                            HashMapExtensions.jsonStringAsMap(
                                    brokerResult.getHttpResponseBody()) :
                            null
            );
            serviceException.setHttpResponseHeaders(
                    brokerResult.getHttpResponseHeaders() != null ?
                            HeaderSerializationUtil.fromJson(
                                    brokerResult.getHttpResponseHeaders()) :
                            null
            );

        } catch (JSONException e) {
            Logger.warn(methodTag, "Unable to parse json");
        }
        return serviceException;

    }

    /**
     * Helper method to retrieve UiRequiredException from BrokerResult
     *
     * @return {@link com.microsoft.identity.common.java.exception.UiRequiredException}
     */
    @NonNull
    private UiRequiredException getUiRequiredException(@NonNull final BrokerResult brokerResult) {
        final String errorCode = brokerResult.getErrorCode();
        final UiRequiredException exception = new UiRequiredException(
                errorCode,
                brokerResult.getErrorMessage()
        );
        if (OAuth2ErrorCode.INTERACTION_REQUIRED.equalsIgnoreCase(errorCode) ||
                OAuth2ErrorCode.INVALID_GRANT.equalsIgnoreCase(errorCode)) {
            exception.setSubErrorCode(brokerResult.getSubErrorCode());
        }
        if (!StringUtil.isNullOrEmpty(brokerResult.getUserName())) {
            exception.setUsername(brokerResult.getUserName());
        }
        return exception;
    }

    @NonNull
    public String verifyHelloFromResultBundle(@NonNull final String activeBrokerPackageName,
                                              @Nullable final Bundle bundle) throws BaseException {
        final String methodTag = TAG + ":verifyHelloFromResultBundle";

        // This means that the Broker doesn't support hello().
        if (bundle == null) {
            Logger.warn(methodTag, "The hello result bundle is null.");
            throw new UnsupportedBrokerException(activeBrokerPackageName);
        }

        final String negotiatedBrokerProtocolVersion = bundle.getString(AuthenticationConstants.Broker.NEGOTIATED_BP_VERSION_KEY);
        if (!StringUtil.isNullOrEmpty(negotiatedBrokerProtocolVersion)) {
            Logger.info(methodTag,
                    "Able to establish the connect, " +
                            "the broker protocol version in common is ["
                            + negotiatedBrokerProtocolVersion + "]");
            return negotiatedBrokerProtocolVersion;
        }

        // Actual handshake error.
        if (!StringUtil.isNullOrEmpty(bundle.getString(HELLO_ERROR_CODE))) {
            final String errorCode = bundle.getString(HELLO_ERROR_CODE);
            final String errorMessage = bundle.getString(HELLO_ERROR_MESSAGE);
            throw new UnsupportedBrokerException(activeBrokerPackageName, errorCode, errorMessage);
        }

        final Object resultObject = bundle.get(AuthenticationConstants.Broker.BROKER_RESULT_V2);
        if (resultObject instanceof BrokerResult) {
            // for the back compatibility purpose to version 3.0.4 and 3.0.6.
            final BrokerResult brokerResult = (BrokerResult) resultObject;
            throw new ClientException(brokerResult.getErrorCode(), brokerResult.getErrorMessage());
        }

        // This means that the Broker doesn't support hello().
        Logger.warn(methodTag, "The result bundle is not in a recognizable format.");
        throw new UnsupportedBrokerException(activeBrokerPackageName);
    }

    @NonNull
    public Intent getIntentForInteractiveRequestFromResultBundle(@NonNull final Bundle resultBundle,
                                                                 @NonNull final String negotiatedBrokerProtocolVersion) throws ClientException {
        final Bundle interactiveRequestBundle = extractInteractiveRequestBundleFromResultBundle(resultBundle);

        final String packageName = interactiveRequestBundle.getString(BROKER_PACKAGE_NAME);
        final String className = interactiveRequestBundle.getString(BROKER_ACTIVITY_NAME);
        if (StringUtil.isNullOrEmpty(packageName) ||
                StringUtil.isNullOrEmpty(className)) {
            throw new ClientException(INVALID_BROKER_BUNDLE, "Content of Authorization Intent's package and class name should not be null.");
        }

        final Intent intent = new Intent();
        intent.setPackage(packageName);
        intent.setClassName(
                packageName,
                className
        );
        intent.putExtras(interactiveRequestBundle);
        intent.putExtra(NEGOTIATED_BP_VERSION_KEY, negotiatedBrokerProtocolVersion);
        return intent;
    }

    /**
     * AccountManager strategy is currently returning result in a different format compared with the other strategies.
     * We should make sure this does NOT happen going forward.
     */
    public Bundle extractInteractiveRequestBundleFromResultBundle(@NonNull final Bundle resultBundle) {
        final Intent interactiveRequestIntent = resultBundle.getParcelable(AccountManager.KEY_INTENT);
        if (interactiveRequestIntent != null) {
            return interactiveRequestIntent.getExtras();
        }

        return resultBundle;
    }

    /**
     * Get authorizationResult from resultBundle for Device Code Flow
     *
     * @param resultBundle The bundle to interpret
     * @return authorizationResult {@link AuthorizationResult}
     * @throws BaseException
     * @throws ClientException
     */
    @NonNull
    public AuthorizationResult getDeviceCodeFlowAuthResultFromResultBundle(@NonNull final Bundle resultBundle) throws BaseException, ClientException {
        final String serializedDCFAuthResult = resultBundle.getString(AuthenticationConstants.Broker.BROKER_DCF_AUTH_RESULT);
        if (serializedDCFAuthResult != null) {
            // Broker IPC telemetry is deliberately not read here. AuthorizationResult does not
            // implement IBrokerIpcTelemetryProvider — only AcquireTokenResult and BaseException do —
            // so there is nowhere on the success result to attach it. Surfacing DCF step-1 telemetry
            // would require widening a common4j result type, which is tracked separately.
            // Note this only affects the success path: the failure path below funnels through
            // getBaseExceptionFromBundle, which does attach telemetry to the thrown BaseException.
            final AuthorizationResult authorizationResult = ObjectMapper.deserializeJsonStringToObject(serializedDCFAuthResult, MicrosoftStsAuthorizationResult.class);
            return authorizationResult;
        }

        // DCF not supported - thrown when BrokerFlight.ENABLE_DCF_IN_BROKER is false
        BrokerResult brokerResult = brokerResultFromBundle(resultBundle);
        if (brokerResult.getErrorCode() != null && brokerResult.getErrorCode().equals(ErrorStrings.DEVICE_CODE_FLOW_NOT_SUPPORTED)) {
            Logger.error(TAG, DCF_NOT_SUPPORTED_ERROR, new ClientException(ErrorStrings.DEVICE_CODE_FLOW_NOT_SUPPORTED, DCF_NOT_SUPPORTED_ERROR));
            throw new ClientException(ErrorStrings.DEVICE_CODE_FLOW_NOT_SUPPORTED, DCF_NOT_SUPPORTED_ERROR);
        }

        throw getBaseExceptionFromBundle(resultBundle);
    }

    /**
     * Get acquireTokenResult from resultBundle for Device Code Flow
     *
     * @param resultBundle The bundle to interpret
     * @return acquireTokenResult {@link AcquireTokenResult}
     * @throws BaseException
     * @throws ClientException
     */
    public AcquireTokenResult getDeviceCodeFlowTokenResultFromResultBundle(@NonNull final Bundle resultBundle) throws BaseException, ClientException {

        BrokerResult brokerResult = brokerResultFromBundle(resultBundle);
        final Span span = OTelUtility.createSpan(SpanName.AcquireTokenDcfFetchToken.name());

        span.setAttribute(AttributeName.correlation_id.name(), brokerResult.getCorrelationId());
        span.setAttribute(AttributeName.public_api_id.name(), brokerResult.getClientId());

        try (final Scope scope = SpanExtension.makeCurrentSpan(span)) {
            // DCF not supported - thrown when BrokerFlight.ENABLE_DCF_IN_BROKER is false
            if (brokerResult.getErrorCode() != null && brokerResult.getErrorCode().equals(ErrorStrings.DEVICE_CODE_FLOW_NOT_SUPPORTED)) {
                span.setStatus(StatusCode.ERROR, "acquireDeviceCodeFlowToken() not supported in BrokerMsalController");
                Logger.error(TAG, "acquireDeviceCodeFlowToken() not supported in BrokerMsalController", new ClientException(ErrorStrings.DEVICE_CODE_FLOW_NOT_SUPPORTED, DCF_NOT_SUPPORTED_ERROR));
                throw new ClientException(ErrorStrings.DEVICE_CODE_FLOW_NOT_SUPPORTED, "acquireDeviceCodeFlowToken() not supported in BrokerMsalController");
            }

            if (resultBundle.getBoolean(AuthenticationConstants.Broker.BROKER_REQUEST_V2_SUCCESS)) {
                final AcquireTokenResult acquireTokenResult = new AcquireTokenResult();
                final ILocalAuthenticationResult authResult = authenticationResultFromBundle(resultBundle);
                acquireTokenResult.setLocalAuthenticationResult(authResult);

                final BrokerIpcTelemetry ipcTelemetry = getBrokerIpcTelemetryFromBundle(resultBundle);
                if (ipcTelemetry != null) {
                    acquireTokenResult.setBrokerIpcTelemetry(ipcTelemetry);
                }

                span.setStatus(StatusCode.OK);
                return acquireTokenResult;
            } else if (brokerResult.getErrorCode().equals(ErrorStrings.DEVICE_CODE_FLOW_AUTHORIZATION_PENDING_ERROR_CODE)) {
                // Returning null signals BrokerMsalController.acquireDeviceCodeFlowToken to sleep
                // and poll again. Any broker IPC telemetry on this intermediate poll is discarded
                // by design: each poll is a separate broker request with its own EventCollector,
                // and AcquireTokenResult — the only carrier available here — is not constructed on
                // this branch. The terminal poll (success above, or the throw below) is the one
                // whose telemetry reaches the caller.
                span.setStatus(StatusCode.OK, "authorization_pending response");
                return null;
            }

            throw getBaseExceptionFromBundle(resultBundle);

        } catch (final Throwable throwable) {
            span.setStatus(StatusCode.ERROR);
            span.recordException(throwable);
            throw throwable;
        } finally {
            span.end();
        }
    }

    public @NonNull
    AcquireTokenResult getAcquireTokenResultFromResultBundle(@NonNull final Bundle resultBundle) throws BaseException {
        final MsalBrokerResultAdapter resultAdapter = new MsalBrokerResultAdapter();
        if (resultBundle.getBoolean(AuthenticationConstants.Broker.BROKER_REQUEST_V2_SUCCESS)) {
            // Deserialize BrokerResult once and reuse for both the local authentication result
            // and the onboarding telemetry blob, instead of letting authenticationResultFromBundle
            // and getOnboardingBlobFromBundle each pay the deserialization cost.
            final BrokerResult brokerResult = resultAdapter.brokerResultFromBundle(resultBundle);

            final AcquireTokenResult acquireTokenResult = new AcquireTokenResult();
            acquireTokenResult.setLocalAuthenticationResult(
                    resultAdapter.authenticationResultFromBrokerResult(brokerResult)
            );
            acquireTokenResult.setPowerOptimizationSettings(
                    brokerResult.getPowerOptimizationSettings()
            );
            // Set broker performance metrics if available
            final BrokerPerformanceMetrics metrics = resultAdapter.getBrokerPerformanceMetricsFromBundle(resultBundle);
            if (metrics != null) {
                acquireTokenResult.setBrokerPerformanceMetrics(metrics);
            }

            final BrokerIpcTelemetry ipcTelemetry =
                    resultAdapter.getBrokerIpcTelemetryFromBundle(resultBundle);
            if (ipcTelemetry != null) {
                acquireTokenResult.setBrokerIpcTelemetry(ipcTelemetry);
            }

            // Set broker app info if available
            if (resultBundle.containsKey(AuthenticationConstants.Broker.BROKER_VERSION)) {
                acquireTokenResult.setBrokerAppVersion(
                        resultBundle.getString(AuthenticationConstants.Broker.BROKER_VERSION)
                );
            }
            final String brokerPackageName = getBrokerPackageName(resultBundle);
            if (!StringUtil.isNullOrEmpty(brokerPackageName)) {
                acquireTokenResult.setBrokerAppPackageName(brokerPackageName);
            }

            // Set onboarding telemetry blob if present (best-effort; never fails the result).
            final String onboardingBlob = resultAdapter.getOnboardingBlobFromBundle(brokerResult);
            if (onboardingBlob != null) {
                acquireTokenResult.setOnboardingBlob(onboardingBlob);
            }

            return acquireTokenResult;
        }

        throw getBaseExceptionFromBundle(resultBundle);
    }

    @Nullable
    private String getBrokerPackageName(@NonNull final Bundle resultBundle) {
        final String activeBrokerPackageName =
                resultBundle.getString(ACTIVE_BROKER_PACKAGE_NAME_KEY);
        if (!StringUtil.isNullOrEmpty(activeBrokerPackageName)) {
            return activeBrokerPackageName;
        }

        return resultBundle.getString(AuthenticationConstants.Broker.BROKER_PACKAGE_NAME);
    }

    /**
     * Serializes a list of {@link ICacheRecord} entries into a broker account-list {@link Bundle}
     * for account-query IPC responses (e.g., {@code getAccounts}, {@code getCurrentAccount},
     * {@code provisionResourceAccount}).
     * <p>
     * Account-query APIs return account metadata and ID token claims only; downstream account
     * consumers do not require refresh token credentials. When
     * {@link CommonFlight#OMIT_REFRESH_TOKEN_FROM_BROKER_ACCOUNTS_BUNDLE} is enabled, any
     * {@code RefreshTokenRecord} attached to the input records is intentionally omitted prior to
     * IPC serialization.
     *
     * @param cacheRecords              the account cache records to serialize.
     * @param negotiatedProtocolVersion the negotiated broker protocol version, used to determine
     *                                  whether the serialized JSON payload may be gzip-compressed.
     * @return a {@link Bundle} containing the serialized account list.
     */
    @NonNull
    public Bundle bundleFromAccounts(@NonNull final List<ICacheRecord> cacheRecords,
                                     @Nullable final String negotiatedProtocolVersion) {
        final String methodTag = TAG + ":bundleFromAccounts";
        final Span span = OTelUtility.createSpan(SpanName.BundleFromAccounts.name());
        try {
            final Bundle resultBundle = new Bundle();

            final boolean omitRefreshToken = CommonFlightsManager.INSTANCE.getFlightsProvider()
                    .isFlightEnabled(CommonFlight.OMIT_REFRESH_TOKEN_FROM_BROKER_ACCOUNTS_BUNDLE);
            span.setAttribute(
                    AttributeName.omit_refresh_token_from_broker_accounts_bundle_flight_enabled.name(),
                    omitRefreshToken
            );

            // Intentionally omit RefreshTokenRecord credentials from account-list IPC responses;
            // account-query callers only consume account metadata and ID token claims.
            boolean refreshTokenOmitted = false;
            final List<ICacheRecord> recordsToSerialize;
            if (omitRefreshToken) {
                for (final ICacheRecord record : cacheRecords) {
                    if (record != null && record.getRefreshToken() != null) {
                        refreshTokenOmitted = true;
                        break;
                    }
                }
                recordsToSerialize = removeRefreshTokenFromCacheRecords(cacheRecords);
            } else {
                recordsToSerialize = cacheRecords;
            }
            span.setAttribute(
                    AttributeName.refresh_token_omitted_from_broker_accounts_bundle.name(),
                    refreshTokenOmitted
            );

            final String jsonString = JsonExtensions.getJsonStringFromICacheRecordList(recordsToSerialize);
            if (BrokerProtocolVersionUtil.canCompressBrokerPayloads(negotiatedProtocolVersion)) {
                try {
                    byte[] bytes = GzipUtil.compressString(jsonString);
                    Logger.info(methodTag, "Get accounts, raw payload size :"
                            + jsonString.getBytes(AuthenticationConstants.CHARSET_UTF8).length + " compressed size " + bytes.length
                    );
                    resultBundle.putByteArray(BROKER_ACCOUNTS_COMPRESSED, bytes);
                } catch (IOException e) {
                    Logger.error(methodTag, " Failed to compress account list to bytes, sending as jsonString", e);
                    resultBundle.putString(BROKER_ACCOUNTS, jsonString);
                }
            } else {
                Logger.info(methodTag, "Broker protocol version: " + negotiatedProtocolVersion +
                        " lower than compression changes, sending as string"
                );
                resultBundle.putString(BROKER_ACCOUNTS, jsonString);
            }

            span.setStatus(StatusCode.OK);
            return resultBundle;
        } catch (final Throwable t) {
            span.setStatus(StatusCode.ERROR);
            span.recordException(t);
            throw t;
        } finally {
            span.end();
        }
    }

    @NonNull
    public List<ICacheRecord> getAccountsFromResultBundle(@NonNull final Bundle bundle) throws BaseException {
        final String methodTag = TAG + ":getAccountsFromResultBundle";
        String accountJson;

        final byte[] compressedData = bundle.getByteArray(BROKER_ACCOUNTS_COMPRESSED);
        if (compressedData != null) {
            try {
                accountJson = GzipUtil.decompressBytesToString(compressedData);
            } catch (IOException e) {
                Logger.error(methodTag, " Failed to decompress account list to bytes", e);
                throw new ClientException(INVALID_BROKER_BUNDLE, " Failed to decompress account list to bytes.");
            }
        } else {
            accountJson = bundle.getString(BROKER_ACCOUNTS);
        }

        if (StringUtil.isNullOrEmpty(accountJson)) {
            throw new MsalBrokerResultAdapter().getBaseExceptionFromBundle(bundle);
        }

        return JsonExtensions.getICacheRecordListFromJsonString(accountJson);
    }

    /**
     * Get resource account record from the result bundle. If successful, new account
     * record part of ICachedRecord is returned.
     *
     * @param bundle The result bundle from the broker.
     * @throws BaseException
     */
    public ICacheRecord resourceAccountRecordFromBundle(@NonNull final Bundle bundle) throws BaseException {
        final String methodTag = TAG + ":resourceAccountRecordFromBundle";
        final List<ICacheRecord> cacheRecords = getAccountsFromResultBundle(bundle);
        if (cacheRecords.isEmpty()) {
            Logger.error(methodTag, "No accounts found in the result bundle", null);
            throw new ClientException(INVALID_BROKER_BUNDLE, "No accounts found in the result bundle");
        }
        if (cacheRecords.size() > 1) {
            Logger.error(methodTag, "Multiple accounts found in the result bundle", null);
            throw new ClientException(INVALID_BROKER_BUNDLE, "Multiple accounts found in the result bundle");
        }
        return cacheRecords.get(0);
    }

    public void verifyRemoveAccountResultFromBundle(@Nullable final Bundle bundle) throws BaseException {
        final String methodTag = TAG + ":verifyRemoveAccountResultFromBundle";
        if (bundle == null) {
            // Backward compatibility. We treated null = success.
            return;
        }

        final String brokerResultString = bundle.getString(AuthenticationConstants.Broker.BROKER_RESULT_V2);
        if (StringUtil.isNullOrEmpty(brokerResultString)) {
            throw getBaseExceptionFromBundle(bundle);
        }

        final BrokerResult brokerResult = JsonExtensions.getBrokerResultFromJsonString(brokerResultString);
        if (brokerResult != null && brokerResult.isSuccess()) {
            return;
        }

        Logger.warn(methodTag, "Failed to remove account.");
        throw getBaseExceptionFromBundle(bundle);
    }

    @NonNull
    public Bundle bundleFromDeviceMode(final boolean isSharedDevice) {
        final Bundle resultBundle = new Bundle();
        resultBundle.putBoolean(BROKER_DEVICE_MODE, isSharedDevice);
        return resultBundle;
    }

    public boolean getDeviceModeFromResultBundle(@NonNull final Bundle bundle) throws BaseException {
        if (!bundle.containsKey(BROKER_DEVICE_MODE)) {
            throw new MsalBrokerResultAdapter().getBaseExceptionFromBundle(bundle);
        }

        return bundle.getBoolean(BROKER_DEVICE_MODE);
    }

    @NonNull
    public ClientException getExceptionForEmptyResultBundle() {
        return new ClientException(INVALID_BROKER_BUNDLE, "Broker Result not returned from Broker.");
    }

    /**
     * Deserializes the {@link GenerateShrResult} object from the broker response {@link Bundle}.
     *
     * @param resultBundle The result Bundle produced by the broker.
     * @return The deserialized GenerateShrResult object containing the result (or corresponding
     * error).
     */
    public GenerateShrResult getGenerateShrResultFromResultBundle(@NonNull final Bundle resultBundle) {
        final String resultJson = resultBundle.getString(BROKER_GENERATE_SHR_RESULT);
        final GenerateShrResult shrResult = AuthenticationSchemeTypeAdapter.getGsonInstance().fromJson(
                resultJson,
                GenerateShrResult.class
        );

        return shrResult;
    }

    /**
     * Checks if the provided {@link Bundle} contains a key indicating the preferred auth method.
     *
     * @param bundle The {@link Bundle} to check.
     * @return The {@link PreferredAuthMethod} if the bundle contains the key.
     * @throws BaseException If the bundle does not contain the key.
     */
    public PreferredAuthMethod getPreferredAuthMethodFromResultBundle(@Nullable final Bundle bundle) throws BaseException {
        final String methodTag = TAG + ":getPreferredAuthMethodFromResultBundle";
        if (bundle == null) {
            throw getExceptionForEmptyResultBundle();
        }
        if (!bundle.containsKey(PREFERRED_AUTH_METHOD_CODE)) {
            throw new MsalBrokerResultAdapter().getBaseExceptionFromBundle(bundle);
        }
        final int preferredAuthMethodCode = bundle.getInt(PREFERRED_AUTH_METHOD_CODE);
        try {
            return PreferredAuthMethod.fromCode(preferredAuthMethodCode);
        } catch (final NoSuchElementException e) {
            final ClientException exception = new ClientException(
                    ClientException.CLIENT_UPDATE_REQUIRED,
                    "Preferred auth method code "+ preferredAuthMethodCode +" not recognized.",
                    e
            );
            Logger.error(methodTag, exception.getMessage(), exception);
            throw exception;
        }
    }

    /**
     * Gets the {@link AadDeviceIdRecord} from the result bundle.
     * record part of ICachedRecord is returned.
     * @param resultBundle The result bundle from the broker.
     * @throws BaseException
     */
    public AadDeviceIdRecord aadDeviceIdRecordFromBundle(@NonNull final Bundle resultBundle) throws BaseException {
        final BrokerResult brokerResult = brokerResultFromBundle(resultBundle);
        final AadDeviceIdRecord aadDeviceIdRecord = brokerResult.getAadDeviceIdRecord();
        if (aadDeviceIdRecord == null) {
            throw this.getBaseExceptionFromBundle(resultBundle);
        }
        return aadDeviceIdRecord;
    }

    /**
     * Gets the supported web apps contract string from the result bundle.
     * @param resultBundle The result bundle from the broker.
     */
    @NonNull
    public String getSupportedWebAppsContractFromBundle(@NonNull final Bundle resultBundle) throws ClientException {
        final String result = resultBundle.getString(BROKER_WEBAPPS_GET_CONTRACTS_RESULT);
        if (result == null) {
            throw new ClientException(INVALID_BROKER_BUNDLE, WEBAPPS_ENTRY_IS_NULL_ERROR + " for " + BROKER_WEBAPPS_GET_CONTRACTS_RESULT);
        }
        return result;
    }

    /**
     * Gets the execute web app request result string from the result bundle.
     *
     * @param resultBundle The result bundle from the broker.
     * @return The result string from the web app execution.
     */
    @NonNull
    public String getExecuteWebAppRequestResultFromBundle(@NonNull final Bundle resultBundle) throws ClientException {
        final String methodTag = TAG + ":getExecuteWebAppRequestResultFromBundle";
        final String errorMessage = "For interactive request, WebApps entry in bundle null for ";
        // Expect success payload or error fields reused from BrokerResult
        if (resultBundle.containsKey(BROKER_WEB_APPS_SUCCESSFUL_RESULT_COMPRESSED)) {
            byte[] compressedBytes = resultBundle.getByteArray(BROKER_WEB_APPS_SUCCESSFUL_RESULT_COMPRESSED);
            if (compressedBytes != null) {
                try {
                    return GzipUtil.decompressBytesToString(compressedBytes);
                } catch (final IOException e) {
                    // We should never hit this ideally unless the string/bytes are malformed for some unknown reason.
                    Logger.error(methodTag, "Failed to decompress broker result :", e);
                    throw new ClientException(INVALID_BROKER_BUNDLE, "Failed to decompress broker result", e);
                }
            } else {
                throw new ClientException(INVALID_BROKER_BUNDLE, errorMessage + BROKER_WEB_APPS_SUCCESSFUL_RESULT_COMPRESSED);
            }
        } else if (resultBundle.containsKey(BROKER_WEB_APPS_SUCCESSFUL_RESULT)) {
            final String result = resultBundle.getString(BROKER_WEB_APPS_SUCCESSFUL_RESULT);
            if (result == null) {
                throw new ClientException(INVALID_BROKER_BUNDLE, errorMessage + BROKER_WEB_APPS_SUCCESSFUL_RESULT);
            }
            return result;
        } else if (resultBundle.containsKey(BROKER_WEB_APPS_ERROR_RESULT)) {
            final String result = resultBundle.getString(BROKER_WEB_APPS_ERROR_RESULT);
            if (result == null) {
                throw new ClientException(INVALID_BROKER_BUNDLE, errorMessage + BROKER_WEB_APPS_ERROR_RESULT);
            }
            return result;
        } else {
            throw new ClientException(INVALID_BROKER_BUNDLE, "For interactive request, no response or error found in bundle.");
        }
    }
}
