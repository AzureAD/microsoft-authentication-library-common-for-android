// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.ui.webview.certbasedauth

import android.app.Activity
import android.content.DialogInterface
import android.content.res.Resources
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.widget.ListView
import android.widget.RadioButton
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
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.cert.X509Certificate
import javax.security.auth.x500.X500Principal

/** Covers certificate selection and on-device/smartcard choice through the actual dialog listeners. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class SmartcardCertificateDialogInteractionTest {
    private val activity = mock<Activity>()
    private val resources = mock<Resources>()
    private val inflater = mock<LayoutInflater>()
    private val alert = mock<AlertDialog>()
    private val list = mock<ListView>()
    private val first = mock<ICertDetails>()
    private val second = mock<ICertDetails>()
    private val select = mock<SmartcardCertPickerDialog.PositiveButtonListener>()
    private val choose = mock<UserChoiceDialog.PositiveButtonListener>()
    private val cancel = mock<ICancelCbaCallback>()
    private lateinit var builders: MockedConstruction<AlertDialog.Builder>
    private lateinit var inflaters: MockedStatic<LayoutInflater>

    @Before
    fun setUp() {
        doAnswer { it.getArgument<Runnable>(0).run(); null }
            .whenever(activity).runOnUiThread(any())
        whenever(activity.resources).thenReturn(resources)
        whenever(resources.getString(R.string.user_choice_dialog_on_device_name)).thenReturn("On device")
        whenever(resources.getString(R.string.user_choice_dialog_smartcard_name)).thenReturn("Smartcard")
        whenever(alert.listView).thenReturn(list)
        inflaters = Mockito.mockStatic(LayoutInflater::class.java)
        inflaters.`when`<LayoutInflater> { LayoutInflater.from(activity) }.thenReturn(inflater)
        builders = Mockito.mockConstruction(AlertDialog.Builder::class.java,
            Mockito.withSettings().defaultAnswer(Answers.RETURNS_SELF)) { builder, _ ->
            whenever(builder.create()).thenReturn(alert)
        }
    }

    @After
    fun tearDown() {
        builders.close()
        inflaters.close()
    }

    @Test
    fun certificateConfirmationReturnsTheCurrentlyCheckedCertificate() {
        picker()
        whenever(list.checkedItemPosition).thenReturn(1)

        positiveListener(R.string.smartcard_cert_dialog_positive_button)
            .onClick(alert, DialogInterface.BUTTON_POSITIVE)

        verify(select).onClick(second)
        verifyNoInteractions(cancel)
    }

    @Test
    fun certificateConfirmationDefaultsToFirstEntry() {
        picker()

        positiveListener(R.string.smartcard_cert_dialog_positive_button)
            .onClick(alert, DialogInterface.BUTTON_POSITIVE)

        verify(select).onClick(first)
    }

    @Test
    fun changingCertificateSelectionUpdatesSingleChoiceAndRefreshesRows() {
        picker()
        val listener = argumentCaptor<android.widget.AdapterView.OnItemClickListener>()
        verify(list).onItemClickListener = listener.capture()

        listener.firstValue.onItemClick(list, mock(), 1, 1L)

        verify(list).setItemChecked(1, true)
        verifyNoInteractions(select, cancel)
    }

    @Test
    fun certificateCancelButtonCancelsWithoutSelectingAnyCertificate() {
        picker()

        negativeListener(R.string.smartcard_cert_dialog_negative_button)
            .onClick(alert, DialogInterface.BUTTON_NEGATIVE)

        verify(cancel).onCancel()
        verifyNoInteractions(select)
    }

    @Test
    fun certificateBackCancellationCancelsWithoutSelectingAnyCertificate() {
        picker()

        cancelListener().onCancel(alert)

        verify(cancel).onCancel()
        verifyNoInteractions(select)
    }

    @Test
    fun certificateUnplugCancelsPendingSelection() {
        picker().onUnexpectedUnplug()

        verify(cancel).onCancel()
        verifyNoInteractions(select)
    }

    @Test
    fun certificateDialogCanBeShownAndDismissedWithoutCompletingSelection() {
        val dialog = picker()

        dialog.show()
        dialog.dismiss()

        inOrder(alert) {
            verify(alert).show()
            verify(alert).dismiss()
        }
        verify(alert).setCanceledOnTouchOutside(false)
        verifyNoInteractions(select, cancel)
    }

    @Test
    fun certificateRowInflationShowsSubjectIssuerAndCheckedState() {
        val row = rowFor(first)
        whenever(inflater.inflate(R.layout.certificate_row_layout, list, false)).thenReturn(row)
        val adapter = SmartcardCertPickerDialog.CertDetailsAdapter(activity, listOf(first, second))

        assertSame(row, adapter.getView(0, null, list))

        verify(row.findViewById<TextView>(R.id.subjectText)).text = "CN=Synthetic Subject"
        verify(row.findViewById<TextView>(R.id.issuerText)).text = "CN=Synthetic Issuer"
        verify(row.findViewById<RadioButton>(R.id.radioButton)).isChecked = true
    }

    @Test
    fun recycledCertificateRowReflectsNewEntryAndClearsPreviousRadioSelection() {
        val row = rowFor(second)
        val adapter = SmartcardCertPickerDialog.CertDetailsAdapter(activity, listOf(first, second))

        assertSame(row, adapter.getView(1, row, list))

        verify(row.findViewById<RadioButton>(R.id.radioButton)).isChecked = false
        verify(inflater, never()).inflate(any<Int>(), anyOrNull(), any<Boolean>())
    }

    @Test
    fun userChoiceForSmartcardReturnsCheckedPosition() {
        choice()
        whenever(list.checkedItemPosition).thenReturn(1)

        positiveListener(R.string.user_choice_dialog_positive_button)
            .onClick(alert, DialogInterface.BUTTON_POSITIVE)

        verify(choose).onClick(1)
        verifyNoInteractions(cancel)
    }

    @Test
    fun userChoiceForOnDeviceReturnsDefaultPosition() {
        choice()

        positiveListener(R.string.user_choice_dialog_positive_button)
            .onClick(alert, DialogInterface.BUTTON_POSITIVE)

        verify(choose).onClick(0)
    }

    @Test
    fun userChoiceCancelEndsFlowWithoutChoosingCertificateSource() {
        choice()

        negativeListener(R.string.user_choice_dialog_negative_button)
            .onClick(alert, DialogInterface.BUTTON_NEGATIVE)

        verify(cancel).onCancel()
        verifyNoInteractions(choose)
    }

    @Test
    fun userChoiceBackCancellationEndsFlowWithoutChoosingCertificateSource() {
        choice()

        cancelListener().onCancel(alert)

        verify(cancel).onCancel()
        verifyNoInteractions(choose)
    }

    @Test
    fun unplugWhileChoosingCertificateSourceDoesNotCancelTheChoice() {
        choice().onUnexpectedUnplug()

        verifyNoInteractions(choose, cancel)
        verify(alert, never()).dismiss()
    }

    private fun picker() = SmartcardCertPickerDialog(listOf(first, second), select, cancel, activity)
    private fun choice() = UserChoiceDialog(choose, cancel, activity)

    private fun positiveListener(resource: Int): DialogInterface.OnClickListener {
        val listener = argumentCaptor<DialogInterface.OnClickListener>()
        verify(builders.constructed().single()).setPositiveButton(eq(resource), listener.capture())
        return listener.firstValue
    }

    private fun negativeListener(resource: Int): DialogInterface.OnClickListener {
        val listener = argumentCaptor<DialogInterface.OnClickListener>()
        verify(builders.constructed().single()).setNegativeButton(eq(resource), listener.capture())
        return listener.firstValue
    }

    private fun cancelListener(): DialogInterface.OnCancelListener {
        val listener = argumentCaptor<DialogInterface.OnCancelListener>()
        verify(alert).setOnCancelListener(listener.capture())
        return listener.firstValue
    }

    private fun rowFor(details: ICertDetails): View {
        val certificate = mock<X509Certificate>()
        whenever(certificate.subjectDN).thenReturn(X500Principal("CN=Synthetic Subject"))
        whenever(certificate.issuerDN).thenReturn(X500Principal("CN=Synthetic Issuer"))
        whenever(details.certificate).thenReturn(certificate)
        return mock<View>().apply {
            whenever(findViewById<TextView>(R.id.subjectText)).thenReturn(mock())
            whenever(findViewById<TextView>(R.id.issuerText)).thenReturn(mock())
            whenever(findViewById<RadioButton>(R.id.radioButton)).thenReturn(mock())
        }
    }
}
