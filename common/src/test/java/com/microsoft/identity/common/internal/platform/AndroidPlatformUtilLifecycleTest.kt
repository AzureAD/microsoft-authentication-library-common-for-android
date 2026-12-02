// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.platform

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Looper
import android.os.UserManager
import com.microsoft.identity.common.java.commands.ICommand
import com.microsoft.identity.common.java.commands.InteractiveTokenCommand
import com.microsoft.identity.common.java.commands.parameters.InteractiveTokenCommandParameters
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AndroidPlatformUtilLifecycleTest {
    private val context = mock<Context>()
    private val packageManager = mock<PackageManager>()
    private val activity = mock<Activity>()
    private val activityManager = mock<ActivityManager>()
    private val component = ComponentName("test.client", "test.client.EntryActivity")

    @Test
    fun installedCompanyPortalVersionIsReadFromPackageInfo() {
        whenever(context.packageManager).thenReturn(packageManager)
        whenever(packageManager.getPackageInfo(eq("com.microsoft.windowsintune.companyportal"), eq(0)))
            .thenReturn(PackageInfo().apply { versionName = "5.1.2" })
        assertEquals("5.1.2", AndroidPlatformUtil(context, null).installedCompanyPortalVersion)
    }

    @Test
    fun absentCompanyPortalDoesNotFailAuthentication() {
        whenever(context.packageManager).thenReturn(packageManager)
        whenever(packageManager.getPackageInfo(any<String>(), eq(0)))
            .thenThrow(PackageManager.NameNotFoundException())
        assertNull(AndroidPlatformUtil(context, null).installedCompanyPortalVersion)
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun commandResultIsQueuedOnMainLooperRatherThanRunInline() {
        var invocations = 0
        AndroidPlatformUtil(context, null).postCommandResult { invocations++ }
        assertEquals(0, invocations)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, invocations)
    }

    @Test
    fun nonInteractiveResultDoesNotRequireActivity() {
        AndroidPlatformUtil(context, null).onReturnCommandResult(mock<ICommand<Any>>())
        verifyNoInteractions(context)
    }

    @Test
    fun interactiveResultWithoutActivityIsExplicitFailure() {
        assertThrows(IllegalStateException::class.java) {
            AndroidPlatformUtil(context, null).onReturnCommandResult(mock<InteractiveTokenCommand>())
        }
    }

    @Test
    fun taskReorderingIsOptIn() {
        AndroidPlatformUtil(context, activity).onReturnCommandResult(interactiveCommand(false))
        verifyNoInteractions(activity, context)
    }

    @Test
    fun missingTaskAffinityRestoresLaunchingTask() {
        prepareActivity(ActivityInfo())
        AndroidPlatformUtil(context, activity).onReturnCommandResult(interactiveCommand())
        verify(activityManager).moveTaskToFront(42, 0)
    }

    @Test
    fun existingTaskAffinityDoesNotReorderTask() {
        prepareActivity(ActivityInfo().apply { taskAffinity = "test.affinity" })
        AndroidPlatformUtil(context, activity).onReturnCommandResult(interactiveCommand())
        verify(activityManager, never()).moveTaskToFront(any(), any())
    }

    @Test
    fun missingActivityInfoRestoresLaunchingTask() {
        prepareActivity(null)
        AndroidPlatformUtil(context, activity).onReturnCommandResult(interactiveCommand())
        verify(activityManager).moveTaskToFront(42, 0)
    }

    @Test
    fun missingComponentRestoresLaunchingTaskWithoutPackageLookup() {
        prepareActivity(null)
        whenever(activity.componentName).thenReturn(null)
        AndroidPlatformUtil(context, activity).onReturnCommandResult(interactiveCommand())
        verify(packageManager, never()).getActivityInfo(any<ComponentName>(), any<Int>())
        verify(activityManager).moveTaskToFront(42, 0)
    }

    @Test
    fun unresolvedActivityDoesNotAssumeMissingAffinity() {
        prepareActivity(null)
        whenever(packageManager.getActivityInfo(component, 0))
            .thenThrow(PackageManager.NameNotFoundException())
        AndroidPlatformUtil(context, activity).onReturnCommandResult(interactiveCommand())
        verify(activityManager, never()).moveTaskToFront(any(), any())
    }

    @Test
    fun unavailableActivityManagerDoesNotFailResultDelivery() {
        prepareActivity(ActivityInfo())
        whenever(context.getSystemService(Context.ACTIVITY_SERVICE)).thenReturn(null)
        AndroidPlatformUtil(context, activity).onReturnCommandResult(interactiveCommand())
    }

    @Test
    fun noActiveDeviceAdministratorsMeansNoManagedProfileOnOlderAndroid() {
        val policy = policyManager()
        whenever(policy.activeAdmins).thenReturn(null)
        assertFalse(AndroidPlatformUtil.isInManagedProfile(context))
        verify(policy, never()).isProfileOwnerApp(any())
    }

    @Test
    fun deviceAdministratorAloneDoesNotImplyManagedProfile() {
        val policy = policyManager()
        whenever(policy.activeAdmins).thenReturn(listOf(component))
        whenever(policy.isProfileOwnerApp(component.packageName)).thenReturn(false)
        assertFalse(AndroidPlatformUtil.isInManagedProfile(context))
    }

    @Test
    fun anyProfileOwnerIdentifiesManagedProfileOnOlderAndroid() {
        val policy = policyManager()
        val owner = ComponentName("test.profile.owner", "test.profile.owner.Admin")
        whenever(policy.activeAdmins).thenReturn(listOf(component, owner))
        whenever(policy.isProfileOwnerApp(owner.packageName)).thenReturn(true)
        assertTrue(AndroidPlatformUtil.isInManagedProfile(context))
        verify(policy).isProfileOwnerApp(component.packageName)
        verify(policy).isProfileOwnerApp(owner.packageName)
    }

    @Test
    @Config(sdk = [30])
    fun androidRUsesCurrentUserProfileRatherThanDeviceAdministratorHeuristic() {
        val users = mock<UserManager>()
        whenever(context.getSystemService(Context.USER_SERVICE)).thenReturn(users)
        whenever(users.isManagedProfile).thenReturn(true)
        assertTrue(AndroidPlatformUtil.isInManagedProfile(context))
        whenever(users.isManagedProfile).thenReturn(false)
        assertFalse(AndroidPlatformUtil.isInManagedProfile(context))
        verify(context, never()).getSystemService(Context.DEVICE_POLICY_SERVICE)
    }

    @Test
    fun webAppsValidationIsNotSupportedByNonBrokerPlatform() {
        assertThrows(UnsupportedOperationException::class.java) {
            AndroidPlatformUtil(context, null).isValidCallingAppForWebApps(1234)
        }
    }

    private fun interactiveCommand(handleNullAffinity: Boolean = true): InteractiveTokenCommand {
        val parameters = InteractiveTokenCommandParameters.builder()
            .platformComponents(mock<IPlatformComponents>())
            .handleNullTaskAffinity(handleNullAffinity)
            .build()
        return mock { on { getParameters() } doReturn parameters }
    }

    private fun prepareActivity(info: ActivityInfo?) {
        whenever(activity.packageManager).thenReturn(packageManager)
        whenever(activity.componentName).thenReturn(component)
        whenever(activity.taskId).thenReturn(42)
        whenever(packageManager.getActivityInfo(component, 0)).thenReturn(info)
        whenever(context.getSystemService(Context.ACTIVITY_SERVICE)).thenReturn(activityManager)
    }

    private fun policyManager(): DevicePolicyManager {
        val manager = mock<DevicePolicyManager>()
        whenever(context.getSystemService(Context.DEVICE_POLICY_SERVICE)).thenReturn(manager)
        return manager
    }
}
