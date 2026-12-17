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

package com.microsoft.identity.common.internal.fido

import com.microsoft.identity.common.BuildConfig
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectory
import com.microsoft.identity.common.logging.Logger
import io.opentelemetry.api.trace.Span
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/**
 * Independently evaluates original authorization hosts and native PassKey response endpoints.
 *
 * This is not a current-page, relying-party, or source/destination-pair authorization policy.
 *
 * @param incomingHosts canonical hosts permitted to start native authentication.
 * @param responseEndpoints canonical HTTPS host/exact-raw-path response endpoints.
 */
class PasskeyEndpointPolicy(
    incomingHosts: Set<String> = emptySet(),
    responseEndpoints: Set<String> = emptySet()
) {
    private val incomingHosts = incomingHosts.toSet()
    private val responseEndpoints = responseEndpoints.toSet()

    init {
        require(this.incomingHosts.all { host ->
            parse("https://$host")?.let {
                it.host == host && host == host.lowercase(Locale.ROOT) &&
                    structuralResult("https://$host", it) == Result.ALLOWED &&
                    it.rawPath.isEmpty() && it.rawQuery == null
            } == true
        }) { "Incoming hosts must be canonical HTTPS hostnames." }
        require(this.responseEndpoints.all { endpoint ->
            parse(endpoint)?.let {
                structuralResult(endpoint, it) == Result.ALLOWED &&
                    it.rawPath.isNotEmpty() && it.rawQuery == null && endpointKey(it) == endpoint
            } == true
        }) { "Response endpoints must be canonical HTTPS host/path URLs." }
    }

    private val responseHosts = this.responseEndpoints.map { URI(it).host }.toSet()

    /**
     * Bounded endpoint verdicts recorded by name without URL or challenge data.
     * Structural checks precede allowlist checks; a verdict alone does not imply enforcement.
     */
    enum class Result {
        /** URL structure and the applicable incoming-host or response-endpoint allowlist match. */
        ALLOWED,

        /** URL is null, empty, or blank when evaluated by the policy. */
        MISSING,

        /** URI parsing, required authority structure, or lazy submit-field validation failed. */
        MALFORMED,

        /** Parseable URL uses a scheme other than HTTPS. */
        NOT_HTTPS,

        /** URL contains a user-information component, including an empty one. */
        USER_INFO,

        /** URL contains a fragment component, including an empty one. */
        FRAGMENT,

        /** URL specifies a port other than 443; an omitted port is permitted. */
        PORT_NOT_ALLOWED,

        /** Host is absent from the applicable incoming-host or response-host inventory. */
        HOST_NOT_ALLOWED,

        /** Response host is recognized, but its exact raw path is not allowlisted. */
        ROUTE_NOT_ALLOWED
    }

    companion object {
        /** Exact, undecoded response path used by the default inventory and route classification. */
        private const val CREDENTIAL_PATH = "/common/credential"

        /** Logger tag for bounded policy-mismatch warnings. */
        private const val LOG_TAG = "PasskeyEndpointPolicy:evaluateAndRecord"

        /** Host or route cannot be classified because no parsed URI is available. */
        private const val CLASSIFICATION_UNAVAILABLE = "UNAVAILABLE"

        /** Parsed host or route does not match the corresponding diagnostic classification. */
        private const val CLASSIFICATION_OTHER = "OTHER"

        /** Host resolves to validated AAD cloud metadata; this does not imply policy acceptance. */
        private const val HOST_CLASS_AAD_CLOUD = "AAD_CLOUD"

        /** Raw path equals [CREDENTIAL_PATH], independently of host and structural verdicts. */
        private const val ROUTE_CLASS_CREDENTIAL = "CREDENTIAL"

        /** Both endpoint verdicts are [Result.ALLOWED], regardless of enforcement mode. */
        private const val ACTION_ALLOW = "ALLOW"

        /** At least one endpoint failed policy evaluation, but enforcement is disabled. */
        private const val ACTION_WOULD_REJECT = "WOULD_REJECT"

        /** At least one endpoint failed policy evaluation and enforcement will reject the challenge. */
        private const val ACTION_BLOCK = "BLOCK"

        /**
         * Supported native authentication endpoints, excluding registration-bridge hosts.
         * Debug builds additionally accept PPE as an incoming host, not as a response endpoint.
         */
        @JvmField
        val DEFAULT = createDefaultPolicy(BuildConfig.DEBUG)

        internal fun createDefaultPolicy(isDebug: Boolean) = PasskeyEndpointPolicy(
            incomingHosts = buildSet {
                addAll(setOf(
                    "login.microsoftonline.com", "login.windows.net", "login.microsoft.com",
                    "loginex.microsoftonline.com", "login.chinacloudapi.cn",
                    "login.partner.microsoftonline.cn", "loginex.partner.microsoftonline.cn",
                    "login.microsoftonline.us", "login-us.microsoftonline.com",
                    "login.microsoftonline.eaglex.ic.gov", "login.microsoftonline.microsoft.scloud",
                    "login.sovcloud-identity.fr", "login.sovcloud-identity.de",
                    "login.sovcloud-identity.sg"
                ))
                if (isDebug) add("login.windows-ppe.net")
            },
            responseEndpoints = setOf(
                "https://login.microsoftonline.com$CREDENTIAL_PATH",
                "https://login.chinacloudapi.cn$CREDENTIAL_PATH",
                "https://login.microsoftonline.us$CREDENTIAL_PATH",
                "https://login.microsoftonline.eaglex.ic.gov$CREDENTIAL_PATH",
                "https://login.microsoftonline.microsoft.scloud$CREDENTIAL_PATH",
                "https://login.sovcloud-identity.fr$CREDENTIAL_PATH",
                "https://login.sovcloud-identity.de$CREDENTIAL_PATH",
                "https://login.sovcloud-identity.sg$CREDENTIAL_PATH"
            )
        )

        private fun parse(value: String?): URI? {
            if (value.isNullOrBlank()) return null
            return try {
                val uri = URI(value)
                if (!uri.isAbsolute || uri.host.isNullOrEmpty() || value.contains('\\') ||
                    uri.rawAuthority.endsWith(':')
                ) null else uri
            } catch (exception: URISyntaxException) {
                null
            }
        }

        private fun endpointKey(uri: URI): String =
            "https://${uri.host.lowercase(Locale.ROOT)}${uri.rawPath}"

        private fun structuralResult(value: String?, uri: URI?): Result = when {
            value.isNullOrBlank() -> Result.MISSING
            uri == null -> Result.MALFORMED
            !uri.scheme.equals("https", ignoreCase = true) -> Result.NOT_HTTPS
            uri.rawUserInfo != null -> Result.USER_INFO
            uri.rawFragment != null -> Result.FRAGMENT
            uri.port != -1 && uri.port != 443 -> Result.PORT_NOT_ALLOWED
            else -> Result.ALLOWED
        }
    }

    /**
     * Records bounded results and, when enforced, rejects before provider selection or response.
     * Evaluates each endpoint independently, parsing each URL once, and records both verdicts
     * before enforcing the combined decision.
     * Shadow evaluation does not change the challenge or call its response handlers.
     */
    @Throws(ClientException::class)
    fun evaluateAndRecord(requestUrl: String?, challenge: FidoChallenge, span: Span, enforced: Boolean) {
        val incomingUri = parse(requestUrl)
        val incomingResult = evaluateIncomingEndpoint(requestUrl, incomingUri)

        // Field validation is lazy: observing a malformed field must not change shadow behavior.
        var submitFieldInvalid = false
        val submitUrl = try {
            challenge.submitUrl.getOrThrow()
        } catch (exception: ClientException) {
            submitFieldInvalid = true
            null
        }
        val submitUri = parse(submitUrl)
        val submitResult = if (submitFieldInvalid) {
            Result.MALFORMED
        } else {
            evaluateSubmitEndpoint(submitUrl, submitUri)
        }

        val allowed = incomingResult == Result.ALLOWED && submitResult == Result.ALLOWED
        recordPolicyResults(span, incomingUri, incomingResult, submitUri, submitResult, enforced)
        if (!allowed) {
            Logger.warn(
                LOG_TAG,
                "Passkey endpoint policy mismatch: enforced=$enforced, " +
                    "incoming=${incomingResult.name}, submit=${submitResult.name}."
            )
        }
        if (enforced && !allowed) {
            throw ClientException(
                ClientException.PASSKEY_PROTOCOL_REQUEST_PARSING_ERROR,
                "Passkey endpoint policy rejected the challenge: " +
                    "incoming=${incomingResult.name}, submit=${submitResult.name}."
            )
        }
    }

    /**
     * Checks URL structure and the original authorization host against the incoming inventory.
     * Paths and queries do not participate in this host-only allowlist check.
     *
     * @param requestUrl original authorization-request URL, or null if unavailable.
     * @param incomingUri result of parsing [requestUrl], or null if parsing failed.
     * @return the structural failure, host rejection, or [Result.ALLOWED].
     */
    private fun evaluateIncomingEndpoint(requestUrl: String?, incomingUri: URI?): Result {
        val structure = structuralResult(requestUrl, incomingUri)
        return when {
            structure != Result.ALLOWED -> structure
            incomingHosts.contains(incomingUri!!.host.lowercase(Locale.ROOT)) -> Result.ALLOWED
            else -> Result.HOST_NOT_ALLOWED
        }
    }

    /**
     * Checks URL structure and the response host/exact raw path against the response inventory.
     * Host matching ignores case; paths are neither decoded nor normalized. Queries are ignored.
     * This check is independent of the incoming host and does not enforce the verdict.
     *
     * @param submitUrl submit URL obtained from the challenge after successful field validation.
     * @param submitUri result of parsing [submitUrl], or null if parsing failed.
     * @return the structural failure, host/route rejection, or [Result.ALLOWED].
     */
    private fun evaluateSubmitEndpoint(submitUrl: String?, submitUri: URI?): Result {
        val structure = structuralResult(submitUrl, submitUri)
        return when {
            structure != Result.ALLOWED -> structure
            responseEndpoints.contains(endpointKey(submitUri!!)) -> Result.ALLOWED
            !responseHosts.contains(submitUri.host.lowercase(Locale.ROOT)) -> Result.HOST_NOT_ALLOWED
            else -> Result.ROUTE_NOT_ALLOWED
        }
    }

    /**
     * Writes bounded verdicts, endpoint classifications, policy configuration, and effective mode.
     * Records ALLOW, WOULD_REJECT, or BLOCK without exporting raw URLs or challenge data.
     * Does not enforce the decision or end the caller-owned span.
     *
     * @param span policy span receiving the attributes.
     * @param incomingUri parsed original request URL used only for host classification.
     * @param incomingResult verdict from evaluating the original request endpoint.
     * @param submitUri parsed submit URL used only for host and route classification.
     * @param submitResult verdict from evaluating the submit endpoint or its challenge field.
     * @param enforced whether mismatches will be blocked rather than observed.
     */
    private fun recordPolicyResults(
        span: Span,
        incomingUri: URI?,
        incomingResult: Result,
        submitUri: URI?,
        submitResult: Result,
        enforced: Boolean
    ) {
        span.setAttribute(
            AttributeName.passkey_endpoint_policy_configured.name,
            incomingHosts.isNotEmpty() && responseEndpoints.isNotEmpty()
        )
        span.setAttribute(AttributeName.passkey_incoming_endpoint_result.name, incomingResult.name)
        span.setAttribute(AttributeName.passkey_submit_endpoint_result.name, submitResult.name)
        span.setAttribute(AttributeName.passkey_incoming_host_class.name, hostClass(incomingUri))
        span.setAttribute(AttributeName.passkey_submit_host_class.name, hostClass(submitUri))
        span.setAttribute(
            AttributeName.passkey_submit_route_class.name,
            when {
                submitUri == null -> CLASSIFICATION_UNAVAILABLE
                submitUri.rawPath == CREDENTIAL_PATH -> ROUTE_CLASS_CREDENTIAL
                else -> CLASSIFICATION_OTHER
            }
        )
        span.setAttribute(AttributeName.passkey_endpoint_policy_enforced.name, enforced)
        span.setAttribute(
            AttributeName.passkey_endpoint_policy_action.name,
            when {
                incomingResult == Result.ALLOWED && submitResult == Result.ALLOWED -> ACTION_ALLOW
                enforced -> ACTION_BLOCK
                else -> ACTION_WOULD_REJECT
            }
        )
    }

    /**
     * Classifies a parsed host for telemetry without returning its hostname.
     * Uses validated AAD cloud metadata, not the policy allowlists, so AAD_CLOUD does not imply
     * that the endpoint is allowed. This classification does not affect enforcement.
     *
     * @param uri URI produced by [parse], or null if unavailable or invalid.
     * @return UNAVAILABLE for null, AAD_CLOUD for a host with validated cloud metadata,
     * or OTHER for any remaining parsed host.
     */
    private fun hostClass(uri: URI?): String = when {
        uri == null -> CLASSIFICATION_UNAVAILABLE
        AzureActiveDirectory.getAzureActiveDirectoryCloudFromHostName(
            uri.host.lowercase(Locale.ROOT)
        )?.isValidated == true -> HOST_CLASS_AAD_CLOUD
        else -> CLASSIFICATION_OTHER
    }
}
