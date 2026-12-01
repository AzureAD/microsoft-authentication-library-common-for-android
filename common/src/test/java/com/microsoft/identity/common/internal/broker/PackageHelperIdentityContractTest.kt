// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.broker

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Build
import android.util.Base64
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.MessageDigest

/** Covers package signing identity, broker redirect encoding, UID and install-state diagnostics. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class PackageHelperIdentityContractTest {
    private val packageName = "synthetic.app"
    private val packages = mock<PackageManager>()
    private val context = mock<Context>()
    private val helper = PackageHelper(packages)
    private val certificate = byteArrayOf(1, 7, 42, 91)

    @Test
    fun sha1ThumbprintUsesTheFirstCertificateInSigningHistory() {
        install(signatures = arrayOf(Signature(certificate), Signature(byteArrayOf(2))))

        assertEquals(digest("SHA-1"), helper.getSha1SignatureForPackage(packageName))
    }

    @Test
    fun sha512ThumbprintUsesApkSignersForPackagesWithMultipleSigners() {
        install(multiple = true)

        assertEquals(digest("SHA-512"), helper.getSha512SignatureForPackage(packageName))
    }

    @Test
    fun unknownPackageDoesNotReturnASigningThumbprint() {
        whenever(packages.getPackageInfo(eq(packageName), any<Int>()))
            .thenThrow(PackageManager.NameNotFoundException(packageName))

        assertNull(helper.getSha1SignatureForPackage(packageName))
        assertNull(helper.getSha512SignatureForPackage(packageName))
    }

    @Test
    fun missingSigningInfoDoesNotInventASigningIdentity() {
        whenever(packages.getPackageInfo(eq(packageName), any<Int>())).thenReturn(PackageInfo())

        assertNull(helper.getSha1SignatureForPackage(packageName))
    }

    @Test
    fun emptySigningHistoryDoesNotReturnAThumbprint() {
        install(signatures = emptyArray())

        assertNull(helper.getSha512SignatureForPackage(packageName))
    }

    @Test
    fun contextConstructorResolvesThePackageManagerForUidLookup() {
        whenever(context.packageManager).thenReturn(packages)
        whenever(packages.getApplicationInfo(packageName, 0))
            .thenReturn(ApplicationInfo().apply { uid = 12345 })

        assertEquals(12345, PackageHelper(context).getUIDForPackage(packageName))
    }

    @Test
    fun missingPackageAndNullApplicationInfoHaveNoAssignedUid() {
        whenever(packages.getApplicationInfo(packageName, 0))
            .thenThrow(PackageManager.NameNotFoundException(packageName))
        assertEquals(0, helper.getUIDForPackage(packageName))

        whenever(packages.getApplicationInfo("synthetic.null", 0)).thenReturn(null)
        assertEquals(0, helper.getUIDForPackage("synthetic.null"))
    }

    @Test
    fun brokerRedirectEscapesTheBase64SignatureAsAPathComponent() {
        assertEquals("msauth://synthetic.app/a%2Bb%2Fc%3D",
            PackageHelper.getBrokerRedirectUrl(packageName, "a+b/c="))
    }

    @Test
    fun brokerRedirectIsNotCreatedWithoutBothPackageAndSigningIdentity() {
        assertEquals("", PackageHelper.getBrokerRedirectUrl(packageName, " "))
        assertEquals("", PackageHelper.getBrokerRedirectUrl("", "synthetic-signature"))
    }

    @Test
    fun contextRedirectUsesTheInstalledPackageCertificate() {
        install()
        whenever(context.packageManager).thenReturn(packages)

        assertEquals(PackageHelper.getBrokerRedirectUrl(packageName, digest("SHA-1")),
            PackageHelper.getBrokerRedirectUri(context, packageName))
    }

    @Test
    fun contextSignatureLookupReturnsSigningHistory() {
        val expected = arrayOf(Signature(certificate))
        install(signatures = expected)
        whenever(context.packageManager).thenReturn(packages)
        whenever(context.packageName).thenReturn(packageName)

        assertArrayEquals(expected, PackageHelper.getSignatures(context))
        verify(packages).getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    }

    @Test
    fun signatureHashesAreUrlSafeAndDeduplicateRepeatedCertificates() {
        val signature = Signature(certificate)
        val info = install(signatures = arrayOf(signature, signature))

        val hashes = PackageHelper.generateSignatureHashes(info)

        assertEquals(setOf(Base64.encodeToString(MessageDigest.getInstance("SHA-512").digest(certificate),
            Base64.URL_SAFE or Base64.NO_WRAP)), hashes)
    }

    @Test
    fun installSummaryDescribesEnabledInstalledPackage() {
        install()
        whenever(packages.getApplicationInfo(packageName, 0)).thenReturn(ApplicationInfo().apply { enabled = true })
        whenever(packages.getApplicationEnabledSetting(packageName))
            .thenReturn(PackageManager.COMPONENT_ENABLED_STATE_ENABLED)

        assertEquals("appInfo=true,appEnabled=true,pkgInfo=true,enabledSetting=ENABLED",
            helper.getPackageInstallStateSummary(packageName))
    }

    @Test
    fun installSummaryKeepsIndependentPackageManagerResultsWhenAppInfoIsMissing() {
        install()
        whenever(packages.getApplicationInfo(packageName, 0))
            .thenThrow(PackageManager.NameNotFoundException(packageName))
        whenever(packages.getApplicationEnabledSetting(packageName)).thenThrow(IllegalArgumentException("missing"))

        assertEquals("appInfo=false,appEnabled=false,pkgInfo=true,enabledSetting=UNKNOWN",
            helper.getPackageInstallStateSummary(packageName))
    }

    @Test
    fun installSummaryReportsMissingPackageWithoutThrowing() {
        whenever(packages.getApplicationInfo(packageName, 0)).thenReturn(null)
        whenever(packages.getPackageInfo(eq(packageName), any<Int>()))
            .thenThrow(PackageManager.NameNotFoundException(packageName))
        whenever(packages.getApplicationEnabledSetting(packageName))
            .thenReturn(PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER)

        assertEquals("appInfo=false,appEnabled=false,pkgInfo=false,enabledSetting=DISABLED_USER",
            helper.getPackageInstallStateSummary(packageName))
    }

    @Test
    fun installSummaryPreservesEachExplicitEnabledSettingAndUnknownValues() {
        val settings = mapOf(
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT to "DEFAULT",
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED to "DISABLED",
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED to "DISABLED_UNTIL_USED",
            999 to "UNKNOWN(999)"
        )
        for ((setting, name) in settings) {
            whenever(packages.getApplicationEnabledSetting(packageName)).thenReturn(setting)
            assertEquals("appInfo=false,appEnabled=false,pkgInfo=false,enabledSetting=$name",
                helper.getPackageInstallStateSummary(packageName))
        }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.O_MR1])
    @Suppress("DEPRECATION")
    fun prePieThumbprintsReadLegacySignaturesWithTheLegacyPackageFlag() {
        val info = PackageInfo().apply { signatures = arrayOf(Signature(certificate)) }
        whenever(packages.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)).thenReturn(info)

        assertEquals(digest("SHA-1"), helper.getSha1SignatureForPackage(packageName))
        verify(packages).getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
    }

    private fun install(
        signatures: Array<Signature> = arrayOf(Signature(certificate)),
        multiple: Boolean = false
    ): PackageInfo {
        val signing = mock<SigningInfo>()
        whenever(signing.hasMultipleSigners()).thenReturn(multiple)
        if (multiple) whenever(signing.apkContentsSigners).thenReturn(signatures)
        else whenever(signing.signingCertificateHistory).thenReturn(signatures)
        return PackageInfo().apply { signingInfo = signing }.also {
            whenever(packages.getPackageInfo(eq(packageName), any<Int>())).thenReturn(it)
        }
    }

    private fun digest(algorithm: String) =
        Base64.encodeToString(MessageDigest.getInstance(algorithm).digest(certificate), Base64.NO_WRAP)
}
