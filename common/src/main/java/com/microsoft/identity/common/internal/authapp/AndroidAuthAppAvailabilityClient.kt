// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.internal.authapp

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import androidx.annotation.RequiresApi
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.AZURE_AUTHENTICATOR_APP_PACKAGE_NAME
import com.microsoft.identity.common.internal.broker.IBrokerValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume

internal sealed class AvailabilityResult {
    class Header(val value: String) : AvailabilityResult()
    class Omitted(val outcome: String) : AvailabilityResult()
}

/** Performs Authenticator's v1 availability query with bounded, cancellable worker execution. */
internal class AndroidAuthAppAvailabilityClient(
    private val context: Context,
    private val validator: IBrokerValidator,
    private val timeoutMs: Long = 1_000L,
    private val permits: Semaphore = workerPermits
) {
    init {
        require(timeoutMs > 0L)
    }

    /**
     * Queries one normalized UPN or all accounts within [timeoutMs] in total. When that budget runs out while
     * Authenticator holds the request, the outcome is [AvailabilityOutcome.PROVIDER_TIMEOUT]; when it runs out
     * before the request reaches Authenticator, or no worker is free, it is [AvailabilityOutcome.TIMEOUT].
     * A blocked Binder call retains its permit until it returns, so additional calls fail fast rather than
     * accumulating an unbounded worker queue.
     */
    @RequiresApi(Build.VERSION_CODES.O)
    suspend fun query(hint: String?): AvailabilityResult {
        if (!permits.tryAcquire()) return AvailabilityResult.Omitted(AvailabilityOutcome.TIMEOUT)
        var dispatched = false
        val providerCalled = AtomicBoolean(false)
        try {
            return withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { continuation ->
                    val signal = CancellationSignal()
                    continuation.invokeOnCancellation { signal.cancel() }
                    Dispatchers.IO.dispatch(EmptyCoroutineContext) {
                        try {
                            if (continuation.isActive) {
                                continuation.resume(queryOnWorker(hint, signal, providerCalled))
                            }
                        } finally {
                            permits.release()
                        }
                    }
                    dispatched = true
                }
            } ?: AvailabilityResult.Omitted(
                if (providerCalled.get()) AvailabilityOutcome.PROVIDER_TIMEOUT else AvailabilityOutcome.TIMEOUT
            )
        } finally {
            if (!dispatched) permits.release()
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun queryOnWorker(
        hint: String?,
        signal: CancellationSignal,
        providerCalled: AtomicBoolean
    ): AvailabilityResult {
        return try {
            queryBlocking(hint, signal, providerCalled)
        } catch (_: SecurityException) {
            AvailabilityResult.Omitted(AvailabilityOutcome.REJECTED)
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            AvailabilityResult.Omitted(AvailabilityOutcome.PROVIDER_ERROR)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun queryBlocking(
        hint: String?,
        signal: CancellationSignal,
        providerCalled: AtomicBoolean
    ): AvailabilityResult {
        val providerInfo = context.packageManager.resolveContentProvider(AUTHORITY, 0)
            ?: return AvailabilityResult.Omitted(AvailabilityOutcome.UNSUPPORTED)
        if (!providerInfo.packageName.equals(AZURE_AUTHENTICATOR_APP_PACKAGE_NAME, ignoreCase = true) ||
            !validator.isValidBrokerPackage(AZURE_AUTHENTICATOR_APP_PACKAGE_NAME)
        ) return AvailabilityResult.Omitted(AvailabilityOutcome.REJECTED)

        val scope = if (hint == null) SCOPE_ALL else SCOPE_ONE
        val attemptId = UUID.randomUUID().toString()
        val arguments = Bundle().apply {
            putString(ARG_SCOPE, scope)
            putString(ARG_ATTEMPT_ID, attemptId)
            // The hint is already decoded from login_hint; Authenticator percent-decodes ARG_UPN once more.
            if (hint != null) putString(ARG_UPN, hint.replace("%", "%25"))
        }

        signal.throwIfCanceled()
        providerCalled.set(true)
        val cursor = try {
            context.contentResolver.query(ENDPOINT, null, arguments, signal)
        } catch (e: SecurityException) {
            throw e
        } catch (_: RuntimeException) {
            return AvailabilityResult.Omitted(AvailabilityOutcome.PROVIDER_ERROR)
        } ?: return AvailabilityResult.Omitted(AvailabilityOutcome.PROVIDER_ERROR)

        return cursor.use {
            try {
                parse(it, attemptId, scope, hint, signal)
            } catch (_: RuntimeException) {
                AvailabilityResult.Omitted(AvailabilityOutcome.INVALID_RESPONSE)
            }
        }
    }

    internal fun parse(
        cursor: Cursor,
        attemptId: String,
        scope: String,
        expectedUpn: String?,
        signal: CancellationSignal
    ): AvailabilityResult {
        val extras = cursor.extras
        if (extras.getInt(EXTRA_PROTOCOL_VERSION, -1) != PROTOCOL_VERSION) return invalidResponse

        val status = extras.getString(EXTRA_STATUS)
        val echoedAttempt = extras.getString(ARG_ATTEMPT_ID)
        if ((echoedAttempt != attemptId || extras.getString(ARG_SCOPE) != scope) &&
            !(status in UNVALIDATED_STATUSES && isUnechoedEmptyResponse(cursor, extras))
        ) return invalidResponse

        val providerFailure = when (status) {
            STATUS_OK -> null
            STATUS_UNSUPPORTED -> AvailabilityOutcome.UNSUPPORTED
            STATUS_REJECTED -> AvailabilityOutcome.REJECTED
            STATUS_DISABLED -> AvailabilityOutcome.PROVIDER_DISABLED
            STATUS_ERROR -> AvailabilityOutcome.PROVIDER_ERROR
            STATUS_INVALID_REQUEST -> AvailabilityOutcome.PROVIDER_INVALID_REQUEST
            STATUS_TIMEOUT -> AvailabilityOutcome.PROVIDER_TIMEOUT
            else -> AvailabilityOutcome.INVALID_RESPONSE
        }
        if (providerFailure != null) return AvailabilityResult.Omitted(providerFailure)

        @Suppress("DEPRECATION")
        val complete = extras[EXTRA_COMPLETE] as? Boolean ?: return invalidResponse
        if (!complete) return AvailabilityResult.Omitted(AvailabilityOutcome.INCOMPLETE)

        return readAccounts(cursor, expectedUpn, signal)
    }

    /**
     * Authenticator echoes attempt_id and scope only after it has validated the request, so statuses it can send
     * earlier (see [UNVALIDATED_STATUSES]) may omit both. Accept that only in the provider's exact shape: no echo
     * keys, incomplete and no rows.
     */
    private fun isUnechoedEmptyResponse(cursor: Cursor, extras: Bundle): Boolean {
        @Suppress("DEPRECATION")
        val complete = extras[EXTRA_COMPLETE]
        return !extras.containsKey(ARG_ATTEMPT_ID) &&
            !extras.containsKey(ARG_SCOPE) &&
            complete == false &&
            cursor.count == 0
    }

    private fun readAccounts(cursor: Cursor, expectedUpn: String?, signal: CancellationSignal): AvailabilityResult {
        val count = cursor.count
        if (count !in 0..MAX_ACCOUNTS || (expectedUpn != null && count > 1)) return invalidResponse

        val columnNames = cursor.columnNames
        if (columnNames.size != 2 || columnNames.toSet() != setOf(COLUMN_UPN, COLUMN_STATE)) {
            return invalidResponse
        }
        val upnColumn = cursor.getColumnIndex(COLUMN_UPN)
        val stateColumn = cursor.getColumnIndex(COLUMN_STATE)
        if (upnColumn < 0 || stateColumn < 0) return invalidResponse

        val qualifyingAccounts = linkedSetOf<String>()
        repeat(count) {
            signal.throwIfCanceled()
            if (!cursor.moveToNext() ||
                cursor.getType(upnColumn) != Cursor.FIELD_TYPE_STRING ||
                cursor.getType(stateColumn) != Cursor.FIELD_TYPE_STRING
            ) return invalidResponse

            val upn = cursor.getString(upnColumn)?.lowercase(Locale.ROOT) ?: return invalidResponse
            if (!isValidUpn(upn) || (expectedUpn != null && upn != expectedUpn)) return invalidResponse
            when (cursor.getString(stateColumn)) {
                STATE_AVAILABLE, STATE_UNKNOWN -> qualifyingAccounts.add(upn)
                STATE_UNAVAILABLE -> Unit
                else -> return invalidResponse
            }
        }
        if (cursor.moveToNext()) return invalidResponse
        return AuthAppLocalHeader.serialize(qualifyingAccounts)
    }

    private fun isValidUpn(value: String): Boolean {
        val at = value.indexOf('@')
        return value.length in 3..MAX_UPN_LENGTH &&
            at > 0 &&
            at == value.lastIndexOf('@') &&
            at < value.lastIndex &&
            value.none { it.isWhitespace() || it.isISOControl() || it == '\uFFFD' }
    }

    private companion object {
        const val AUTHORITY = "$AZURE_AUTHENTICATOR_APP_PACKAGE_NAME.authapp.availability"
        val ENDPOINT: Uri = Uri.parse("content://$AUTHORITY/v1/availability")
        const val PROTOCOL_VERSION = 1
        const val ARG_SCOPE = "scope"
        const val ARG_ATTEMPT_ID = "attempt_id"
        const val ARG_UPN = "upn"
        const val EXTRA_PROTOCOL_VERSION = "protocol_version"
        const val EXTRA_STATUS = "status"
        const val EXTRA_COMPLETE = "complete"
        const val COLUMN_UPN = "upn"
        const val COLUMN_STATE = "state"
        const val SCOPE_ONE = "one"
        const val SCOPE_ALL = "all"
        const val STATUS_OK = "OK"
        const val STATUS_UNSUPPORTED = "UNSUPPORTED"
        const val STATUS_REJECTED = "REJECTED"
        const val STATUS_DISABLED = "DISABLED"
        const val STATUS_ERROR = "ERROR"
        const val STATUS_INVALID_REQUEST = "INVALID_REQUEST"
        const val STATUS_TIMEOUT = "TIMEOUT"

        /**
         * Statuses Authenticator can return before validating the request: caller rejection, flight off, unsupported
         * path, invalid arguments and unexpected failures. OK and TIMEOUT always follow validation.
         */
        val UNVALIDATED_STATUSES = setOf(
            STATUS_REJECTED,
            STATUS_DISABLED,
            STATUS_UNSUPPORTED,
            STATUS_INVALID_REQUEST,
            STATUS_ERROR
        )

        const val STATE_AVAILABLE = "AVAILABLE"
        const val STATE_UNKNOWN = "UNKNOWN"
        const val STATE_UNAVAILABLE = "UNAVAILABLE"
        const val MAX_ACCOUNTS = 100
        const val MAX_UPN_LENGTH = 320
        val invalidResponse = AvailabilityResult.Omitted(AvailabilityOutcome.INVALID_RESPONSE)
        val workerPermits = Semaphore(2)
    }
}
