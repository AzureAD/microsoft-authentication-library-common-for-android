// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.authapp

import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationRequest
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AuthAppAvailabilityRequestTest {
    @Test
    fun localAvailability_isTransferredFromRequestOnlyOnce() {
        val request = MicrosoftStsAuthorizationRequest.Builder().build()
        val availability = noOpAvailability()

        request.setAuthAppLocalAvailability(availability)

        assertSame(availability, request.takeAuthAppLocalAvailability())
        assertNull(request.takeAuthAppLocalAvailability())
    }

    @Test
    fun settingNullClearsPendingAvailability() {
        val request = MicrosoftStsAuthorizationRequest.Builder().build()
        val availability = noOpAvailability()
        request.setAuthAppLocalAvailability(availability)

        request.setAuthAppLocalAvailability(null)

        assertNull(request.takeAuthAppLocalAvailability())
    }

    private fun noOpAvailability(): IAuthAppLocalAvailability =
        object : IAuthAppLocalAvailability {
            override fun reportAttachFailed() = Unit
        }
}
