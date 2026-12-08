// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.ui.webview.certbasedauth

import android.app.Activity
import android.content.DialogInterface
import android.content.res.Resources
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.microsoft.identity.common.R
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

/** Drives PIN submission, error recovery, and cancellation through captured Android UI listeners. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class SmartcardPinDialogInteractionTest {
    private val activity = mock<Activity>()
    private val inflater = mock<LayoutInflater>()
    private val resources = mock<Resources>()
    private val layout = mock<View>()
    private val pin = mock<EditText>()
    private val error = mock<TextView>()
    private val positiveButton = mock<Button>()
    private val alert = mock<AlertDialog>()
    private val submit = mock<SmartcardPinDialog.PositiveButtonListener>()
    private val cancel = mock<ICancelCbaCallback>()
    private val editable = SpannableStringBuilder()
    private lateinit var builders: MockedConstruction<AlertDialog.Builder>
    private lateinit var dialog: SmartcardPinDialog

    @Before
    fun setUp() {
        doAnswer { it.getArgument<Runnable>(0).run(); null }
            .whenever(activity).runOnUiThread(any())
        whenever(activity.layoutInflater).thenReturn(inflater)
        whenever(activity.resources).thenReturn(resources)
        whenever(resources.getColor(R.color.dialogErrorText)).thenReturn(0xffff0000.toInt())
        whenever(resources.getColor(R.color.dialogPinEditText)).thenReturn(0xff0000ff.toInt())
        whenever(inflater.inflate(eq(R.layout.pin_textview_layout), isNull(), eq(false))).thenReturn(layout)
        whenever(layout.findViewById<EditText>(R.id.pinEditText)).thenReturn(pin)
        whenever(layout.findViewById<TextView>(R.id.errorTextView)).thenReturn(error)
        whenever(pin.text).thenReturn(editable)
        whenever(pin.length()).thenAnswer { editable.length }
        whenever(alert.getButton(DialogInterface.BUTTON_POSITIVE)).thenReturn(positiveButton)
        builders = Mockito.mockConstruction(AlertDialog.Builder::class.java,
            Mockito.withSettings().defaultAnswer(Answers.RETURNS_SELF)) { builder, _ ->
            whenever(builder.create()).thenReturn(alert)
        }
        dialog = SmartcardPinDialog(submit, cancel, activity)
    }

    @After
    fun tearDown() {
        builders.close()
    }

    @Test
    fun pinSubmissionPassesCharactersWithoutAutomaticallyDismissingDialog() {
        editable.append("123456")
        dialog.show()

        positiveClick().onClick(positiveButton)

        val captured = argumentCaptor<CharArray>()
        verify(submit).onClick(captured.capture())
        assertArrayEquals(charArrayOf('1', '2', '3', '4', '5', '6'), captured.firstValue)
        assertEquals("123456", editable.toString())
        verify(alert, never()).dismiss()
        verifyNoInteractions(cancel)
    }

    @Test
    fun emptyPinStillReachesValidationAsAnEmptyCharacterArray() {
        dialog.show()

        positiveClick().onClick(positiveButton)

        verify(submit).onClick(argThat { isEmpty() })
        verify(alert, never()).dismiss()
    }

    @Test
    fun errorModeClearsPreviousPinAndShowsErrorPresentation() {
        editable.append("123456")

        dialog.setErrorMode()

        assertEquals(0, editable.length)
        verify(pin).backgroundTintList = argThat { defaultColor == 0xffff0000.toInt() }
        verify(error).setText(R.string.smartcard_pin_dialog_error_message)
    }

    @Test
    fun resetErrorModeRemovesErrorMessageAndRestoresNormalTint() {
        dialog.resetErrorMode()

        verify(error).text = ""
        verify(pin).backgroundTintList = argThat { defaultColor == 0xff0000ff.toInt() }
    }

    @Test
    fun startingReplacementPinClearsPriorErrorMode() {
        dialog.show()
        val watcher = argumentCaptor<TextWatcher>()
        verify(pin).addTextChangedListener(watcher.capture())

        watcher.firstValue.beforeTextChanged("123456", 0, 6, 1)

        verify(error).text = ""
        verify(pin).backgroundTintList = argThat { defaultColor == 0xff0000ff.toInt() }
    }

    @Test
    fun editingInsidePinDoesNotPrematurelyResetErrorPresentation() {
        dialog.show()
        val watcher = argumentCaptor<TextWatcher>()
        verify(pin).addTextChangedListener(watcher.capture())

        watcher.firstValue.beforeTextChanged("123456", 2, 1, 1)
        watcher.firstValue.onTextChanged("124456", 2, 1, 1)
        watcher.firstValue.afterTextChanged(editable)

        verifyNoInteractions(error)
        verifyNoInteractions(submit, cancel)
    }

    @Test
    fun negativeButtonCancelsCertificateAuthentication() {
        val listener = argumentCaptor<DialogInterface.OnClickListener>()
        verify(builders.constructed().single()).setNegativeButton(
            eq(R.string.smartcard_pin_dialog_negative_button), listener.capture())

        listener.firstValue.onClick(alert, DialogInterface.BUTTON_NEGATIVE)

        verify(cancel).onCancel()
        verifyNoInteractions(submit)
    }

    @Test
    fun backCancellationUsesSameCancellationCallback() {
        val listener = argumentCaptor<DialogInterface.OnCancelListener>()
        verify(alert).setOnCancelListener(listener.capture())

        listener.firstValue.onCancel(alert)

        verify(cancel).onCancel()
        verifyNoInteractions(submit)
    }

    @Test
    fun unexpectedSmartcardRemovalCancelsPendingPinPrompt() {
        dialog.onUnexpectedUnplug()

        verify(cancel).onCancel()
        verifyNoInteractions(submit)
    }

    @Test
    fun missingPinViewCancelsInsteadOfInstallingSubmissionListener() {
        whenever(layout.findViewById<EditText>(R.id.pinEditText)).thenReturn(null)

        dialog.show()

        verify(cancel).onCancel()
        verify(positiveButton, never()).setOnClickListener(any())
        verifyNoInteractions(submit)
    }

    @Test
    fun explicitDismissClosesDialogOnUiThread() {
        dialog.show()

        dialog.dismiss()

        inOrder(alert) {
            verify(alert).show()
            verify(alert).dismiss()
        }
        verify(alert).setCanceledOnTouchOutside(false)
    }

    private fun positiveClick(): View.OnClickListener {
        val listener = argumentCaptor<View.OnClickListener>()
        verify(positiveButton).setOnClickListener(listener.capture())
        return listener.firstValue
    }
}
