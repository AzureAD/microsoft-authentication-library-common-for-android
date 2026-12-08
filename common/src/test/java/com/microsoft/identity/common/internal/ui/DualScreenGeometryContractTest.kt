// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.ui

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import com.microsoft.device.display.DisplayMask
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Covers hinge/window intersection rather than relying solely on the device feature flag. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class DualScreenGeometryContractTest {
    private val activity = mock<Activity>()
    private val packages = mock<PackageManager>()
    private val windows = mock<WindowManager>()
    private val display = mock<Display>()
    private val mask = mock<DisplayMask>()
    private val subject = DualScreenActivity()
    private lateinit var masks: MockedStatic<DisplayMask>
    private var window = Rect(0, 0, 1800, 1800)

    @Before
    fun setUp() {
        whenever(activity.packageManager).thenReturn(packages)
        whenever(activity.getSystemService(Context.WINDOW_SERVICE)).thenReturn(windows)
        whenever(activity.windowManager).thenReturn(windows)
        whenever(windows.defaultDisplay).thenReturn(display)
        whenever(display.rotation).thenReturn(Surface.ROTATION_90)
        whenever(packages.hasSystemFeature("com.microsoft.device.display.displaymask")).thenReturn(true)
        doAnswer { it.getArgument<Rect>(0).set(window); null }.whenever(display).getRectSize(any())
        whenever(mask.getBoundingRectsForRotation(Surface.ROTATION_90))
            .thenAnswer { listOf(Rect(0, 850, 1800, 950)) }
        masks = Mockito.mockStatic(DisplayMask::class.java)
        masks.`when`<DisplayMask> { DisplayMask.fromResourcesRect(activity) }.thenReturn(mask)
    }

    @After
    fun tearDown() {
        masks.close()
    }

    @Test
    fun spanningRequiresWindowToIntersectHinge() {
        assertTrue(subject.isAppSpanned(activity))
        window = Rect(0, 0, 1800, 800)
        assertFalse(subject.isAppSpanned(activity))
    }

    @Test
    fun featureAbsenceStopsBeforeDisplayMaskLookup() {
        whenever(packages.hasSystemFeature("com.microsoft.device.display.displaymask")).thenReturn(false)
        assertFalse(subject.isAppSpanned(activity))
        masks.verifyNoInteractions()
    }

    @Test
    fun zeroSizedWindowDoesNotCountAsSpanning() {
        window = Rect(0, 0, 0, 0)
        assertFalse(subject.isAppSpanned(activity))
    }

    @Test
    fun absentHingeGeometryDoesNotCountAsSpanning() {
        whenever(mask.getBoundingRectsForRotation(Surface.ROTATION_90)).thenReturn(emptyList())
        assertFalse(subject.isAppSpanned(activity))
    }

    @Test
    fun displayMaskFailureDoesNotCrashAuthorizationHost() {
        masks.`when`<DisplayMask> { DisplayMask.fromResourcesRect(activity) }
            .thenThrow(IllegalStateException("synthetic missing display-mask service"))
        assertFalse(subject.isAppSpanned(activity))
    }

    @Test
    fun rotationComesFromDisplayAndDefaultsWhenWindowServiceIsAbsent() {
        assertEquals(Surface.ROTATION_90, subject.getRotation(activity))
        whenever(activity.getSystemService(Context.WINDOW_SERVICE)).thenReturn(null)
        assertEquals(Surface.ROTATION_0, subject.getRotation(activity))
    }
}
