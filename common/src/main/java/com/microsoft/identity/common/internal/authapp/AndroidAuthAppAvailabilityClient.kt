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
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupResult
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
        if (providerInfo.packageName != AZURE_AUTHENTICATOR_APP_PACKAGE_NAME ||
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

    /**
     * TEMPORARY (retired when AuthUX PBI 3825572 ships): opt-in `fields=restore` query for one
     * normalized UPN. It shares [query]'s worker permits and timeout but never alters that path;
     * the existing strict two-column parser is not used here. Never throws.
     */
    @RequiresApi(Build.VERSION_CODES.O)
    suspend fun queryRestore(hint: String): AuthAppRestoreLookupResult {
        if (!permits.tryAcquire()) return restoreFailure(AuthAppRestoreLookupOutcome.TIMEOUT)
        var dispatched = false
        try {
            return withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { continuation ->
                    val signal = CancellationSignal()
                    continuation.invokeOnCancellation { signal.cancel() }
                    Dispatchers.IO.dispatch(EmptyCoroutineContext) {
                        try {
                            if (continuation.isActive) {
                                continuation.resume(queryRestoreOnWorker(hint, signal))
                            }
                        } finally {
                            permits.release()
                        }
                    }
                    dispatched = true
                }
            } ?: restoreFailure(AuthAppRestoreLookupOutcome.TIMEOUT)
        } finally {
            if (!dispatched) permits.release()
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun queryRestoreOnWorker(hint: String, signal: CancellationSignal): AuthAppRestoreLookupResult {
        return try {
            queryRestoreBlocking(hint, signal)
        } catch (_: RuntimeException) {
            restoreFailure(AuthAppRestoreLookupOutcome.ERROR)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun queryRestoreBlocking(hint: String, signal: CancellationSignal): AuthAppRestoreLookupResult {
        val providerInfo = context.packageManager.resolveContentProvider(AUTHORITY, 0)
            ?: return restoreFailure(AuthAppRestoreLookupOutcome.PROVIDER_UNAVAILABLE)
        if (providerInfo.packageName != AZURE_AUTHENTICATOR_APP_PACKAGE_NAME ||
            !validator.isValidBrokerPackage(AZURE_AUTHENTICATOR_APP_PACKAGE_NAME)
        ) return restoreFailure(AuthAppRestoreLookupOutcome.PROVIDER_UNAVAILABLE)

        val attemptId = UUID.randomUUID().toString()
        val arguments = Bundle().apply {
            putString(ARG_SCOPE, SCOPE_ONE)
            putString(ARG_ATTEMPT_ID, attemptId)
            // The provider percent-decodes upn once and keeps literal '+'; the hint is already decoded, so
            // escape only '%' to make that decode return the exact hint matched below.
            putString(ARG_UPN, hint.replace("%", "%25"))
            putString(ARG_FIELDS, FIELDS_RESTORE)
        }

        signal.throwIfCanceled()
        val cursor = context.contentResolver.query(ENDPOINT, null, arguments, signal)
            ?: return restoreFailure(AuthAppRestoreLookupOutcome.ERROR)
        return cursor.use {
            try {
                parseRestore(it, attemptId, hint, signal)
            } catch (_: RuntimeException) {
                restoreFailure(AuthAppRestoreLookupOutcome.ERROR)
            }
        }
    }

    /**
     * Parses a `fields=restore` response for [expectedUpn], the normalized, lower-case UPN that was
     * queried. A response without the `fields=restore` extra, or with the legacy two-column
     * schema, is [AuthAppRestoreLookupOutcome.FIELDS_UNSUPPORTED]. The restore fields are computed
     * independently of availability, so a partial (`complete=false`) answer is still honored; its
     * NULL flags are [AuthAppRestoreLookupOutcome.ERROR].
     */
    internal fun parseRestore(
        cursor: Cursor,
        attemptId: String,
        expectedUpn: String,
        signal: CancellationSignal
    ): AuthAppRestoreLookupResult {
        val extras = cursor.extras
        if (extras.getInt(EXTRA_PROTOCOL_VERSION, -1) != PROTOCOL_VERSION ||
            extras.getString(ARG_ATTEMPT_ID) != attemptId ||
            extras.getString(ARG_SCOPE) != SCOPE_ONE
        ) return restoreFailure(AuthAppRestoreLookupOutcome.ERROR)

        when (extras.getString(EXTRA_STATUS)) {
            STATUS_OK -> Unit
            STATUS_TIMEOUT -> return restoreFailure(AuthAppRestoreLookupOutcome.TIMEOUT)
            else -> return restoreFailure(AuthAppRestoreLookupOutcome.ERROR)
        }

        @Suppress("DEPRECATION")
        val complete = extras[EXTRA_COMPLETE]
        if (complete !is Boolean) return restoreFailure(AuthAppRestoreLookupOutcome.ERROR)
        if (extras.getString(EXTRA_FIELDS) != FIELDS_RESTORE) {
            return restoreFailure(AuthAppRestoreLookupOutcome.FIELDS_UNSUPPORTED)
        }

        return readRestoreRow(cursor, expectedUpn, signal)
    }

    private fun readRestoreRow(
        cursor: Cursor,
        expectedUpn: String,
        signal: CancellationSignal
    ): AuthAppRestoreLookupResult {
        val names = cursor.columnNames
        val columns = names.toSet()
        if (columns == LEGACY_COLUMNS && names.size == LEGACY_COLUMNS.size) {
            return restoreFailure(AuthAppRestoreLookupOutcome.FIELDS_UNSUPPORTED)
        }
        if (columns != RESTORE_COLUMNS || names.size != RESTORE_COLUMNS.size) {
            return restoreFailure(AuthAppRestoreLookupOutcome.ERROR)
        }

        // A single-account query can match at most one row; anything else is ambiguous.
        if (cursor.count != 1) return restoreFailure(AuthAppRestoreLookupOutcome.NO_MATCH)

        signal.throwIfCanceled()
        val upnColumn = cursor.getColumnIndex(COLUMN_UPN)
        val stateColumn = cursor.getColumnIndex(COLUMN_STATE)
        val needsRestoreColumn = cursor.getColumnIndex(COLUMN_NEEDS_RESTORE)
        val passkeyColumn = cursor.getColumnIndex(COLUMN_IS_PASSKEY)
        if (!cursor.moveToNext() ||
            cursor.getType(upnColumn) != Cursor.FIELD_TYPE_STRING ||
            cursor.getType(stateColumn) != Cursor.FIELD_TYPE_STRING
        ) return restoreFailure(AuthAppRestoreLookupOutcome.ERROR)

        val upn = cursor.getString(upnColumn)?.lowercase(Locale.ROOT)
            ?: return restoreFailure(AuthAppRestoreLookupOutcome.ERROR)
        if (upn != expectedUpn) return restoreFailure(AuthAppRestoreLookupOutcome.NO_MATCH)
        if (cursor.getString(stateColumn) !in KNOWN_STATES) {
            return restoreFailure(AuthAppRestoreLookupOutcome.ERROR)
        }

        val needsRestore = readFlag(cursor, needsRestoreColumn)
            ?: return restoreFailure(AuthAppRestoreLookupOutcome.ERROR)
        if (!needsRestore) return restoreFailure(AuthAppRestoreLookupOutcome.NOT_NEEDED)
        return AuthAppRestoreLookupResult(
            AuthAppRestoreLookupOutcome.NEEDS_RESTORE,
            readFlag(cursor, passkeyColumn) == true
        )
    }

    /** Reads an INTEGER 1/0 flag; NULL, other types and other values are null (unknown). */
    private fun readFlag(cursor: Cursor, column: Int): Boolean? {
        if (cursor.getType(column) != Cursor.FIELD_TYPE_INTEGER) return null
        return when (cursor.getLong(column)) {
            1L -> true
            0L -> false
            else -> null
        }
    }

    private companion object {
        const val AUTHORITY = "$AZURE_AUTHENTICATOR_APP_PACKAGE_NAME.authapp.availability"
        val ENDPOINT: Uri = Uri.parse("content://$AUTHORITY/v1/availability")
        const val PROTOCOL_VERSION = 1
        const val ARG_SCOPE = "scope"
        const val ARG_ATTEMPT_ID = "attempt_id"
        const val ARG_UPN = "upn"
        const val ARG_FIELDS = "fields"
        const val EXTRA_PROTOCOL_VERSION = "protocol_version"
        const val EXTRA_STATUS = "status"
        const val EXTRA_COMPLETE = "complete"
        const val EXTRA_FIELDS = "fields"
        const val COLUMN_UPN = "upn"
        const val COLUMN_STATE = "state"
        const val COLUMN_NEEDS_RESTORE = "needs_restore"
        const val COLUMN_IS_PASSKEY = "is_passkey"
        const val FIELDS_RESTORE = "restore"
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
        val LEGACY_COLUMNS = setOf(COLUMN_UPN, COLUMN_STATE)
        val RESTORE_COLUMNS = setOf(COLUMN_UPN, COLUMN_STATE, COLUMN_NEEDS_RESTORE, COLUMN_IS_PASSKEY)
        val KNOWN_STATES = setOf(STATE_AVAILABLE, STATE_UNKNOWN, STATE_UNAVAILABLE)

        fun restoreFailure(outcome: AuthAppRestoreLookupOutcome) = AuthAppRestoreLookupResult(outcome, false)
    }
}
