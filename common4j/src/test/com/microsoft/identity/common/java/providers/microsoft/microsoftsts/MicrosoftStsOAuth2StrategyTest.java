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
package com.microsoft.identity.common.java.providers.microsoft.microsoftsts;

import com.microsoft.identity.common.components.MockPlatformComponentsFactory;
import com.microsoft.identity.common.java.authscheme.BearerAuthenticationSchemeInternal;
import com.microsoft.identity.common.java.interfaces.IPlatformComponents;
import com.microsoft.identity.common.java.net.HttpResponse;
import com.microsoft.identity.common.java.providers.oauth2.OAuth2StrategyParameters;
import com.microsoft.identity.common.java.providers.oauth2.TokenResult;
import com.microsoft.identity.common.java.authorities.Environment;
import com.microsoft.identity.common.java.exception.ClientException;
import com.microsoft.identity.common.java.flighting.CommonFlight;
import com.microsoft.identity.common.java.flighting.CommonFlightsManager;
import com.microsoft.identity.common.java.flighting.MockFlightsManager;
import com.microsoft.identity.common.java.flighting.MockFlightsProvider;
import com.microsoft.identity.common.java.net.HttpUrlConnectionFactory;
import com.microsoft.identity.common.java.opentelemetry.AttributeName;
import com.microsoft.identity.common.java.opentelemetry.SpanExtension;
import com.microsoft.identity.common.java.providers.microsoft.MicrosoftAuthorizationResponse;
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectory;
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectoryCloud;
import com.microsoft.identity.common.java.util.ObjectMapper;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.mockito.Mockito;

import java.io.ByteArrayInputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import javax.net.ssl.HttpsURLConnection;

import lombok.NonNull;
import lombok.SneakyThrows;

/**
 * Tests for {@link MicrosoftStsOAuth2Strategy}
 */
@RunWith(JUnit4.class)
public class MicrosoftStsOAuth2StrategyTest {
    private static final String ORIGINAL_HOST = "login.microsoftonline.com";
    private static final String VALIDATED_HOST = "login.valid.example";
    private static final String OTHER_HOST = "login.other.example";
    private static final String ORIGINAL_ENDPOINT =
            "https://login.microsoftonline.com/common/oauth2/v2.0/token";
    private static final String NONCANONICAL_ENDPOINT =
            "http://user@login.microsoftonline.com/common/oauth2/v2.0/token";

    private static final String MOCK_TOKEN_SUCCESS_RESPONSE = "{\n" +
            "\t\"token_type\": \"Bearer\",\n" +
            "\t\"scope\": \"mock_scope_1\",\n" +
            "\t\"expires_in\": 3599,\n" +
            "\t\"ext_expires_in\": 3599,\n" +
            "\t\"access_token\": \"b06d0810-12ff-4a4e-850b-4bda1540d895\",\n" +
            "\t\"refresh_token\": \"6b80f5b5-d53c-4c46-992d-66c5dcd4cfb1\",\n" +
            "\t\"id_token\": \"95608142-3a7a-4643-a543-6db44e403e97\",\n" +
            "\t\"client_info\": \"2245f73e-287a-41c4-ba87-560809ad06b9\"\n" +
            "}";

    @SneakyThrows
    @Test
    public void testGetTokenResultFromHttpResponse() {
        final IPlatformComponents mockPlatformComponents = MockPlatformComponentsFactory.getNonFunctionalBuilder().build();
        final MicrosoftStsOAuth2Configuration mockConfig = new MicrosoftStsOAuth2Configuration();
        mockConfig.setAuthorityUrl(new URL("https://login.microsoftonline.com/common"));
        final OAuth2StrategyParameters parameters = OAuth2StrategyParameters.builder()
                .platformComponents(mockPlatformComponents)
                .usingOpenIdConfiguration(false)
                .build();
        final MicrosoftStsOAuth2Strategy microsoftStsOAuth2Strategy = new MicrosoftStsOAuth2Strategy(mockConfig, parameters);
        final HttpResponse mockHttpResponse = new HttpResponse(200, MOCK_TOKEN_SUCCESS_RESPONSE, null);
        final TokenResult tokenResult = microsoftStsOAuth2Strategy.getTokenResultFromHttpResponse(mockHttpResponse);
        Assert.assertNotNull(tokenResult);
        Assert.assertNotNull(tokenResult.getSuccessResponse());
        Assert.assertTrue(tokenResult.getSuccess());
    }

