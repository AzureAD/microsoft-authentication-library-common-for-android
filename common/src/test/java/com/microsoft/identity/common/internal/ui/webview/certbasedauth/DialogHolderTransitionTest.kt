// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.ui.webview.certbasedauth

import android.app.Activity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Covers dialog replacement, completion callbacks, and smartcard-specific event routing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.P])
class DialogHolderTransitionTest {
    private val holder = DialogHolder(mock<Activity>())

    @Test
    fun replacementDismissesOldDialogBeforeShowingNextAndClearsOnDismiss() {
        val first = mock<SmartcardDialog>()
        val second = mock<SmartcardDialog>()
        holder.showDialog(first)
        holder.showDialog(second)
        inOrder(first, second) {
            verify(first).show()
            verify(first).dismiss()
            verify(second).show()
        }
        holder.dismissDialog()
        holder.dismissDialog()
        verify(second, times(1)).dismiss()
        assertFalse(holder.isDialogShowing)
    }

    @Test
    fun unplugAndPinErrorAreRoutedOnlyToCurrentDialog() {
        val pin = mock<SmartcardPinDialog>()
        holder.showDialog(pin)
        holder.setPinDialogErrorMode()
        holder.onUnexpectedUnplug()
        verify(pin).setErrorMode()
        verify(pin).onUnexpectedUnplug()
        holder.dismissDialog()
        holder.onUnexpectedUnplug()
        holder.setPinDialogErrorMode()
        verify(pin, times(1)).onUnexpectedUnplug()
    }

    @Test
    fun nonPinDialogDoesNotReceivePinErrorInstruction() {
        val dialog = mock<SmartcardDialog>()
        holder.showDialog(dialog)
        holder.setPinDialogErrorMode()
        verify(dialog).show()
        verifyNoMoreInteractions(dialog)
    }

    @Test
    fun removalCompletionDismissesBeforeNotifyingCaller() {
        val callback = mock<IDismissCallback>()
        var dismiss: IDismissCallback? = null
        Mockito.mockConstruction(SmartcardRemovalPromptDialog::class.java) { _, context ->
            dismiss = context.arguments()[0] as IDismissCallback
        }.use { dialogs ->
            holder.showSmartcardRemovalPromptDialog(callback)
            assertTrue(holder.isSmartcardRemovalPromptDialogShowing)
            requireNotNull(dismiss).onDismiss()
            inOrder(dialogs.constructed().single(), callback) {
                verify(dialogs.constructed().single()).dismiss()
                verify(callback).onDismiss()
            }
            assertFalse(holder.isDialogShowing)
        }
    }

    @Test
    fun removalCompletionSupportsAbsentExternalCallback() {
        var dismiss: IDismissCallback? = null
        Mockito.mockConstruction(SmartcardRemovalPromptDialog::class.java) { _, context ->
            dismiss = context.arguments()[0] as IDismissCallback
        }.use {
            holder.showSmartcardRemovalPromptDialog(null)
            requireNotNull(dismiss).onDismiss()
            assertFalse(holder.isDialogShowing)
        }
    }

    @Test
    fun bothErrorDialogVariantsDismissTheirCurrentDialog() {
        val callbacks = mutableListOf<IDismissCallback>()
        Mockito.mockConstruction(SmartcardErrorDialog::class.java) { _, context ->
            callbacks += context.arguments()[3] as IDismissCallback
        }.use { dialogs ->
            holder.showErrorDialog(1, 2)
            callbacks[0].onDismiss()
            assertFalse(holder.isDialogShowing)
            holder.showErrorDialog(1, 2, 3)
            callbacks[1].onDismiss()
            verify(dialogs.constructed()[0]).dismiss()
            verify(dialogs.constructed()[1]).dismiss()
            assertFalse(holder.isDialogShowing)
        }
    }

    @Test
    fun promptAndLoadingTransitionsKeepExactlyOneCurrentDialog() {
        Mockito.mockConstruction(SmartcardPromptDialog::class.java).use { prompt ->
            Mockito.mockConstruction(SmartcardNfcLoadingDialog::class.java).use { loading ->
                Mockito.mockConstruction(SmartcardNfcPromptDialog::class.java).use { nfc ->
                    Mockito.mockConstruction(SmartcardNfcReminderDialog::class.java).use { reminder ->
                        holder.showSmartcardPromptDialog(mock())
                        holder.showSmartcardNfcLoadingDialog()
                        holder.showSmartcardNfcPromptDialog(mock())
                        holder.showSmartcardNfcReminderDialog(mock())
                        assertTrue(holder.isDialogShowing)
                        verify(prompt.constructed().single()).dismiss()
                        verify(loading.constructed().single()).dismiss()
                        verify(nfc.constructed().single()).dismiss()
                        verify(reminder.constructed().single()).show()
                    }
                }
            }
        }
    }

    @Test
    fun pinPickerAndUserChoiceTransitionsShowExpectedDialog() {
        Mockito.mockConstruction(SmartcardPinDialog::class.java).use { pin ->
            Mockito.mockConstruction(SmartcardCertPickerDialog::class.java).use { picker ->
                Mockito.mockConstruction(UserChoiceDialog::class.java).use { choice ->
                    holder.showPinDialog(mock(), mock())
                    holder.showCertPickerDialog(emptyList(), mock(), mock())
                    holder.showUserChoiceDialog(mock(), mock())
                    verify(pin.constructed().single()).show()
                    verify(pin.constructed().single()).dismiss()
                    verify(picker.constructed().single()).show()
                    verify(picker.constructed().single()).dismiss()
                    verify(choice.constructed().single()).show()
                }
            }
        }
    }
}
