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
import com.microsoft.identity.client.ui.automation.logging.LogLevel
import com.microsoft.identity.client.ui.automation.logging.Logger
import com.microsoft.identity.client.ui.automation.logging.appender.IAppender
import com.microsoft.identity.client.ui.automation.rules.UncaughtExceptionHandlerRule
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class AutomationFlightedLoggingTest {
    private val originalHandler = Thread.getDefaultUncaughtExceptionHandler()
    private var appender: IAppender? = null

    @After
    fun tearDown() {
        appender?.let { Logger.getAppenderRegistry().unregisterAppender(it) }
        Thread.setDefaultUncaughtExceptionHandler(originalHandler)
        CommonFlightsManager.resetFlightsManager()
        ShadowLog.clear()
    }

    @Test
    fun flightOffKeepsTheOriginalLogcatMessage() {
        setFlight(false)
        ShadowLog.clear()
        reportUncaughtException()
        val entries = ShadowLog.getLogsForTag("UncaughtExceptionHandlerRule")
        assertEquals(1, entries.size)
        assertTrue(entries.single().msg.contains("Exception caught from"))
    }

    @Test
    fun flightOnRoutesTheMessageToAutomationLogger() {
        setFlight(true)
        ShadowLog.clear()
        val message = AtomicReference<String>()
        val registered = IAppender { level, tag, text, _ ->
            if (tag == "UncaughtExceptionHandlerRule") {
                assertEquals(LogLevel.INFO, level)
                message.set(text)
            }
        }
        appender = registered
        Logger.getAppenderRegistry().registerAppender(registered)
        reportUncaughtException()
        assertTrue(message.get().contains("Exception caught from"))
        assertTrue(ShadowLog.getLogsForTag("UncaughtExceptionHandlerRule").isEmpty())
    }

    private fun reportUncaughtException() {
        val base = object : Statement() {
            override fun evaluate() {
                Thread.getDefaultUncaughtExceptionHandler()
                    .uncaughtException(Thread.currentThread(), IllegalStateException("test failure"))
            }
        }
        val description = Description.createTestDescription(javaClass, "uncaught")
        assertThrows(AssertionError::class.java) {
            UncaughtExceptionHandlerRule().apply(base, description).evaluate()
        }
    }

    private fun setFlight(enabled: Boolean) {
        val provider = mock<IFlightsProvider>()
        whenever(provider.isFlightEnabled(CommonFlight.USE_COMMON_LOGGER)).thenReturn(enabled)
        val manager = mock<IFlightsManager>()
        whenever(manager.getFlightsProvider(any<Long>())).thenReturn(provider)
        CommonFlightsManager.initializeCommonFlightsManager(manager)
    }
}