    @SneakyThrows
    @Test
    public void testRequestToken_WithResponseHandler() {
        final IPlatformComponents mockPlatformComponents = MockPlatformComponentsFactory.getNonFunctionalBuilder().build();
        final MicrosoftStsOAuth2Configuration mockConfig = new MicrosoftStsOAuth2Configuration();
        mockConfig.setAuthorityUrl(new URL("https://login.microsoftonline.com/common"));
        final OAuth2StrategyParameters parameters = OAuth2StrategyParameters.builder()
                .platformComponents(mockPlatformComponents)
                .usingOpenIdConfiguration(false)
                .build();

        final HttpResponse mockHttpResponse = new HttpResponse(200, "response_body", null);
        final MicrosoftStsOAuth2Strategy microsoftStsOAuth2Strategy = new MicrosoftStsOAuth2Strategy(mockConfig, parameters) {
            @Override
            public HttpResponse performTokenRequest(@NonNull MicrosoftStsTokenRequest requestContext) {
                return mockHttpResponse;
            }
        };
        final AbstractMicrosoftStsTokenResponseHandler mockTokenResponseHandler = new AbstractMicrosoftStsTokenResponseHandler() {
            @Override
            protected MicrosoftStsTokenResponse getSuccessfulResponse(@NonNull HttpResponse httpResponse) {
                return ObjectMapper.deserializeJsonStringToObject(MOCK_TOKEN_SUCCESS_RESPONSE, MicrosoftStsTokenResponse.class);
            }
        };
        final MicrosoftStsTokenRequest mockTokenRequest = new MicrosoftStsTokenRequest();
        final TokenResult tokenResult = microsoftStsOAuth2Strategy.requestToken(mockTokenRequest, mockTokenResponseHandler);
        Assert.assertNotNull(tokenResult);
        Assert.assertNotNull(tokenResult.getSuccessResponse());
        Assert.assertTrue(tokenResult.getSuccess());
        Assert.assertNotNull(tokenResult.getSuccessResponse().getAuthority());
    }


    @SneakyThrows
    @Test
    public void testRequestToken() {
        final IPlatformComponents mockPlatformComponents = MockPlatformComponentsFactory.getNonFunctionalBuilder().build();
        final MicrosoftStsOAuth2Configuration mockConfig = new MicrosoftStsOAuth2Configuration();
        mockConfig.setAuthorityUrl(new URL("https://login.microsoftonline.com/common"));
        final OAuth2StrategyParameters parameters = OAuth2StrategyParameters.builder()
                .platformComponents(mockPlatformComponents)
                .usingOpenIdConfiguration(false)
                .build();

        final HttpResponse mockHttpResponse = new HttpResponse(200, MOCK_TOKEN_SUCCESS_RESPONSE, null);
        final MicrosoftStsOAuth2Strategy microsoftStsOAuth2Strategy = new MicrosoftStsOAuth2Strategy(mockConfig, parameters) {
            @Override
            public HttpResponse performTokenRequest(@NonNull MicrosoftStsTokenRequest requestContext) {
                return mockHttpResponse;
            }
        };

        final MicrosoftStsTokenRequest mockTokenRequest = new MicrosoftStsTokenRequest();
        final TokenResult tokenResult = microsoftStsOAuth2Strategy.requestToken(mockTokenRequest);
        Assert.assertNotNull(tokenResult);
        Assert.assertNotNull(tokenResult.getSuccessResponse());
        Assert.assertTrue(tokenResult.getSuccess());
        Assert.assertNotNull(tokenResult.getSuccessResponse().getAuthority());
    }
    @Before
    public void setUpCloudEndpoint() {
        resetCloudEndpointTestState();
        AzureActiveDirectory.putCloud(VALIDATED_HOST, new AzureActiveDirectoryCloud(
                VALIDATED_HOST, VALIDATED_HOST, Collections.singletonList(VALIDATED_HOST)));
    }

    @After
    public void tearDownCloudEndpoint() {
        resetCloudEndpointTestState();
    }

    @Test
    public void cloudEndpoint_otherHost_flightOff_preservesLegacy() throws Exception {
        final HttpsURLConnection discovery = enqueueCloudDiscoveryResponse(VALIDATED_HOST);
        setCloudEndpointValidationEnabled(false);
        assertCloudEndpointAccepted(OTHER_HOST);
        Assert.assertEquals(1, HttpUrlConnectionFactory.getMockedConnectionCountInQueue());
        Mockito.verify(discovery, Mockito.never()).setRequestMethod("GET");
    }

