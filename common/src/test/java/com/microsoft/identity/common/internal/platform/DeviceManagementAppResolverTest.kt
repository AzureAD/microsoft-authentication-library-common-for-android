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
package com.microsoft.identity.common.internal.platform

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Build
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.COMPANY_PORTAL_APP_PACKAGE_NAME
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.INTUNE_APP_PACKAGE_NAME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class DeviceManagementAppResolverTest {
    private val context = mock<Context>()
    private val policies = mock<DevicePolicyManager>()

    @Test
    fun companyPortalProfileOwnerTakesPrecedenceWithoutMoreOwnerQueries() {
        whenever(context.getSystemService(Context.DEVICE_POLICY_SERVICE)).thenReturn(policies)
        whenever(policies.isProfileOwnerApp(COMPANY_PORTAL_APP_PACKAGE_NAME)).thenReturn(true)

        val owner = DeviceManagementAppResolver.resolveOwner(context)

        assertEquals(DeviceManagementAppResolver.Owner.COMPANY_PORTAL_PROFILE, owner)
        assertEquals(COMPANY_PORTAL_APP_PACKAGE_NAME, owner.appPackageName)
        verify(context).getSystemService(Context.DEVICE_POLICY_SERVICE)
        verify(policies).isProfileOwnerApp(COMPANY_PORTAL_APP_PACKAGE_NAME)
        verifyNoMoreInteractions(policies)
    }

    @Test
    fun googleProfileOwnerSelectsIntuneWithoutQueryingDeviceOwner() {
        whenever(context.getSystemService(Context.DEVICE_POLICY_SERVICE)).thenReturn(policies)
        whenever(policies.isProfileOwnerApp(GOOGLE_DPC_PACKAGE_NAME)).thenReturn(true)

        val owner = DeviceManagementAppResolver.resolveOwner(context)

        assertEquals(DeviceManagementAppResolver.Owner.GOOGLE_DPC_PROFILE, owner)
        assertEquals(INTUNE_APP_PACKAGE_NAME, owner.appPackageName)
        verify(context).getSystemService(Context.DEVICE_POLICY_SERVICE)
        verify(policies).isProfileOwnerApp(COMPANY_PORTAL_APP_PACKAGE_NAME)
        verify(policies).isProfileOwnerApp(GOOGLE_DPC_PACKAGE_NAME)
        verifyNoMoreInteractions(policies)
    }

    @Test
    fun googleDeviceOwnerSelectsIntuneWhenNeitherSupportedAppOwnsProfile() {
        whenever(context.getSystemService(Context.DEVICE_POLICY_SERVICE)).thenReturn(policies)
        whenever(policies.isDeviceOwnerApp(GOOGLE_DPC_PACKAGE_NAME)).thenReturn(true)

        val owner = DeviceManagementAppResolver.resolveOwner(context)

        assertEquals(DeviceManagementAppResolver.Owner.GOOGLE_DPC_DEVICE, owner)
        assertEquals(INTUNE_APP_PACKAGE_NAME, owner.appPackageName)
        verify(context).getSystemService(Context.DEVICE_POLICY_SERVICE)
        verify(policies).isProfileOwnerApp(COMPANY_PORTAL_APP_PACKAGE_NAME)
        verify(policies).isProfileOwnerApp(GOOGLE_DPC_PACKAGE_NAME)
        verify(policies).isDeviceOwnerApp(GOOGLE_DPC_PACKAGE_NAME)
        verifyNoMoreInteractions(policies)
    }

    @Test
    fun noSupportedOwnerDoesNotSelectCompanion() {
        whenever(context.getSystemService(Context.DEVICE_POLICY_SERVICE)).thenReturn(policies)

        val owner = DeviceManagementAppResolver.resolveOwner(context)

        assertEquals(DeviceManagementAppResolver.Owner.NONE, owner)
        assertNull(owner.appPackageName)
        verify(context).getSystemService(Context.DEVICE_POLICY_SERVICE)
    }

    @Test
    fun unavailablePolicyManagerDoesNotSelectCompanion() {
        val owner = DeviceManagementAppResolver.resolveOwner(context)

        assertEquals(DeviceManagementAppResolver.Owner.DEVICE_POLICY_MANAGER_UNAVAILABLE, owner)
        assertNull(owner.appPackageName)
        verify(context).getSystemService(Context.DEVICE_POLICY_SERVICE)
        verifyNoInteractions(policies)
    }

    private companion object {
        const val GOOGLE_DPC_PACKAGE_NAME = "com.google.android.apps.work.clouddpc"
    }
}
