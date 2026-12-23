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

import android.net.Uri
import com.microsoft.identity.common.BuildConfig
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.telemetry.Telemetry
import com.microsoft.identity.common.java.telemetry.events.ErrorEvent
import com.microsoft.identity.common.logging.Logger
import io.opentelemetry.api.trace.Span
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PasskeyEndpointPolicyTest {
    private val policy = PasskeyEndpointPolicy(
        setOf("request.example"), setOf("https://response.example/common/credential")
    )

    private fun challenge(submitUrl: String?): FidoChallenge {
        val query = Uri.Builder().apply {
            if (submitUrl != null) appendQueryParameter("submitUrl", submitUrl)
        }.build().encodedQuery
        return FidoChallenge.createFromRedirectUri("urn:http-auth:PassKey?$query")
    }

    @Test
    fun independentHostsQueryAndExplicitHttpsPortAreAllowed() {
        val span = mock(Span::class.java)
        policy.evaluateAndRecord(
            "HTTPS://REQUEST.EXAMPLE:443/tenant/authorize",
            challenge("HTTPS://RESPONSE.EXAMPLE:443/common/credential?passKeyAuth=1.0%2Fpasskey"),
            span, true
        )
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "ALLOW")
    }

    @Test
    fun mismatchesLogOnlyBoundedVerdictsInShadowAndEnforcedModes() {
        val challenge = challenge("https://unlisted.example/common/credential?context=private-context")
        listOf(false, true).forEach { enforced ->
            val span = mock(Span::class.java)
            mockStatic(Logger::class.java).use { logger ->
                if (enforced) {
                    assertThrows(ClientException::class.java) {
                        policy.evaluateAndRecord("https://request.example/authorize", challenge, span, true)
                    }
                } else {
                    policy.evaluateAndRecord("https://request.example/authorize", challenge, span, false)
                }
                logger.verify {
                    Logger.warn(
                        "PasskeyEndpointPolicy:evaluateAndRecord",
                        "Passkey endpoint policy mismatch: enforced=$enforced, " +
                            "incoming=ALLOWED, submit=HOST_NOT_ALLOWED."
                    )
                }
                logger.verifyNoMoreInteractions()
            }
        }
    }

    @Test
    fun approvedEndpointsDoNotAddPolicyLogs() {
        val challenge = challenge("https://response.example/common/credential")
        val span = mock(Span::class.java)
        mockStatic(Logger::class.java).use { logger ->
            policy.evaluateAndRecord("https://request.example/authorize", challenge, span, true)
            logger.verifyNoInteractions()
        }
    }

    @Test
    fun supportedInventoryAllowsAliasesAndIndependentCloudCombinations() {
        val incoming = listOf(
            "login.microsoftonline.com", "login.windows.net", "login.microsoft.com",
            "loginex.microsoftonline.com", "login.chinacloudapi.cn",
            "login.partner.microsoftonline.cn", "loginex.partner.microsoftonline.cn",
            "login.microsoftonline.us", "login-us.microsoftonline.com",
            "login.microsoftonline.eaglex.ic.gov", "login.microsoftonline.microsoft.scloud",
            "login.sovcloud-identity.fr", "login.sovcloud-identity.de", "login.sovcloud-identity.sg"
        )
        val responses = listOf(
            "login.microsoftonline.com", "login.chinacloudapi.cn", "login.microsoftonline.us",
            "login.microsoftonline.eaglex.ic.gov", "login.microsoftonline.microsoft.scloud",
            "login.sovcloud-identity.fr", "login.sovcloud-identity.de", "login.sovcloud-identity.sg"
        )
        incoming.forEach { host ->
            val span = mock(Span::class.java)
            PasskeyEndpointPolicy.DEFAULT.evaluateAndRecord(
                "https://$host/tenant/authorize",
                challenge("https://login.microsoftonline.com/common/credential"), span, true
            )
            verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "ALLOW")
        }
        responses.forEach { host ->
            val span = mock(Span::class.java)
            PasskeyEndpointPolicy.DEFAULT.evaluateAndRecord(
                "https://login.windows.net/authorize",
                challenge("https://$host/common/credential?passKeyAuth=test"), span, true
            )
            verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "ALLOW")
        }
    }

    @Test
    fun ppeIncomingHostIsAllowedOnlyInDebugBuilds() {
        listOf(
            PasskeyEndpointPolicy.createDefaultPolicy(false) to false,
            PasskeyEndpointPolicy.createDefaultPolicy(true) to true,
            PasskeyEndpointPolicy.DEFAULT to BuildConfig.DEBUG
        ).forEach { (policy, isDebug) ->
            val span = mock(Span::class.java)
            val evaluate = {
                policy.evaluateAndRecord(
                    "https://LOGIN.WINDOWS-PPE.NET:443/common/oauth2/v2.0/authorize",
                    challenge("https://login.microsoftonline.com/common/credential"),
                    span, true
                )
            }
            if (isDebug) evaluate() else assertThrows(ClientException::class.java) { evaluate() }
            verify(span).setAttribute(
                AttributeName.passkey_incoming_endpoint_result.name,
                if (isDebug) "ALLOWED" else "HOST_NOT_ALLOWED"
            )
            verify(span).setAttribute(AttributeName.passkey_submit_endpoint_result.name, "ALLOWED")
            verify(span).setAttribute(
                AttributeName.passkey_endpoint_policy_action.name, if (isDebug) "ALLOW" else "BLOCK"
            )
        }
    }

    @Test
    fun ppeResponseEndpointIsRejectedInDebugAndReleaseBuilds() {
        listOf(false, true).forEach { isDebug ->
            val span = mock(Span::class.java)
            assertThrows(ClientException::class.java) {
                PasskeyEndpointPolicy.createDefaultPolicy(isDebug).evaluateAndRecord(
                    "https://login.microsoftonline.com/authorize",
                    challenge("https://login.windows-ppe.net/common/credential"), span, true
                )
            }
            verify(span).setAttribute(AttributeName.passkey_incoming_endpoint_result.name, "ALLOWED")
            verify(span).setAttribute(AttributeName.passkey_submit_endpoint_result.name, "HOST_NOT_ALLOWED")
            verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "BLOCK")
        }
    }

    @Test
    fun debugPpeIncomingHostRetainsStructuralAndExactHostChecks() {
        val debugPolicy = PasskeyEndpointPolicy.createDefaultPolicy(true)
        mapOf(
            "http://login.windows-ppe.net/authorize" to "NOT_HTTPS",
            "https://login.windows-ppe.net.evil.example/authorize" to "HOST_NOT_ALLOWED",
            "https://sub.login.windows-ppe.net/authorize" to "HOST_NOT_ALLOWED",
            "https://user@login.windows-ppe.net/authorize" to "USER_INFO",
            "https://login.windows-ppe.net:8443/authorize" to "PORT_NOT_ALLOWED"
        ).forEach { (url, result) ->
            val span = mock(Span::class.java)
            assertThrows(ClientException::class.java) {
                debugPolicy.evaluateAndRecord(
                    url, challenge("https://login.microsoftonline.com/common/credential"), span, true
                )
            }
            verify(span).setAttribute(AttributeName.passkey_incoming_endpoint_result.name, result)
            verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "BLOCK")
        }
    }

    @Test
    fun registrationHostsAreRejectedAsEitherEndpoint() {
        listOf(
            "account.live.com", "mysignins.microsoft.com", "mysignins.azure.us",
            "mysignins.microsoft.scloud", "mysignins.eaglex.ic.gov"
        ).forEach { host ->
            assertThrows(ClientException::class.java) {
                PasskeyEndpointPolicy.DEFAULT.evaluateAndRecord(
                    "https://$host/authorize",
                    challenge("https://login.microsoftonline.com/common/credential"),
                    mock(Span::class.java), true
                )
            }
            assertThrows(ClientException::class.java) {
                PasskeyEndpointPolicy.DEFAULT.evaluateAndRecord(
                    "https://login.microsoftonline.com/authorize",
                    challenge("https://$host/common/credential"), mock(Span::class.java), true
                )
            }
        }
    }

    @Test
    fun strictResponseVariantsAreRejectedWithBoundedReasons() {
        mapOf(
            "http://response.example/common/credential" to "NOT_HTTPS",
            "https://name@response.example/common/credential" to "USER_INFO",
            "https://response.example:8443/common/credential" to "PORT_NOT_ALLOWED",
            "https://response.example/common/credential#fragment" to "FRAGMENT",
            "https://response.example.evil/common/credential" to "HOST_NOT_ALLOWED",
            "https://response.example./common/credential" to "HOST_NOT_ALLOWED",
            "https://response.example/common/credential/" to "ROUTE_NOT_ALLOWED",
            "https://response.example/Common/credential" to "ROUTE_NOT_ALLOWED",
            "https://response.example/common/%63redential" to "ROUTE_NOT_ALLOWED",
            "https://response.example/common/../common/credential" to "ROUTE_NOT_ALLOWED",
            "https://response.example//common/credential" to "ROUTE_NOT_ALLOWED",
            "https://response.example\\other/common/credential" to "MALFORMED",
            "https://response.example:/common/credential" to "MALFORMED",
            "https://response.example:invalid/common/credential" to "MALFORMED",
            "https://%72esponse.example/common/credential" to "MALFORMED",
            "https://response.example/common/credential\n" to "MALFORMED",
            "/common/credential" to "MALFORMED"
        ).forEach { (url, result) ->
            val span = mock(Span::class.java)
            assertThrows(url, ClientException::class.java) {
                policy.evaluateAndRecord("https://request.example/authorize", challenge(url), span, true)
            }
            verify(span).setAttribute(AttributeName.passkey_submit_endpoint_result.name, result)
            verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "BLOCK")
        }
    }

    @Test
    fun missingAndMalformedFieldsRemainShadowOnly() {
        mockStatic(Telemetry::class.java).use { telemetry ->
            listOf(null, "", " \t", "not a url", "custom://response.example/common/credential").forEach {
                val span = mock(Span::class.java)
                policy.evaluateAndRecord(null, challenge(it), span, false)
                verify(span).setAttribute(AttributeName.passkey_incoming_endpoint_result.name, "MISSING")
                verify(span).setAttribute(AttributeName.passkey_submit_endpoint_result.name, "MALFORMED")
                verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "WOULD_REJECT")
            }
            telemetry.verifyNoInteractions()
        }
    }

    @Test
    fun malformedSubmitFieldRecordsBothVerdictsBeforeEnforcementThrows() {
        val span = mock(Span::class.java)
        mockStatic(Telemetry::class.java).use { telemetry ->
            assertThrows(ClientException::class.java) {
                policy.evaluateAndRecord("https://request.example/authorize", challenge(null), span, true)
            }
            telemetry.verify { Telemetry.emit(any(ErrorEvent::class.java)) }
        }
        verify(span).setAttribute(AttributeName.passkey_incoming_endpoint_result.name, "ALLOWED")
        verify(span).setAttribute(AttributeName.passkey_submit_endpoint_result.name, "MALFORMED")
        verify(span).setAttribute(AttributeName.passkey_submit_host_class.name, "UNAVAILABLE")
        verify(span).setAttribute(AttributeName.passkey_submit_route_class.name, "UNAVAILABLE")
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "BLOCK")
    }

    @Test
    fun unapprovedOriginalRequestRejectsEvenWithApprovedResponse() {
        mapOf(
            "" to "MISSING",
            "relative" to "MALFORMED",
            "http://request.example/authorize" to "NOT_HTTPS",
            "custom://request.example/authorize" to "NOT_HTTPS",
            "https://user@request.example/authorize" to "USER_INFO",
            "https://request.example:8443/authorize" to "PORT_NOT_ALLOWED",
            "https://request.example/authorize#fragment" to "FRAGMENT",
            "https://unlisted.example/authorize" to "HOST_NOT_ALLOWED"
        ).forEach { (url, result) ->
            val span = mock(Span::class.java)
            assertThrows(url, ClientException::class.java) {
                policy.evaluateAndRecord(
                    url, challenge("https://response.example/common/credential"), span, true
                )
            }
            verify(span).setAttribute(AttributeName.passkey_incoming_endpoint_result.name, result)
            verify(span).setAttribute(AttributeName.passkey_submit_endpoint_result.name, "ALLOWED")
            verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "BLOCK")
        }
    }

    @Test
    fun emptyInventoryDoesNotFailOpenWhenEnforced() {
        val empty = PasskeyEndpointPolicy()
        val span = mock(Span::class.java)
        empty.evaluateAndRecord(
            "https://request.example/authorize",
            challenge("https://response.example/common/credential"), span, false
        )
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_configured.name, false)
        verify(span).setAttribute(AttributeName.passkey_endpoint_policy_action.name, "WOULD_REJECT")
        assertThrows(ClientException::class.java) {
            empty.evaluateAndRecord(
                "https://request.example/authorize",
                challenge("https://response.example/common/credential"), mock(Span::class.java), true
            )
        }
    }

    @Test
    fun invalidPolicyConfigurationIsRejectedExplicitly() {
        listOf("REQUEST.EXAMPLE", "request.example:443", "request.example/path", "user@request.example")
            .forEach {
                assertThrows(IllegalArgumentException::class.java) { PasskeyEndpointPolicy(setOf(it)) }
            }
        listOf(
            "http://response.example/common/credential", "https://response.example:443/common/credential",
            "https://response.example/common/credential?query=value", "https://response.example",
            "not a URI"
        ).forEach {
            assertThrows(IllegalArgumentException::class.java) {
                PasskeyEndpointPolicy(responseEndpoints = setOf(it))
            }
        }
    }
}
