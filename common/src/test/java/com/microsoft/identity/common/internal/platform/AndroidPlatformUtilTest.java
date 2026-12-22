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
package com.microsoft.identity.common.internal.platform;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;

import androidx.test.core.app.ApplicationProvider;

import com.microsoft.identity.common.BuildConfig;
import com.microsoft.identity.common.adal.internal.AuthenticationConstants;
import com.microsoft.identity.common.internal.broker.BrokerData;
import com.microsoft.identity.common.internal.broker.PackageHelper;
import com.microsoft.identity.common.java.constants.FidoConstants;
import com.microsoft.identity.common.java.exception.ClientException;
import com.microsoft.identity.common.java.exception.ErrorStrings;
import com.microsoft.identity.common.java.opentelemetry.AttributeName;

import org.junit.Test;
import org.junit.Assume;
import org.mockito.Mockito;
import org.mockito.MockedConstruction;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowPackageManager;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;

@RunWith(RobolectricTestRunner.class)
public class AndroidPlatformUtilTest {

    final Map.Entry<String, String> webauthnParam = new AbstractMap.SimpleEntry<>(
    FidoConstants.WEBAUTHN_QUERY_PARAMETER_FIELD,
    FidoConstants.WEBAUTHN_QUERY_PARAMETER_VALUE
    );
    final ArrayList<Map.Entry<String, String>> emptyList = new ArrayList<>();
    final ArrayList<Map.Entry<String, String>> singleList = new ArrayList<>(Collections.singletonList(new AbstractMap.SimpleEntry<>("foo", "1")));
    final ArrayList<Map.Entry<String, String>> alreadyInList = new ArrayList<>(Collections.singletonList((webauthnParam)));

    @Test
    @Config(sdk = 28)
    public void testUpdateWithOrDeleteWebAuthnParam_emptyListWebAuthnCapable() {
        final ArrayList<Map.Entry<String, String>> list = AndroidPlatformUtil.updateWithOrDeleteWebAuthnParam(emptyList, true);
        assertTrue(list.contains(webauthnParam));
    }

    @Test
    @Config(sdk = 28)
    public void testUpdateWithOrDeleteWebAuthnParam_emptyListNotWebAuthnCapable() {
        final ArrayList<Map.Entry<String, String>> list = AndroidPlatformUtil.updateWithOrDeleteWebAuthnParam(emptyList, false);
        assertFalse(list.contains(webauthnParam));
    }

    @Test
    @Config(sdk = 28)
    public void testUpdateWithOrDeleteWebAuthnParam_singleListWebAuthnCapable() {
        final ArrayList<Map.Entry<String, String>> list = AndroidPlatformUtil.updateWithOrDeleteWebAuthnParam(singleList, true);
        assertTrue(list.contains(webauthnParam));
    }

    @Test
    @Config(sdk = 28)
    public void testUpdateWithOrDeleteWebAuthnParam_singleListNotWebAuthnCapable() {
        final ArrayList<Map.Entry<String, String>> list = AndroidPlatformUtil.updateWithOrDeleteWebAuthnParam(singleList, false);
        assertFalse(list.contains(webauthnParam));
    }

    @Test
    @Config(sdk = 28)
    public void testUpdateWithOrDeleteWebAuthnParam_alreadyInListWebAuthnCapable() {
        final ArrayList<Map.Entry<String, String>> list = AndroidPlatformUtil.updateWithOrDeleteWebAuthnParam(alreadyInList, true);
        assertTrue(list.contains(webauthnParam));
    }

    @Test
    @Config(sdk = 28)
    public void testUpdateWithOrDeleteWebAuthnParam_alreadyListNotWebAuthnCapable() {
        final ArrayList<Map.Entry<String, String>> list = AndroidPlatformUtil.updateWithOrDeleteWebAuthnParam(alreadyInList, false);
        // We don't remove, since the app could be doing the per-request option and manually adding the param.
        assertTrue(list.contains(webauthnParam));
    }

