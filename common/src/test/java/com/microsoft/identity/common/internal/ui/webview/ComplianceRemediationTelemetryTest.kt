// Copyright (c) Microsoft Corporation.
// All rights reserved.
//
// This code is licensed under the MIT License.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files(the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and / or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions :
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
package com.microsoft.identity.common.internal.ui.webview

import android.app.Activity
import android.os.Build
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.opentelemetry.DefaultOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.IOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class ComplianceRemediationTelemetryTest {
    private val factory = mock<IOTelSpanFactory>()
    private val span = mock<Span>()
    private lateinit var telemetry: ComplianceRemediationTelemetry

    @Before
    fun setUp() {
        whenever(factory.createSpanFromParent(any(), anyOrNull(), any())).thenReturn(span)
        OTelUtility.setSpanFactory(factory)
        telemetry = ComplianceRemediationTelemetry(mock<Activity>(), "synthetic-correlation", null)
    }

    @After
    fun tearDown() {
        telemetry.finish()
        OTelUtility.setSpanFactory(DefaultOTelSpanFactory())
    }

    @Test
    fun noEligibleNavigationCreatesNoSpanEvenAfterCleanupOrLateNavigation() {
        telemetry.finish()
        telemetry.recordNavigation(true, true, "msauth_compliance")
        verifyNoInteractions(factory, span)
    }

    @Test
    fun repeatedNavigationSharesOneObservationAndPreservesInitialDisabledCohort() {
        telemetry.recordNavigation(false, false, "browser_compliance")
        telemetry.recordNavigation(true, true, "msauth_compliance")
        telemetry.recordRoute("management_app")

        verify(factory).createSpanFromParent(eq("ComplianceRemediation"), anyOrNull(), eq(""))
        verify(span).setAttribute(AttributeName.compliance_remediation_flight_enabled.name, false)
        verify(span, never()).setAttribute(AttributeName.compliance_remediation_flight_enabled.name, true)
        val events = argumentCaptor<Attributes>()
        verify(span, times(2)).addEvent(eq("compliance_remediation_routing"), events.capture())
        val flight = AttributeKey.booleanKey(AttributeName.compliance_remediation_flight_enabled.name)
        assertEquals(listOf(false, true), events.allValues.map { it.get(flight) })
        val redirectType = AttributeKey.stringKey(AttributeName.compliance_remediation_redirect_type.name)
        assertEquals(listOf("browser_compliance", "msauth_compliance"), events.allValues.map {
            it.get(redirectType)
        })
        assertEquals(listOf("legacy_handling", "native_handling"), events.allValues.map {
            it.get(AttributeKey.stringKey(AttributeName.operation_outcome.name))
        })
        verify(span, never()).end()
        telemetry.finish()
        telemetry.finish()
        telemetry.recordNavigation(false, false, "browser_compliance")
        verify(span).end()
        verify(factory, times(1)).createSpanFromParent(any(), anyOrNull(), any())
        verify(span, times(2)).addEvent(eq("compliance_remediation_routing"), any<Attributes>())
    }

    @Test
    fun enabledNavigationWithoutHandlerObservesLegacyHandling() {
        telemetry.recordNavigation(true, false, "msauth_compliance")
        val event = argumentCaptor<Attributes>()
        verify(span).addEvent(eq("compliance_remediation_routing"), event.capture())
        verify(span).setAttribute(AttributeName.compliance_remediation_flight_enabled.name, true)
        assertEquals("legacy_handling", event.firstValue.get(
            AttributeKey.stringKey(AttributeName.operation_outcome.name)))
        assertEquals("msauth_compliance", event.firstValue.get(
            AttributeKey.stringKey(AttributeName.compliance_remediation_redirect_type.name)))
        verify(span, never()).end()
    }

    @Test
    fun synchronousCompletionDefersEndUntilNestedOperationsFinishRecording() {
        telemetry.recordNavigation(true, true, "msauth_compliance")
        telemetry.observe {
            telemetry.observe {
                telemetry.finish()
                verify(span, never()).end()
            }
            telemetry.recordNavigation(false, false, "browser_compliance")
            telemetry.recordEvent("compliance_remediation_recheck", "dispatched")
            verify(span, never()).end()
        }
        val order = inOrder(span)
        order.verify(span).addEvent(eq("compliance_remediation_recheck"), any<Attributes>())
        order.verify(span).end()
        verify(span).addEvent(eq("compliance_remediation_routing"), any<Attributes>())
    }

    @Test
    fun invalidationPreventsStartingButDoesNotEndBeforeMainThreadCleanup() {
        telemetry.recordNavigation(true, true, "msauth_compliance")
        telemetry.invalidate()
        telemetry.observe { }
        verify(span, never()).end()
        telemetry.finish()
        verify(span).end()
        val late = ComplianceRemediationTelemetry(mock<Activity>(), null, null)
        late.invalidate()
        late.recordNavigation(true, true, "msauth_compliance")
        verify(factory, times(1)).createSpanFromParent(any(), anyOrNull(), any())
    }

    @Test
    fun initializationFailureIsNotRetriedOnLaterNavigation() {
        whenever(factory.createSpanFromParent(any(), anyOrNull(), any()))
            .thenThrow(IllegalStateException("synthetic factory failure"))
        telemetry.recordNavigation(true, true, "browser_compliance")
        telemetry.recordNavigation(true, true, "msauth_compliance")
        telemetry.finish()
        verify(factory).createSpanFromParent(any(), anyOrNull(), any())
        verifyNoInteractions(span)
    }

    @Test
    fun eventAndEndFailuresDoNotEscapeOrRetryFinalization() {
        doThrow(IllegalStateException("synthetic event failure")).whenever(span)
            .addEvent(any(), any<Attributes>())
        doThrow(IllegalStateException("synthetic end failure")).whenever(span).end()
        telemetry.recordNavigation(false, false, "browser_compliance")
        telemetry.finish()
        telemetry.finish()
        verify(span).end()
    }

    @Test
    fun admittedOperationFailureStillFinishesAndPropagates() {
        telemetry.recordNavigation(true, true, "msauth_compliance")
        val failure = IllegalStateException("synthetic dispatch failure")
        val actual = assertThrows(IllegalStateException::class.java) {
            telemetry.observe {
                telemetry.finish()
                throw failure
            }
        }
        assertSame(failure, actual)
        verify(span).end()
    }
}
