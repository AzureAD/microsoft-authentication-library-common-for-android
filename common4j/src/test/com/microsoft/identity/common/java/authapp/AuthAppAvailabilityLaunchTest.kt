// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.authapp

import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationRequest
import com.microsoft.identity.common.java.ui.AuthorizationAgent
import io.opentelemetry.api.trace.Span
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Method
import java.lang.reflect.Modifier

class AuthAppAvailabilityLaunchTest {
    private val request = MicrosoftStsAuthorizationRequest.Builder().build()

    @Test
    fun brokered_flowEnabled_passesInputsThroughAsBrokeredFlow() {
        val span = Span.getInvalid()

        val launch = AuthAppAvailabilityLaunch.brokered(
            request,
            AuthorizationAgent.WEBVIEW,
            ORIGINAL_APP,
            true,
            span
        )

        assertEquals(AuthAppAvailabilityFlow.BROKERED, launch.flow)
        assertSame(request, launch.request)
        assertEquals(AuthorizationAgent.WEBVIEW, launch.authorizationAgent)
        assertEquals(ORIGINAL_APP, launch.verifiedPackage)
        assertTrue(launch.flowEnabled)
        assertSame(span, launch.interactiveSpan)
    }

    @Test
    fun brokered_flowDisabled_keepsDisabledDecisionAndInputs() {
        val span = Span.getInvalid()

        val launch = AuthAppAvailabilityLaunch.brokered(
            request,
            AuthorizationAgent.BROWSER,
            ORIGINAL_APP,
            false,
            span
        )

        assertEquals(AuthAppAvailabilityFlow.BROKERED, launch.flow)
        assertSame(request, launch.request)
        assertEquals(AuthorizationAgent.BROWSER, launch.authorizationAgent)
        assertEquals(ORIGINAL_APP, launch.verifiedPackage)
        assertFalse(launch.flowEnabled)
        assertSame(span, launch.interactiveSpan)
    }

    @Test
    fun companyPortalLocal_flowEnabled_passesInputsThroughWithoutInteractiveSpan() {
        val launch = AuthAppAvailabilityLaunch.companyPortalLocal(
            request,
            AuthorizationAgent.WEBVIEW,
            COMPANY_PORTAL,
            true
        )

        assertEquals(AuthAppAvailabilityFlow.COMPANY_PORTAL_LOCAL, launch.flow)
        assertSame(request, launch.request)
        assertEquals(AuthorizationAgent.WEBVIEW, launch.authorizationAgent)
        assertEquals(COMPANY_PORTAL, launch.verifiedPackage)
        assertTrue(launch.flowEnabled)
        assertNull(launch.interactiveSpan)
    }

    @Test
    fun companyPortalLocal_flowDisabled_keepsDisabledDecisionWithoutInteractiveSpan() {
        val launch = AuthAppAvailabilityLaunch.companyPortalLocal(
            request,
            AuthorizationAgent.WEBVIEW,
            COMPANY_PORTAL,
            false
        )

        assertEquals(AuthAppAvailabilityFlow.COMPANY_PORTAL_LOCAL, launch.flow)
        assertEquals(COMPANY_PORTAL, launch.verifiedPackage)
        assertFalse(launch.flowEnabled)
        assertNull(launch.interactiveSpan)
    }

    /**
     * Broker and Company Portal launch code is Java, which binds to the static factories rather
     * than to the Kotlin companion object that Kotlin call sites use.
     */
    @Test
    fun staticFactories_calledFromJava_selectTheirOwnFlow() {
        val span = Span.getInvalid()
        val brokeredFactory = staticFactory(
            "brokered",
            MicrosoftStsAuthorizationRequest::class.java,
            AuthorizationAgent::class.java,
            String::class.java,
            java.lang.Boolean.TYPE,
            Span::class.java
        )
        val companyPortalFactory = staticFactory(
            "companyPortalLocal",
            MicrosoftStsAuthorizationRequest::class.java,
            AuthorizationAgent::class.java,
            String::class.java,
            java.lang.Boolean.TYPE
        )

        val brokered = brokeredFactory.invoke(
            null, request, AuthorizationAgent.WEBVIEW, ORIGINAL_APP, true, span
        ) as AuthAppAvailabilityLaunch
        val companyPortal = companyPortalFactory.invoke(
            null, request, AuthorizationAgent.WEBVIEW, COMPANY_PORTAL, false
        ) as AuthAppAvailabilityLaunch

        assertEquals(AuthAppAvailabilityFlow.BROKERED, brokered.flow)
        assertEquals(ORIGINAL_APP, brokered.verifiedPackage)
        assertTrue(brokered.flowEnabled)
        assertSame(span, brokered.interactiveSpan)
        assertEquals(AuthAppAvailabilityFlow.COMPANY_PORTAL_LOCAL, companyPortal.flow)
        assertEquals(COMPANY_PORTAL, companyPortal.verifiedPackage)
        assertFalse(companyPortal.flowEnabled)
        assertNull(companyPortal.interactiveSpan)
    }

    private fun staticFactory(name: String, vararg parameterTypes: Class<*>): Method =
        AuthAppAvailabilityLaunch::class.java.getMethod(name, *parameterTypes).also {
            assertTrue("$name must be static for Java callers", Modifier.isStatic(it.modifiers))
        }

    private companion object {
        const val ORIGINAL_APP = "com.contoso.original"
        const val COMPANY_PORTAL = "com.microsoft.windowsintune.companyportal"
    }
}
