// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.internal.authapp

import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import com.microsoft.identity.common.internal.authapp.FakeAuthAppProvider.Companion.row
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.ERROR
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.FIELDS_UNSUPPORTED
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.FLIGHT_OFF
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.NEEDS_RESTORE
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.NOT_NEEDED
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.NO_LOGIN_HINT
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.NO_MATCH
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.PROVIDER_UNAVAILABLE
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupOutcome.TIMEOUT
import com.microsoft.identity.common.java.authapp.AuthAppRestoreLookupResult
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AndroidAuthAppRestoreStateLookupTest {
    @After
    fun resetFlights() {
        CommonFlightsManager.resetFlightsManager()
    }

    @Test
    fun lookup_flightOffOrUnreadableMakesNoIpc() {
        val provider = FakeAuthAppProvider()
        val unreadable = lookup(provider) { throw IllegalStateException("flight configuration unavailable") }

        assertEquals(result(FLIGHT_OFF), onWorker(lookup(provider) { false }, "user@contoso.com"))
        assertEquals(result(FLIGHT_OFF), onWorker(unreadable, "user@contoso.com"))
        assertEquals(result(FLIGHT_OFF), onWorker(lookup(provider) { false }, null))

        verifyNoIpc(provider)
    }

    @Test
    fun lookup_defaultsOffAndReadsOnlyTheRestoreGuidanceFlight() {
        val provider = FakeAuthAppProvider(providerPackage = null)

        assertEquals(
            result(FLIGHT_OFF),
            onWorker(AndroidAuthAppRestoreStateLookup(provider.context), "user@contoso.com")
        )
        verifyNoIpc(provider)

        val flights = mock(IFlightsProvider::class.java)
        `when`(flights.isFlightEnabled(CommonFlight.ENABLE_AUTH_APP_AVAILABILITY_CONSUMER)).thenReturn(true)
        val manager = mock(IFlightsManager::class.java)
        `when`(manager.getFlightsProvider(anyLong())).thenReturn(flights)
        CommonFlightsManager.initializeCommonFlightsManager(manager)
        assertEquals(
            result(FLIGHT_OFF),
            onWorker(AndroidAuthAppRestoreStateLookup(provider.context), "user@contoso.com")
        )

        `when`(flights.isFlightEnabled(CommonFlight.ENABLE_AUTH_APP_RESTORE_GUIDANCE)).thenReturn(true)
        assertEquals(
            result(PROVIDER_UNAVAILABLE),
            onWorker(AndroidAuthAppRestoreStateLookup(provider.context), "user@contoso.com")
        )
    }

    @Test
    fun lookup_missingBlankOrImplausibleHintMakesNoIpc() {
        val provider = FakeAuthAppProvider()
        val lookup = lookup(provider)

        listOf(null, "", "   ", "\t\n").forEach {
            assertEquals("hint=$it", result(NO_LOGIN_HINT), onWorker(lookup, it))
        }
        listOf("user", "@contoso.com", "user@", "a@b@contoso.com", "us er@contoso.com", "user%zz@contoso.com")
            .forEach { assertEquals("hint=$it", result(NO_MATCH), onWorker(lookup, it)) }

        verifyNoIpc(provider)
    }

    @Test
    fun lookup_normalizesTheHintOnceKeepsPlusAndMatchesOnlyTheExactUpn() {
        val provider = FakeAuthAppProvider()
        val lookup = lookup(provider)
        provider.respondWith(listOf(row(needsRestore = 1, isPasskey = 1)))

        assertEquals(result(NEEDS_RESTORE, true), onWorker(lookup, "  User@Contoso.COM "))
        assertEquals(result(NEEDS_RESTORE, true), onWorker(lookup, "user%40contoso.com"))
        assertEquals("user@contoso.com", provider.requests[0].getString("upn"))
        assertEquals("user@contoso.com", provider.requests[1].getString("upn"))

        // Decode before trimming, like the availability helper and the provider: an encoded space is padding.
        assertEquals(result(NEEDS_RESTORE, true), onWorker(lookup, "%20User%40Contoso.COM%20"))
        assertEquals("user@contoso.com", provider.requests[2].getString("upn"))

        provider.respondWith(listOf(row(upn = "first+tag@contoso.com", needsRestore = 0)))
        assertEquals(result(NOT_NEEDED), onWorker(lookup, "First+Tag@contoso.com"))
        assertEquals("first+tag@contoso.com", provider.requests[3].getString("upn"))

        provider.respondWith(listOf(row(upn = "first@contoso.com", needsRestore = 1, isPasskey = 1)))
        assertEquals(result(NO_MATCH), onWorker(lookup, "first+tag@contoso.com"))
        provider.respondWith(listOf(row(upn = "first tag@contoso.com", needsRestore = 1, isPasskey = 1)))
        assertEquals(result(NO_MATCH), onWorker(lookup, "first+tag@contoso.com"))
    }

    @Test
    fun lookup_escapesPercentSoTheProviderDecodeYieldsTheDecodedHint() {
        val provider = FakeAuthAppProvider()
        val lookup = lookup(provider)
        provider.respondWith(listOf(row(upn = "a%41@contoso.com", needsRestore = 1, isPasskey = 0)))

        assertEquals(result(NEEDS_RESTORE), onWorker(lookup, "a%2541@contoso.com"))
        val sent = provider.requests.single().getString("upn")
        assertEquals("a%2541@contoso.com", sent)
        assertEquals("a%41@contoso.com", java.net.URLDecoder.decode(sent, Charsets.UTF_8.name()))
    }

    @Test
    fun lookup_reportsRestoreAndPasskeyState() {
        val lookup = lookup(FakeAuthAppProvider().also {
            it.respondWith(listOf(row(needsRestore = 1, isPasskey = 1)))
        })
        assertEquals(result(NEEDS_RESTORE, true), onWorker(lookup, "user@contoso.com"))

        val cases = listOf(
            row(needsRestore = 1, isPasskey = 0) to result(NEEDS_RESTORE),
            row(needsRestore = 1, isPasskey = null) to result(NEEDS_RESTORE),
            row(needsRestore = 1, isPasskey = "yes") to result(NEEDS_RESTORE),
            row(needsRestore = 0, isPasskey = 1) to result(NOT_NEEDED),
            row(needsRestore = null, isPasskey = 1) to result(ERROR),
            row(needsRestore = "1", isPasskey = 1) to result(ERROR)
        )
        cases.forEach { (providerRow, expected) ->
            val provider = FakeAuthAppProvider().also { it.respondWith(listOf(providerRow)) }
            assertEquals(expected, onWorker(lookup(provider), "user@contoso.com"))
        }
    }

    @Test
    fun lookup_usesTheRestoreFieldsOfAPartialAvailabilityAssessment() {
        val provider = FakeAuthAppProvider()
        val lookup = lookup(provider)
        val unknownState = arrayOf<Any?>("user@contoso.com", "UNKNOWN", 1, 1)
        provider.respondWith(listOf(unknownState), complete = false)

        assertEquals(result(NEEDS_RESTORE, true), onWorker(lookup, "user@contoso.com"))

        provider.respondWith(listOf(arrayOf<Any?>("user@contoso.com", "UNKNOWN", null, null)), complete = false)
        assertEquals(result(ERROR), onWorker(lookup, "user@contoso.com"))
    }

    @Test
    fun lookup_failsOpenForUnavailableOlderAmbiguousAndFailingAuthenticator() {
        val absent = FakeAuthAppProvider(providerPackage = null)
        val unverified = FakeAuthAppProvider(verified = false)
        val older = FakeAuthAppProvider().also {
            it.respondWith(
                rows = listOf(arrayOf("user@contoso.com", "AVAILABLE")),
                columns = arrayOf("upn", "state"),
                fields = null
            )
        }
        val ambiguous = FakeAuthAppProvider().also {
            it.respondWith(listOf(row(needsRestore = 1, isPasskey = 1), row(needsRestore = 1, isPasskey = 1)))
        }
        val providerError = FakeAuthAppProvider().also { it.respondWith(emptyList(), status = "ERROR") }
        val throwing = FakeAuthAppProvider().also { it.respond { throw SecurityException("rejected") } }

        assertEquals(result(PROVIDER_UNAVAILABLE), onWorker(lookup(absent), "user@contoso.com"))
        assertEquals(result(PROVIDER_UNAVAILABLE), onWorker(lookup(unverified), "user@contoso.com"))
        assertEquals(result(FIELDS_UNSUPPORTED), onWorker(lookup(older), "user@contoso.com"))
        assertEquals(result(NO_MATCH), onWorker(lookup(ambiguous), "user@contoso.com"))
        assertEquals(result(ERROR), onWorker(lookup(providerError), "user@contoso.com"))
        assertEquals(result(ERROR), onWorker(lookup(throwing), "user@contoso.com"))
        verify(unverified.contentResolver, never()).query(
            any(Uri::class.java),
            isNull(Array<String>::class.java),
            any(Bundle::class.java),
            any(CancellationSignal::class.java)
        )
    }

    @Test
    fun lookup_timesOutWithinTheBoundWhenAuthenticatorBlocks() {
        val provider = FakeAuthAppProvider()
        val enteredProvider = CountDownLatch(1)
        val releaseProvider = CountDownLatch(1)
        val permits = Semaphore(1)
        provider.respond {
            enteredProvider.countDown()
            releaseProvider.await(5, TimeUnit.SECONDS)
            null
        }
        val blocked = AndroidAuthAppRestoreStateLookup(
            AndroidAuthAppAvailabilityClient(provider.context, provider.validator, 200L, permits)
        ) { true }

        try {
            val startedAt = System.nanoTime()
            assertEquals(result(TIMEOUT), onWorker(blocked, "user@contoso.com"))
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt) < 2_000L)
            assertTrue(enteredProvider.await(5, TimeUnit.SECONDS))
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
    fun lookup_mainThreadCallIsAnErrorWithoutIpc() {
        val provider = FakeAuthAppProvider()

        assertEquals(result(ERROR), lookup(provider).lookup("user@contoso.com"))

        verifyNoIpc(provider)
    }

    @Test
    @Config(sdk = [24])
    fun lookup_beforeAndroidOReportsProviderUnavailableWithoutIpc() {
        val provider = FakeAuthAppProvider()

        assertEquals(result(PROVIDER_UNAVAILABLE), onWorker(lookup(provider), "user@contoso.com"))

        verifyNoIpc(provider)
    }

    @Test
    fun lookup_interruptedWorkerFailsOpenAndKeepsTheInterrupt(): Unit = runBlocking(Dispatchers.IO) {
        val provider = FakeAuthAppProvider()
        val lookup = lookup(provider)

        Thread.currentThread().interrupt()
        val outcome = lookup.lookup("user@contoso.com")
        val stillInterrupted = Thread.interrupted()

        assertEquals(result(ERROR), outcome)
        assertTrue(stillInterrupted)
        verifyNoIpc(provider)
    }

    private fun lookup(
        provider: FakeAuthAppProvider,
        flightEnabled: () -> Boolean = { true }
    ) = AndroidAuthAppRestoreStateLookup(
        AndroidAuthAppAvailabilityClient(provider.context, provider.validator, permits = Semaphore(1)),
        flightEnabled
    )

    private fun result(outcome: AuthAppRestoreLookupOutcome, isPasskey: Boolean = false) =
        AuthAppRestoreLookupResult(outcome, isPasskey)

    private fun onWorker(lookup: AndroidAuthAppRestoreStateLookup, hint: String?) =
        runBlocking(Dispatchers.IO) { lookup.lookup(hint) }

    private fun verifyNoIpc(provider: FakeAuthAppProvider) {
        verify(provider.packageManager, never()).resolveContentProvider(any(String::class.java), eq(0))
        assertTrue(provider.requests.isEmpty())
    }
}