    @Test
    @Config(sdk = 26)
    public void testUpdateWithOrDeleteWebAuthnParam_emptyListWebAuthnCapableLowOs() {
        final ArrayList<Map.Entry<String, String>> list = AndroidPlatformUtil.updateWithOrDeleteWebAuthnParam(emptyList, true);
        assertFalse(list.contains(webauthnParam));
    }

    @Test
    @Config(sdk = 26)
    public void testUpdateWithOrDeleteWebAuthnParam_singleListWebAuthnCapableLowOs() {
        final ArrayList<Map.Entry<String, String>> list = AndroidPlatformUtil.updateWithOrDeleteWebAuthnParam(singleList, true);
        assertFalse(list.contains(webauthnParam));
    }

    @Test
    @Config(sdk = 26)
    public void testUpdateWithOrDeleteWebAuthnParam_alreadyInListWebAuthnCapableLowOs() {
        final ArrayList<Map.Entry<String, String>> list = AndroidPlatformUtil.updateWithOrDeleteWebAuthnParam(alreadyInList, true);
        assertFalse(list.contains(webauthnParam));
    }

    // ---- isValidCallingApp(redirectUri, packageName, callingUid) (AB#3687466): real getPackagesForUid
    //      caller-ownership membership. The uid-ownership check runs before the redirect-URI check, so a
    //      spoofed caller is rejected with UNKNOWN_CALLER regardless of the redirect argument; an owned
    //      caller falls through to the redirect check (which returns false here for these synthetic
    //      packages, i.e. no exception). ----------------------------------------------------------------

    private static final int OWNER_UID = 20001;
    private static final int UNMAPPED_UID = 99999;
    private static final String OWNED_PACKAGE = "com.test.callerapp";
    private static final String COMPANION_PACKAGE = "com.test.callerapp.companion";
    private static final String OTHER_PACKAGE = "com.microsoft.emmx";
    private static final String DUMMY_REDIRECT = "msauth://com.test.callerapp/signature";

    private AndroidPlatformUtil platformUtil() {
        return new AndroidPlatformUtil(ApplicationProvider.getApplicationContext(), null);
    }

    private ShadowPackageManager shadowPackageManager() {
        final Context context = ApplicationProvider.getApplicationContext();
        return Shadows.shadowOf(context.getPackageManager());
    }

    private void assertUnknownCaller(final int callingUid, final String callerPackageName) {
        try {
            platformUtil().isValidCallingApp(DUMMY_REDIRECT, callerPackageName, callingUid);
            fail("Expected ClientException(UNKNOWN_CALLER) for uid=" + callingUid
                    + " caller=" + callerPackageName);
        } catch (final ClientException e) {
            assertEquals(ErrorStrings.UNKNOWN_CALLER, e.getErrorCode());
        }
    }

    @Test
    @Config(sdk = 28)
    public void isValidCallingApp_callerOwnedByUid_passesCallerCheck() throws ClientException {
        shadowPackageManager().setPackagesForUid(OWNER_UID, OWNED_PACKAGE);

        // The self-reported caller package is owned by the attested uid: the caller-ownership check does not
        // throw (the redirect-URI result is irrelevant to this assertion).
        platformUtil().isValidCallingApp(DUMMY_REDIRECT, OWNED_PACKAGE, OWNER_UID);
    }

    @Test
    @Config(sdk = 28)
    public void isValidCallingApp_sharedUidCallerIsOneOfPackages_passesCallerCheck() throws ClientException {
        shadowPackageManager().setPackagesForUid(OWNER_UID, OWNED_PACKAGE, COMPANION_PACKAGE);

        // A shared-uid caller naming any package the uid owns is accepted by the caller-ownership check.
        platformUtil().isValidCallingApp(DUMMY_REDIRECT, COMPANION_PACKAGE, OWNER_UID);
    }

