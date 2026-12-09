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
import com.microsoft.identity.common.internal.commands.RefreshOnCommand
import com.microsoft.identity.common.java.commands.parameters.SilentTokenCommandParameters
import com.microsoft.identity.common.java.controllers.BaseController
import com.microsoft.identity.common.java.controllers.IControllerFactory
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.java.logging.Logger
import com.microsoft.identity.common.java.providers.oauth2.TokenErrorResponse
import com.microsoft.identity.common.java.providers.oauth2.TokenResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class ProductionLoggingTest {
    private val loggerId = "ProductionLoggingTest"
    private val previousAllowPii = Logger.isAllowPii()
    private val previousLogLevel = Logger.getLogLevel()

    @Before
    fun setUp() {
        Logger.setLogLevel(Logger.LogLevel.VERBOSE)
    }

    @After
    fun tearDown() {
        Logger.setLogger(loggerId, null)
        Logger.setAllowPii(previousAllowPii)
        Logger.setLogLevel(previousLogLevel)
    }

    @Test
    fun malformedUrlLogsTheErrorThroughCommonLogger() {
        val result = AtomicReference<String>()
        val level = AtomicReference<Logger.LogLevel>()
        val containsPii = AtomicReference<Boolean>()
        val logged = CountDownLatch(1)
        Logger.setLogger(loggerId) { tag, logLevel, message, pii ->
            if (tag == "StringExtensions") {
                result.set(message)
                level.set(logLevel)
                containsPii.set(pii)
                logged.countDown()
            }
        }

        assertNull(StringExtensions.getUrl("not a url"))
        assertTrue("Common logger did not emit the error", logged.await(5, TimeUnit.SECONDS))
        assertEquals(Logger.LogLevel.ERROR, level.get())
        assertFalse(containsPii.get())
        assertTrue(result.get().contains(ErrorStrings.AUTHORITY_URL_NOT_VALID))
    }

    @Test
    fun refreshFailureDoesNotThrowOrLogSensitiveErrorWhenPiiDisabled() {
        Logger.setAllowPii(false)
        val messages = Collections.synchronizedList(mutableListOf<Pair<String, Boolean>>())
        val flushed = CountDownLatch(1)
        Logger.setLogger(loggerId) { tag, _, message, containsPii ->
            when (tag) {
                "RefreshOnCommand" -> messages.add(message to containsPii)
                "LoggingTestFlush" -> flushed.countDown()
            }
        }
        assertNotNull(failingRefresh().execute())
        Logger.error("LoggingTestFlush", "flush", null)
        assertTrue("Log queue did not drain", flushed.await(5, TimeUnit.SECONDS))
        assertEquals(1, messages.size)
        assertTrue(messages.single().first.contains("Token refresh failed"))
        assertFalse(messages.single().first.contains("sensitive-example"))
        assertFalse(messages.single().second)
    }

    @Test
    fun refreshIncludesSensitiveErrorWhenPiiAllowed() {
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

    @Test
    fun refreshNullErrorDoesNotThrowWhenPiiAllowed() {
        Logger.setAllowPii(true)
        val logged = CountDownLatch(1)
        Logger.setLogger(loggerId) { tag, _, _, containsPii ->
            if (tag == "RefreshOnCommand" && containsPii) logged.countDown()
        }
        assertNotNull(failingRefresh(null).execute())
        assertTrue("Null error was not logged", logged.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun refreshWithoutErrorResponseReturnsVoidResult() {
        assertNotNull(failingRefresh(errorResponsePresent = false).execute())
    }

    private fun failingRefresh(
        errorMessage: String? = "sensitive-example",
        errorResponsePresent: Boolean = true
    ): RefreshOnCommand {
        val parameters = mock<SilentTokenCommandParameters>()
        val controller = mock<BaseController>()
        val factory = mock<IControllerFactory>()
        val result = if (errorResponsePresent) {
            TokenResult(TokenErrorResponse().apply { setError(errorMessage) })
        } else {
            TokenResult()
        }
        whenever(factory.getDefaultController()).thenReturn(controller)
        whenever(controller.renewAccessToken(parameters)).thenReturn(result)
        return RefreshOnCommand(parameters, factory, "test")
    }
}
