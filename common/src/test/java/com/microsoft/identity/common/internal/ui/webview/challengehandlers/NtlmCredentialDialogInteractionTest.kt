// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.ui.webview.challengehandlers

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.os.Build
import android.text.SpannableStringBuilder
import android.view.LayoutInflater
import android.view.View
import android.webkit.HttpAuthHandler
import android.widget.EditText
import com.microsoft.identity.common.R
import com.microsoft.identity.common.java.flighting.*
import com.microsoft.identity.common.java.providers.RawAuthorizationResult
import com.microsoft.identity.common.java.ui.webview.authorization.IAuthorizationCompletionCallback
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

/** Covers NTLM credential submission and authentication cancellation through captured dialog actions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class NtlmCredentialDialogInteractionTest {
    private val activity = mock<Activity>()
    private val resources = mock<Resources>()
    private val parser = mock<XmlResourceParser>()
    private val inflater = mock<LayoutInflater>()
    private val view = mock<View>()
    private val username = mock<EditText>()
    private val password = mock<EditText>()
    private val alert = mock<AlertDialog>()
    private val http = mock<HttpAuthHandler>()
    private val completion = mock<IAuthorizationCompletionCallback>()
    private lateinit var inflaters: MockedStatic<LayoutInflater>
    private lateinit var builders: MockedConstruction<AlertDialog.Builder>

    @Before
    fun setUp() {
        val flights = mock<IFlightsProvider>()
        val manager = mock<IFlightsManager>()
        whenever(manager.getFlightsProvider(any())).thenReturn(flights)
        CommonFlightsManager.initializeCommonFlightsManager(manager)
        whenever(activity.resources).thenReturn(resources)
        whenever(resources.getLayout(R.layout.http_auth_dialog)).thenReturn(parser)
        whenever(activity.getText(R.string.http_auth_dialog_title)).thenReturn("Synthetic HTTP authentication")
        whenever(inflater.inflate(parser, null)).thenReturn(view)
        whenever(view.findViewById<EditText>(R.id.editUserName)).thenReturn(username)
        whenever(view.findViewById<EditText>(R.id.editPassword)).thenReturn(password)
        whenever(username.text).thenReturn(SpannableStringBuilder("synthetic-user"))
        whenever(password.text).thenReturn(SpannableStringBuilder("synthetic-password"))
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
        CommonFlightsManager.resetFlightsManager()
    }

    @Test
    fun positiveActionSubmitsEnteredCredentialsWithoutCancellingAuthorization() {
        show()
        val click = argumentCaptor<DialogInterface.OnClickListener>()
        verify(builders.constructed().single()).setPositiveButton(eq(R.string.http_auth_dialog_login), click.capture())
        click.firstValue.onClick(alert, DialogInterface.BUTTON_POSITIVE)
        verify(http).proceed("synthetic-user", "synthetic-password")
        verify(http, never()).cancel()
        verifyNoInteractions(completion)
        verify(alert).show()
    }

    @Test
    fun negativeActionCancelsHttpRequestAndAuthorization() {
        show()
        val click = argumentCaptor<DialogInterface.OnClickListener>()
        verify(builders.constructed().single()).setNegativeButton(eq(R.string.http_auth_dialog_cancel), click.capture())
        click.firstValue.onClick(alert, DialogInterface.BUTTON_NEGATIVE)
        assertCancellation()
    }

    @Test
    fun backDismissalCancelsHttpRequestAndAuthorization() {
        show()
        val cancel = argumentCaptor<DialogInterface.OnCancelListener>()
        verify(builders.constructed().single()).setOnCancelListener(cancel.capture())
        cancel.firstValue.onCancel(alert)
        assertCancellation()
    }

    private fun show() {
        NtlmChallengeHandler(activity, completion).processChallenge(
            NtlmChallenge(null, http, "synthetic.example.test", "synthetic-realm"))
    }

    private fun assertCancellation() {
        verify(http).cancel()
        verify(http, never()).proceed(any(), any())
        val result = argumentCaptor<RawAuthorizationResult>()
        verify(completion).onChallengeResponseReceived(result.capture())
        assertEquals(RawAuthorizationResult.ResultCode.CANCELLED, result.firstValue.resultCode)
    }
}