    @Test
    @Config(sdk = 28)
    public void isValidCallingApp_callerNotOwnedByUid_throwsUnknownCaller() {
        shadowPackageManager().setPackagesForUid(OWNER_UID, OWNED_PACKAGE);

        // The uid owns OWNED_PACKAGE, but the request self-reports a victim package it does not own.
        assertUnknownCaller(OWNER_UID, OTHER_PACKAGE);
    }

    @Test
    @Config(sdk = 28)
    public void isValidCallingApp_emptyCallerPackage_throwsUnknownCaller() {
        shadowPackageManager().setPackagesForUid(OWNER_UID, OWNED_PACKAGE);

        // An empty caller package is not owned by the uid: rejected fail-closed (no backfill).
        assertUnknownCaller(OWNER_UID, "");
    }

    @Test
    @Config(sdk = 28)
    public void isValidCallingApp_uidResolvesToNoPackage_throwsUnknownCaller() {
        // No packages mapped for the uid: getPackagesForUid returns null -> empty owned set -> fail closed.
        assertUnknownCaller(UNMAPPED_UID, OWNED_PACKAGE);
    }

    @Test
    @Config(sdk = 26)
    public void redirectDiagnostics_captureTrustedOperandsAndExplainMismatches() throws ClientException {
        Assume.assumeFalse(BuildConfig.bypassRedirectUriCheck);
        final String expected = installSignedCaller();
        final String differentCertificate =
                expected.substring(0, expected.lastIndexOf('/') + 1) + "AAAAAAAAAAAAAAAAAAAAAAAAAAA%3D";
        final String[][] cases = {
                {expected, "match"},
                {expected.toUpperCase(java.util.Locale.ROOT), "match"},
                {expected.replace(OWNED_PACKAGE, OTHER_PACKAGE), "package_component_mismatch"},
                {differentCertificate, "certificate_component_mismatch"},
                {expected.replace("%3D", "="), "representation_mismatch"}
        };
        for (final String[] entry : cases) {
            final boolean match = "match".equals(entry[1]);
            final Span span = validateWithDiagnostics(entry[0], match, true);
            if (match) {
                Mockito.verify(span).setAttribute(AttributeName.redirect_uri.name(), entry[0]);
            } else {
                Mockito.verify(span, Mockito.never()).setAttribute(
                        Mockito.eq(AttributeName.redirect_uri.name()), Mockito.anyString());
            }
            Mockito.verify(span).setAttribute(AttributeName.expected_redirect_uri.name(), expected);
            Mockito.verify(span).setAttribute(AttributeName.redirect_validation_result.name(), entry[1]);
            Mockito.verify(span).setAttribute(AttributeName.redirect_uri_redacted.name(), !match);
        }
    }

    @Test
    @Config(sdk = 26)
    public void redirectDiagnostics_trustedAuthenticatorAliasIsAcceptedButWithheld() throws ClientException {
        Assume.assumeFalse(BuildConfig.bypassRedirectUriCheck);
        final String packageName = AuthenticationConstants.Broker.AZURE_AUTHENTICATOR_APP_PACKAGE_NAME;
        final String supplied = AuthenticationConstants.Broker.BROKER_REDIRECT_URI;
        shadowPackageManager().setPackagesForUid(OWNER_UID, packageName);
        final String signatureDigest = "synthetic-signature-digest";
        final String expected = PackageHelper.getBrokerRedirectUrl(packageName, signatureDigest);
        final Span span = Mockito.mock(Span.class, Mockito.CALLS_REAL_METHODS);
        try (final MockedConstruction<PackageHelper> ignored = Mockito.mockConstruction(
                PackageHelper.class, (helper, context) -> {
                    Mockito.when(helper.getSha1SignatureForPackage(packageName)).thenReturn(signatureDigest);
                    Mockito.when(helper.getSha512SignatureForPackage(packageName)).thenReturn(
                            BrokerData.getProdMicrosoftAuthenticator().getSigningCertificateThumbprint());
                });
             final Scope scope = span.makeCurrent()) {
            assertTrue(platformUtil().isValidCallingApp(supplied, packageName, OWNER_UID, true));
        }
        Mockito.verify(span).setAttribute(AttributeName.redirect_validation_result.name(), "broker_redirect_match");
        Mockito.verify(span).setAttribute(AttributeName.expected_redirect_uri.name(), expected);
        Mockito.verify(span).setAttribute(AttributeName.redirect_uri_redacted.name(), true);
        Mockito.verify(span, Mockito.never()).setAttribute(
                Mockito.eq(AttributeName.redirect_uri.name()), Mockito.anyString());
    }

