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
package com.microsoft.identity.common.java.util;

import com.microsoft.identity.common.java.commands.ICommand;
import com.microsoft.identity.common.java.exception.ClientException;
import com.microsoft.identity.common.java.exception.ErrorStrings;

import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;

import javax.net.ssl.KeyManagerFactory;

import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.Nullable;

public interface IPlatformUtil {
    /**
     * Gets version of the installed Company Portal app.
     * Returns null if the app is not installed, the value cannot be retrieved, or this operation is not supported.
     */
    @Nullable
    String getInstalledCompanyPortalVersion();

    /**
     * Check if the network is available. If the network is unavailable, {@link ClientException}
     * will throw with error code {@link ErrorStrings#NO_NETWORK_CONNECTION_POWER_OPTIMIZATION}
     * when connection is not available to refresh token because power optimization is enabled, or
     * throw with error code {@link ErrorStrings#DEVICE_NETWORK_NOT_AVAILABLE} otherwise.
     *
     * @param performPowerOptimizationCheck True, if power optimization checks should be performed.
     *                                      False otherwise.
     * @throws ClientException throw network exception
     */
    void throwIfNetworkNotAvailable(final boolean performPowerOptimizationCheck) throws ClientException;

    /**
     * Clear all cookies from embedded webview.
     * This might be a blocking call, so should not be called on UI thread.
     */
    void removeCookiesFromWebView();

    /**
     * Validate that the app owns the redirect URI.
     * Returns true if nothing goes wrong.
     *
     * @deprecated This overload performs only the redirect-URI ownership check and does <em>not</em>
     * validate the caller against the OS-attested calling uid. For the silent broker token path prefer
     * {@link #isValidCallingApp(String, String, int)}, which additionally rejects request-bundle caller
     * spoofing (AB#3687466). Retained for the interactive path and platforms/flows that have no
     * OS-attested per-app caller uid.
     */
    @Deprecated
    boolean isValidCallingApp(@NonNull final String redirectUri, @NonNull final String packageName);

    /**
     * Caller-validating overload of {@link #isValidCallingApp(String, String)} that additionally rejects
     * request-bundle caller spoofing (AB#3687466). An implementation with an OS-attested per-app caller
     * model (e.g. {@code AndroidPlatformUtil}) <strong>must override</strong> this to first assert that
     * {@code packageName} (the self-reported caller package from the untrusted request bundle) is owned by
     * the app that owns the kernel-attested {@code callingUid}, rejecting a mismatch fail-closed with
     * {@code ClientException(unknown_caller)}, before applying the redirect-URI check. That ownership check
     * must run <em>before</em> any redirect-URI short-circuit, so it cannot be bypassed.
     *
     * <p>The default implementation performs <em>no</em> uid check and simply delegates to
     * {@link #isValidCallingApp(String, String)} — appropriate for platforms with no per-app uid model
     * (e.g. Linux) and for test doubles. Broker uses this overload to admit the original silent
     * caller before local execution or passthrough when {@code VALIDATE_SILENT_CALLER} is enabled;
     * the two-argument overload remains available when the flight is disabled.
     *
     * @param redirectUri  the redirect URI to validate ownership of.
     * @param packageName  the self-reported caller package from the (untrusted) request bundle.
     * @param callingUid   the kernel-attested calling uid ({@code Binder.getCallingUid()}).
     * @return {@code true} if the app owns the redirect URI; {@code false} otherwise.
     * @throws ClientException with {@code unknown_caller} if an overriding implementation determines that
     *                         {@code packageName} does not match the uid's packages, or the uid resolves to
     *                         no package.
     */
    default boolean isValidCallingApp(@NonNull final String redirectUri,
                                      @NonNull final String packageName,
                                      final int callingUid) throws ClientException {
        return isValidCallingApp(redirectUri, packageName);
    }

