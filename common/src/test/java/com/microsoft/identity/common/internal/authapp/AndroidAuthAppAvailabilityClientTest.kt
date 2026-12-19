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
import com.microsoft.identity.common.internal.authapp.FakeAuthAppProvider.Companion.row
import com.microsoft.identity.common.internal.broker.IBrokerValidator
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.ERROR
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.FIELDS_UNSUPPORTED
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.NEEDS_RESTORE
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.NOT_NEEDED
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.NO_MATCH
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.PROVIDER_UNAVAILABLE
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.TIMEOUT
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupResult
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
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class AndroidAuthAppAvailabilityClientTest {
    private val context = mock(Context::class.java)
    private val validator = mock(IBrokerValidator::class.java)
    private val client = AndroidAuthAppAvailabilityClient(context, validator)

    /** Statuses Authenticator can send before validating the request, mapped to the outcome Common reports. */
    private val unvalidatedStatuses = mapOf(
        "REJECTED" to AvailabilityOutcome.REJECTED,
        "DISABLED" to AvailabilityOutcome.PROVIDER_DISABLED,
        "UNSUPPORTED" to AvailabilityOutcome.UNSUPPORTED,
        "INVALID_REQUEST" to AvailabilityOutcome.PROVIDER_INVALID_REQUEST,
        "ERROR" to AvailabilityOutcome.PROVIDER_ERROR
    )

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

        providerInfo.packageName = AZURE_AUTHENTICATOR_APP_PACKAGE_NAME.uppercase(Locale.ROOT)
        val caseVariant = AndroidAuthAppAvailabilityClient(
            queryContext,
            validator,
            permits = Semaphore(1)
        ).query(null)
        assertEquals(
            AvailabilityOutcome.REJECTED,
            (caseVariant as AvailabilityResult.Omitted).outcome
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
        // Only the canonical owner reaches package-signature validation.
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
                AvailabilityOutcome.PROVIDER_TIMEOUT,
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
        }
        assertTrue(permits.tryAcquire(5, TimeUnit.SECONDS))
        assertEquals(0, permits.availablePermits())
    }

    @Test
    @Config(sdk = [28])
    fun query_budgetExpiresBeforeReachingProvider_reportsLocalTimeout(): Unit = runBlocking {
        val permits = Semaphore(1)
        val releaseValidator = CountDownLatch(1)
        val providerCalls = AtomicInteger()
        val queryClient = trustedProviderClient(timeoutMs = 200L, permits = permits) {
            providerCalls.incrementAndGet()
            unvalidatedProviderCursor("DISABLED")
        }
        `when`(validator.isValidBrokerPackage(AZURE_AUTHENTICATOR_APP_PACKAGE_NAME)).thenAnswer {
            releaseValidator.await(5, TimeUnit.SECONDS)
            true
        }

        val result = try {
            queryClient.query(null)
        } finally {
            releaseValidator.countDown()
        }
        // The abandoned worker returns its permit once it sees the cancelled signal, without calling Authenticator.
        assertTrue(permits.tryAcquire(5, TimeUnit.SECONDS))

        assertEquals(AvailabilityOutcome.TIMEOUT, (result as AvailabilityResult.Omitted).outcome)
        assertEquals(0, providerCalls.get())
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

    @Test
    @Config(sdk = [28])
    fun query_providerFlightDisabled_returnsProviderDisabledWithoutHeader(): Unit = runBlocking {
        val queryClient = trustedProviderClient { unvalidatedProviderCursor("DISABLED") }

        val allAccounts = queryClient.query(null)
        val oneAccount = queryClient.query("user@contoso.com")

        assertEquals(
            AvailabilityOutcome.PROVIDER_DISABLED,
            (allAccounts as AvailabilityResult.Omitted).outcome
        )
        assertEquals(
            AvailabilityOutcome.PROVIDER_DISABLED,
            (oneAccount as AvailabilityResult.Omitted).outcome
        )
    }

    @Test
    @Config(sdk = [28])
    fun query_workOnePathSendsNoFieldsAndKeepsStrictTwoColumnSchema(): Unit = runBlocking {
        val provider = FakeAuthAppProvider()
        provider.respondWith(
            rows = listOf(arrayOf("user@contoso.com", "AVAILABLE")),
            columns = arrayOf("upn", "state"),
            fields = null
        )
        val workOneClient = restoreClient(provider)

        val oneAccount = workOneClient.query("user@contoso.com")
        workOneClient.query(null)

        assertEquals("\"user%40contoso.com\"", (oneAccount as AvailabilityResult.Header).value)
        assertEquals(setOf("scope", "attempt_id", "upn"), provider.requests[0].keySet())
        assertEquals(setOf("scope", "attempt_id"), provider.requests[1].keySet())

        provider.respondWith(rows = listOf(row(needsRestore = 1, isPasskey = 1)))
        val restoreShaped = workOneClient.query("user@contoso.com")
        assertEquals(
            AvailabilityOutcome.INVALID_RESPONSE,
            (restoreShaped as AvailabilityResult.Omitted).outcome
        )
        Unit
    }

    @Test
    @Config(sdk = [28])
    fun query_hintContainsPercent_escapesItSoProviderDecodesTheSameAccount(): Unit = runBlocking {
        val sentUpns = mutableListOf<String?>()
        val queryClient = trustedProviderClient { arguments ->
            val sent = arguments.getString("upn")
            sentUpns.add(sent)
            // Mirrors Authenticator's UpnNormalizer.normalizeRequested: one percent-decode that keeps a literal '+'.
            val decoded = URLDecoder.decode(checkNotNull(sent).replace("+", "%2B"), Charsets.UTF_8.name())
            okProviderCursor(arguments, decoded.trim().lowercase(Locale.ROOT))
        }

        val percent = queryClient.query("a%41@contoso.com")
        val plus = queryClient.query("first+tag@contoso.com")

        assertEquals(listOf("a%2541@contoso.com", "first+tag@contoso.com"), sentUpns)
        assertEquals("\"a%2541%40contoso.com\"", (percent as AvailabilityResult.Header).value)
        assertEquals("\"first%2Btag%40contoso.com\"", (plus as AvailabilityResult.Header).value)
    }

    @Test
    fun parse_unvalidatedStatusWithoutEchoedRequest_returnsProviderOutcome() {
        unvalidatedStatuses.forEach { (status, outcome) ->
            val result = parse(rows = emptyList(), attemptId = null, scope = null, complete = false, status = status)

            assertEquals(status, outcome, (result as AvailabilityResult.Omitted).outcome)
        }
    }

    @Test
    fun parse_unvalidatedStatusWithoutEchoButMalformed_returnsInvalidResponse() {
        unvalidatedStatuses.keys.forEach { status ->
            fun unechoed(
                rows: List<Array<String>> = emptyList(),
                complete: Boolean = false,
                protocolVersion: Int = 1
            ) = parse(
                rows = rows,
                attemptId = null,
                scope = null,
                complete = complete,
                status = status,
                protocolVersion = protocolVersion
            )
            val malformed = listOf(
                unechoed(rows = listOf(arrayOf("user@contoso.com", "AVAILABLE"))),
                unechoed(complete = true),
                unechoed(protocolVersion = 2),
                parse(rows = emptyList(), scope = null, complete = false, status = status),
                parse(rows = emptyList(), attemptId = null, complete = false, status = status)
            )

            malformed.forEach {
                assertEquals(status, AvailabilityOutcome.INVALID_RESPONSE, (it as AvailabilityResult.Omitted).outcome)
            }
        }
        val unknownStatus = parse(rows = emptyList(), attemptId = null, scope = null, complete = false, status = "PAUSED")
        assertEquals(AvailabilityOutcome.INVALID_RESPONSE, (unknownStatus as AvailabilityResult.Omitted).outcome)
    }

    @Test
    fun parse_unvalidatedStatusWithMismatchedRequest_returnsInvalidResponse() {
        unvalidatedStatuses.keys.forEach { status ->
            val wrongAttempt = parse(rows = emptyList(), attemptId = "other-attempt", complete = false, status = status)
            val wrongScope = parse(rows = emptyList(), scope = "one", complete = false, status = status)

            assertEquals(
                status,
                AvailabilityOutcome.INVALID_RESPONSE,
                (wrongAttempt as AvailabilityResult.Omitted).outcome
            )
            assertEquals(
                status,
                AvailabilityOutcome.INVALID_RESPONSE,
                (wrongScope as AvailabilityResult.Omitted).outcome
            )
        }
    }

    @Test
    fun parse_validatedStatusWithoutEchoedRequest_returnsInvalidResponse() {
        listOf("OK", "TIMEOUT").forEach { status ->
            val result = parse(rows = emptyList(), attemptId = null, scope = null, complete = false, status = status)

            assertEquals(AvailabilityOutcome.INVALID_RESPONSE, (result as AvailabilityResult.Omitted).outcome)
        }
    }

    /**
     * Returns a client whose provider resolves to the trusted Authenticator package and answers every query
     * with [respond], which receives the query arguments.
     */
    private fun trustedProviderClient(
        timeoutMs: Long = 1_000L,
        permits: Semaphore = Semaphore(1),
        respond: (Bundle) -> Cursor?
    ): AndroidAuthAppAvailabilityClient {
        val packageManager = mock(PackageManager::class.java)
        val contentResolver = mock(ContentResolver::class.java)
        val queryContext = mock(Context::class.java)
        `when`(queryContext.packageManager).thenReturn(packageManager)
        `when`(queryContext.contentResolver).thenReturn(contentResolver)
        `when`(packageManager.resolveContentProvider(any(String::class.java), eq(0)))
            .thenReturn(ProviderInfo().apply { packageName = AZURE_AUTHENTICATOR_APP_PACKAGE_NAME })
        `when`(validator.isValidBrokerPackage(AZURE_AUTHENTICATOR_APP_PACKAGE_NAME)).thenReturn(true)
        `when`(
            contentResolver.query(
                any(Uri::class.java),
                isNull(Array<String>::class.java),
                any(Bundle::class.java),
                any(CancellationSignal::class.java)
            )
        ).thenAnswer { respond(it.getArgument(2)) }
        return AndroidAuthAppAvailabilityClient(queryContext, validator, timeoutMs, permits)
    }

    /**
     * Mirrors the cursor Authenticator returns before it validates request arguments, for example when its flight
     * is off or the caller is rejected.
     */
    private fun unvalidatedProviderCursor(status: String): Cursor =
        MatrixCursor(arrayOf("upn", "state"), 0).apply {
            extras = Bundle().apply {
                putInt("protocol_version", 1)
                putString("status", status)
                putBoolean("complete", false)
            }
        }

    /** Mirrors a complete Authenticator answer that echoes the validated request and reports [upn] as available. */
    private fun okProviderCursor(arguments: Bundle, upn: String): Cursor =
        MatrixCursor(arrayOf("upn", "state"), 1).apply {
            addRow(arrayOf<Any>(upn, "AVAILABLE"))
            extras = Bundle().apply {
                putInt("protocol_version", 1)
                putString("status", "OK")
                putBoolean("complete", true)
                putString("attempt_id", arguments.getString("attempt_id"))
                putString("scope", arguments.getString("scope"))
            }
        }

    @Test
    @Config(sdk = [28])
    fun queryRestore_requestsRestoreFieldsForOneAccountAndParsesTheRow(): Unit = runBlocking {
        val provider = FakeAuthAppProvider()
        provider.respondWith(rows = listOf(row(needsRestore = 1, isPasskey = 1)))

        val result = restoreClient(provider).queryRestore("user@contoso.com")

        assertEquals(AuthAppRestoreLookupResult(NEEDS_RESTORE, true), result)
        val request = provider.requests.single()
        assertEquals(setOf("scope", "attempt_id", "upn", "fields"), request.keySet())
        assertEquals("one", request.getString("scope"))
        assertEquals("user@contoso.com", request.getString("upn"))
        assertEquals("restore", request.getString("fields"))
        Unit
    }

    @Test
    @Config(sdk = [28])
    fun queryRestore_failsOpenWhenProviderIsAbsentUnverifiedOrFailing(): Unit = runBlocking {
        val absent = FakeAuthAppProvider(providerPackage = null)
        val foreign = FakeAuthAppProvider(providerPackage = "com.attacker.provider")
        val differentCase = FakeAuthAppProvider(providerPackage = AZURE_AUTHENTICATOR_APP_PACKAGE_NAME.uppercase())
        val unverified = FakeAuthAppProvider(verified = false)
        val nullCursor = FakeAuthAppProvider().also { it.respond { null } }
        val rejected = FakeAuthAppProvider().also { it.respond { throw SecurityException("rejected") } }
        val failing = FakeAuthAppProvider().also { it.respond { throw IllegalStateException("boom") } }

        assertEquals(PROVIDER_UNAVAILABLE, restoreOutcome(absent))
        assertEquals(PROVIDER_UNAVAILABLE, restoreOutcome(foreign))
        assertEquals(PROVIDER_UNAVAILABLE, restoreOutcome(differentCase))
        assertEquals(PROVIDER_UNAVAILABLE, restoreOutcome(unverified))
        assertEquals(ERROR, restoreOutcome(nullCursor))
        assertEquals(ERROR, restoreOutcome(rejected))
        assertEquals(ERROR, restoreOutcome(failing))
        listOf(absent, foreign, differentCase, unverified).forEach {
            verify(it.contentResolver, never()).query(
                any(Uri::class.java),
                isNull(Array<String>::class.java),
                any(Bundle::class.java),
                any(CancellationSignal::class.java)
            )
        }
        Unit
    }

    @Test
    @Config(sdk = [28])
    fun queryRestore_timesOutWhenProviderBlocksAndReleasesItsPermit(): Unit = runBlocking {
        val provider = FakeAuthAppProvider()
        val permits = Semaphore(1)
        val enteredProvider = CountDownLatch(1)
        val releaseProvider = CountDownLatch(1)
        provider.respond {
            enteredProvider.countDown()
            releaseProvider.await(5, TimeUnit.SECONDS)
            null
        }
        val blockedClient = AndroidAuthAppAvailabilityClient(
            provider.context,
            provider.validator,
            timeoutMs = 200L,
            permits = permits
        )

        try {
            assertEquals(
                AuthAppRestoreLookupResult(TIMEOUT, false),
                blockedClient.queryRestore("user@contoso.com")
            )
            assertTrue(enteredProvider.await(5, TimeUnit.SECONDS))
            assertEquals(
                AuthAppRestoreLookupResult(TIMEOUT, false),
                blockedClient.queryRestore("user@contoso.com")
            )
            assertEquals(1, provider.requests.size)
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
    fun parseRestore_onlyIntegerOneIsAConfirmedPasskeyAndOnlyWhenRestoreIsNeeded() {
        val passkeyValues = listOf<Pair<Any?, Boolean>>(
            1 to true,
            1L to true,
            0 to false,
            null to false,
            2 to false,
            "1" to false,
            1.0 to false,
            byteArrayOf(1) to false,
            true to false
        )

        passkeyValues.forEach { (value, expected) ->
            assertEquals(
                "is_passkey=$value",
                AuthAppRestoreLookupResult(NEEDS_RESTORE, expected),
                parseRestore(listOf(row(needsRestore = 1, isPasskey = value)))
            )
        }
        assertEquals(
            AuthAppRestoreLookupResult(NOT_NEEDED, false),
            parseRestore(listOf(row(needsRestore = 0, isPasskey = 1)))
        )
    }

    @Test
    fun parseRestore_nullOrMalformedNeedsRestoreIsAnError() {
        listOf<Any?>(null, 2, -1, "1", 1.0, byteArrayOf(1)).forEach { value ->
            assertEquals(
                "needs_restore=$value",
                AuthAppRestoreLookupResult(ERROR, false),
                parseRestore(listOf(row(needsRestore = value, isPasskey = 1)))
            )
        }
    }

    @Test
    fun parseRestore_legacyOrFieldlessResponsesAreUnsupported() {
        val legacyRow = arrayOf<Any?>("user@contoso.com", "AVAILABLE")
        val unsupported = AuthAppRestoreLookupResult(FIELDS_UNSUPPORTED, false)

        assertEquals(
            unsupported,
            parseRestore(listOf(legacyRow), columns = arrayOf("upn", "state"), fields = null)
        )
        assertEquals(
            unsupported,
            parseRestore(listOf(legacyRow), columns = arrayOf("upn", "state"))
        )
        assertEquals(
            unsupported,
            parseRestore(listOf(row(needsRestore = 1, isPasskey = 1)), fields = null)
        )
        assertEquals(
            unsupported,
            parseRestore(listOf(row(needsRestore = 1, isPasskey = 1)), fields = "other")
        )
    }

    @Test
    fun parseRestore_readsColumnsByNameAndNormalizesTheRowUpn() {
        val reordered = arrayOf("is_passkey", "needs_restore", "state", "upn")

        val result = parseRestore(
            rows = listOf(arrayOf<Any?>(1, 1, "UNKNOWN", "USER@Contoso.com")),
            columns = reordered
        )

        assertEquals(AuthAppRestoreLookupResult(NEEDS_RESTORE, true), result)
    }

    @Test
    fun parseRestore_aMismatchedEmptyOrAmbiguousResponseIsNoMatch() {
        val noMatch = AuthAppRestoreLookupResult(NO_MATCH, false)

        assertEquals(noMatch, parseRestore(emptyList()))
        assertEquals(
            noMatch,
            parseRestore(listOf(row(upn = "user+alias@contoso.com", needsRestore = 1, isPasskey = 1)))
        )
        assertEquals(
            noMatch,
            parseRestore(
                listOf(
                    row(needsRestore = 1, isPasskey = 1),
                    row(needsRestore = 1, isPasskey = 1)
                )
            )
        )
    }

    @Test
    fun parseRestore_honorsAPartialAssessmentBecauseRestoreFieldsAreIndependentOfCompleteness() {
        // Authenticator answers an unfinished availability read (complete=false, state UNKNOWN) with restore columns.
        val partialRestore = arrayOf<Any?>("user@contoso.com", "UNKNOWN", 1, 1)
        val partialNotNeeded = arrayOf<Any?>("user@contoso.com", "UNKNOWN", 0, 0)
        val partialUnknown = arrayOf<Any?>("user@contoso.com", "UNKNOWN", null, null)

        assertEquals(
            AuthAppRestoreLookupResult(NEEDS_RESTORE, true),
            parseRestore(listOf(partialRestore), complete = false)
        )
        assertEquals(
            AuthAppRestoreLookupResult(NOT_NEEDED, false),
            parseRestore(listOf(partialNotNeeded), complete = false)
        )
        assertEquals(
            AuthAppRestoreLookupResult(ERROR, false),
            parseRestore(listOf(partialUnknown), complete = false)
        )
        assertEquals(
            AuthAppRestoreLookupResult(FIELDS_UNSUPPORTED, false),
            parseRestore(
                listOf(arrayOf<Any?>("user@contoso.com", "UNKNOWN")),
                columns = arrayOf("upn", "state"),
                complete = false,
                fields = null
            )
        )
    }

    @Test
    fun parseRestore_aRowWithNoLocalAccountIsNotNeeded() {
        // Authenticator always returns the one requested row for scope=one, with both flags false when unknown locally.
        assertEquals(
            AuthAppRestoreLookupResult(NOT_NEEDED, false),
            parseRestore(listOf(arrayOf<Any?>("user@contoso.com", "UNAVAILABLE", 0, 0)))
        )
    }

    @Test
    fun parseRestore_rejectsInvalidEnvelopeSchemaStateAndTypes() {
        val error = AuthAppRestoreLookupResult(ERROR, false)
        val validRow = listOf(row(needsRestore = 1, isPasskey = 1))

        assertEquals(AuthAppRestoreLookupResult(TIMEOUT, false), parseRestore(validRow, status = "TIMEOUT"))
        listOf("DISABLED", "UNSUPPORTED", "REJECTED", "ERROR", "INVALID_REQUEST", "OTHER").forEach {
            assertEquals(it, error, parseRestore(validRow, status = it))
        }
        assertEquals(error, parseRestore(validRow, complete = null))
        assertEquals(error, parseRestore(validRow, attemptId = "other-attempt"))
        assertEquals(error, parseRestore(validRow, scope = "all"))
        assertEquals(error, parseRestore(validRow, protocolVersion = 2))
        assertEquals(
            error,
            parseRestore(
                validRow,
                columns = arrayOf("upn", "state", "needs_restore", "other")
            )
        )
        assertEquals(
            error,
            parseRestore(
                listOf(arrayOf<Any?>("user@contoso.com", "UNAVAILABLE", 1)),
                columns = arrayOf("upn", "state", "needs_restore")
            )
        )
        assertEquals(error, parseRestore(listOf(arrayOf<Any?>("user@contoso.com", "PARTIAL", 1, 1))))
        assertEquals(error, parseRestore(listOf(arrayOf<Any?>(null, "UNAVAILABLE", 1, 1))))
        assertEquals(error, parseRestore(listOf(arrayOf<Any?>("user@contoso.com", 7, 1, 1))))
    }

    private fun restoreClient(provider: FakeAuthAppProvider) = AndroidAuthAppAvailabilityClient(
        provider.context,
        provider.validator,
        permits = Semaphore(1)
    )

    private suspend fun restoreOutcome(provider: FakeAuthAppProvider): AuthAppRestoreLookupOutcome {
        val result = restoreClient(provider).queryRestore("user@contoso.com")
        assertEquals(false, result.isPasskey)
        return result.outcome
    }

    private fun parseRestore(
        rows: List<Array<Any?>>,
        columns: Array<String> = FakeAuthAppProvider.RESTORE_COLUMNS,
        attemptId: String = "attempt-1",
        scope: String = "one",
        status: String = "OK",
        complete: Boolean? = true,
        protocolVersion: Int = 1,
        fields: String? = "restore"
    ): AuthAppRestoreLookupResult {
        val extras = Bundle().apply {
            putInt("protocol_version", protocolVersion)
            putString("attempt_id", attemptId)
            putString("scope", scope)
            putString("status", status)
            if (complete != null) putBoolean("complete", complete)
            if (fields != null) putString("fields", fields)
        }
        return client.parseRestore(
            FakeAuthAppProvider.cursor(rows, columns, extras),
            "attempt-1",
            "user@contoso.com",
            CancellationSignal()
        )
    }

    private fun parse(
        rows: List<Array<String>>,
        attemptId: String? = "attempt-1",
        scope: String? = "all",
        complete: Boolean = true,
        status: String = "OK",
        columns: Array<String> = arrayOf("upn", "state"),
        expectedUpn: String? = null,
        protocolVersion: Int = 1
    ): AvailabilityResult {
        val matrix = MatrixCursor(columns)
        rows.forEach { matrix.addRow(it) }
        val extras = Bundle().apply {
            putInt("protocol_version", protocolVersion)
            attemptId?.let { putString("attempt_id", it) }
            scope?.let { putString("scope", it) }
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
