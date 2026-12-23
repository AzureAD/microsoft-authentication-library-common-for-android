// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.authapp

import com.microsoft.identity.common.java.exception.ClientException

/** Evaluates Authenticator availability before an interactive authorization launch. */
fun interface IAuthAppAvailabilityEvaluator {
    /**
     * Evaluates one fresh launch on its worker thread without changing OAuth parameters.
     *
     * @return an opaque, destination-bound result to install on the request, or null when the consumer
     * or this launch's flow is disabled, the launch is ineligible, or no safe, complete header is available.
     * @throws ClientException when the worker is interrupted; callers must preserve interruption.
     */
    @Throws(ClientException::class)
    fun evaluate(launch: AuthAppAvailabilityLaunch): IAuthAppLocalAvailability?
}
