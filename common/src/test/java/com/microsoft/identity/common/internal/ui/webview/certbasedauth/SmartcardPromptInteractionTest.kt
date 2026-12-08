// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.ui.webview.certbasedauth

import android.app.Activity
import android.content.DialogInterface
import android.os.Build
import androidx.appcompat.app.AlertDialog
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Answers
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Covers the user actions that terminate smartcard error, connection, and NFC reminder prompts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class SmartcardPromptInteractionTest {
    private val activity = mock<Activity>()
    private val alert = mock<AlertDialog>()
    private val cancel = mock<ICancelCbaCallback>()
    private val dismiss = mock<IDismissCallback>()
    private lateinit var builders: MockedConstruction<AlertDialog.Builder>

    @Before
    fun setUp() {
        doAnswer { it.getArgument<Runnable>(0).run(); null }.whenever(activity).runOnUiThread(any())
        builders = Mockito.mockConstruction(AlertDialog.Builder::class.java,
            Mockito.withSettings().defaultAnswer(Answers.RETURNS_SELF)) { builder, _ ->
            whenever(builder.create()).thenReturn(alert)
        }
    }

    @After
    fun tearDown() {
        builders.close()
    }

    @Test
    fun errorPromptDismissButtonInvokesCompletion() {
        SmartcardErrorDialog(1, 2, 3, dismiss, activity)
        val listener = argumentCaptor<DialogInterface.OnClickListener>()
        verify(builders.constructed().single()).setPositiveButton(eq(3), listener.capture())
        listener.firstValue.onClick(alert, DialogInterface.BUTTON_POSITIVE)
        verify(dismiss).onDismiss()
        verify(alert).setCanceledOnTouchOutside(false)
    }

    @Test
    fun errorPromptBackAndUnplugUseDismissCallback() {
        val dialog = SmartcardErrorDialog(1, 2, 3, dismiss, activity)
        val listener = argumentCaptor<DialogInterface.OnCancelListener>()
        verify(alert).setOnCancelListener(listener.capture())
        listener.firstValue.onCancel(alert)
        dialog.onUnexpectedUnplug()
        verify(dismiss, times(2)).onDismiss()
    }

    @Test
    fun smartcardPromptCancelButtonCancelsAuthentication() {
        SmartcardPromptDialog(cancel, activity)
        val listener = argumentCaptor<DialogInterface.OnClickListener>()
        verify(builders.constructed().single()).setNegativeButton(any<Int>(), listener.capture())
        listener.firstValue.onClick(alert, DialogInterface.BUTTON_NEGATIVE)
        verify(cancel).onCancel()
        verify(alert).setCanceledOnTouchOutside(false)
    }

    @Test
    fun smartcardPromptBackAndUnplugCancelAuthentication() {
        val dialog = SmartcardPromptDialog(cancel, activity)
        val listener = argumentCaptor<DialogInterface.OnCancelListener>()
        verify(alert).setOnCancelListener(listener.capture())
        listener.firstValue.onCancel(alert)
        dialog.onUnexpectedUnplug()
        verify(cancel, times(2)).onCancel()
    }

    @Test
    fun nfcConnectionPromptCancellationUsesCallerCallback() {
        SmartcardNfcPromptDialog(cancel, activity)
        val listener = argumentCaptor<DialogInterface.OnClickListener>()
        verify(builders.constructed().single()).setNegativeButton(any<Int>(), listener.capture())
        listener.firstValue.onClick(alert, DialogInterface.BUTTON_NEGATIVE)
        verify(cancel).onCancel()
        verify(alert).setCanceledOnTouchOutside(false)
    }

    @Test
    fun nfcReminderPositiveButtonAndBackBothDismissReminder() {
        SmartcardNfcReminderDialog(dismiss, activity)
        val positive = argumentCaptor<DialogInterface.OnClickListener>()
        val back = argumentCaptor<DialogInterface.OnCancelListener>()
        verify(builders.constructed().single()).setPositiveButton(any<Int>(), positive.capture())
        verify(alert).setOnCancelListener(back.capture())
        positive.firstValue.onClick(alert, DialogInterface.BUTTON_POSITIVE)
        back.firstValue.onCancel(alert)
        verify(dismiss, times(2)).onDismiss()
        verify(alert).setCanceledOnTouchOutside(false)
    }
}
