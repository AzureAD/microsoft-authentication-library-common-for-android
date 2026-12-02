// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.providers.microsoft.microsoftsts

import com.microsoft.identity.common.java.challengehandlers.PKeyAuthChallenge
import com.microsoft.identity.common.java.challengehandlers.PKeyAuthChallengeFactory
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.logging.DiagnosticContext
import com.microsoft.identity.common.java.net.HttpResponse
import com.microsoft.identity.common.java.net.UrlConnectionHttpClient
import com.microsoft.identity.common.java.providers.oauth2.AuthorizationStatus
import com.microsoft.identity.common.java.providers.oauth2.OAuth2StrategyParameters
import com.microsoft.identity.common.java.util.IClockSkewManager
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import java.io.IOException
import java.net.URL
import java.net.URLDecoder
import java.util.Date

/** Covers real OAuth serialization, response parsing, device-code, and challenge retry orchestration. */
class MicrosoftStsProtocolTransportTest {
    private val http = mock<UrlConnectionHttpClient>()
    private val clock = mock<IClockSkewManager>()
    private val components = mock<IPlatformComponents>()
    private lateinit var clients: MockedStatic<UrlConnectionHttpClient>
    private lateinit var strategy: MicrosoftStsOAuth2Strategy
    private val request = MicrosoftStsTokenRequest().apply {
        clientId = "synthetic-client"
        grantType = "refresh_token"
        refreshToken = "synthetic token+with/special"
        scope = "User.Read openid"
        clientAppName = "synthetic-app"
        clientAppVersion = "1.2.3"
    }

    @Before
    fun setUp() {
        whenever(components.clockSkewManager).thenReturn(clock)
        clients = Mockito.mockStatic(UrlConnectionHttpClient::class.java)
        clients.`when`<UrlConnectionHttpClient> { UrlConnectionHttpClient.getDefaultInstance() }.thenReturn(http)
        strategy = MicrosoftStsOAuth2Strategy(
            MicrosoftStsOAuth2Configuration().apply {
                authorityUrl = URL("https://login.example.test/synthetic-tenant")
            },
            OAuth2StrategyParameters.builder().platformComponents(components)
                .usingOpenIdConfiguration(false).build()
        )
        DiagnosticContext.INSTANCE.clear()
        DiagnosticContext.INSTANCE.requestContext[DiagnosticContext.CORRELATION_ID] =
            "00000000-0000-0000-0000-000000000001"
    }

    @After
    fun tearDown() {
        clients.close()
        DiagnosticContext.INSTANCE.clear()
    }

    @Test
    fun refreshExchangeSerializesProtocolFieldsAndAttachesAppAndCorrelationHeaders() {
        whenever(http.post(any(), any(), any())).thenReturn(rejection())

        val result = strategy.requestToken(request)

        assertFalse(result.success)
        assertEquals("invalid_grant", result.errorResponse.error)
        val url = argumentCaptor<URL>()
        val headers = argumentCaptor<Map<String, String>>()
        val body = argumentCaptor<ByteArray>()
        verify(http).post(url.capture(), headers.capture(), body.capture())
        assertEquals("https://login.example.test/synthetic-tenant/oAuth2/v2.0/token", url.firstValue.toString())
        assertEquals("application/x-www-form-urlencoded", headers.firstValue["Content-Type"])
        assertEquals("synthetic-app", headers.firstValue["x-app-name"])
        assertEquals("1.2.3", headers.firstValue["x-app-ver"])
        assertEquals("00000000-0000-0000-0000-000000000001", headers.firstValue["client-request-id"])
        val form = form(body.firstValue)
        assertEquals("synthetic-client", form["client_id"])
        assertEquals("refresh_token", form["grant_type"])
        assertEquals("synthetic token+with/special", form["refresh_token"])
        assertEquals("User.Read openid", form["scope"])
    }

    @Test
    fun successfulExchangeParsesTokensAndRecordsTheActualTokenAuthority() {
        whenever(http.post(any(), any(), any())).thenReturn(HttpResponse(200,
            """{"access_token":"synthetic-at","refresh_token":"synthetic-rt","id_token":"synthetic-id","token_type":"Bearer","expires_in":3600,"scope":"User.Read"}""",
            emptyMap()))

        val result = strategy.requestToken(request)

        assertTrue(result.success)
        assertEquals("synthetic-at", result.tokenResponse.accessToken)
        assertEquals("synthetic-rt", result.tokenResponse.refreshToken)
        assertEquals("https://login.example.test/synthetic-tenant/oAuth2/v2.0/token", result.tokenResponse.authority)
    }

    @Test
    fun responseDateIsPassedToClockSkewManager() {
        val timestamp = 1445412480000L
        val response = HttpResponse(Date(timestamp), 400,
            """{"error":"invalid_grant"}""", emptyMap())
        whenever(http.post(any(), any(), any())).thenReturn(response)

        strategy.requestToken(request)

        verify(clock).onTimestampReceived(timestamp)
    }

