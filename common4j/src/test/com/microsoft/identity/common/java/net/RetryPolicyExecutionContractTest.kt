// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.net

import com.microsoft.identity.common.java.exception.ClientException
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Callable

/** Covers bounded retry execution, successful recovery, and terminal exception identity. */
class RetryPolicyExecutionContractTest {
    @Test
    fun unacceptableRetryableResponseIsRetriedUntilSuccess() {
        val transient = HttpResponse(503, "synthetic unavailable", emptyMap())
        val success = HttpResponse(200, "synthetic success", emptyMap())
        var calls = 0
        val attempts = mutableListOf<Int>()
        val policy = StatusCodeAndExceptionRetry.builder().number(2).initialDelay(1)
            .isAcceptable { it.statusCode == 200 }
            .isRetryable { _, retries -> attempts += retries; true }.build()
        val result = policy.attempt { if (++calls < 3) transient else success }
        assertSame(success, result)
        assertEquals(3, calls)
        assertEquals(listOf(2, 1), attempts)
    }

    @Test
    fun exhaustedResponseRetriesReturnLastServerResponse() {
        val response = HttpResponse(503, "synthetic unavailable", emptyMap())
        var calls = 0
        val policy = StatusCodeAndExceptionRetry.builder().number(1).initialDelay(1)
            .isAcceptable { false }.isRetryable { _, _ -> true }.build()
        assertSame(response, policy.attempt { calls++; response })
        assertEquals(2, calls)
    }

    @Test
    fun retryableTransportExceptionCanRecoverWithoutBecomingTerminalFailure() {
        val response = HttpResponse(200, "synthetic success", emptyMap())
        var calls = 0
        val policy = StatusCodeAndExceptionRetry.builder().number(1).initialDelay(1)
            .isRetryableException { it is IOException }.build()
        assertSame(response, policy.attempt {
            if (++calls == 1) throw IOException("synthetic first attempt")
            response
        })
        assertEquals(2, calls)
    }

    @Test
    fun terminalClientExceptionIsPreservedRatherThanWrapped() {
        val failure = ClientException("synthetic_terminal", "not retryable")
        val policy = StatusCodeAndExceptionRetry.builder().build()
        assertSame(failure, assertThrows(ClientException::class.java) {
            policy.attempt(Callable { throw failure })
        })
    }

    @Test
    fun exhaustedTransportExceptionRetainsItsCause() {
        val failure = IOException("synthetic exhausted transport")
        var calls = 0
        val policy = StatusCodeAndExceptionRetry.builder().number(2).initialDelay(1)
            .isRetryableException { true }.build()
        val terminal = assertThrows(RetryFailedException::class.java) {
            policy.attempt(Callable { calls++; throw failure })
        }
        assertSame(failure, terminal.cause)
        assertEquals(3, calls)
    }

    @Test
    fun negativeIoRetryBudgetIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            StatusCodeAndExceptionRetry.getIOExceptionRetryPolicy("synthetic-test", -1, null)
        }
    }
}
