// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.authapp

import com.microsoft.identity.common.java.exception.ClientException

/** Evaluates Authenticator availability before an interactive authorization launch. */
fun interface IAuthAppAvailabilityEvaluator {
    /**
     * Evaluates one fresh launch on its worker thread without changing OAuth parameters.
     *
     * @return an opaque, destination-bound result to install on the request, or null when disabled,
     * ineligible, in the control cohort, or when assessment cannot safely produce a complete header.
     * @throws ClientException when the worker is interrupted; callers must preserve interruption.
     */
    @Throws(ClientException::class)
    fun evaluate(launch: AuthAppAvailabilityLaunch): IAuthAppLocalAvailability?
}