    @Test
    fun strategyWithoutPlatformClockCanStillExchangeTokens() {
        whenever(http.post(any(), any(), any())).thenReturn(rejection())
        val withoutClock = MicrosoftStsOAuth2Strategy(
            MicrosoftStsOAuth2Configuration().apply {
                authorityUrl = URL("https://login.example.test/synthetic-tenant")
            },
            OAuth2StrategyParameters.builder().usingOpenIdConfiguration(false).build()
        )

        assertFalse(withoutClock.requestToken(request).success)

        verifyNoInteractions(clock)
    }

    @Test
    fun transportFailurePreservesCauseWithoutRetryingAtStrategyLayer() {
        val cause = IOException("synthetic offline failure")
        val failure = ClientException("synthetic-transport-failure", "synthetic offline failure", cause)
        whenever(http.post(any(), any(), any())).thenThrow(failure)

        val actual = assertThrows(ClientException::class.java) { strategy.requestToken(request) }
        assertSame(failure, actual)
        assertSame(cause, actual.cause)

        verify(http, times(1)).post(any(), any(), any())
    }

    @Test
    fun deviceAuthorizationPostsToDeviceEndpointAndParsesUserInstructions() {
        whenever(http.post(any(), any(), any())).thenReturn(HttpResponse(200,
            """{"device_code":"synthetic-device-code","user_code":"ABCD-EFGH","verification_uri":"https://verify.example.test","expires_in":"900","interval":"5","message":"synthetic instructions"}""",
            emptyMap()))
        val authorization = strategy.createAuthorizationRequestBuilder()
            .setClientId("synthetic-client").setScope("User.Read").setState("synthetic-state").build()

        val result = strategy.getDeviceCode(authorization)

        assertEquals(AuthorizationStatus.SUCCESS, result.authorizationStatus)
        val response = result.authorizationResponse as MicrosoftStsAuthorizationResponse
        assertEquals("synthetic-device-code", response.deviceCode)
        assertEquals("ABCD-EFGH", response.userCode)
        assertEquals("https://verify.example.test", response.verificationUri)
        assertEquals("900", response.expiresIn)
        assertEquals("synthetic instructions", response.message)
        assertEquals(authorization.state, response.state)
        val url = argumentCaptor<URL>()
        verify(http).post(url.capture(), any(), any())
        assertEquals("https://login.example.test/synthetic-tenant/oAuth2/v2.0/devicecode", url.firstValue.toString())
    }

    @Test
    fun deviceAuthorizationRejectionPreservesServiceErrorAndDescription() {
        whenever(http.post(any(), any(), any())).thenReturn(rejection())
        val authorization = strategy.createAuthorizationRequestBuilder()
            .setClientId("synthetic-client").setScope("User.Read").build()

        val result = strategy.getDeviceCode(authorization)

        assertEquals(AuthorizationStatus.FAIL, result.authorizationStatus)
        assertEquals("invalid_grant", result.authorizationErrorResponse.error)
        assertEquals("synthetic rejected token", result.authorizationErrorResponse.errorDescription)
    }

    @Test
    fun deviceCertificateChallengeReplaysSameBodyWithChallengeAuthorizationHeader() {
        val challengeHeader = "PKeyAuth synthetic-challenge"
        whenever(http.post(any(), any(), any())).thenReturn(
            HttpResponse(401, "", mapOf("WWW-Authenticate" to listOf(challengeHeader))),
            rejection()
        )
        val challenge = mock<PKeyAuthChallenge>()
        whenever(challenge.challengeHeader).thenReturn(mapOf("Authorization" to "PKeyAuth synthetic-response"))
        Mockito.mockConstruction(PKeyAuthChallengeFactory::class.java) { factory, _ ->
            whenever(factory.getPKeyAuthChallengeFromTokenEndpointResponse(any(), any())).thenReturn(challenge)
        }.use { factories ->
            assertFalse(strategy.requestToken(request).success)

            val bodies = argumentCaptor<ByteArray>()
            val headers = argumentCaptor<Map<String, String>>()
            verify(http, times(2)).post(any(), headers.capture(), bodies.capture())
            assertArrayEquals(bodies.allValues[0], bodies.allValues[1])
            assertEquals("PKeyAuth synthetic-response", headers.allValues[1]["Authorization"])
            verify(factories.constructed().single()).getPKeyAuthChallengeFromTokenEndpointResponse(
                challengeHeader, "https://login.example.test/synthetic-tenant/oAuth2/v2.0/token"
            )
        }
    }

    @Test
    fun unauthorizedResponseWithoutDeviceChallengeIsNotReplayed() {
        whenever(http.post(any(), any(), any())).thenReturn(HttpResponse(401,
            """{"error":"unauthorized_client","error_description":"synthetic unauthorized"}""", emptyMap()))

        assertEquals("unauthorized_client", strategy.requestToken(request).errorResponse.error)

        verify(http, times(1)).post(any(), any(), any())
    }

    private fun rejection(headers: Map<String, List<String>> = emptyMap()) = HttpResponse(400,
        """{"error":"invalid_grant","error_description":"synthetic rejected token"}""", headers)

    private fun form(body: ByteArray) = String(body, Charsets.UTF_8).split("&").associate { pair ->
        val parts = pair.split("=", limit = 2)
        URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts.getOrElse(1) { "" }, "UTF-8")
    }
}
