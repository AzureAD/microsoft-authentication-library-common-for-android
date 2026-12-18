// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.internal.authapp

import android.content.Context
import android.content.ContentResolver
import android.database.Cursor
import android.database.CursorWrapper
import android.database.MatrixCursor
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.AZURE_AUTHENTICATOR_APP_PACKAGE_NAME
import com.microsoft.identity.common.internal.broker.IBrokerValidator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class AndroidAuthAppAvailabilityClientTest {
    private val context = mock(Context::class.java)
    private val validator = mock(IBrokerValidator::class.java)
    private val client = AndroidAuthAppAvailabilityClient(context, validator)

    @Test
    @Config(sdk = [28])
    fun query_rejectsUnverifiedProviderBeforeQueryingIt(): Unit = runBlocking {
        val packageManager = mock(PackageManager::class.java)
        val contentResolver = mock(ContentResolver::class.java)
        val providerInfo = ProviderInfo().apply {
            packageName = "com.attacker.provider"
        }
        val queryContext = mock(Context::class.java)
        `when`(queryContext.packageManager).thenReturn(packageManager)
        `when`(queryContext.contentResolver).thenReturn(contentResolver)
        `when`(packageManager.resolveContentProvider(any(String::class.java), eq(0)))
            .thenReturn(providerInfo)
        val queryClient = AndroidAuthAppAvailabilityClient(
            queryContext,
            validator,
            permits = Semaphore(1)
        )

        val result = queryClient.query(null)

        assertEquals(
            AvailabilityOutcome.REJECTED,
            (result as AvailabilityResult.Omitted).outcome
        )

        providerInfo.packageName = AZURE_AUTHENTICATOR_APP_PACKAGE_NAME
        val signatureResult = AndroidAuthAppAvailabilityClient(
            queryContext,
            validator,
            permits = Semaphore(1)
        ).query(null)
        assertEquals(
            AvailabilityOutcome.REJECTED,
            (signatureResult as AvailabilityResult.Omitted).outcome
        )
        verify(validator, times(1)).isValidBrokerPackage(AZURE_AUTHENTICATOR_APP_PACKAGE_NAME)
        verify(contentResolver, never()).query(
            any(Uri::class.java),
            isNull(Array<String>::class.java),
            any(Bundle::class.java),
            any(CancellationSignal::class.java)
        )
        Unit
    }

    @Test
    @Config(sdk = [28])
    fun query_timesOutWithoutGrowingBlockedProviderWorkers(): Unit = runBlocking {
        val packageManager = mock(PackageManager::class.java)
        val contentResolver = mock(ContentResolver::class.java)
        val providerInfo = ProviderInfo().apply {
            packageName = AZURE_AUTHENTICATOR_APP_PACKAGE_NAME
        }
        val queryContext = mock(Context::class.java)
        val permits = Semaphore(1)
        val enteredProvider = CountDownLatch(1)
        val releaseProvider = CountDownLatch(1)
        `when`(queryContext.packageManager).thenReturn(packageManager)
        `when`(queryContext.contentResolver).thenReturn(contentResolver)
        `when`(packageManager.resolveContentProvider(any(String::class.java), eq(0)))
            .thenReturn(providerInfo)
        `when`(validator.isValidBrokerPackage(AZURE_AUTHENTICATOR_APP_PACKAGE_NAME)).thenReturn(true)
        doAnswer {
            enteredProvider.countDown()
            releaseProvider.await(5, TimeUnit.SECONDS)
            null
        }.`when`(contentResolver).query(
            any(Uri::class.java),
            isNull(Array<String>::class.java),
            any(Bundle::class.java),
            any(CancellationSignal::class.java)
        )
        val queryClient = AndroidAuthAppAvailabilityClient(
            queryContext,
            validator,
            timeoutMs = 1_000L,
            permits = permits
        )

        try {
            val first = queryClient.query(null)
            assertEquals(
                AvailabilityOutcome.TIMEOUT,
                (first as AvailabilityResult.Omitted).outcome
            )
            assertTrue(enteredProvider.await(5, TimeUnit.SECONDS))
            val second = queryClient.query(null)
            assertEquals(
                AvailabilityOutcome.TIMEOUT,
                (second as AvailabilityResult.Omitted).outcome
            )
            val signalCaptor = ArgumentCaptor.forClass(CancellationSignal::class.java)
            verify(contentResolver).query(
                any(Uri::class.java),
                isNull(Array<String>::class.java),
                any(Bundle::class.java),
                signalCaptor.capture()
            )
            assertTrue(signalCaptor.value.isCanceled)
        } finally {
            releaseProvider.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (permits.availablePermits() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(10)
            }
        }
        assertEquals(1, permits.availablePermits())
    }

    @Test
    fun parse_completeResponseFiltersUnavailableAccountsAndDeduplicatesUpns() {
        val result = parse(
            rows = listOf(
                arrayOf("user@contoso.com", "AVAILABLE"),
                arrayOf("USER@CONTOSO.COM", "UNKNOWN"),
                arrayOf("other@contoso.com", "UNAVAILABLE")
            )
        )

        assertEquals(
            "\"user%40contoso.com\"",
            (result as AvailabilityResult.Header).value
        )
    }

    @Test
    fun parse_emptyMustBeCompleteAndMetadataMustMatchRequest() {
        val empty = parse(rows = emptyList())
        val incomplete = parse(rows = emptyList(), complete = false)
        val wrongAttempt = parse(rows = emptyList(), attemptId = "other-attempt")
        val wrongScope = parse(rows = emptyList(), scope = "one")
        val wrongAccount = parse(
            rows = listOf(arrayOf("other@contoso.com", "AVAILABLE")),
            expectedUpn = "user@contoso.com"
        )
        val multipleAccounts = parse(
            rows = listOf(
                arrayOf("user@contoso.com", "AVAILABLE"),
                arrayOf("other@contoso.com", "UNKNOWN")
            ),
            expectedUpn = "user@contoso.com"
        )

        assertEquals("empty", (empty as AvailabilityResult.Header).value)
        assertEquals(
            AvailabilityOutcome.INCOMPLETE,
            (incomplete as AvailabilityResult.Omitted).outcome
        )
        assertEquals(
            AvailabilityOutcome.INVALID_RESPONSE,
            (wrongAttempt as AvailabilityResult.Omitted).outcome
        )
        assertEquals(
            AvailabilityOutcome.INVALID_RESPONSE,
            (wrongScope as AvailabilityResult.Omitted).outcome
        )
        assertEquals(
            AvailabilityOutcome.INVALID_RESPONSE,
            (wrongAccount as AvailabilityResult.Omitted).outcome
        )
        assertEquals(
            AvailabilityOutcome.INVALID_RESPONSE,
            (multipleAccounts as AvailabilityResult.Omitted).outcome
        )
    }

    @Test
    fun parse_preservesProviderStatusesAndRejectsInvalidSchemaOrState() {
        val disabled = parse(rows = emptyList(), status = "DISABLED")
        val providerTimeout = parse(rows = emptyList(), status = "TIMEOUT")
        val invalidRequest = parse(rows = emptyList(), status = "INVALID_REQUEST")
        val providerStatuses = listOf(
            "UNSUPPORTED" to AvailabilityOutcome.UNSUPPORTED,
            "REJECTED" to AvailabilityOutcome.REJECTED,
            "ERROR" to AvailabilityOutcome.PROVIDER_ERROR
        ).map { (status, outcome) ->
            outcome to parse(rows = emptyList(), status = status)
        }
        val badSchema = parse(
            rows = listOf(arrayOf("user@contoso.com", "AVAILABLE", "extra")),
            columns = arrayOf("upn", "state", "unexpected")
        )
        val badState = parse(rows = listOf(arrayOf("user@contoso.com", "PARTIAL")))

        assertEquals(
            AvailabilityOutcome.PROVIDER_DISABLED,
            (disabled as AvailabilityResult.Omitted).outcome
        )
        assertEquals(
            AvailabilityOutcome.PROVIDER_TIMEOUT,
            (providerTimeout as AvailabilityResult.Omitted).outcome
        )
        assertEquals(
            AvailabilityOutcome.PROVIDER_INVALID_REQUEST,
            (invalidRequest as AvailabilityResult.Omitted).outcome
        )
        providerStatuses.forEach { (expected, result) ->
            assertEquals(expected, (result as AvailabilityResult.Omitted).outcome)
        }
        assertEquals(
            AvailabilityOutcome.INVALID_RESPONSE,
            (badSchema as AvailabilityResult.Omitted).outcome
        )
        assertEquals(
            AvailabilityOutcome.INVALID_RESPONSE,
            (badState as AvailabilityResult.Omitted).outcome
        )
    }

    private fun parse(
        rows: List<Array<String>>,
        attemptId: String = "attempt-1",
        scope: String = "all",
        complete: Boolean = true,
        status: String = "OK",
        columns: Array<String> = arrayOf("upn", "state"),
        expectedUpn: String? = null
    ): AvailabilityResult {
        val matrix = MatrixCursor(columns)
        rows.forEach { matrix.addRow(it) }
        val extras = Bundle().apply {
            putInt("protocol_version", 1)
            putString("attempt_id", attemptId)
            putString("scope", scope)
            putString("status", status)
            putBoolean("complete", complete)
        }
        return client.parse(
            CursorWithExtras(matrix, extras),
            "attempt-1",
            "all",
            expectedUpn,
            CancellationSignal()
        )
    }

    private class CursorWithExtras(
        cursor: Cursor,
        private val responseExtras: Bundle
    ) : CursorWrapper(cursor) {
        override fun getExtras(): Bundle = responseExtras
    }
}