    @Test
    @Config(sdk = 26)
    public void redirectDiagnostics_redactUnsafeUrisAndExplainFailure() throws ClientException {
        Assume.assumeFalse(BuildConfig.bypassRedirectUriCheck);
        final String expected = installSignedCaller();
        final String[][] cases = {
                {expected.replace("msauth:", "https:"), "scheme_mismatch"},
                {expected + "?login_hint=user@example.com", "unexpected_uri_components"},
                {expected + "#access_token=secret", "unexpected_uri_components"},
                {"msauth://" + OWNED_PACKAGE + "/user@example.com", "certificate_component_mismatch"},
                {"msauth://alice.smith/PasswordPasswordPassword123%3D", "package_component_mismatch"},
                {"msauth://" + OWNED_PACKAGE + "/PasswordPasswordPassword123%3D", "certificate_component_mismatch"}
        };
        for (final String[] entry : cases) {
            final Span span = validateWithDiagnostics(entry[0], false, true);
            Mockito.verify(span, Mockito.never()).setAttribute(
                    Mockito.eq(AttributeName.redirect_uri.name()), Mockito.anyString());
            Mockito.verify(span).setAttribute(AttributeName.expected_redirect_uri.name(), expected);
            Mockito.verify(span).setAttribute(AttributeName.redirect_validation_result.name(), entry[1]);
            Mockito.verify(span).setAttribute(AttributeName.redirect_uri_redacted.name(), true);
        }
    }

    @Test
    @Config(sdk = 26)
    public void redirectDiagnostics_optOutDoesNotRecordAttributes() throws ClientException {
        final String expected = installSignedCaller();
        final Span span = validateWithDiagnostics(expected, true, false);
        Mockito.verify(span, Mockito.never()).setAttribute(Mockito.anyString(), Mockito.anyString());
        Mockito.verify(span, Mockito.never()).setAttribute(Mockito.anyString(), Mockito.anyBoolean());
    }

    @Test
    @Config(sdk = 26)
    public void redirectDiagnostics_bypassWithholdsUriAndRespectsOptIn() throws ClientException {
        Assume.assumeTrue(BuildConfig.DEBUG);
        installSignedCaller();
        final String supplied = "msauth://com.microsoft.teams/VCpKgbYCXucoq1mZ4BZPsh5taNE=";
        for (final boolean enabled : new boolean[]{false, true}) {
            final Span span = validateWithDiagnostics(supplied, true, enabled);
            if (enabled) {
                Mockito.verify(span).setAttribute(AttributeName.redirect_validation_result.name(), "bypassed");
                Mockito.verify(span).setAttribute(AttributeName.redirect_uri_redacted.name(), true);
            } else {
                Mockito.verify(span, Mockito.never()).setAttribute(Mockito.anyString(), Mockito.anyString());
                Mockito.verify(span, Mockito.never()).setAttribute(Mockito.anyString(), Mockito.anyBoolean());
            }
            Mockito.verify(span, Mockito.never()).setAttribute(
                    Mockito.eq(AttributeName.redirect_uri.name()), Mockito.anyString());
            Mockito.verify(span, Mockito.never()).setAttribute(
                    Mockito.eq(AttributeName.expected_redirect_uri.name()), Mockito.anyString());
        }
    }

