// Copyright (c) Microsoft Corporation.
// All rights reserved.
//
// This code is licensed under the MIT License.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files (the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in
// all copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
// THE SOFTWARE.
package com.microsoft.identity.common.internal

import android.os.Build
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.logging.Logger
import com.microsoft.identity.internal.testutils.annotations.RetryFlakyTest
import com.microsoft.identity.internal.testutils.rules.FlakyTestRetryRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class FlakyRetryLoggingTest {
    private val loggerId = "FlakyRetryLoggingTest"
    private val previousAllowPii = Logger.isAllowPii()

    @After
    fun tearDown() {
        Logger.setLogger(loggerId, null)
        Logger.setAllowPii(previousAllowPii)
        CommonFlightsManager.resetFlightsManager()
        ShadowLog.clear()
    }

    @Test
    fun flightOffKeepsRetryWarningAndPassMarkerOnLogcat() {
        setFlight(false)
        ShadowLog.clear()

        runFlakyTest()

        val logs = ShadowLog.getLogsForTag("FlakyTestRetryRule")
        assertEquals(2, logs.size)
        assertTrue(logs[0].msg.contains("attempt 1 of 2 failed"))
        assertTrue(logs[1].msg.contains("FLAKY_TEST_PASSED_AFTER_RETRY:"))
    }

    @Test
    fun flightOnRoutesWarningAndExceptionThroughLoggerButKeepsMarkerOnLogcat() {
        setFlight(true)
        Logger.setAllowPii(true)
        ShadowLog.clear()
        val stackTrace = AtomicReference<String>()
        val logged = CountDownLatch(2)
        Logger.setLogger(loggerId) { tag, level, message, containsPii ->
            if (tag == "FlakyTestRetryRule") {
                assertEquals(Logger.LogLevel.WARN, level)
                if (containsPii) stackTrace.set(message)
                logged.countDown()
            }
        }

        runFlakyTest()

        assertTrue("Retry warnings were not delivered", logged.await(5, TimeUnit.SECONDS))
        assertTrue(stackTrace.get().contains("expected retry failure"))
        val logs = ShadowLog.getLogsForTag("FlakyTestRetryRule")
        assertEquals(1, logs.size)
        assertTrue(logs.single().msg.contains("FLAKY_TEST_PASSED_AFTER_RETRY:"))
    }

    @Test
    fun flightOnDoesNotSendExceptionDetailsWhenPiiIsDisabled() {
        setFlight(true)
        Logger.setAllowPii(false)
        val warning = AtomicReference<String>()
        val logged = CountDownLatch(1)
        Logger.setLogger(loggerId) { tag, _, message, _ ->
            if (tag == "FlakyTestRetryRule") {
                warning.set(message)
                logged.countDown()
            }
        }

        runFlakyTest()

        assertTrue("Retry warning was not delivered", logged.await(5, TimeUnit.SECONDS))
        assertTrue(warning.get().contains("attempt 1 of 2 failed"))
        assertTrue(!warning.get().contains("expected retry failure"))
    }

    @Test
    fun exhaustedRetriesKeepLegacyErrorAndRethrowWithFlightOff() {
        setFlight(false)
        ShadowLog.clear()
        val failure = IllegalStateException("expected retry failure")
        val thrown = assertThrows(IllegalStateException::class.java) {
            runExhaustedTest(failure)
        }
        assertSame(failure, thrown)
        val logs = ShadowLog.getLogsForTag("FlakyTestRetryRule")
        assertEquals(3, logs.size)
        assertTrue(logs.last().msg.contains("giving up after 2 attempt(s)"))
    }

    @Test
    fun exhaustedRetriesUseLoggerAndRethrowWithFlightOn() {
        setFlight(true)
        Logger.setAllowPii(false)
        ShadowLog.clear()
        val failure = IllegalStateException("expected retry failure")
        val message = AtomicReference<String>()
        val logged = CountDownLatch(1)
        Logger.setLogger(loggerId) { tag, level, text, _ ->
            if (tag == "FlakyTestRetryRule" && level == Logger.LogLevel.ERROR) {
                message.set(text)
                logged.countDown()
            }
        }
        val thrown = assertThrows(IllegalStateException::class.java) {
            runExhaustedTest(failure)
        }
        assertSame(failure, thrown)
        assertTrue("Exhausted retry error was not emitted", logged.await(5, TimeUnit.SECONDS))
        assertTrue(message.get().contains("giving up after 2 attempt(s)"))
        assertTrue(ShadowLog.getLogsForTag("FlakyTestRetryRule").isEmpty())
    }

    private fun runFlakyTest() {
        val annotation = RetryFixture::class.java.getDeclaredMethod("retry")
            .getAnnotation(RetryFlakyTest::class.java)
        val description = Description.createTestDescription(RetryFixture::class.java, "retry", annotation)
        var attempts = 0
        val base = object : Statement() {
            override fun evaluate() {
                if (++attempts == 1) throw IllegalStateException("expected retry failure")
            }
        }
        FlakyTestRetryRule().apply(base, description).evaluate()
        assertEquals(2, attempts)
    }

    private fun runExhaustedTest(failure: Throwable) {
        val annotation = RetryFixture::class.java.getDeclaredMethod("retry")
            .getAnnotation(RetryFlakyTest::class.java)
        val description = Description.createTestDescription(RetryFixture::class.java, "retry", annotation)
        val base = object : Statement() {
            override fun evaluate() {
                throw failure
            }
        }
        FlakyTestRetryRule().apply(base, description).evaluate()
    }

    private fun setFlight(enabled: Boolean) {
        val provider = mock<IFlightsProvider>()
        whenever(provider.isFlightEnabled(CommonFlight.USE_COMMON_LOGGER)).thenReturn(enabled)
        val manager = mock<IFlightsManager>()
        whenever(manager.getFlightsProvider(any<Long>())).thenReturn(provider)
        CommonFlightsManager.initializeCommonFlightsManager(manager)
    }

    class RetryFixture {
        @RetryFlakyTest(retryCount = 1)
        fun retry() = Unit
    }
}
