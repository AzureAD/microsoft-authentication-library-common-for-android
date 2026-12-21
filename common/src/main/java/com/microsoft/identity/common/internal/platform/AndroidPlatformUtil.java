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
package com.microsoft.identity.common.internal.platform;

import static com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.COMPANY_PORTAL_APP_PACKAGE_NAME;
import static com.microsoft.identity.common.java.constants.FidoConstants.WEBAUTHN_QUERY_PARAMETER_FIELD;
import static com.microsoft.identity.common.java.constants.FidoConstants.WEBAUTHN_QUERY_PARAMETER_VALUE;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserManager;

import com.microsoft.identity.common.BuildConfig;
import com.microsoft.identity.common.adal.internal.AuthenticationConstants;
import com.microsoft.identity.common.adal.internal.net.DefaultConnectionService;
import com.microsoft.identity.common.internal.broker.BrokerData;
import com.microsoft.identity.common.internal.broker.IntuneMAMEnrollmentIdGateway;
import com.microsoft.identity.common.internal.broker.PackageHelper;
import com.microsoft.identity.common.internal.ui.webview.WebViewUtil;
import com.microsoft.identity.common.internal.util.ProcessUtil;
import com.microsoft.identity.common.java.commands.ICommand;
import com.microsoft.identity.common.java.commands.InteractiveTokenCommand;
import com.microsoft.identity.common.java.commands.parameters.InteractiveTokenCommandParameters;
import com.microsoft.identity.common.java.exception.ClientException;
import com.microsoft.identity.common.java.exception.ErrorStrings;
import com.microsoft.identity.common.java.flighting.CommonFlight;
import com.microsoft.identity.common.java.flighting.CommonFlightsManager;
import com.microsoft.identity.common.java.logging.Logger;
import com.microsoft.identity.common.java.opentelemetry.AttributeName;
import com.microsoft.identity.common.java.opentelemetry.SpanExtension;
import com.microsoft.identity.common.java.util.IPlatformUtil;
import com.microsoft.identity.common.java.util.StringUtil;

import java.security.NoSuchAlgorithmException;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import javax.net.ssl.KeyManagerFactory;

import io.opentelemetry.api.trace.Span;
import edu.umd.cs.findbugs.annotations.Nullable;
import lombok.AllArgsConstructor;
import lombok.NonNull;

@AllArgsConstructor
public class AndroidPlatformUtil implements IPlatformUtil {
    private static final String TAG = AndroidPlatformUtil.class.getSimpleName();

    @NonNull
    private final Context mContext;

    @Nullable
    private final Activity mActivity;

    @Nullable
    @Override
    public String getInstalledCompanyPortalVersion() {
        try {
            final PackageInfo packageInfo =
                    mContext.getPackageManager().getPackageInfo(COMPANY_PORTAL_APP_PACKAGE_NAME, 0);
            return packageInfo.versionName;
        } catch (final PackageManager.NameNotFoundException e) {
            // CP is not installed. No need to do anything.
        }

        return null;
    }

    public void throwIfNetworkNotAvailable(final boolean performPowerOptimizationCheck)
            throws ClientException {

        final DefaultConnectionService connectionService = new DefaultConnectionService(mContext);

        if (performPowerOptimizationCheck && connectionService.isNetworkDisabledFromOptimizations()) {
            throw new ClientException(
                    ErrorStrings.NO_NETWORK_CONNECTION_POWER_OPTIMIZATION,
                    "Connection is not available to refresh token because power optimization is "
                            + "enabled. And the device is in doze mode or the app is standby");
        }

        if (CommonFlightsManager.INSTANCE.getFlightsProvider().isFlightEnabled(CommonFlight.DISABLE_NETWORK_CONNECTIVITY_CHECK)){
            // Skip the check.
            return;
        }

        if (!connectionService.isConnectionAvailable()) {
            throw new ClientException(
                    ErrorStrings.DEVICE_NETWORK_NOT_AVAILABLE,
                    "Connection is not available to refresh token");
        }
    }

    @Override
    public void removeCookiesFromWebView() {
        WebViewUtil.removeCookiesFromWebView(mContext);
    }

    @Override
    public boolean isValidCallingApp(@NonNull String redirectUri, @NonNull String packageName) {
        return isValidCallingApp(redirectUri, packageName, false);
    }

