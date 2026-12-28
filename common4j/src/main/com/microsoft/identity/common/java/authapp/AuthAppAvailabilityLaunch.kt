// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.authapp

import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationRequest
import com.microsoft.identity.common.java.ui.AuthorizationAgent
import io.opentelemetry.api.trace.Span

/**
 * Inputs for one interactive availability assessment, supplied by the owner of the launch.
 *
 * The owner must provide the final request and its independently resolved flow decision, and must
 * verify the original app (Flow A) or the Company Portal host (Flow B) before constructing this
 * value. Common revalidates the running host and never derives functional decisions from telemetry.
 */
class AuthAppAvailabilityLaunch private constructor(
    /** The final request whose authorize URL will be used for the assessment and WebView launch. */
    val request: MicrosoftStsAuthorizationRequest,
    /** Resolved strategy; only an embedded WebView request is eligible. */
    val authorizationAgent: AuthorizationAgent,
    /** Flow-specific gate decision, not the independent Common consumer master switch. */
    val flow: AuthAppAvailabilityFlow,
    /** Verified original app for Flow A or verified Company Portal host for Flow B. */
    val verifiedPackage: String,
    /** Result of the selected flow's own gate. Never combine Flow A and Flow B decisions. */
    val flowEnabled: Boolean,
    /** Existing Flow A interactive span. Common adds bounded attributes but never ends this span. */
    val interactiveSpan: Span?
) {
    companion object {
        /**
         * Creates Flow A inputs after Broker verifies the caller and resolves its own flight.
         */
        @JvmStatic
        fun brokered(
            request: MicrosoftStsAuthorizationRequest,
            authorizationAgent: AuthorizationAgent,
            verifiedOriginalApp: String,
            brokeredFlowEnabled: Boolean,
            interactiveSpan: Span
        ) = AuthAppAvailabilityLaunch(
            request,
            authorizationAgent,
            AuthAppAvailabilityFlow.BROKERED,
            verifiedOriginalApp,
            brokeredFlowEnabled,
            interactiveSpan
        )

        /**
         * Creates Flow B inputs after Company Portal verifies its local host and resolves its own flight.
         */
        @JvmStatic
        fun companyPortalLocal(
            request: MicrosoftStsAuthorizationRequest,
            authorizationAgent: AuthorizationAgent,
            verifiedHostPackage: String,
            companyPortalLocalFlowEnabled: Boolean
        ) = AuthAppAvailabilityLaunch(
            request,
            authorizationAgent,
            AuthAppAvailabilityFlow.COMPANY_PORTAL_LOCAL,
            verifiedHostPackage,
            companyPortalLocalFlowEnabled,
            null
        )
    }
}