    @Test
    public void cloudEndpoint_validatedHost_flightOff_works() throws Exception {
        setCloudEndpointValidationEnabled(false);
        assertCloudEndpointAccepted(VALIDATED_HOST);
    }

    @Test
    public void cloudEndpoint_otherHost_flightOn_rejectedBeforeMutation() throws Exception {
        setCloudEndpointValidationEnabled(true);
        final Span span = Mockito.mock(Span.class, Mockito.CALLS_REAL_METHODS);
        try (final Scope scope = SpanExtension.makeCurrentSpan(span)) {
            assertCloudEndpointRejectedAfterDiscovery();
        }
        Mockito.verify(span).addEvent("CloudEndpointSelection", cloudOutcome("rejected"));
    }

    @Test
    public void cloudEndpoint_validatedHost_flightOn_works() throws Exception {
        setCloudEndpointValidationEnabled(true);
        final Span span = Mockito.mock(Span.class, Mockito.CALLS_REAL_METHODS);
        try (final Scope scope = SpanExtension.makeCurrentSpan(span)) {
            assertCloudEndpointAccepted(VALIDATED_HOST);
        }
        Mockito.verify(span).addEvent("CloudEndpointSelection", cloudOutcome("allowed"));
    }

    @Test
    public void cloudEndpoint_noncanonicalEndpoint_flightOff_preservesLegacy() throws Exception {
        setCloudEndpointValidationEnabled(false);
        final TestMicrosoftStsOAuth2Strategy strategy = createCloudEndpointStrategy(true);
        strategy.useTokenEndpoint(NONCANONICAL_ENDPOINT);
        strategy.createTokenRequest(createCloudEndpointRequest(false),
                createCloudEndpointResponse(VALIDATED_HOST),
                new BearerAuthenticationSchemeInternal());
        Assert.assertEquals(NONCANONICAL_ENDPOINT.replace(ORIGINAL_HOST, VALIDATED_HOST),
                strategy.getTokenEndpoint());
    }

    @Test
    public void cloudEndpoint_noncanonicalEndpoint_flightOn_usesHttpsWithoutUserInfo()
            throws Exception {
        setCloudEndpointValidationEnabled(true);
        final TestMicrosoftStsOAuth2Strategy strategy = createCloudEndpointStrategy(true);
        strategy.useTokenEndpoint(NONCANONICAL_ENDPOINT);
        strategy.createTokenRequest(createCloudEndpointRequest(false),
                createCloudEndpointResponse(VALIDATED_HOST),
                new BearerAuthenticationSchemeInternal());
        Assert.assertEquals(ORIGINAL_ENDPOINT.replace(ORIGINAL_HOST, VALIDATED_HOST),
                strategy.getTokenEndpoint());
    }

    @Test
    public void cloudEndpoint_preseededSovereignHost_defaultOn_works() throws Exception {
        assertCloudEndpointAccepted(AzureActiveDirectoryCloud.BLEU_CLOUD_HOST);
    }

    @Test
    public void cloudEndpoint_globalHost_defaultOn_worksAfterDiscovery() throws Exception {
        final HttpsURLConnection discovery = enqueueCloudDiscoveryResponse(ORIGINAL_HOST);
        assertCloudEndpointAccepted(ORIGINAL_HOST);
        Assert.assertEquals(0, HttpUrlConnectionFactory.getMockedConnectionCountInQueue());
        Mockito.verify(discovery).setRequestMethod("GET");
    }

    @Test
    public void cloudEndpoint_preseededAuthority_discoversMissingResponseHost() throws Exception {
        AzureActiveDirectory.putCloud(ORIGINAL_HOST, new AzureActiveDirectoryCloud(
                ORIGINAL_HOST, ORIGINAL_HOST, Collections.singletonList(ORIGINAL_HOST)));
        final HttpsURLConnection discovery = enqueueCloudDiscoveryResponse(OTHER_HOST);

        assertCloudEndpointAccepted(OTHER_HOST);
        Mockito.verify(discovery).setRequestMethod("GET");
    }