    private boolean isValidCallingApp(@NonNull final String redirectUri,
                                      @NonNull final String packageName,
                                      final boolean recordRedirectUriValidation) {
        final String methodTag = TAG + ":isValidCallingApp";

        if (BuildConfig.bypassRedirectUriCheck || isValidHubRedirectURIForNAATests(redirectUri)) {
            if (recordRedirectUriValidation) {
                SpanExtension.current().setAttribute(
                        AttributeName.redirect_validation_result.name(), "bypassed");
            }
            Logger.warn(methodTag, "Bypassing RedirectUri Check. This should not be enabled in PROD. "+ redirectUri);
            return true;
        }

        final String expectedBrokerRedirectUri = PackageHelper.getBrokerRedirectUri(mContext, packageName);
        boolean isValidBrokerRedirect = StringUtil.equalsIgnoreCase(redirectUri, expectedBrokerRedirectUri);
        if (packageName.equals(AuthenticationConstants.Broker.AZURE_AUTHENTICATOR_APP_PACKAGE_NAME)) {
            final PackageHelper info = new PackageHelper(mContext.getPackageManager());
            //For merely verifying that the app is AuthApp, use a 512 hash.
            final String signatureDigest = info.getSha512SignatureForPackage(packageName);
            if (BrokerData.getProdMicrosoftAuthenticator().getSigningCertificateThumbprint().equals(signatureDigest)
                    || BrokerData.getDebugMicrosoftAuthenticator().getSigningCertificateThumbprint().equals(signatureDigest)) {
                // If the caller is the Authenticator, check if the redirect uri matches with either
                // the one generated with package name and signature or broker redirect uri.
                isValidBrokerRedirect |= StringUtil.equalsIgnoreCase(redirectUri, AuthenticationConstants.Broker.BROKER_REDIRECT_URI);
            }
        }

        if (recordRedirectUriValidation) {
            recordRedirectUriValidation(redirectUri, expectedBrokerRedirectUri, isValidBrokerRedirect);
        }

        if (!isValidBrokerRedirect) {
            com.microsoft.identity.common.logging.Logger.error(
                    methodTag,
                    "Broker redirect uri is invalid. Expected: "
                            + expectedBrokerRedirectUri
                            + " Actual: "
                            + redirectUri
                    ,
                    null
            );
        }

        return isValidBrokerRedirect;
    }

    @Override
    public boolean isValidCallingApp(@NonNull final String redirectUri,
                                     @NonNull final String packageName,
                                     final int callingUid) throws ClientException {
        // SECURITY (AB#3687466): enforce the OS-attested caller ownership BEFORE the redirect-URI check
        // (and before any debug redirect bypass inside the two-argument overload), so caller-spoofing
        // rejection can never be short-circuited. Only if the caller owns the attested uid do we fall
        // through to the redirect-URI validation and return its boolean result.
        validateCallerOwnedByUid(callingUid, packageName);
        return isValidCallingApp(redirectUri, packageName);
    }

    @Override
    public boolean isValidCallingApp(@NonNull final String redirectUri,
                                     @NonNull final String packageName,
                                     final int callingUid,
                                     final boolean recordRedirectUriValidation) throws ClientException {
        if (!recordRedirectUriValidation) {
            return isValidCallingApp(redirectUri, packageName, callingUid);
        }
        validateCallerOwnedByUid(callingUid, packageName);
        return isValidCallingApp(redirectUri, packageName, true);
    }

    private static void recordRedirectUriValidation(@NonNull final String redirectUri,
                                                    @NonNull final String expectedRedirectUri,
                                                    final boolean valid) {
        final Span span = SpanExtension.current();
        final Uri supplied = Uri.parse(redirectUri);
        final String authority = supplied.getEncodedAuthority();
        final String path = supplied.getPath();
        final boolean safeToEmit = isSafeToEmitRedirectUri(redirectUri, supplied);
        if (safeToEmit) {
            span.setAttribute(AttributeName.redirect_uri.name(), redirectUri);
        }
        span.setAttribute(AttributeName.redirect_uri_redacted.name(), !safeToEmit);
        span.setAttribute(AttributeName.expected_redirect_uri.name(), expectedRedirectUri);

        final String result;
        final Uri expected = Uri.parse(expectedRedirectUri);
        if (valid) {
            result = StringUtil.equalsIgnoreCase(redirectUri, expectedRedirectUri)
                    ? "match" : "broker_redirect_match";
        } else if (StringUtil.isNullOrEmpty(expectedRedirectUri)) {
            result = "expected_redirect_unavailable";
        } else if (!StringUtil.equalsIgnoreCase(supplied.getScheme(), expected.getScheme())) {
            result = "scheme_mismatch";
        } else if (!StringUtil.equalsIgnoreCase(authority, expected.getEncodedAuthority())) {
            result = "package_component_mismatch";
        } else if (supplied.getQuery() != null || supplied.getFragment() != null) {
            result = "unexpected_uri_components";
        } else if (!StringUtil.equalsIgnoreCase(path, expected.getPath())) {
            result = "certificate_component_mismatch";
        } else {
            result = "representation_mismatch";
        }
        span.setAttribute(AttributeName.redirect_validation_result.name(), result);
    }

