// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.providers.oauth2

import com.google.gson.JsonSyntaxException
import com.microsoft.identity.common.java.exception.ServiceException
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.net.HttpUrlConnectionFactory
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.*
import java.io.ByteArrayInputStream
import java.net.URL
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/** Exercises metadata loading through the real HTTP client without accessing the network. */
class OpenIdConfigurationTransportContractTest {
    private val authority = "https://metadata.example.test/${UUID.randomUUID()}"
    private val requests = mutableListOf<URL>()
    private val responses = ArrayDeque<HttpsURLConnection>()
    private lateinit var connections: MockedStatic<HttpUrlConnectionFactory>
    private val client = OpenIdProviderConfigurationClient()

    @Before
    fun setUp() {
        val flights = mock<IFlightsProvider>()
        val manager = mock<IFlightsManager>()
        whenever(manager.getFlightsProvider(any())).thenReturn(flights)
        CommonFlightsManager.initializeCommonFlightsManager(manager)
        connections = Mockito.mockStatic(HttpUrlConnectionFactory::class.java)
        connections.`when`<HttpsURLConnection> {
            HttpUrlConnectionFactory.createHttpURLConnection(any())
        }.thenAnswer {
            requests.add(it.getArgument(0))
            check(responses.isNotEmpty()) { "Unexpected metadata request" }
            responses.removeFirst()
        }
    }

    @After
    fun tearDown() {
        connections.close()
        CommonFlightsManager.resetFlightsManager()
    }

    @Test
    fun loadsAndParsesMetadataAtTheV2WellKnownEndpoint() {
        enqueue(200, """{"issuer":"$authority/v2.0","authorization_endpoint":"$authority/authorize","token_endpoint":"$authority/token","jwks_uri":"$authority/keys"}""")

        val result = client.loadOpenIdProviderConfigurationFromAuthority(authority)

        assertEquals("$authority/v2.0", result.issuer)
        assertEquals("$authority/authorize", result.authorizationEndpoint)
        assertEquals("$authority/token", result.tokenEndpoint)
        assertEquals("$authority/keys", result.jwksUri)
        assertEquals("$authority/v2.0/.well-known/openid-configuration", requests.single().toString())
    }

    @Test
    fun trailingAuthoritySlashDoesNotProduceADoubleSlashInTheRequestPath() {
        enqueue()

        client.loadOpenIdProviderConfigurationFromAuthority("$authority/")

        assertEquals("$authority/v2.0/.well-known/openid-configuration", requests.single().toString())
    }

    @Test
    fun surroundingWhitespaceIsRemovedBeforeBuildingTheMetadataUrl() {
        enqueue()

        client.loadOpenIdProviderConfigurationFromAuthority("  $authority  ")

        assertEquals("$authority/v2.0/.well-known/openid-configuration", requests.single().toString())
    }

    @Test
    fun successfulMetadataIsCachedAcrossClientInstances() {
        enqueue()
        val first = client.loadOpenIdProviderConfigurationFromAuthority(authority)

        val second = OpenIdProviderConfigurationClient()
            .loadOpenIdProviderConfigurationFromAuthority(authority)

        assertSame(first, second)
        assertEquals(1, requests.size)
    }

    @Test
    fun extraParametersArePreservedAndFormPartOfTheCacheKey() {
        enqueue(200, """{"issuer":"first"}""")
        enqueue(200, """{"issuer":"second"}""")
        val first = client.loadOpenIdProviderConfigurationFromAuthorityWithExtraParams(authority, "?appid=one")
        val second = client.loadOpenIdProviderConfigurationFromAuthorityWithExtraParams(authority, "?appid=two")
        val cached = client.loadOpenIdProviderConfigurationFromAuthorityWithExtraParams(authority, "?appid=one")

        assertEquals("first", first.issuer)
        assertEquals("second", second.issuer)
        assertSame(first, cached)
        assertEquals(listOf("?appid=one", "?appid=two"), requests.map { "?${it.query}" })
    }

    @Test
    fun nonSuccessfulHttpStatusIsReportedAsMetadataLoadFailure() {
        enqueue(400, """{"error":"invalid_request"}""")

        val error = assertThrows(ServiceException::class.java) {
            client.loadOpenIdProviderConfigurationFromAuthority(authority)
        }

        assertEquals(ServiceException.OPENID_PROVIDER_CONFIGURATION_FAILED_TO_LOAD, error.errorCode)
        assertTrue(error.message!!.contains("400"))
    }

    @Test
    fun emptySuccessfulResponseIsRejectedInsteadOfCached() {
        enqueue(200, "")

        val error = assertThrows(ServiceException::class.java) {
            client.loadOpenIdProviderConfigurationFromAuthority(authority)
        }

        assertEquals(ServiceException.OPENID_PROVIDER_CONFIGURATION_FAILED_TO_LOAD, error.errorCode)
    }

    @Test
    fun failedResponseDoesNotPreventTheNextLoadFromRetrying() {
        enqueue(400, "")
        enqueue()
        assertThrows(ServiceException::class.java) {
            client.loadOpenIdProviderConfigurationFromAuthority(authority)
        }

        val result = client.loadOpenIdProviderConfigurationFromAuthority(authority)

        assertEquals("$authority/v2.0", result.issuer)
        assertEquals(2, requests.size)
    }

    @Test
    fun malformedAuthorityIsWrappedWithoutMakingANetworkRequest() {
        val error = assertThrows(ServiceException::class.java) {
            client.loadOpenIdProviderConfigurationFromAuthority("$authority/invalid path")
        }

        assertEquals(ServiceException.OPENID_PROVIDER_CONFIGURATION_FAILED_TO_LOAD, error.errorCode)
        assertTrue(error.cause is java.net.URISyntaxException)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun unsupportedUrlSchemeIsWrappedWithoutMakingANetworkRequest() {
        val error = assertThrows(ServiceException::class.java) {
            client.loadOpenIdProviderConfigurationFromAuthority("synthetic://metadata/tenant")
        }

        assertTrue(error.cause is java.net.MalformedURLException)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun malformedMetadataIsNotCachedAndAValidSubsequentResponseCanLoad() {
        enqueue(200, "{")
        enqueue()
        assertThrows(JsonSyntaxException::class.java) {
            client.loadOpenIdProviderConfigurationFromAuthority(authority)
        }

        assertEquals("$authority/v2.0", client.loadOpenIdProviderConfigurationFromAuthority(authority).issuer)
        assertEquals(2, requests.size)
    }

    private fun enqueue(status: Int = 200, body: String = """{"issuer":"$authority/v2.0"}""") {
        val connection = mock<HttpsURLConnection>()
        whenever(connection.responseCode).thenReturn(status)
        whenever(connection.inputStream).thenReturn(ByteArrayInputStream(body.toByteArray()))
        whenever(connection.headerFields).thenReturn(emptyMap())
        responses.add(connection)
    }
}
