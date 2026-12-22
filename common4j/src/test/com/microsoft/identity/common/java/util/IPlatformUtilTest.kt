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

package com.microsoft.identity.common.java.util

import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ErrorStrings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

class IPlatformUtilTest {
    private val platform = Mockito.mock(IPlatformUtil::class.java, Mockito.CALLS_REAL_METHODS)
    private val redirect = "msauth://com.example.app/redirect"
    private val packageName = "com.example.app"
    private val uid = 12345

    @Test
    fun diagnosticsFallbackPreservesAcceptance() {
        Mockito.doReturn(true).`when`(platform).isValidCallingApp(redirect, packageName, uid)
        assertTrue(platform.isValidCallingApp(redirect, packageName, uid, true))
        assertTrue(platform.isValidCallingApp(redirect, packageName, uid, false))
        Mockito.verify(platform, Mockito.times(2)).isValidCallingApp(redirect, packageName, uid)
    }

    @Test
    fun diagnosticsFallbackPreservesRejection() {
        Mockito.doReturn(false).`when`(platform).isValidCallingApp(redirect, packageName, uid)
        assertFalse(platform.isValidCallingApp(redirect, packageName, uid, true))
        assertFalse(platform.isValidCallingApp(redirect, packageName, uid, false))
        Mockito.verify(platform, Mockito.times(2)).isValidCallingApp(redirect, packageName, uid)
    }

    @Test
    fun diagnosticsFallbackPropagatesCallerValidationFailure() {
        val failure = ClientException(ErrorStrings.UNKNOWN_CALLER, "Caller not owned by UID")
        Mockito.doThrow(failure).`when`(platform).isValidCallingApp(redirect, packageName, uid)
        for (enabled in listOf(false, true)) {
            assertSame(failure, assertThrows(ClientException::class.java) {
                platform.isValidCallingApp(redirect, packageName, uid, enabled)
            })
        }
    }
}