    private static boolean isSafeToEmitRedirectUri(@NonNull final String redirectUri,
                                                   @NonNull final Uri supplied) {
        final String authority = supplied.getEncodedAuthority();
        final String path = supplied.getPath();
        // Never export arbitrary caller-controlled URLs, identifiers, queries, or fragments.
        return redirectUri.length() <= 512
                && "msauth".equalsIgnoreCase(supplied.getScheme())
                && authority != null && authority.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*")
                && path != null && path.matches("/[A-Za-z0-9+/]{27}=")
                && supplied.getQuery() == null && supplied.getFragment() == null;
    }

    @Override
    public void isValidCallingAppForWebApps(int callingUid) throws ClientException, UnsupportedOperationException {
        // This operation is not supported in non-broker contexts.
        throw new UnsupportedOperationException("WebApp APIs are not functional in non-broker scenarios.");
    }

    /**
     * Asserts that {@code callerPackageName} (self-reported, from the untrusted request bundle) is owned by
     * the app that owns the kernel-attested {@code callingUid}, rejecting request-bundle caller spoofing
     * (AB#3687466) fail-closed. See {@link #isValidCallingApp(String, String, int)} for the wiring.
     *
     * @throws ClientException with {@code unknown_caller} if the package does not match the uid's packages,
     *                         or the uid resolves to no package.
     */
    private void validateCallerOwnedByUid(final int callingUid,
                                          @NonNull final String callerPackageName) throws ClientException {
        final String methodTag = TAG + ":validateCallerOwnedByUid";
        final String[] uidPackages = mContext.getPackageManager().getPackagesForUid(callingUid);
        final List<String> ownedPackages =
                uidPackages == null ? Collections.emptyList() : Arrays.asList(uidPackages);
        if (ownedPackages.isEmpty()) {
            Logger.error(methodTag,
                    "No package could be resolved for the OS-attested calling uid. Rejecting request.",
                    null);
            throw new ClientException(ErrorStrings.UNKNOWN_CALLER,
                    "Unable to resolve the calling package from the OS-attested calling uid.");
        }
        if (!ownedPackages.contains(callerPackageName)) {
            Logger.error(methodTag,
                    "Caller package in request bundle is not owned by the OS-attested calling uid. "
                            + "Rejecting potential impersonation.", null);
            throw new ClientException(ErrorStrings.UNKNOWN_CALLER,
                    "Caller package does not match the OS-attested calling app.");
        }
    }
    @Override
    @Nullable
    public String getEnrollmentId(@NonNull final String userId, @NonNull final String packageName) {
        return IntuneMAMEnrollmentIdGateway
                .getInstance().getEnrollmentId(
                        mContext,
                        userId,
                        packageName
                );
    }

    @Override
    public void onReturnCommandResult(@NonNull ICommand<?> command) {
        optionallyReorderTasks(command);
    }

    @Override
    public long getNanosecondTime() {
        return SystemClock.elapsedRealtimeNanos();
    }

    @Override
    public void postCommandResult(@NonNull Runnable runnable) {
        final Handler handler = new Handler(Looper.getMainLooper());
        handler.post(runnable);
    }

    @Override
    public KeyManagerFactory getSslContextKeyManagerFactory() throws NoSuchAlgorithmException {
        return KeyManagerFactory.getInstance("X509");
    }

    @Nullable
    @Override
    public String getPackageNameFromUid(int uid) {
        return mContext.getPackageManager().getNameForUid(uid);
    }

    @Override
    public List<Map.Entry<String, String>> updateWithAndGetPlatformSpecificExtraQueryParameters(@Nullable List<Map.Entry<String, String>> originalList) {
        return originalList;
    }