    @Test
    public void cloudEndpoint_discoveryHttpError_reportsMetadataUnavailable() throws Exception {
        final HttpsURLConnection discovery = enqueueCloudDiscoveryHttpError();
        final HttpsURLConnection retry = enqueueCloudDiscoveryHttpError();
        final TestMicrosoftStsOAuth2Strategy strategy = createCloudEndpointStrategy(true);

        final Span span = Mockito.mock(Span.class, Mockito.CALLS_REAL_METHODS);
        final ClientException exception;
        try (final Scope scope = SpanExtension.makeCurrentSpan(span)) {
            exception = Assert.assertThrows(ClientException.class,
                    () -> strategy.createTokenRequest(createCloudEndpointRequest(false),
                            createCloudEndpointResponse(OTHER_HOST),
                            new BearerAuthenticationSchemeInternal()));
        }
        Assert.assertEquals(ClientException.IO_ERROR, exception.getErrorCode());
        Assert.assertEquals(ORIGINAL_ENDPOINT, strategy.getTokenEndpoint());
        Assert.assertEquals(0, HttpUrlConnectionFactory.getMockedConnectionCountInQueue());
        Mockito.verify(span).addEvent("CloudEndpointSelection", cloudOutcome("metadata_unavailable"));
        Mockito.verify(discovery).setRequestMethod("GET");
        Mockito.verify(retry).setRequestMethod("GET");
    }

    @Test
    public void cloudEndpoint_requestAware_defaultOn_works() throws Exception {
        final TestMicrosoftStsOAuth2Strategy strategy = createCloudEndpointStrategy(false);
        strategy.createTokenRequest(createCloudEndpointRequest(true),
                createCloudEndpointResponse(VALIDATED_HOST),
                new BearerAuthenticationSchemeInternal());
        Assert.assertEquals(ORIGINAL_ENDPOINT.replace(ORIGINAL_HOST, VALIDATED_HOST),
                strategy.getTokenEndpoint());
    }

    @Test
    public void cloudEndpoint_otherHost_defaultOn_rejectedBeforeMutation() throws Exception {
        assertCloudEndpointRejectedAfterDiscovery();
    }

    @Test
    public void cloudEndpoint_missingHost_defaultOn_usesOriginalEndpoint() throws Exception {
        final TestMicrosoftStsOAuth2Strategy strategy = createCloudEndpointStrategy(true);
        strategy.createTokenRequest(createCloudEndpointRequest(false),
                createCloudEndpointResponse(null), new BearerAuthenticationSchemeInternal());
        Assert.assertEquals(ORIGINAL_ENDPOINT, strategy.getTokenEndpoint());
    }

    @Test
    public void cloudEndpoint_multicloudDisabled_usesOriginalEndpoint() throws Exception {
        final TestMicrosoftStsOAuth2Strategy strategy = createCloudEndpointStrategy(false);
        strategy.createTokenRequest(createCloudEndpointRequest(false),
                createCloudEndpointResponse(OTHER_HOST), new BearerAuthenticationSchemeInternal());
        Assert.assertEquals(ORIGINAL_ENDPOINT, strategy.getTokenEndpoint());
    }

    private void assertCloudEndpointAccepted(final String host) throws Exception {
        final TestMicrosoftStsOAuth2Strategy strategy = createCloudEndpointStrategy(true);
        final MicrosoftStsAuthorizationRequest request = createCloudEndpointRequest(false);
        final MicrosoftStsTokenRequest tokenRequest = strategy.createTokenRequest(
                request, createCloudEndpointResponse(host), new BearerAuthenticationSchemeInternal());
        Assert.assertEquals(ORIGINAL_ENDPOINT.replace(ORIGINAL_HOST, host),
                strategy.getTokenEndpoint());
        Assert.assertEquals("test-code", tokenRequest.getCode());
        Assert.assertEquals(request.getPkceCodeVerifier(), tokenRequest.getCodeVerifier());
    }

    private void assertCloudEndpointRejectedAfterDiscovery() throws Exception {
        final HttpsURLConnection discovery = enqueueCloudDiscoveryResponse(VALIDATED_HOST);
        final TestMicrosoftStsOAuth2Strategy strategy = createCloudEndpointStrategy(true);
        final ClientException exception = Assert.assertThrows(ClientException.class,
                () -> strategy.createTokenRequest(createCloudEndpointRequest(false),
                        createCloudEndpointResponse(OTHER_HOST),
                        new BearerAuthenticationSchemeInternal()));
        Assert.assertEquals(ClientException.UNKNOWN_AUTHORITY, exception.getErrorCode());
        Assert.assertEquals(ORIGINAL_ENDPOINT, strategy.getTokenEndpoint());
        Assert.assertEquals(0, HttpUrlConnectionFactory.getMockedConnectionCountInQueue());
        Mockito.verify(discovery).setRequestMethod("GET");
        Mockito.verify(discovery, Mockito.never()).getOutputStream();
    }