    /**
     * Validates caller ownership and optionally records redirect comparison diagnostics on the
     * current span. Android records the expected native URI, a bounded comparison result, and the
     * supplied URI only if it matches the redirect constructed from the installed caller's
     * package and certificate. Unavailable expected URIs are omitted.
     * Platforms without diagnostic support retain the existing validation behavior.
     *
     * @param redirectUri the supplied redirect URI
     * @param packageName the caller package
     * @param callingUid the OS-attested caller uid
     * @param recordRedirectUriValidation whether to record comparison diagnostics
     * @return whether the caller owns the redirect URI
     * @throws ClientException if caller ownership validation fails
     */
    default boolean isValidCallingApp(@NonNull final String redirectUri,
                                      @NonNull final String packageName,
                                      final int callingUid,
                                      final boolean recordRedirectUriValidation) throws ClientException {
        return isValidCallingApp(redirectUri, packageName, callingUid);
    }

    /**
     * Validates that the calling uid belongs to an acceptable app for web apps.
     *
     * @param callingUid the calling uid to validate
     * @throws ClientException if the calling uid is not valid
     * @throws UnsupportedOperationException if the instance does not support this operation
     */
    void isValidCallingAppForWebApps(int callingUid) throws ClientException, UnsupportedOperationException;

    /**
     * Retrieve the Intune MAM enrollment id for the given user and package from
     * the Intune Company Portal, if available.
     *
     * @param userId      object id of the user for whom a token is being acquired.
     * @param packageName name of the package requesting the token.
     * @return the enrollment id, or null if enrollment id can't be retrieved.
     */
    @Nullable
    String getEnrollmentId(@NonNull final String userId, @NonNull final String packageName);

    /**
     * An operation to be triggered when result of a {@link ICommand} is returned.
     */
    void onReturnCommandResult(@NonNull final ICommand<?> command);

    /**
     * @return a view of the elapsed time in nanoseconds.  This is *only useful* as a measure of
     * time differences to other points acquired from this precise method in the same thread.
     */
    long getNanosecondTime();

    /**
     * Posts a runnable for returning the command execution result.
     */
    void postCommandResult(@NonNull final Runnable runnable);

    /**
     * BouncyCastle doesn't play well with Conscrypt (Android 11's default SSLSocket implementation)
     * https://developer.android.com/about/versions/11/behavior-changes-all#ssl-sockets-conscrypt
     * <p>
     * This causes the DRS request TLS handshake to fail - 'key not found' - even if cert is provided.
     * <p>
     * As a short-term work around, we're going to use the 'default' KeyManagerFactory in Android,
     * and keeps using BouncyCastle in Linux.
     * <p>
     * Long term, we're going to move away from platform's default implementation
     * and use external libraries that are FIPS compliant.
     * <p>
     * We use KeyManagerFactory to construct an {@link javax.net.ssl.SSLContext} object
     * with a WPJ certificate - to authenticate into DRS (via TLS challenge).
     *
     * See <a href="https://developer.android.com/reference/javax/net/ssl/KeyManagerFactory">KeyManagerFactory</a>
     **/
    KeyManagerFactory getSslContextKeyManagerFactory() throws NoSuchAlgorithmException;

    /**
     * Returns the package name of the app for which the uid is supplied.
     *
     * @param uid the uid of the app for which to return package name
     * @return package name
     */
    @Nullable
    String getPackageNameFromUid(final int uid);

    /**
     * We might want to add (or remove) extra query parameters which are specific to each platform.
     * @param originalList existing list of extra query parameters to
     * @return a list of extra query parameters, or null.
     */
    @Nullable
    List<Map.Entry<String, String>> updateWithAndGetPlatformSpecificExtraQueryParameters(@Nullable List<Map.Entry<String, String>> originalList);

    /**
     * Checks if the current process is a broker process.
     *
     * @return true if running in a broker process, false otherwise.
     */
    boolean isBrokerProcess();
}
