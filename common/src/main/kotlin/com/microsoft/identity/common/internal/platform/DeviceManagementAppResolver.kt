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
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.COMPANY_PORTAL_APP_PACKAGE_NAME
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.INTUNE_APP_PACKAGE_NAME
import com.microsoft.identity.common.logging.Logger

/** Resolves the management owner visible in the current Android user and its companion package. */
internal object DeviceManagementAppResolver {
    /** A management-owner observation, independent of caller-specific telemetry or launch policy. */
    enum class Owner(
        /** Companion package, or null when no supported management app can be selected. */
        val appPackageName: String?,
    ) {
        COMPANY_PORTAL_PROFILE(COMPANY_PORTAL_APP_PACKAGE_NAME),
        GOOGLE_DPC_PROFILE(INTUNE_APP_PACKAGE_NAME),
        GOOGLE_DPC_DEVICE(INTUNE_APP_PACKAGE_NAME),
        DEVICE_POLICY_MANAGER_UNAVAILABLE(null),
        NONE(null),
    }

    /** Detects ownership without checking app installation, signing identity or launch support. */
    fun resolveOwner(context: Context): Owner {
        val methodTag = "$TAG:resolveOwner"
        val devicePolicyManager = context.getSystemService(Context.DEVICE_POLICY_SERVICE)
            as? DevicePolicyManager
        if (devicePolicyManager == null) {
            Logger.warn(methodTag, "DevicePolicyManager is unavailable. No management owner can be detected.")
            return Owner.DEVICE_POLICY_MANAGER_UNAVAILABLE
        }
        if (devicePolicyManager.isProfileOwnerApp(COMPANY_PORTAL_APP_PACKAGE_NAME)) {
            Logger.info(methodTag, "Company Portal is the profile owner in the current Android user.")
            return Owner.COMPANY_PORTAL_PROFILE
        }
        if (devicePolicyManager.isProfileOwnerApp(GOOGLE_DPC_PACKAGE_NAME)) {
            Logger.info(methodTag, "Google DPC is the profile owner in the current Android user.")
            return Owner.GOOGLE_DPC_PROFILE
        }
        if (devicePolicyManager.isDeviceOwnerApp(GOOGLE_DPC_PACKAGE_NAME)) {
            Logger.info(methodTag, "Google DPC is the device owner.")
            return Owner.GOOGLE_DPC_DEVICE
        }
        Logger.info(methodTag, "No supported profile owner or device owner was detected.")
        return Owner.NONE
    }

    private val TAG = DeviceManagementAppResolver::class.java.simpleName
    private const val GOOGLE_DPC_PACKAGE_NAME = "com.google.android.apps.work.clouddpc"
}