    private TestMicrosoftStsOAuth2Strategy createCloudEndpointStrategy(
            final boolean multipleCloudsSupported) throws Exception {
        final MicrosoftStsOAuth2Configuration config = new MicrosoftStsOAuth2Configuration();
        config.setAuthorityUrl(new URL("https://login.microsoftonline.com/common"));
        config.setMultipleCloudsSupported(multipleCloudsSupported);
        final OAuth2StrategyParameters parameters = OAuth2StrategyParameters.builder()
                .platformComponents(MockPlatformComponentsFactory.getNonFunctionalBuilder().build())
                .usingOpenIdConfiguration(false)
                .build();
        final TestMicrosoftStsOAuth2Strategy strategy =
                new TestMicrosoftStsOAuth2Strategy(config, parameters);
        strategy.useTokenEndpoint(ORIGINAL_ENDPOINT);
        return strategy;
    }

    private MicrosoftStsAuthorizationRequest createCloudEndpointRequest(
            final boolean multipleCloudAware) throws Exception {
        return new MicrosoftStsAuthorizationRequest.Builder()
                .setAuthority(new URL("https://login.microsoftonline.com/common"))
                .setClientId("test-client")
                .setRedirectUri("msauth://test-app/test-signature")
                .setMultipleCloudAware(multipleCloudAware)
                .build();
    }

    private MicrosoftStsAuthorizationResponse createCloudEndpointResponse(final String host) {
        return new MicrosoftStsAuthorizationResponse("test-code", "test-state",
                host == null ? Collections.emptyMap() : Collections.singletonMap(
                        MicrosoftAuthorizationResponse.CLOUD_INSTANCE_HOST_NAME, host));
    }

    private void setCloudEndpointValidationEnabled(final boolean enabled) {
        final MockFlightsProvider provider = new MockFlightsProvider();
        provider.addFlight(CommonFlight.VALIDATE_CLOUD_TOKEN_ENDPOINT.getKey(),
                Boolean.toString(enabled));
        final MockFlightsManager manager = new MockFlightsManager();
        manager.setMockBrokerFlightsProvider(provider);
        CommonFlightsManager.INSTANCE.initializeCommonFlightsManager(manager);
    }

    private HttpsURLConnection enqueueCloudDiscoveryResponse(final String discoveredHost)
            throws Exception {
        final HttpsURLConnection connection = Mockito.mock(HttpsURLConnection.class);
        final String metadata = "{\"metadata\":[{\"preferred_network\":\""
                + discoveredHost + "\",\"preferred_cache\":\"" + discoveredHost
                + "\",\"aliases\":[\"" + discoveredHost + "\"]}]}";
        Mockito.when(connection.getResponseCode()).thenReturn(200);
        Mockito.when(connection.getInputStream()).thenReturn(
                new ByteArrayInputStream(metadata.getBytes(StandardCharsets.UTF_8)));
        HttpUrlConnectionFactory.addMockedConnection(connection);
        return connection;
    }

    private HttpsURLConnection enqueueCloudDiscoveryHttpError() throws Exception {
        final HttpsURLConnection connection = Mockito.mock(HttpsURLConnection.class);
        Mockito.when(connection.getResponseCode()).thenReturn(HttpURLConnection.HTTP_UNAVAILABLE);
        Mockito.when(connection.getErrorStream()).thenReturn(new ByteArrayInputStream(new byte[0]));
        HttpUrlConnectionFactory.addMockedConnection(connection);
        return connection;
    }

    private void resetCloudEndpointTestState() {
        CommonFlightsManager.INSTANCE.resetFlightsManager();
        AzureActiveDirectory.setEnvironment(Environment.PreProduction);
        AzureActiveDirectory.setEnvironment(Environment.Production);
        HttpUrlConnectionFactory.clearMockedConnectionQueue();
    }

    private Attributes cloudOutcome(final String outcome) {
        return Attributes.builder().put(AttributeName.operation_outcome.name(), outcome).build();
    }

    private static final class TestMicrosoftStsOAuth2Strategy extends MicrosoftStsOAuth2Strategy {
        private TestMicrosoftStsOAuth2Strategy(final MicrosoftStsOAuth2Configuration config,
                                              final OAuth2StrategyParameters parameters)
                throws ClientException {
            super(config, parameters);
        }

        @Override
        public String getTokenEndpoint() {
            return super.getTokenEndpoint();
        }

        private void useTokenEndpoint(final String endpoint) throws ClientException {
            setTokenEndpoint(endpoint);
        }
    }
}
