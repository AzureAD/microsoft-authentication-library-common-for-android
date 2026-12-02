// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.request

import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.*
import com.microsoft.identity.common.internal.broker.BrokerRequest
import com.microsoft.identity.common.internal.util.GzipUtil
import com.microsoft.identity.common.java.authorities.AzureActiveDirectoryAuthority
import com.microsoft.identity.common.java.authscheme.BearerAuthenticationSchemeInternal
import com.microsoft.identity.common.java.commands.parameters.*
import com.microsoft.identity.common.java.dto.AccountRecord
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationErrorResponse
import com.microsoft.identity.common.java.providers.microsoft.microsoftsts.MicrosoftStsAuthorizationResult
import com.microsoft.identity.common.java.providers.oauth2.AuthorizationStatus
import com.microsoft.identity.common.java.request.SdkType
import com.microsoft.identity.common.java.util.ObjectMapper
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URL

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class MsalBrokerRequestAdapterSilentDeviceCodeTest {
    private val adapter = MsalBrokerRequestAdapter()
    private val components = mock<IPlatformComponents>()
    private val authority = mock<AzureActiveDirectoryAuthority>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val account = AccountRecord().apply {
        homeAccountId = "uid.utid"
        localAccountId = "object"
        username = "user@example.test"
        environment = "login.example.test"
    }

    @Before
    fun setUp() {
        whenever(authority.authorityURL).thenReturn(URL("https://login.example.test/tenant"))
        whenever(authority.isMultipleCloudsSupported).thenReturn(true)
    }

    @Test
    fun silentRequestPreservesAccountAuthorityAndNestedApplication() {
        val request = adapter.brokerRequestFromSilentOperationParameters(silent().toBuilder()
            .childClientId("child-client")
            .childRedirectUri("msauth://child/redirect")
            .build())
        assertEquals("https://login.example.test/tenant", request.authority)
        assertEquals("uid.utid", request.homeAccountId)
        assertEquals("object", request.localAccountId)
        assertEquals("user@example.test", request.userName)
        assertEquals("child-client", request.childClientId)
        assertEquals("msauth://child/redirect", request.childRedirectUri)
        assertTrue(request.isMultipleCloudsSupported)
    }

    @Test
    fun silentRequestPreservesClaimsRefreshAndCallerMetadata() {
        val request = adapter.brokerRequestFromSilentOperationParameters(silent())
        assertEquals(setOf("User.Read", "Mail.Read"), request.scope.split(" ").toSet())
        assertEquals("client", request.clientId)
        assertEquals("msauth://test/redirect", request.redirect)
        assertEquals("""{"id_token":{}}""", request.claims)
        assertTrue(request.isForceRefresh)
        assertEquals("correlation", request.correlationId)
        assertEquals("test.app", request.applicationName)
        assertEquals("1.2", request.applicationVersion)
        assertEquals("9.0", request.msalVersion)
        assertEquals(SdkType.MSAL, request.sdkType)
        assertEquals(BearerAuthenticationSchemeInternal.SCHEME_BEARER, request.authenticationScheme?.name)
    }

    @Test
    fun silentBundleUsesCallingUidAndLegacyJsonWithoutCompression() {
        val bundle = adapter.getRequestBundleForAcquireTokenSilent(context, silent(), "1.0")
        val decoded = decode(bundle)
        assertEquals("uid.utid", decoded.homeAccountId)
        assertEquals(context.applicationInfo.uid, bundle.getInt(CALLER_INFO_UID))
        assertEquals("1.0", bundle.getString(NEGOTIATED_BP_VERSION_KEY))
        assertEquals("6.0", bundle.getString(CLIENT_CONFIGURED_MINIMUM_BP_VERSION_KEY))
        assertNull(bundle.getByteArray(BROKER_REQUEST_V2_COMPRESSED))
    }

    @Test
    fun silentBundleUsesCompressedPayloadWhenNegotiated() {
        val bundle = adapter.getRequestBundleForAcquireTokenSilent(context, silent(), "19.0")
        assertNotNull(bundle.getByteArray(BROKER_REQUEST_V2_COMPRESSED))
        assertNull(bundle.getString(BROKER_REQUEST_V2))
        assertEquals("client", decode(bundle).clientId)
        assertEquals("uid.utid", decode(bundle).homeAccountId)
    }

    @Test
    fun deviceCodeRequestDoesNotInventAccountIdentity() {
        val request = adapter.brokerRequestFromDeviceCodeFlowCommandParameters(deviceCode())
        assertNull(request.homeAccountId)
        assertNull(request.localAccountId)
        assertEquals("client", request.clientId)
        assertEquals("User.Read", request.scope)
        assertEquals("https://login.example.test/tenant", request.authority)
        assertTrue(request.isMultipleCloudsSupported)
    }

    @Test
    fun deviceCodeAuthorizationBundleContainsUidAndRequiredVersion() {
        val bundle = adapter.getRequestBundleForDeviceCodeFlowAuthRequest(context, deviceCode(), "7.0")
        assertEquals(context.applicationInfo.uid, bundle.getInt(CALLER_INFO_UID))
        assertEquals("6.0", bundle.getString(CLIENT_CONFIGURED_MINIMUM_BP_VERSION_KEY))
        assertEquals("client", decode(bundle).clientId)
    }

    @Test
    fun deviceCodeTokenBundleCarriesAuthorizationResultAlongsideRequest() {
        val result = MicrosoftStsAuthorizationResult(
            AuthorizationStatus.FAIL,
            MicrosoftStsAuthorizationErrorResponse("authorization_pending", "synthetic pending")
        )
        val bundle = adapter.getRequestBundleForDeviceCodeFlowTokenRequest(
            context, deviceCode(), result, "7.0"
        )
        assertEquals(context.applicationInfo.uid, bundle.getInt(CALLER_INFO_UID))
        val decoded = ObjectMapper.deserializeJsonStringToObject(
            bundle.getString(BROKER_DCF_AUTH_RESULT), MicrosoftStsAuthorizationResult::class.java
        )
        assertEquals(AuthorizationStatus.FAIL, decoded.authorizationStatus)
        assertEquals("authorization_pending", decoded.authorizationErrorResponse.error)
        assertEquals("User.Read", decode(bundle).scope)
    }

    @Test
    fun getAccountsRequestIsNotRestrictedToAnEnvironmentOrTenant() {
        val bundle = adapter.getRequestBundleForGetAccounts(command(), "7.0")
        assertEquals("client", bundle.getString(ACCOUNT_CLIENTID_KEY))
        assertEquals("msauth://test/redirect", bundle.getString(ACCOUNT_REDIRECT))
        assertFalse(bundle.containsKey(ENVIRONMENT))
        assertFalse(bundle.containsKey(ACCOUNT_HOME_ACCOUNT_ID))
        assertEquals("6.0", bundle.getString(CLIENT_CONFIGURED_MINIMUM_BP_VERSION_KEY))
    }

    @Test
    fun removeAccountRequestIncludesExactAccountPartition() {
        val parameters = RemoveAccountCommandParameters.builder().platformComponents(components)
            .clientId("client").account(account).requiredBrokerProtocolVersion("6.0").build()
        val bundle = adapter.getRequestBundleForRemoveAccount(parameters, "7.0")
        assertEquals("client", bundle.getString(ACCOUNT_CLIENTID_KEY))
        assertEquals("login.example.test", bundle.getString(ENVIRONMENT))
        assertEquals("uid.utid", bundle.getString(ACCOUNT_HOME_ACCOUNT_ID))
        assertEquals("6.0", bundle.getString(CLIENT_CONFIGURED_MINIMUM_BP_VERSION_KEY))
    }

    @Test
    fun missingAccountRemovalDoesNotInventAccountPartition() {
        val parameters = RemoveAccountCommandParameters.builder().platformComponents(components).build()
        val bundle = adapter.getRequestBundleForRemoveAccount(parameters, "7.0")
        assertFalse(bundle.containsKey(ACCOUNT_CLIENTID_KEY))
        assertFalse(bundle.containsKey(ENVIRONMENT))
        assertFalse(bundle.containsKey(ACCOUNT_HOME_ACCOUNT_ID))
        assertEquals("7.0", bundle.getString(NEGOTIATED_BP_VERSION_KEY))
    }

    @Test
    fun sharedDeviceRemovalSendsProtocolRatherThanIndividualAccountPartition() {
        val parameters = RemoveAccountCommandParameters.builder().platformComponents(components)
            .account(account).requiredBrokerProtocolVersion("6.0").build()
        val bundle = adapter.getRequestBundleForRemoveAccountFromSharedDevice(parameters, "7.0")
        assertFalse(bundle.containsKey(ACCOUNT_HOME_ACCOUNT_ID))
        assertEquals("6.0", bundle.getString(CLIENT_CONFIGURED_MINIMUM_BP_VERSION_KEY))
        assertEquals("7.0", bundle.getString(NEGOTIATED_BP_VERSION_KEY))
    }

    @Test
    fun helloAdvertisesMaximumAndCallerMinimumIndependently() {
        val bundle = adapter.getRequestBundleForHello(command())
        assertEquals(CLIENT_MAX_PROTOCOL_VERSION, bundle.getString(CLIENT_ADVERTISED_MAXIMUM_BP_VERSION_KEY))
        assertEquals("6.0", bundle.getString(CLIENT_CONFIGURED_MINIMUM_BP_VERSION_KEY))
    }

    @Test
    fun unspecifiedMinimumIsOmittedFromHelloWireContract() {
        val bundle = adapter.getRequestBundleForHello(command().toBuilder()
            .requiredBrokerProtocolVersion("").build())
        assertFalse(bundle.containsKey(CLIENT_CONFIGURED_MINIMUM_BP_VERSION_KEY))
    }

    @Test
    fun allSsoTokensIncludesOptionalRoutingAndCorrelationWhenSupplied() {
        val parameters = AcquirePrtSsoTokenCommandParameters.builder().platformComponents(components)
            .requestAuthority("https://login.example.test/tenant")
            .ssoUrl("https://resource.example.test")
            .correlationId("correlation").requiredBrokerProtocolVersion("6.0").build()
        val bundle = adapter.getRequestBundleForAllSsoTokens(parameters, "7.0")
        assertEquals("https://login.example.test/tenant", bundle.getString(REQUEST_AUTHORITY))
        assertEquals("https://resource.example.test", bundle.getString(BROKER_SSO_URL_KEY))
        assertEquals("correlation", bundle.getString(ACCOUNT_CORRELATIONID))
        assertEquals("6.0", bundle.getString(CLIENT_CONFIGURED_MINIMUM_BP_VERSION_KEY))
    }

    @Test
    fun allSsoTokensOmitsAbsentOptionalRoutingFields() {
        val parameters = AcquirePrtSsoTokenCommandParameters.builder().platformComponents(components).build()
        val bundle = adapter.getRequestBundleForAllSsoTokens(parameters, "7.0")
        assertFalse(bundle.containsKey(REQUEST_AUTHORITY))
        assertFalse(bundle.containsKey(BROKER_SSO_URL_KEY))
        assertFalse(bundle.containsKey(ACCOUNT_CORRELATIONID))
    }

    private fun command() = CommandParameters.builder().platformComponents(components)
        .clientId("client").redirectUri("msauth://test/redirect")
        .requiredBrokerProtocolVersion("6.0").build()

    private fun silent() = SilentTokenCommandParameters.builder().platformComponents(components)
        .clientId("client").redirectUri("msauth://test/redirect").authority(authority)
        .account(account).scopes(linkedSetOf("User.Read", "Mail.Read"))
        .claimsRequestJson("""{"id_token":{}}""").forceRefresh(true)
        .correlationId("correlation").applicationName("test.app").applicationVersion("1.2")
        .sdkVersion("9.0").sdkType(SdkType.MSAL)
        .authenticationScheme(BearerAuthenticationSchemeInternal())
        .requiredBrokerProtocolVersion("6.0").build()

    private fun deviceCode() = DeviceCodeFlowCommandParameters.builder().platformComponents(components)
        .clientId("client").redirectUri("msauth://test/redirect").authority(authority)
        .correlationId("correlation").applicationName("test.app").applicationVersion("1.2")
        .sdkVersion("9.0").sdkType(SdkType.MSAL)
        .scopes(setOf("User.Read")).authenticationScheme(BearerAuthenticationSchemeInternal())
        .requiredBrokerProtocolVersion("6.0").build()

    private fun decode(bundle: Bundle): BrokerRequest {
        val compressed = bundle.getByteArray(BROKER_REQUEST_V2_COMPRESSED)
        val json = if (compressed == null) bundle.getString(BROKER_REQUEST_V2)
            else GzipUtil.decompressBytesToString(compressed)
        return AuthenticationSchemeTypeAdapter.getGsonInstance().fromJson(json, BrokerRequest::class.java)
    }
}
