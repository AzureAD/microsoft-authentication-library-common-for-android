// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.adal.internal.net

import android.os.Build
import com.microsoft.identity.common.adal.internal.AuthenticationSettings
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Exercises request/response transport contracts without opening a network connection. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class HttpWebRequestOfflineContractTest {
    private val connection = mock<HttpURLConnection>()
    private val url = URL("https://login.example.test:8443/token")
    private var originalFollowRedirects = false

    @Before
    fun setUp() {
        originalFollowRedirects = HttpURLConnection.getFollowRedirects()
        HttpUrlConnectionFactory.setMockedHttpUrlConnection(connection)
        whenever(connection.inputStream).thenReturn(ByteArrayInputStream(ByteArray(0)))
        whenever(connection.responseCode).thenReturn(200)
        whenever(connection.headerFields).thenReturn(emptyMap())
    }

    @After
    fun tearDown() {
        HttpUrlConnectionFactory.setMockedHttpUrlConnection(null)
        HttpURLConnection.setFollowRedirects(originalFollowRedirects)
    }

    @Test
    fun getConfiguresHostHeadersTimeoutsAndPoolingBeforeReadingResponse() {
        val responseStream = spy(ByteArrayInputStream("first\r\nsecond\nthird".toByteArray()))
        val headers = mapOf("X-Synthetic-Header" to listOf("value"))
        whenever(connection.inputStream).thenReturn(responseStream)
        whenever(connection.headerFields).thenReturn(headers)

        val response = HttpWebRequest(url, "GET", mapOf("Accept" to "application/json")).send()

        assertSame(url, HttpUrlConnectionFactory.getMockedConnectionOpenUrl())
        verify(connection).setRequestProperty("Host", "login.example.test:8443")
        verify(connection).setRequestProperty("Accept", "application/json")
        verify(connection).connectTimeout = AuthenticationSettings.INSTANCE.connectTimeOut
        verify(connection).readTimeout = AuthenticationSettings.INSTANCE.readTimeOut
        verify(connection).instanceFollowRedirects = true
        verify(connection).useCaches = false
        verify(connection).requestMethod = "GET"
        verify(connection).doInput = true
        verify(connection, never()).setDoOutput(true)
        inOrder(connection) {
            verify(connection).inputStream
            verify(connection).responseCode
        }
        assertEquals(200, response.statusCode)
        assertEquals("first\nsecond\nthird", response.body)
        assertSame(headers, response.responseHeaders)
        verify(responseStream, atLeastOnce()).close()
        verify(connection, never()).disconnect()
    }

    @Test
    fun constructorCopiesCallerHeadersBeforeTheRequestIsSent() {
        val headers = hashMapOf("X-Synthetic" to "original")
        val request = HttpWebRequest(url, "GET", headers)
        headers["X-Synthetic"] = "mutated"

        request.send()

        verify(connection).setRequestProperty("X-Synthetic", "original")
        verify(connection, never()).setRequestProperty("X-Synthetic", "mutated")
    }

    @Test
    fun postWritesExactBytesAndClosesOutputBeforeReadingInput() {
        val payload = byteArrayOf(0, 1, 2, 127, -1)
        val output = spy(ByteArrayOutputStream())
        whenever(connection.outputStream).thenReturn(output)

        HttpWebRequest(url, "POST", emptyMap(), payload, "application/octet-stream").send()

        assertArrayEquals(payload, output.toByteArray())
        verify(connection).doOutput = true
        verify(connection).setRequestProperty("Content-Type", "application/octet-stream")
        verify(connection).setRequestProperty("Content-Length", "5")
        verify(connection).setFixedLengthStreamingMode(5)
        inOrder(output, connection) {
            verify(output).close()
            verify(connection).inputStream
        }
    }

    @Test
    fun emptyPostStillWritesZeroLengthBodyWithoutInventingContentType() {
        val output = spy(ByteArrayOutputStream())
        whenever(connection.outputStream).thenReturn(output)

        HttpWebRequest(url, "POST", emptyMap(), ByteArray(0), "").send()

        verify(connection).setFixedLengthStreamingMode(0)
        verify(connection).setRequestProperty("Content-Length", "0")
        verify(connection, never()).setRequestProperty(eq("Content-Type"), any())
        verify(output).close()
    }

    @Test
    fun nullContentTypeDoesNotOverrideCallerSuppliedHeader() {
        whenever(connection.outputStream).thenReturn(ByteArrayOutputStream())

        HttpWebRequest(url, "POST", mapOf("Content-Type" to "synthetic/custom"), byteArrayOf(1), null).send()

        verify(connection).setRequestProperty("Content-Type", "synthetic/custom")
        verify(connection, times(1)).setRequestProperty(eq("Content-Type"), any())
    }

    @Test
    fun failedInputUsesErrorStreamAndPreservesHttpStatusAndErrorBody() {
        whenever(connection.inputStream).thenThrow(IOException("synthetic HTTP failure"))
        val error = spy(ByteArrayInputStream("synthetic error body".toByteArray()))
        whenever(connection.errorStream).thenReturn(error)
        whenever(connection.responseCode).thenReturn(401)

        val response = HttpWebRequest(url, "GET", emptyMap()).send()

        assertEquals(401, response.statusCode)
        assertEquals("synthetic error body", response.body)
        verify(error, atLeastOnce()).close()
        verify(connection, never()).disconnect()
    }

    @Test
    fun unavailableErrorStreamPreservesOriginalTransportFailure() {
        val failure = IOException("synthetic connection failure")
        whenever(connection.inputStream).thenThrow(failure)

        assertSame(failure, assertThrows(IOException::class.java) {
            HttpWebRequest(url, "GET", emptyMap()).send()
        })

        verify(connection, never()).responseCode
    }

    @Test
    fun responseReadFailureStillClosesResponseStream() {
        val failure = IOException("synthetic interrupted response")
        val input = mock<InputStream>()
        whenever(input.read(any<ByteArray>(), any(), any())).thenThrow(failure)
        whenever(connection.inputStream).thenReturn(input)

        assertSame(failure, assertThrows(IOException::class.java) {
            HttpWebRequest(url, "GET", emptyMap()).send()
        })

        verify(input, atLeastOnce()).close()
    }

    @Test
    fun requestWriteFailureClosesOutputAndDoesNotReadResponse() {
        val failure = IOException("synthetic interrupted upload")
        val output = mock<OutputStream>()
        whenever(connection.outputStream).thenReturn(output)
        doThrow(failure).whenever(output).write(any<ByteArray>())

        assertSame(failure, assertThrows(IOException::class.java) {
            HttpWebRequest(url, "POST", emptyMap(), byteArrayOf(1), "synthetic/type").send()
        })

        verify(output).close()
        verify(connection, never()).inputStream
    }

    @Test
    fun nullUrlIsRejectedBeforeConnectionIsOpened() {
        assertThrows(IllegalArgumentException::class.java) {
            HttpWebRequest(null, "GET", emptyMap()).send()
        }

        verifyNoInteractions(connection)
    }

    @Test
    fun nonHttpSchemeIsRejectedBeforeConnectionIsOpened() {
        assertThrows(IllegalArgumentException::class.java) {
            HttpWebRequest(URL("file:///synthetic-token"), "GET", emptyMap()).send()
        }

        verifyNoInteractions(connection)
    }
}
