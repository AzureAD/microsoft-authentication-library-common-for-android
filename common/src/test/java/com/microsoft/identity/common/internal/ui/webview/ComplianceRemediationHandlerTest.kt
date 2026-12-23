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
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.webkit.WebView
import androidx.activity.result.ActivityResultLauncher
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.COMPANY_PORTAL_APP_PACKAGE_NAME
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.SHARED_INTUNE_RELEASE_SIGNATURE_SHA512
import com.microsoft.identity.common.internal.broker.BrokerValidator
import com.microsoft.identity.common.internal.broker.PackageHelper
import com.microsoft.identity.common.internal.providers.oauth2.AuthorizationActivity
import com.microsoft.identity.common.java.logging.DiagnosticContext
import com.microsoft.identity.common.java.logging.RequestContext
import com.microsoft.identity.common.java.opentelemetry.DefaultOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.IOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.TraceFlags
import io.opentelemetry.api.trace.TraceState
import io.opentelemetry.api.baggage.Baggage
import io.opentelemetry.context.Context
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.function.Consumer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeoutException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class ComplianceRemediationHandlerTest {
    private val activity = mock<Activity>()
    private val packages = mock<PackageManager>()
    private val policies = mock<DevicePolicyManager>()
    private val launcher = mock<ActivityResultLauncher<Intent>>()
    private val webView = mock<WebView>()
    private val recheck = mock<Consumer<WebView>>()
    private val errors = mock<Consumer<Throwable>>()
    private var active = true
    private var installed = true
    private var approvedSigner = true
    private val span = mock<Span>()
    private val spanFactory = mock<IOTelSpanFactory>()
    private val events = mutableListOf<Pair<String, Attributes>>()
    private var beforeActiveCheck: (() -> Unit)? = null
    private lateinit var handler: ComplianceRemediationHandler
    private lateinit var telemetry: ComplianceRemediationTelemetry
    private lateinit var helpers: MockedConstruction<PackageHelper>
    private lateinit var validators: MockedConstruction<BrokerValidator>

    @Before
    fun setUp() {
        whenever(spanFactory.createSpanFromParent(any(), anyOrNull(), any())).thenReturn(span)
        OTelUtility.setSpanFactory(spanFactory)
        doAnswer {
            events += it.getArgument<String>(0) to it.getArgument<Attributes>(1)
            span
        }.whenever(span).addEvent(any(), any<Attributes>())
        whenever(activity.packageManager).thenReturn(packages)
        whenever(activity.getSystemService(Activity.DEVICE_POLICY_SERVICE)).thenReturn(policies)
        whenever(policies.isProfileOwnerApp(COMPANY_PORTAL_APP_PACKAGE_NAME)).thenReturn(true)
        whenever(packages.resolveActivity(any<Intent>(), any<Int>())).thenReturn(ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = COMPANY_PORTAL_APP_PACKAGE_NAME
                name = "synthetic.RemediationActivity"
                applicationInfo = ApplicationInfo().apply { packageName = COMPANY_PORTAL_APP_PACKAGE_NAME }
            }
        })
        helpers = Mockito.mockConstruction(PackageHelper::class.java) { helper, _ ->
            whenever(helper.isPackageInstalledAndEnabled(COMPANY_PORTAL_APP_PACKAGE_NAME)).thenReturn(installed)
        }
        validators = Mockito.mockConstruction(BrokerValidator::class.java) { validator, _ ->
            whenever(validator.isSignedByKnownKeys(eq(COMPANY_PORTAL_APP_PACKAGE_NAME), any())).thenReturn(approvedSigner)
        }
        telemetry = ComplianceRemediationTelemetry(activity, "synthetic-correlation", "synthetic-tenant")
        handler = ComplianceRemediationHandler(activity, launcher, {
            beforeActiveCheck?.invoke()
            if (active) webView else null
        }, recheck, errors, telemetry, "synthetic-correlation")
    }

    @After
    fun tearDown() {
        handler.invalidate()
        handler.finishTelemetry()
        validators.close()
        helpers.close()
        OTelUtility.setSpanFactory(DefaultOTelSpanFactory())
    }

    @Test
    fun launchPassesRequestCorrelationIdDespiteDifferentAmbientContext() {
        val originalContext = DiagnosticContext.INSTANCE.requestContext
        try {
            DiagnosticContext.INSTANCE.setRequestContext(RequestContext().apply {
                put(DiagnosticContext.CORRELATION_ID, "unrelated-correlation")
            })
            assertTrue(handler.tryLaunch())
            handler.onRemediationActivityResult()
            assertTrue(handler.tryLaunch())

            verify(launcher, times(2)).launch(argThat {
                getStringExtra("correlation_id") == "synthetic-correlation"
            })
        } finally {
            DiagnosticContext.INSTANCE.setRequestContext(originalContext)
        }
    }

    @Test
    fun launchOmitsMissingOrBlankCorrelationIdWithoutBlockingRemediation() {
        for (correlationId in listOf(null, "", "   ")) {
            val uncorrelatedHandler = ComplianceRemediationHandler(activity, launcher, { webView },
                recheck, errors, ComplianceRemediationTelemetry(activity, correlationId, null), correlationId)
            try {
                assertTrue(uncorrelatedHandler.tryLaunch())
            } finally {
                uncorrelatedHandler.invalidate()
                uncorrelatedHandler.finishTelemetry()
            }
        }
        verify(launcher, times(3)).launch(argThat {
            !hasExtra("correlation_id")
        })
    }

    @Test
    fun launchKeepsAuthorizationPendingAndSuppressesDuplicateNavigation() {
        assertTrue(handler.tryLaunch())
        assertTrue(handler.tryLaunch())

        verify(launcher, times(1)).launch(argThat {
            action == Intent.ACTION_VIEW && `package` == COMPANY_PORTAL_APP_PACKAGE_NAME &&
                dataString == "intune-remediation://compliance"
        })
        verify(webView, times(1)).stopLoading()
        verifyNoInteractions(recheck, errors)
        assertEquals(listOf("compliance_remediation_launch"), events.map { it.first })
        verify(span).setAttribute(AttributeName.compliance_remediation_flight_enabled.name, true)
        verify(span).setAttribute(AttributeName.compliance_remediation_route.name, "management_app")
    }

    @Test
    fun routingAndSequentialHandoffsEndEachAttemptAndConsumeEachReturnOnce() {
        telemetry.recordNavigation(true, true, "browser_compliance")
        assertTrue(handler.tryLaunch())
        handler.onRemediationActivityResult()
        assertEquals(listOf("compliance_remediation_routing", "compliance_remediation_launch", "compliance_remediation_return",
            "compliance_remediation_recheck"), events.map { it.first })
        handler.onRemediationActivityResult()
        verify(recheck, times(1)).accept(webView)

        telemetry.recordNavigation(true, true, "msauth_compliance")
        assertTrue(handler.tryLaunch())
        handler.onRemediationActivityResult()
        verify(recheck, times(2)).accept(webView)
        verify(spanFactory, times(2)).createSpanFromParent(eq("ComplianceRemediation"), anyOrNull(), any())
        verify(span, times(2)).end()
    }

    @Test
    fun synchronousResultDuringLaunchIsNotLost() {
        doAnswer { handler.onRemediationActivityResult() }.whenever(launcher).launch(any())
        assertTrue(handler.tryLaunch())
        verify(recheck).accept(webView)
    }

    @Test
    fun synchronousTerminalRecheckRecordsDispatchBeforeEndingObservation() {
        doAnswer {
            handler.invalidate()
            handler.finishTelemetry()
            verify(span, never()).end()
            null
        }.whenever(recheck).accept(webView)
        assertTrue(handler.tryLaunch())
        handler.onRemediationActivityResult(Activity.RESULT_OK)

        val order = inOrder(span)
        order.verify(span).addEvent(eq("compliance_remediation_recheck"), any<Attributes>())
        order.verify(span).end()
    }

    @Test
    fun synchronousReturnAndTerminalRecheckRetainLaunchEventBeforeEnding() {
        doAnswer {
            handler.invalidate()
            handler.finishTelemetry()
            null
        }.whenever(recheck).accept(webView)
        doAnswer { handler.onRemediationActivityResult(Activity.RESULT_OK) }
            .whenever(launcher).launch(any())

        assertTrue(handler.tryLaunch())

        val order = inOrder(span)
        order.verify(span).addEvent(eq("compliance_remediation_launch"), any<Attributes>())
        order.verify(span).end()
        assertTrue(events.any { it.first == "compliance_remediation_recheck" })
    }

    @Test
    fun synchronousReturnReenteringLaunchKeepsAttemptEventsAndDispatchTimesSeparate() {
        val nextSpan = mock<Span>()
        whenever(spanFactory.createSpanFromParent(any(), anyOrNull(), any())).thenReturn(span, nextSpan)
        var launches = 0
        doAnswer {
            if (launches++ == 0) handler.onRemediationActivityResult(Activity.RESULT_CANCELED)
            null
        }.whenever(launcher).launch(any())
        var rechecks = 0
        doAnswer {
            if (rechecks++ == 0) {
                assertTrue(handler.tryLaunch())
                ShadowSystemClock.advanceBy(Duration.ofMillis(20))
            }
            null
        }.whenever(recheck).accept(webView)

        assertTrue(handler.tryLaunch())
        verify(span).end()
        verify(nextSpan, never()).end()
        ShadowSystemClock.advanceBy(Duration.ofMillis(5))
        handler.onRemediationActivityResult(Activity.RESULT_OK)
        handler.onRemediationActivityResult(Activity.RESULT_OK)

        val firstReturn = argumentCaptor<Attributes>()
        val nextReturn = argumentCaptor<Attributes>()
        verify(span).addEvent(eq("compliance_remediation_return"), firstReturn.capture())
        verify(nextSpan).addEvent(eq("compliance_remediation_return"), nextReturn.capture())
        val resultKey = AttributeKey.stringKey(AttributeName.compliance_remediation_android_result.name)
        val durationKey = AttributeKey.longKey(AttributeName.compliance_remediation_handoff_duration_ms.name)
        assertEquals("canceled", firstReturn.firstValue.get(resultKey))
        assertNull(firstReturn.firstValue.get(durationKey))
        assertEquals("ok", nextReturn.firstValue.get(resultKey))
        assertEquals(25L, nextReturn.firstValue.get(durationKey))
        verify(span).addEvent(eq("compliance_remediation_launch"), any<Attributes>())
        verify(nextSpan).addEvent(eq("compliance_remediation_launch"), any<Attributes>())
        verify(span).addEvent(eq("compliance_remediation_recheck"), any<Attributes>())
        verify(nextSpan).addEvent(eq("compliance_remediation_recheck"), any<Attributes>())
        verify(span).end()
        verify(nextSpan).end()
    }

    @Test
    fun returnWithoutLaunchDoesNotReplayAuthorization() {
        handler.onRemediationActivityResult()
        verifyNoInteractions(recheck, launcher, errors)
    }

    @Test
    fun invalidatedHandlerCannotLaunchOrReplayAuthorization() {
        assertTrue(handler.tryLaunch())
        handler.invalidate()
        handler.onRemediationActivityResult()
        assertFalse(handler.tryLaunch())
        verifyNoInteractions(recheck)
    }

    @Test
    fun inactiveReturnIsConsumedWithoutReplayingLater() {
        assertTrue(handler.tryLaunch())
        active = false
        handler.onRemediationActivityResult()
        active = true
        handler.onRemediationActivityResult()
        verifyNoInteractions(recheck)
        assertEquals(listOf("compliance_remediation_launch", "compliance_remediation_return"), events.map { it.first })
    }

    @Test
    fun launchFailureReleasesOutstandingReturnAndAllowsRetry() {
        doThrow(ActivityNotFoundException()).doNothing().whenever(launcher).launch(any())
        assertFalse(handler.tryLaunch())
        assertEquals(listOf("compliance_remediation_decision"), events.map { it.first })
        assertEquals("activity_not_found", events.single().second
            .get(AttributeKey.stringKey(AttributeName.compliance_remediation_reason.name)))
        handler.runWebsiteFallback {}
        verify(span).setAttribute(AttributeName.compliance_remediation_route.name, "website")
        handler.onRemediationActivityResult()
        verifyNoInteractions(recheck)
        assertTrue(handler.tryLaunch())
        handler.onRemediationActivityResult()
        verify(recheck).accept(webView)
    }

    @Test
    fun recheckFailureUsesExistingErrorCallbackOnlyOnce() {
        val failure = IllegalStateException("synthetic recheck failure")
        doThrow(failure).whenever(recheck).accept(webView)
        assertTrue(handler.tryLaunch())
        handler.onRemediationActivityResult()
        handler.onRemediationActivityResult()
        verify(errors, times(1)).accept(failure)
    }

    @Test
    fun backgroundCancellationInvalidatesReturnBeforeUiCleanup() {
        assertTrue(handler.tryLaunch())
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit { handler.invalidate() }.get(5, TimeUnit.SECONDS)
            handler.onRemediationActivityResult()
            assertFalse(handler.tryLaunch())
            verifyNoInteractions(recheck)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun cancellationWhileCheckingRequestLivenessSuppressesRecheck() {
        assertTrue(handler.tryLaunch())
        val executor = Executors.newSingleThreadExecutor()
        try {
            beforeActiveCheck = { executor.submit { handler.invalidate() }.get(5, TimeUnit.SECONDS) }
            handler.onRemediationActivityResult()
            verifyNoInteractions(recheck)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun cancellationAfterReturnAdmissionSuppressesRecheck() {
        assertTrue(handler.tryLaunch())
        val executor = Executors.newSingleThreadExecutor()
        try {
            doAnswer {
                executor.submit { handler.invalidate("SDK_CANCELLED") }.get(5, TimeUnit.SECONDS)
                span
            }.whenever(span).addEvent(eq("compliance_remediation_return"), any<Attributes>())

            handler.onRemediationActivityResult(Activity.RESULT_OK)

            verifyNoInteractions(recheck, errors)
            verify(span, never()).addEvent(eq("compliance_remediation_recheck"), any<Attributes>())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun backgroundInvalidationCannotOvertakeAnAdmittedRecheck() {
        assertTrue(handler.tryLaunch())
        val executor = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(1)
        lateinit var invalidation: Future<*>
        try {
            doAnswer {
                invalidation = executor.submit {
                    started.countDown()
                    handler.invalidate("SDK_CANCELLED")
                }
                assertTrue(started.await(5, TimeUnit.SECONDS))
                assertThrows(TimeoutException::class.java) {
                    invalidation.get(100, TimeUnit.MILLISECONDS)
                }
                null
            }.whenever(recheck).accept(webView)

            handler.onRemediationActivityResult(Activity.RESULT_OK)
            invalidation.get(5, TimeUnit.SECONDS)
            handler.onRemediationActivityResult(Activity.RESULT_OK)

            verify(recheck, times(1)).accept(webView)
            verifyNoInteractions(errors)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun inactiveRequestDoesNotPrepareOrLaunchCompanion() {
        active = false
        assertFalse(handler.tryLaunch())
        verifyNoInteractions(policies, packages, launcher, webView)
    }

    @Test
    fun noSupportedOwnerPreservesWebsiteHandling() {
        whenever(policies.isProfileOwnerApp(COMPANY_PORTAL_APP_PACKAGE_NAME)).thenReturn(false)
        assertFalse(handler.tryLaunch())
        verifyNoInteractions(launcher, webView)
        assertTrue(helpers.constructed().isEmpty())
    }

    @Test
    fun unavailableManagementAppPreservesWebsiteHandling() {
        installed = false
        assertFalse(handler.tryLaunch())
        verifyNoInteractions(launcher, webView)
        assertTrue(validators.constructed().isEmpty())
    }

    @Test
    fun unapprovedSigningIdentityCannotLaunchCompanion() {
        approvedSigner = false
        assertFalse(handler.tryLaunch())
        verify(validators.constructed().single()).isSignedByKnownKeys(
            COMPANY_PORTAL_APP_PACKAGE_NAME, setOf(SHARED_INTUNE_RELEASE_SIGNATURE_SHA512),
        )
        verifyNoInteractions(launcher, webView)
    }

    @Test
    fun unsupportedRemediationIntentPreservesWebsiteHandling() {
        whenever(packages.resolveActivity(any<Intent>(), any<Int>())).thenReturn(null)
        assertFalse(handler.tryLaunch())
        verifyNoInteractions(launcher, webView)
    }

    @Test
    fun resolvedActivityOutsideTheSelectedPackageCannotLaunch() {
        val target = packages.resolveActivity(Intent(), 0)!!
        target.activityInfo.packageName = "synthetic.unrelated.app"
        target.activityInfo.applicationInfo.packageName = "synthetic.unrelated.app"
        assertFalse(handler.tryLaunch())
        verifyNoInteractions(launcher, webView)
    }

    @Test
    fun securityFailureReleasesHandoffForAnExplicitRetry() {
        doThrow(SecurityException("Synthetic launch denial")).doNothing().whenever(launcher).launch(any())
        assertFalse(handler.tryLaunch())
        handler.onRemediationActivityResult()
        verifyNoInteractions(recheck)
        assertTrue(handler.tryLaunch())
        handler.onRemediationActivityResult()
        verify(recheck).accept(webView)
    }

    @Test
    fun securityFailureDuringTargetResolutionPreservesFallbackAndAllowsRetry() {
        val target = packages.resolveActivity(Intent(), 0)
        whenever(packages.resolveActivity(any<Intent>(), any<Int>()))
            .thenThrow(SecurityException("Synthetic resolution denial")).thenReturn(target)

        assertFalse(handler.tryLaunch())
        verifyNoInteractions(launcher, webView, recheck, errors)
        val decision = events.last { it.first == "compliance_remediation_decision" }.second
        assertEquals("website", decision.get(AttributeKey.stringKey(AttributeName.operation_outcome.name)))
        assertEquals("security_exception",
            decision.get(AttributeKey.stringKey(AttributeName.compliance_remediation_reason.name)))

        assertTrue(handler.tryLaunch())
        handler.onRemediationActivityResult()
        verify(recheck).accept(webView)
    }

    @Test
    fun unexpectedLaunchFailureIsNotHiddenByFallback() {
        val failure = IllegalStateException("Synthetic launcher failure")
        doThrow(failure).whenever(launcher).launch(any())
        assertSame(failure, assertThrows(IllegalStateException::class.java) { handler.tryLaunch() })
        assertEquals(listOf("compliance_remediation_launch"), events.map { it.first })
        assertEquals("failed", events.single().second.get(AttributeKey.stringKey(AttributeName.operation_outcome.name)))
        handler.onRemediationActivityResult()
        verifyNoInteractions(recheck)
    }

    @Test
    fun cancellationWhileCheckingRequestLivenessSuppressesLaunch() {
        beforeActiveCheck = { handler.invalidate() }
        assertFalse(handler.tryLaunch())
        verifyNoInteractions(policies, launcher, webView)
    }

    @Test
    fun cancellationWhileResolvingCompanionSuppressesLaunch() {
        val target = packages.resolveActivity(Intent(), 0)
        whenever(packages.resolveActivity(any<Intent>(), any<Int>())).thenAnswer {
            handler.invalidate()
            target
        }
        assertFalse(handler.tryLaunch())
        verifyNoInteractions(launcher, webView)
    }

    @Test
    fun invalidWebsiteFallbackRecordsFailureOnExistingRemediationSpan() {
        installed = false
        assertFalse(handler.tryLaunch())

        handler.runWebsiteFallback { handler.recordInvalidWebsiteDestination() }

        val failure = events.single { it.first == "compliance_remediation_website_fallback" }.second
        assertEquals("failed", failure.get(AttributeKey.stringKey(AttributeName.operation_outcome.name)))
        assertEquals("invalid_website_destination",
            failure.get(AttributeKey.stringKey(AttributeName.compliance_remediation_reason.name)))
        assertEquals(2, failure.size())
        verify(spanFactory, times(1)).createSpanFromParent(any(), anyOrNull(), any())
        verifyNoInteractions(launcher, webView, recheck, errors)
    }

    @Test
    fun cancellationDuringUnsuccessfulResolutionDoesNotRecordWebsiteDispatch() {
        whenever(packages.resolveActivity(any<Intent>(), any<Int>())).thenAnswer {
            handler.invalidate()
            null
        }
        val fallback = mock<Runnable>()

        assertFalse(handler.tryLaunch())
        handler.runWebsiteFallback(fallback)

        verifyNoInteractions(fallback, launcher, webView)
        verify(span, never()).setAttribute(AttributeName.compliance_remediation_route.name, "website")
        assertTrue(events.isEmpty())
    }

    @Test
    fun cancellationReenteredDuringStopLoadingCannotLaunchCompanion() {
        doAnswer { handler.invalidate(); null }.whenever(webView).stopLoading()

        assertTrue(handler.tryLaunch())
        handler.runWebsiteFallback(mock())

        verifyNoInteractions(launcher, recheck, errors)
        verify(span, never()).setAttribute(AttributeName.compliance_remediation_route.name, "management_app")
    }

    @Test
    fun backgroundInvalidationCannotOvertakeAnAdmittedWebsiteDispatch() {
        val executor = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(1)
        lateinit var invalidation: Future<*>
        try {
            handler.runWebsiteFallback {
                invalidation = executor.submit {
                    started.countDown()
                    handler.invalidate()
                }
                assertTrue(started.await(5, TimeUnit.SECONDS))
                assertThrows(TimeoutException::class.java) {
                    invalidation.get(100, TimeUnit.MILLISECONDS)
                }
            }
            invalidation.get(5, TimeUnit.SECONDS)

            val laterFallback = mock<Runnable>()
            handler.runWebsiteFallback(laterFallback)
            verifyNoInteractions(laterFallback)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun telemetryRetainsEachLaunchAndReturnWithoutClaimingTokenSuccess() {
        assertTrue(handler.tryLaunch())
        ShadowSystemClock.advanceBy(Duration.ofMillis(42))
        handler.onRemediationActivityResult(Activity.RESULT_CANCELED)
        handler.onRemediationActivityResult(Activity.RESULT_OK)
        assertTrue(handler.tryLaunch())
        ShadowSystemClock.advanceBy(Duration.ofMillis(10))
        handler.onRemediationActivityResult(Activity.RESULT_OK)

        val returns = events.filter { it.first == "compliance_remediation_return" }.map { it.second }
        assertEquals(listOf("accepted", "accepted"),
            returns.map { it.get(AttributeKey.stringKey(AttributeName.operation_outcome.name)) })
        assertEquals("canceled", returns[0].get(AttributeKey.stringKey(AttributeName.compliance_remediation_android_result.name)))
        assertEquals(42L, returns[0].get(AttributeKey.longKey(AttributeName.compliance_remediation_handoff_duration_ms.name)))
        assertEquals("ok", returns[1].get(AttributeKey.stringKey(AttributeName.compliance_remediation_android_result.name)))
        assertEquals(10L, returns[1].get(AttributeKey.longKey(AttributeName.compliance_remediation_handoff_duration_ms.name)))
        assertEquals(2, events.count { it.first == "compliance_remediation_recheck" })
        assertEquals(listOf("dispatched", "dispatched"), events.filter { it.first == "compliance_remediation_recheck" }
            .map { it.second.get(AttributeKey.stringKey(AttributeName.operation_outcome.name)) })
        assertEquals(listOf("dispatched", "dispatched"),
            events.filter { it.first == "compliance_remediation_launch" }
                .map { it.second.get(AttributeKey.stringKey(AttributeName.operation_outcome.name)) })
        verify(span, times(2)).setAttribute(AttributeName.correlation_id.name, "synthetic-correlation")
        verify(span, times(2)).setAttribute(AttributeName.tenant_id.name, "synthetic-tenant")
        verify(recheck, times(2)).accept(webView)
        verifyNoInteractions(errors)
    }

    @Test
    fun interruptionRecordsFirstTerminationReasonAndFinishesOnce() {
        assertTrue(handler.tryLaunch())
        handler.invalidate("SDK_CANCELLED")
        handler.invalidate("view_destroyed")
        handler.finishTelemetry()
        handler.finishTelemetry()

        val interrupted = events.single { it.first == "compliance_remediation_interrupted" }.second
        assertEquals("SDK_CANCELLED", interrupted.get(AttributeKey.stringKey(AttributeName.compliance_remediation_reason.name)))
        verify(span).end()
    }

    @Test
    fun synchronousReturnOmitsUnobservableDispatchDuration() {
        doAnswer { handler.onRemediationActivityResult(Activity.RESULT_OK) }.whenever(launcher).launch(any())
        assertTrue(handler.tryLaunch())
        val returned = events.single { it.first == "compliance_remediation_return" }.second
        assertNull(returned.get(AttributeKey.longKey(AttributeName.compliance_remediation_handoff_duration_ms.name)))
    }

    @Test
    fun telemetryFailureDoesNotChangeAuthorizationContinuation() {
        doThrow(IllegalStateException("Synthetic telemetry failure")).whenever(span).addEvent(any(), any<Attributes>())
        assertTrue(handler.tryLaunch())
        handler.onRemediationActivityResult(Activity.RESULT_OK)
        verify(recheck).accept(webView)
        verifyNoInteractions(errors)
    }

    @Test
    fun telemetryInitializationFailureDoesNotBlockHandoffOrRecheck() {
        whenever(spanFactory.createSpanFromParent(any(), anyOrNull(), any()))
            .thenThrow(IllegalStateException("Synthetic factory failure"))
        assertTrue(handler.tryLaunch())
        handler.onRemediationActivityResult(Activity.RESULT_OK)
        verify(recheck).accept(webView)
        verifyNoInteractions(errors, span)
    }

    @Test
    fun telemetryUsesCapturedRequestParentInsteadOfUnrelatedAmbientSpan() {
        val parent = SpanContext.create("11111111111111111111111111111111", "1111111111111111",
            TraceFlags.getSampled(), TraceState.getDefault())
        val ambient = SpanContext.create("22222222222222222222222222222222", "2222222222222222",
            TraceFlags.getSampled(), TraceState.getDefault())
        val requestContext = Context.root().with(Baggage.builder()
            .put(AttributeName.calling_package_name.name, "synthetic.caller").build())
        val authorizationActivity = mock<AuthorizationActivity>()
        whenever(authorizationActivity.packageManager).thenReturn(packages)
        whenever(authorizationActivity.getSystemService(Activity.DEVICE_POLICY_SERVICE)).thenReturn(policies)
        whenever(authorizationActivity.otelContext).thenReturn(requestContext)
        whenever(authorizationActivity.spanContext).thenReturn(parent)
        whenever(spanFactory.createSpanFromParent(any(), anyOrNull(), any())).thenAnswer {
            assertFalse(Span.current().spanContext.isValid)
            span
        }
        val ownedHandler = ComplianceRemediationHandler(authorizationActivity, launcher, { webView },
            recheck, errors, ComplianceRemediationTelemetry(authorizationActivity, "request-correlation", "request-tenant"))
        try {
            Context.root().with(Span.wrap(ambient)).makeCurrent().use {
                assertTrue(ownedHandler.tryLaunch())
                ownedHandler.onRemediationActivityResult(Activity.RESULT_OK)
                assertTrue(ownedHandler.tryLaunch())
                ownedHandler.onRemediationActivityResult(Activity.RESULT_CANCELED)
                assertEquals(ambient, Span.current().spanContext)
            }
            verify(spanFactory, times(2)).createSpanFromParent("ComplianceRemediation", parent, "synthetic.caller")
            verify(span, times(2)).setAttribute(AttributeName.correlation_id.name, "request-correlation")
            verify(span, times(2)).setAttribute(AttributeName.tenant_id.name, "request-tenant")
        } finally {
            ownedHandler.invalidate()
            ownedHandler.finishTelemetry()
        }
    }
}