    @Test
    @Config(sdk = 26)
    public void redirectDiagnostics_missingSuppliedUriIsDistinctFromSchemeMismatch() throws ClientException {
        Assume.assumeFalse(BuildConfig.bypassRedirectUriCheck);
        final String expected = installSignedCaller();
        final Span span = validateWithDiagnostics("", false, true);
        Mockito.verify(span).setAttribute(AttributeName.redirect_validation_result.name(), "missing_redirect");
        Mockito.verify(span).setAttribute(AttributeName.expected_redirect_uri.name(), expected);
        Mockito.verify(span).setAttribute(AttributeName.redirect_uri_redacted.name(), true);
        Mockito.verify(span, Mockito.never()).setAttribute(
                Mockito.eq(AttributeName.redirect_uri.name()), Mockito.anyString());
    }

    @Test
    @Config(sdk = 26)
    public void redirectDiagnostics_distinguishUnavailableExpectedUri() throws ClientException {
        Assume.assumeFalse(BuildConfig.bypassRedirectUriCheck);
        final String supplied = installSignedCaller();
        final PackageInfo info = new PackageInfo();
        info.packageName = OWNED_PACKAGE;
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = OWNED_PACKAGE;
        info.applicationInfo.uid = OWNER_UID;
        info.signatures = new Signature[0];
        shadowPackageManager().installPackage(info);
        for (final String redirect : new String[]{supplied, ""}) {
            final Span span = validateWithDiagnostics(redirect, redirect.isEmpty(), true);
            Mockito.verify(span, Mockito.never()).setAttribute(
                    Mockito.eq(AttributeName.expected_redirect_uri.name()), Mockito.anyString());
            Mockito.verify(span, Mockito.never()).setAttribute(
                    Mockito.eq(AttributeName.redirect_uri.name()), Mockito.anyString());
            Mockito.verify(span).setAttribute(AttributeName.redirect_uri_redacted.name(), true);
            Mockito.verify(span).setAttribute(
                    AttributeName.redirect_validation_result.name(), "expected_redirect_unavailable");
        }
    }

    @Test
    @Config(sdk = 26)
    public void redirectDiagnostics_uidCheckStillPrecedesTelemetry() {
        final String expected = installSignedCaller();
        final Span span = Mockito.mock(Span.class, Mockito.CALLS_REAL_METHODS);
        try (final Scope ignored = span.makeCurrent()) {
            try {
                platformUtil().isValidCallingApp(expected, OWNED_PACKAGE, UNMAPPED_UID, true);
                fail("Expected caller ownership rejection");
            } catch (final ClientException exception) {
                assertEquals(ErrorStrings.UNKNOWN_CALLER, exception.getErrorCode());
            }
        }
        Mockito.verify(span, Mockito.never()).setAttribute(Mockito.anyString(), Mockito.anyString());
    }

    private String installSignedCaller() {
        final PackageInfo info = new PackageInfo();
        info.packageName = OWNED_PACKAGE;
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = OWNED_PACKAGE;
        info.applicationInfo.uid = OWNER_UID;
        info.signatures = new Signature[]{new Signature("00112233445566778899")};
        shadowPackageManager().installPackage(info);
        shadowPackageManager().setPackagesForUid(OWNER_UID, OWNED_PACKAGE);
        return PackageHelper.getBrokerRedirectUri(ApplicationProvider.getApplicationContext(), OWNED_PACKAGE);
    }

    private Span validateWithDiagnostics(final String supplied, final boolean expectedValid,
                                         final boolean enabled) throws ClientException {
        final Span span = Mockito.mock(Span.class, Mockito.CALLS_REAL_METHODS);
        try (final Scope ignored = span.makeCurrent()) {
            assertEquals(expectedValid,
                    platformUtil().isValidCallingApp(supplied, OWNED_PACKAGE, OWNER_UID, enabled));
        }
        return span;
    }
}
