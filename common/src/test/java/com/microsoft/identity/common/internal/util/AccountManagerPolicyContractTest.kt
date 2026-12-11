// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.util

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Covers profile/user policy checks before AccountManager broker communication. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class AccountManagerPolicyContractTest {
    private val context = mock<Context>()
    private val users = mock<UserManager>()
    private val policy = mock<DevicePolicyManager>()
    private val packages = mock<PackageManager>()
    private val types = setOf("synthetic.work", "synthetic.personal")

    @Before
    fun setUp() {
        whenever(context.getSystemService(Context.USER_SERVICE)).thenReturn(users)
        whenever(context.getSystemService(Context.DEVICE_POLICY_SERVICE)).thenReturn(policy)
        whenever(context.packageManager).thenReturn(packages)
        whenever(context.packageName).thenReturn("synthetic.app")
    }

    @Test
    fun userRestrictionStopsBeforeDevicePolicyLookup() {
        whenever(users.hasUserRestriction(UserManager.DISALLOW_MODIFY_ACCOUNTS)).thenReturn(true)
        assertFalse(AccountManagerUtil.canUseAccountManagerOperation(context, types))
        verify(context, never()).getSystemService(Context.DEVICE_POLICY_SERVICE)
    }

    @Test
    fun anyDisabledRequestedAccountTypeBlocksOperation() {
        whenever(policy.accountTypesWithManagementDisabled).thenReturn(arrayOf("unrelated", "synthetic.personal"))
        assertFalse(AccountManagerUtil.canUseAccountManagerOperation(context, types))
    }

    @Test
    fun unrelatedDisabledAccountTypesDoNotBlockRequestedTypes() {
        whenever(policy.accountTypesWithManagementDisabled).thenReturn(arrayOf("unrelated"))
        assertTrue(AccountManagerUtil.canUseAccountManagerOperation(context, types))
        verifyNoInteractions(packages)
    }

    @Test
    fun absentPolicyServiceDoesNotInventManagementRestrictions() {
        whenever(context.getSystemService(Context.DEVICE_POLICY_SERVICE)).thenReturn(null)
        assertTrue(AccountManagerUtil.canUseAccountManagerOperation(context, types))
    }

    @Test
    fun inaccessiblePolicyServiceUsesExistingUnrestrictedFallback() {
        whenever(context.getSystemService(Context.DEVICE_POLICY_SERVICE))
            .thenThrow(IllegalStateException("synthetic unavailable device policy service"))
        assertTrue(AccountManagerUtil.canUseAccountManagerOperation(context, types))
    }

    @Test
    fun permissionCheckUsesCallingPackageAndHonorsDenial() {
        whenever(packages.checkPermission("synthetic.permission", "synthetic.app"))
            .thenReturn(PackageManager.PERMISSION_DENIED)
        assertFalse(AccountManagerUtil.isPermissionGranted(context, "synthetic.permission"))
        whenever(packages.checkPermission("synthetic.permission", "synthetic.app"))
            .thenReturn(PackageManager.PERMISSION_GRANTED)
        assertTrue(AccountManagerUtil.isPermissionGranted(context, "synthetic.permission"))
    }
}
