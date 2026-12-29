// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.internal.authapp

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.CursorWrapper
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.AZURE_AUTHENTICATOR_APP_PACKAGE_NAME
import com.microsoft.identity.common.internal.broker.IBrokerValidator
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.util.concurrent.CopyOnWriteArrayList

internal class ExtrasCursor(cursor: Cursor, private val responseExtras: Bundle) : CursorWrapper(cursor) {
    override fun getExtras(): Bundle = responseExtras
}

/**
 * Mock-backed Authenticator v1 provider. Responses echo the request's attempt id and scope, as the
 * real provider does, and every request Bundle is recorded in [requests].
 */
internal class FakeAuthAppProvider(
    providerPackage: String? = AZURE_AUTHENTICATOR_APP_PACKAGE_NAME,
    verified: Boolean = true
) {
    val validator: IBrokerValidator = mock(IBrokerValidator::class.java)
    val packageManager: PackageManager = mock(PackageManager::class.java)
    val contentResolver: ContentResolver = mock(ContentResolver::class.java)
    val context: Context = mock(Context::class.java)
    val requests = CopyOnWriteArrayList<Bundle>()

    init {
        `when`(context.packageManager).thenReturn(packageManager)
        `when`(context.contentResolver).thenReturn(contentResolver)
        `when`(packageManager.resolveContentProvider(any(String::class.java), eq(0)))
            .thenReturn(providerPackage?.let { ProviderInfo().apply { packageName = it } })
        `when`(validator.isValidBrokerPackage(AZURE_AUTHENTICATOR_APP_PACKAGE_NAME)).thenReturn(verified)
    }

    fun respond(build: (Bundle) -> Cursor?) {
        doAnswer { invocation ->
            val request = invocation.getArgument<Bundle>(2)
            requests.add(request)
            build(request)
        }.`when`(contentResolver).query(
            any(Uri::class.java),
            isNull(Array<String>::class.java),
            any(Bundle::class.java),
            any(CancellationSignal::class.java)
        )
    }

    fun respondWith(
        rows: List<Array<Any?>>,
        columns: Array<String> = RESTORE_COLUMNS,
        status: String = "OK",
        fields: String? = "restore",
        complete: Boolean = true
    ) = respond { request -> cursor(rows, columns, echo(request, status, fields, complete)) }

    private fun echo(request: Bundle, status: String, fields: String?, complete: Boolean) = Bundle().apply {
        putInt("protocol_version", 1)
        putString("attempt_id", request.getString("attempt_id"))
        putString("scope", request.getString("scope"))
        putString("status", status)
        putBoolean("complete", complete)
        if (fields != null) putString("fields", fields)
    }

    companion object {
        val RESTORE_COLUMNS = arrayOf("upn", "state", "needs_restore", "is_passkey")

        fun row(
            upn: String = "user@contoso.com",
            needsRestore: Any?,
            isPasskey: Any? = null
        ): Array<Any?> = arrayOf(upn, "UNAVAILABLE", needsRestore, isPasskey)

        fun cursor(rows: List<Array<Any?>>, columns: Array<String>, extras: Bundle): Cursor {
            val matrix = MatrixCursor(columns)
            rows.forEach { matrix.addRow(it) }
            return ExtrasCursor(matrix, extras)
        }
    }
}
