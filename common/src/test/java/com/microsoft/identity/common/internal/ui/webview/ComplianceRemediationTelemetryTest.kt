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
import com.microsoft.identity.common.internal.providers.oauth2.AuthorizationActivity
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.opentelemetry.DefaultOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.IOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import io.opentelemetry.api.baggage.Baggage
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.context.Context
import io.opentelemetry.context.Scope
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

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
    fun parentLookupCompatibilityFailureDoesNotAbortInitialization() {
        val context = mock<Context>()
        whenever(context.get<Span>(any())).thenThrow(NoSuchMethodError("synthetic span lookup failure"))
        val activity = Robolectric.buildActivity(AuthorizationActivity::class.java).get()
        ReflectionHelpers.setField(activity, "mOtelContext", context)

        telemetry = ComplianceRemediationTelemetry(activity, "synthetic-correlation", null)
        telemetry.finish()

        verifyNoInteractions(factory, span)
    }

    @Test
    fun baggageLookupCompatibilityFailureDoesNotInterruptLegacyNavigation() {
        val context = mock<Context>()
        whenever(context.get<Baggage>(any()))
            .thenThrow(NoSuchMethodError("synthetic baggage lookup failure"))
        whenever(context.makeCurrent()).thenReturn(mock<Scope>())
        val activity = Robolectric.buildActivity(AuthorizationActivity::class.java).get()
        ReflectionHelpers.setField(activity, "mOtelContext", context)
        ReflectionHelpers.setField(activity, "mSpanContext", SpanContext.getInvalid())
        telemetry = ComplianceRemediationTelemetry(activity, "synthetic-correlation", null)
        val navigation = mock<Runnable>()

        telemetry.recordNavigation(false, false, "browser_compliance")
        telemetry.runLegacyNavigation { navigation.run() }

        verify(navigation).run()
        verify(span).addEvent(eq("compliance_remediation_routing"), any<Attributes>())
        verify(span).end()
    }

    @Test
    fun duplicateNavigationKeepsAttemptCohortAndSequentialNavigationCreatesNewSpan() {
        val nextSpan = mock<Span>()
        whenever(factory.createSpanFromParent(any(), anyOrNull(), any())).thenReturn(span, nextSpan)
        telemetry.recordNavigation(false, false, "browser_compliance", false, null)
        telemetry.recordNavigation(true, true, "msauth_compliance", true, true)

        verify(factory).createSpanFromParent(eq("ComplianceRemediation"), anyOrNull(), eq(""))
        verify(span).setAttribute(AttributeName.compliance_remediation_flight_enabled.name, false)
        verify(span, never()).setAttribute(AttributeName.compliance_remediation_flight_enabled.name, true)
        verify(span).setAttribute(AttributeName.compliance_remediation_master_flight_enabled.name, false)
        verify(span, never()).setAttribute(AttributeName.compliance_remediation_master_flight_enabled.name, true)
        verify(span, never()).setAttribute(eq(AttributeName.compliance_remediation_msauth_flight_enabled.name), any<Boolean>())
        val events = argumentCaptor<Attributes>()
        verify(span).addEvent(eq("compliance_remediation_routing"), events.capture())
        val flight = AttributeKey.booleanKey(AttributeName.compliance_remediation_flight_enabled.name)
        assertEquals(false, events.firstValue.get(flight))
        val redirectType = AttributeKey.stringKey(AttributeName.compliance_remediation_redirect_type.name)
        assertEquals("browser_compliance", events.firstValue.get(redirectType))
        assertEquals(false, events.firstValue.get(
            AttributeKey.booleanKey(AttributeName.compliance_remediation_master_flight_enabled.name)))
        assertNull(events.firstValue.get(
            AttributeKey.booleanKey(AttributeName.compliance_remediation_msauth_flight_enabled.name)))
        telemetry.endAttempt()
        verify(span).end()

        telemetry.recordNavigation(true, true, "msauth_compliance", true, true)
        verify(nextSpan).setAttribute(AttributeName.compliance_remediation_flight_enabled.name, true)
        verify(nextSpan).setAttribute(AttributeName.compliance_remediation_master_flight_enabled.name, true)
        verify(nextSpan).setAttribute(AttributeName.compliance_remediation_msauth_flight_enabled.name, true)
        telemetry.recordRoute("management_app")
        verify(nextSpan).setAttribute(AttributeName.compliance_remediation_route.name, "management_app")
        telemetry.finish()
        telemetry.finish()
        telemetry.recordNavigation(false, false, "browser_compliance")
        verify(nextSpan).end()
        verify(factory, times(2)).createSpanFromParent(any(), anyOrNull(), any())
    }

    @Test
    fun reentrantAttemptKeepsOuterTailOnOriginalSpanAndEndsEachOnce() {
        val nextSpan = mock<Span>()
        whenever(factory.createSpanFromParent(any(), anyOrNull(), any())).thenReturn(span, nextSpan)
        telemetry.recordNavigation(true, true, "browser_compliance")
        telemetry.observe {
            telemetry.endAttempt()
            telemetry.recordNavigation(true, true, "msauth_compliance")
            telemetry.observe {
                telemetry.recordEvent("compliance_remediation_launch", "dispatched")
            }
            telemetry.recordEvent("compliance_remediation_recheck", "dispatched")
            verify(span, never()).end()
        }
        verify(span).addEvent(eq("compliance_remediation_recheck"), any<Attributes>())
        verify(span, never()).addEvent(eq("compliance_remediation_launch"), any<Attributes>())
        verify(nextSpan).addEvent(eq("compliance_remediation_launch"), any<Attributes>())
        verify(nextSpan, never()).addEvent(eq("compliance_remediation_recheck"), any<Attributes>())
        verify(span).end()
        verify(nextSpan, never()).end()
        telemetry.finish()
        verify(nextSpan).end()
    }

    @Test
    fun legacyNavigationEndsAttemptEvenWhenActionThrowsAndAllowsNextAttempt() {
        telemetry.recordNavigation(false, false, "browser_compliance")
        val failure = IllegalStateException("synthetic legacy failure")
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            telemetry.runLegacyNavigation { throw failure }
        })
        verify(span).end()
        telemetry.recordNavigation(false, false, "msauth_compliance")
        verify(factory, times(2)).createSpanFromParent(any(), anyOrNull(), any())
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
    fun initializationFailureIsNotRetriedWithinAttemptButNextAttemptCanStart() {
        whenever(factory.createSpanFromParent(any(), anyOrNull(), any()))
            .thenThrow(IllegalStateException("synthetic factory failure"))
            .thenReturn(span)
        telemetry.recordNavigation(true, true, "browser_compliance")
        telemetry.recordNavigation(true, true, "msauth_compliance")
        verify(factory).createSpanFromParent(any(), anyOrNull(), any())
        verifyNoInteractions(span)

        telemetry.endAttempt()
        telemetry.recordNavigation(true, true, "msauth_compliance")
        verify(factory, times(2)).createSpanFromParent(any(), anyOrNull(), any())
        verify(span).addEvent(eq("compliance_remediation_routing"), any<Attributes>())
        telemetry.endAttempt()
        verify(span).end()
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
