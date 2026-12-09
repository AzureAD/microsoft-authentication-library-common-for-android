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
package com.microsoft.identity.common.adal.internal.util

import android.os.Build
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.internal.commands.RefreshOnCommand
import com.microsoft.identity.common.java.commands.parameters.SilentTokenCommandParameters
import com.microsoft.identity.common.java.controllers.BaseController
import com.microsoft.identity.common.java.controllers.IControllerFactory
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.logging.Logger
import com.microsoft.identity.common.java.providers.oauth2.TokenErrorResponse
import com.microsoft.identity.common.java.providers.oauth2.TokenResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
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
class FlightedLoggingTest {
    private val loggerId = "FlightedLoggingTest"
    private val previousAllowPii = Logger.isAllowPii()

    @After
    fun tearDown() {
        Logger.setLogger(loggerId, null)
        Logger.setAllowPii(previousAllowPii)
        CommonFlightsManager.resetFlightsManager()
        ShadowLog.clear()
    }

    @Test
    fun flightOffKeepsTheOriginalLogcatEmission() {
        setFlight(false)
        ShadowLog.clear()

        assertNull(StringExtensions.getUrl("not a url"))
        val entries = ShadowLog.getLogsForTag("StringExtensions")
        assertEquals(1, entries.size)
        assertEquals(android.util.Log.ERROR, entries.single().type)
        assertEquals(ErrorStrings.AUTHORITY_URL_NOT_VALID, entries.single().msg)
    }

    @Test
    fun flightOnRoutesTheErrorThroughCommonLogger() {
        setFlight(true)
        ShadowLog.clear()
        val result = AtomicReference<String>()
        val logged = CountDownLatch(1)
        Logger.setLogger(loggerId) { tag, level, message, containsPii ->
            if (tag == "StringExtensions") {
                assertEquals(Logger.LogLevel.ERROR, level)
                assertFalse(containsPii)
                result.set(message)
                logged.countDown()
            }
        }

        assertNull(StringExtensions.getUrl("not a url"))
        assertTrue("Common logger did not emit the error", logged.await(5, TimeUnit.SECONDS))
        assertTrue(result.get().contains(ErrorStrings.AUTHORITY_URL_NOT_VALID))
        assertTrue(ShadowLog.getLogsForTag("StringExtensions").isEmpty())
    }

    @Test
    fun refreshFlightOffKeepsTheOriginalError() {
        setFlight(false)
        ShadowLog.clear()
        failingRefresh().execute()
        val entries = ShadowLog.getLogsForTag("RefreshOnCommand")
        assertEquals(1, entries.size)
        assertEquals("sensitive-example", entries.single().msg)
    }

    @Test
    fun refreshFlightOnKeepsSensitiveErrorBehindPiiGate() {
        setFlight(true)
        Logger.setAllowPii(false)
        ShadowLog.clear()
        val result = AtomicReference<String>()
        val logged = CountDownLatch(1)
        Logger.setLogger(loggerId) { tag, _, message, _ ->
            if (tag == "RefreshOnCommand") {
                result.set(message)
                logged.countDown()
            }
        }
        failingRefresh().execute()
        assertTrue("Safe refresh error was not emitted", logged.await(5, TimeUnit.SECONDS))
        assertTrue(result.get().contains("Token refresh failed"))
        assertFalse(result.get().contains("sensitive-example"))
        assertTrue(ShadowLog.getLogsForTag("RefreshOnCommand").isEmpty())
    }

    @Test
    fun refreshFlightOnIncludesSensitiveErrorOnlyWhenAllowed() {
        setFlight(true)
        Logger.setAllowPii(true)
        val piiMessage = AtomicReference<String>()
        val logged = CountDownLatch(1)
        Logger.setLogger(loggerId) { tag, _, message, containsPii ->
            if (tag == "RefreshOnCommand" && containsPii) {
                piiMessage.set(message)
                logged.countDown()
            }
        }
        failingRefresh().execute()
        assertTrue("PII refresh error was not emitted", logged.await(5, TimeUnit.SECONDS))
        assertTrue(piiMessage.get().contains("sensitive-example"))
    }

    private fun failingRefresh(): RefreshOnCommand {
        val parameters = mock<SilentTokenCommandParameters>()
        val controller = mock<BaseController>()
        val factory = mock<IControllerFactory>()
        val error = TokenErrorResponse().apply { setError("sensitive-example") }
        whenever(factory.getDefaultController()).thenReturn(controller)
        whenever(controller.renewAccessToken(parameters)).thenReturn(TokenResult(error))
        return RefreshOnCommand(parameters, factory, "test")
    }

    private fun setFlight(enabled: Boolean) {
        val provider = mock<IFlightsProvider>()
        whenever(provider.isFlightEnabled(CommonFlight.USE_COMMON_LOGGER)).thenReturn(enabled)
        val manager = mock<IFlightsManager>()
        whenever(manager.getFlightsProvider(any<Long>())).thenReturn(provider)
        CommonFlightsManager.initializeCommonFlightsManager(manager)
    }
}