    /**
     * Updates the query string parameters with the WebAuthn capability parameter (or removes the parameter) if applicable.
     *
     * @param originalList The original list of query string parameters.
     * @param isWebAuthnCapable A boolean indicating whether the host app intends to be WebAuthn capable.
     */
    @NonNull
    public static ArrayList<Map.Entry<String, String>> updateWithOrDeleteWebAuthnParam(@NonNull final List<Map.Entry<String, String>> originalList,
                                                                                       final boolean isWebAuthnCapable) {
        final String methodTag = TAG + ":UpdateWithOrDeleteWebAuthnParam";
        final Map.Entry<String, String> webauthnParam = new AbstractMap.SimpleEntry<String, String>(
                WEBAUTHN_QUERY_PARAMETER_FIELD,
                WEBAUTHN_QUERY_PARAMETER_VALUE
        );
        final ArrayList<Map.Entry<String, String>> result = new ArrayList<>(originalList);
        // Check the OS version. As of the time this is written, passkeys are only supported on devices that run Android 9 (API 28) or higher.
        // https://developer.android.com/identity/sign-in/credential-manager
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            Logger.info(
                    methodTag,
                    "Device is running on an Android version less than 9 (API 28), which is the minimum level for passkeys."
            );

            // If we don't want to add this query string param, then we should also remove other instances of it that might be already present from MSAL/OneAuth-MSAL.
            result.remove(webauthnParam);
        } else if (isWebAuthnCapable && !originalList.contains(webauthnParam)) {
            result.add(webauthnParam);
        }
        return result;
    }

    /**
     * Check if the host app is running within a managed profile.
     * @param appContext current application context.
     * @return true if app is in a managed profile, false if in personal profile or OS is below LOLLIPOP.
     */
    public static boolean isInManagedProfile(@NonNull final Context appContext) {
        // If the device is running on Android R or above, we can use the UserManager method isManagedProfile.
        // Otherwise, if the device is running on Lollipop or above, we'll use DPM's isProfileOwnerApp. We return false for lower versions.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            final UserManager um = (UserManager) appContext.getSystemService(Context.USER_SERVICE);
            return um.isManagedProfile();
        } else {
            final DevicePolicyManager dpm = (DevicePolicyManager) appContext.getSystemService(Context.DEVICE_POLICY_SERVICE);
            final List<ComponentName> activeAdmins = dpm.getActiveAdmins();
            if (activeAdmins != null) {
                // If any active admin apps are the profile owner, then the current calling app is in a managed profile.
                for (final ComponentName admin : activeAdmins) {
                    final String packageName = admin.getPackageName();
                    if (dpm.isProfileOwnerApp(packageName)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * This method optionally re-orders tasks to bring the task that launched
     * the interactive activity to the foreground. This is useful when the activity provided
     * to us does not have a taskAffinity and as a result it's possible that other apps or the home
     * screen could be in the task stack ahead of the app that launched the interactive
     * authorization UI.
     *
     * @param command The BaseCommand.
     */
    private void optionallyReorderTasks(@NonNull final ICommand<?> command) {
        final String methodTag = TAG + ":optionallyReorderTasks";
        if (command instanceof InteractiveTokenCommand) {
            if (mActivity == null) {
                throw new IllegalStateException("Activity cannot be null in an interactive session.");
            }

            final InteractiveTokenCommand interactiveTokenCommand = (InteractiveTokenCommand) command;
            final InteractiveTokenCommandParameters interactiveTokenCommandParameters = (InteractiveTokenCommandParameters) interactiveTokenCommand.getParameters();
            if (interactiveTokenCommandParameters.getHandleNullTaskAffinity() && !hasTaskAffinity(mActivity)) {
                //If an interactive command doesn't have a task affinity bring the
                //task that launched the command to the foreground
                //In order for this to work the app has to have requested the re-order tasks permission
                //https://developer.android.com/reference/android/Manifest.permission#REORDER_TASKS
                //if the permission has not been granted nothing will happen if you just invoke the method
                final ActivityManager activityManager = (ActivityManager) mContext.getSystemService(Context.ACTIVITY_SERVICE);
                if (activityManager != null) {
                    activityManager.moveTaskToFront(mActivity.getTaskId(), 0);
                } else {
                    Logger.warn(methodTag, "ActivityManager was null; Unable to bring task for the foreground.");
                }
            }
        }
    }

    private static boolean hasTaskAffinity(@NonNull final Activity activity) {
        final String methodTag = TAG + ":hasTaskAffinity";
        final PackageManager packageManager = activity.getPackageManager();
        try {
            final ComponentName componentName = activity.getComponentName();
            final ActivityInfo startActivityInfo = componentName != null ? packageManager.getActivityInfo(componentName, 0) : null;
            if (startActivityInfo == null) {
                return false;
            }
            return startActivityInfo.taskAffinity != null;
        } catch (final PackageManager.NameNotFoundException e) {
            Logger.warn(
                    methodTag,
                    "Unable to get ActivityInfo for activity provided to start authorization."
            );

            //Normally all tasks have an affinity unless configured explicitly for multi-window support to not have one
            return true;
        }
    }

    private boolean isValidHubRedirectURIForNAATests(String redirectUri) {
        // The only allow-listed hub app on ESTS is Teams app. We cannot use our test app's clientId/redirecrURI for testing NAA scenarios
        // Below redirectURI is being used in our automation tests and also by OneAuth tests for NAA
        return BuildConfig.DEBUG && (redirectUri.equals("msauth://com.microsoft.teams/VCpKgbYCXucoq1mZ4BZPsh5taNE=")
                || redirectUri.equals("msauth://com.microsoft.teams/fcg80qvoM1YMKJZibjBwQcDfOno=")
                || redirectUri.equals("https://login.microsoftonline.com/common/oauth2/nativeclient"));
    }

    @Override
    public boolean isBrokerProcess(){
        return ProcessUtil.isBrokerProcess(mContext);
    }

    protected Context getContext() {
        return mContext;
    }
}
