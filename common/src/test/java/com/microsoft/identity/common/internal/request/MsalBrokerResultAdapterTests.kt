//  Copyright (c) Microsoft Corporation.
//  All rights reserved.
//
//  This code is licensed under the MIT License.
//
//  Permission is hereby granted, free of charge, to any person obtaining a copy
//  of this software and associated documentation files(the "Software"), to deal
//  in the Software without restriction, including without limitation the rights
//  to use, copy, modify, merge, publish, distribute, sublicense, and / or sell
//  copies of the Software, and to permit persons to whom the Software is
//  furnished to do so, subject to the following conditions :
//
//  The above copyright notice and this permission notice shall be included in
//  all copies or substantial portions of the Software.
//
//  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
//  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
//  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
//  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
//  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
//  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
//  THE SOFTWARE.
package com.microsoft.identity.common.internal.request

import com.microsoft.identity.common.adal.internal.AuthenticationConstants
import com.microsoft.identity.common.internal.broker.BrokerResult
import com.microsoft.identity.common.internal.cache.ActiveBrokerCacheUpdater.Companion.ACTIVE_BROKER_PACKAGE_NAME_KEY
import com.microsoft.identity.common.internal.result.MsalBrokerResultAdapter
import com.microsoft.identity.common.internal.result.MsalBrokerResultAdapter.REMOVE_RT_FROM_AAD_RESULT_MSAL_PROTOCOL_VERSION
import com.microsoft.identity.common.internal.util.GzipUtil
import com.microsoft.identity.common.java.cache.CacheRecord
import com.microsoft.identity.common.java.cache.ICacheRecord
import com.microsoft.identity.common.java.commands.webapps.WebAppsAccountItem
import com.microsoft.identity.common.java.commands.webapps.WebAppsGetTokenSubOperationResponse
import com.microsoft.identity.common.java.dto.AadDeviceIdRecord
import com.microsoft.identity.common.java.dto.AccountRecord
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.UiRequiredException
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightConfig
import com.microsoft.identity.common.java.flighting.IFlightsManager
import com.microsoft.identity.common.java.flighting.IFlightsProvider
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.opentelemetry.DefaultOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.IOTelSpanFactory
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import com.microsoft.identity.common.java.opentelemetry.SpanName
import com.microsoft.identity.common.java.request.SdkType
import com.microsoft.identity.common.java.result.LocalAuthenticationResult
import com.microsoft.identity.common.java.telemetry.ClientDataInfo
import com.microsoft.identity.common.java.util.SchemaUtil
import com.microsoft.identity.internal.testutils.MockRecords
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.Context
import lombok.SneakyThrows
import org.json.JSONObject
import org.junit.After
import org.junit.Assert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MsalBrokerResultAdapterTests {

    @After
    fun tearDown() {
        CommonFlightsManager.resetFlightsManager()
        OTelUtility.setSpanFactory(DefaultOTelSpanFactory())
    }

    fun getInstance(): MsalBrokerResultAdapter {
        return MsalBrokerResultAdapter(true)
    }

    @Test
    fun testShouldRemoveRefreshToken_MSAResponse() {
        val mockCacheRecord = CacheRecord.builder()
                .account(MockRecords.getMockAccountRecord_MSA())
                .idToken(MockRecords.getMockIdTokenRecord_MSA())
                .accessToken(MockRecords.getMockAccessTokenRecord_MSA())
                .refreshToken(MockRecords.getMockRefreshTokenRecord_MSA())
                .build()

        val cacheRecords: MutableList<ICacheRecord> = ArrayList()
        cacheRecords.add(mockCacheRecord)

        val mockResult = LocalAuthenticationResult(
                mockCacheRecord,
                cacheRecords,
                SdkType.MSAL,
                true
        )

        // We'll return RT to older SDK
        val resultWithOlderSdk = getInstance().buildBrokerResultFromAuthenticationResult(
                mockResult,
                "15.0"
        )

        Assert.assertNotNull(resultWithOlderSdk.refreshToken)
        for(tenantProfile in resultWithOlderSdk.tenantProfileData) {
            Assert.assertNotNull(tenantProfile.refreshToken)
        }

        // With SDK >= 16, we would still return RT.
        val resultWithProtocolVer16 = getInstance().buildBrokerResultFromAuthenticationResult(
                mockResult,
                REMOVE_RT_FROM_AAD_RESULT_MSAL_PROTOCOL_VERSION
        )

        Assert.assertNotNull(resultWithProtocolVer16.refreshToken)
        for(tenantProfile in resultWithProtocolVer16.tenantProfileData) {
            Assert.assertNotNull(tenantProfile.refreshToken)
        }

        val resultWithNewerSdk = getInstance().buildBrokerResultFromAuthenticationResult(
                mockResult,
                "17.1234"
        )

        Assert.assertNotNull(resultWithNewerSdk.refreshToken)
        for(tenantProfile in resultWithNewerSdk.tenantProfileData) {
            Assert.assertNotNull(tenantProfile.refreshToken)
        }
    }

    @Test
    fun testShouldRemoveRefreshToken_AADResponse() {
        val mockCacheRecord = CacheRecord.builder()
                .account(MockRecords.getMockAccountRecord_AAD())
                .idToken(MockRecords.getMockIdTokenRecord_AAD())
                .accessToken(MockRecords.getMockAccessTokenRecord_AAD())
                .refreshToken(MockRecords.getMockRefreshTokenRecord_AAD())
                .build()

        val cacheRecords: MutableList<ICacheRecord> = ArrayList()
        cacheRecords.add(mockCacheRecord)

        val mockResult = LocalAuthenticationResult(
                mockCacheRecord,
                cacheRecords,
                SdkType.MSAL,
                true
        )

        // We'll still return RT to older SDK
        val resultWithOlderSdk = getInstance().buildBrokerResultFromAuthenticationResult(
                mockResult,
                "15.0"
        )

        Assert.assertNotNull(resultWithOlderSdk.refreshToken)
        for(tenantProfile in resultWithOlderSdk.tenantProfileData) {
            Assert.assertNotNull(tenantProfile.refreshToken)
        }

        // With SDK >= 16, we would NOT return RT.
        val resultWithProtocolVer16 = getInstance().buildBrokerResultFromAuthenticationResult(
                mockResult,
                REMOVE_RT_FROM_AAD_RESULT_MSAL_PROTOCOL_VERSION
        )

        Assert.assertNull(resultWithProtocolVer16.refreshToken)
        for(tenantProfile in resultWithProtocolVer16.tenantProfileData) {
            Assert.assertNull(tenantProfile.refreshToken)
        }

        val resultWithNewerSdk = getInstance().buildBrokerResultFromAuthenticationResult(
                mockResult,
                "17.1234"
        )

        Assert.assertNull(resultWithNewerSdk.refreshToken)
        for(tenantProfile in resultWithNewerSdk.tenantProfileData) {
            Assert.assertNull(tenantProfile.refreshToken)
        }
    }

    @Test
    fun testShouldRemoveRefreshToken_MSAPassthroughResponse() {
        val mockCacheRecord = CacheRecord.builder()
                .account(MockRecords.getMockAccountRecord_MSAPassthrough())
                .idToken(MockRecords.getMockIdTokenRecord_MSAPassthrough())
                .accessToken(MockRecords.getMockAccessTokenRecord_MSAPassthrough())
                .refreshToken(MockRecords.getMockRefreshTokenRecord_MSAPassthrough())
                .build()

        val cacheRecords: MutableList<ICacheRecord> = ArrayList()
        cacheRecords.add(mockCacheRecord)

        val mockResult = LocalAuthenticationResult(
                mockCacheRecord,
                cacheRecords,
                SdkType.MSAL,
                true
        )

        // We'll still return RT to older SDK
        val resultWithOlderSdk = getInstance().buildBrokerResultFromAuthenticationResult(
                mockResult,
                "15.0"
        )

        Assert.assertNotNull(resultWithOlderSdk.refreshToken)
        for(tenantProfile in resultWithOlderSdk.tenantProfileData) {
            Assert.assertNotNull(tenantProfile.refreshToken)
        }

        // With SDK >= 16, we would NOT return RT.
        // (Because MSA passthrough = AAD guest scenario)
        val resultWithProtocolVer16 = getInstance().buildBrokerResultFromAuthenticationResult(
                mockResult,
                REMOVE_RT_FROM_AAD_RESULT_MSAL_PROTOCOL_VERSION
        )

        Assert.assertNull(resultWithProtocolVer16.refreshToken)
        for(tenantProfile in resultWithProtocolVer16.tenantProfileData) {
            Assert.assertNull(tenantProfile.refreshToken)
        }

        val resultWithNewerSdk = getInstance().buildBrokerResultFromAuthenticationResult(
                mockResult,
                "17.1234"
        )

        Assert.assertNull(resultWithNewerSdk.refreshToken)
        for(tenantProfile in resultWithNewerSdk.tenantProfileData) {
            Assert.assertNull(tenantProfile.refreshToken)
        }
    }

    /**
     * Tests result for [MsalBrokerResultAdapter.resourceAccountRecordFromBundle]
     */
    fun testResourceAccountRecordFromBundle() {
        val mockHomeAccountId = "mockHomeAccountId"
        val mockNegotiatedBrokerVersion = "18.0"
        val mockAccountName = "mockAccountName"
        val mockAccountRecord = AccountRecord()
        mockAccountRecord.homeAccountId = mockHomeAccountId
        mockAccountRecord.username = mockAccountName
        val mockCacheRecord = CacheRecord.builder()
            .account(mockAccountRecord)
            .build()
        val resultAdapter = MsalBrokerResultAdapter()

        val resultBundle = resultAdapter.bundleFromAccounts(
            listOf<ICacheRecord>(mockCacheRecord),
            mockNegotiatedBrokerVersion
        )

        val resultCacheRecord = resultAdapter.resourceAccountRecordFromBundle(resultBundle)

        assertEquals(mockHomeAccountId, resultCacheRecord.account.homeAccountId)
        assertEquals(mockAccountName, resultCacheRecord.account.username)
    }

    fun testResourceAccountRecordFromBundle_NoAccountReturned() {
        val mockHomeAccountId = "mockHomeAccountId"
        val mockNegotiatedBrokerVersion = "18.0"
        val mockAccountName = "mockAccountName"
        val mockAccountRecord = AccountRecord()
        mockAccountRecord.homeAccountId = mockHomeAccountId
        mockAccountRecord.username = mockAccountName
        val resultAdapter = MsalBrokerResultAdapter()

        val resultBundle = resultAdapter.bundleFromAccounts(
            emptyList(),
            mockNegotiatedBrokerVersion
        )

        try {
            resultAdapter.resourceAccountRecordFromBundle(resultBundle)
            Assert.fail("Expected exception not thrown")
        } catch (e: ClientException) {
            // Expected exception
            assertEquals(ClientException.INVALID_BROKER_BUNDLE, e.errorCode)
        }
    }

    /**
     * Tests result for [MsalBrokerResultAdapter.resourceAccountRecordFromBundle]
     */
    @Test
    @SneakyThrows
    fun testResourceAccountRecordFromBundle_MoreThanOneAccount() {
        val mockHomeAccountId = "mockHomeAccountId"
        val mockNegotiatedBrokerVersion = "18.0"
        val mockAccountName = "mockAccountName"
        val mockAccountRecord = AccountRecord()
        mockAccountRecord.homeAccountId = mockHomeAccountId
        mockAccountRecord.username = mockAccountName
        val mockCacheRecord = CacheRecord.builder()
            .account(mockAccountRecord)
            .build()
        val resultAdapter = MsalBrokerResultAdapter()

        val resultBundle = resultAdapter.bundleFromAccounts(
            listOf<ICacheRecord>(mockCacheRecord, mockCacheRecord),
            mockNegotiatedBrokerVersion
        )

        try {
            resultAdapter.resourceAccountRecordFromBundle(resultBundle)
            Assert.fail("Expected exception not thrown")
        } catch (e: ClientException) {
            // Expected exception
            assertEquals(ClientException.INVALID_BROKER_BUNDLE, e.errorCode)
        }
    }

    @Test
    @SneakyThrows
    fun testAadDeviceIdRecordFromBundle() {
        val mockTenantId = "mockTenantId"
        val mockDeviceId = "mockDeviceId"
        val mockAadDeviceIdRecord = AadDeviceIdRecord(mockTenantId, mockDeviceId)
        val brokerResult = BrokerResult.Builder()
            .aadDeviceIdRecord(mockAadDeviceIdRecord)
            .success(true)
            .build()
        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromBrokerResult(brokerResult, "18.0")

        val aadDeviceRecord = resultAdapter.aadDeviceIdRecordFromBundle(resultBundle)

        assertEquals(mockTenantId, aadDeviceRecord.tenantId)
        assertEquals(mockDeviceId, aadDeviceRecord.deviceId)
    }

    @Test
    @SneakyThrows
    fun testAadDeviceIdRecordFromBundle_NoRegistration() {
        val mockException = ClientException(
            "no_such_device_registration",
            "The device registration record requested does not exist"
        )
        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromBaseException(mockException, null)

        try {
            resultAdapter.aadDeviceIdRecordFromBundle(resultBundle)
            Assert.fail("Expected exception not thrown")
        } catch (e: ClientException) {
            // Expected exception
            assertEquals(mockException.errorCode, e.errorCode)
        }
    }

    @Test
    @SneakyThrows
    fun testBundleFromBaseException_UiRequiredException() {
        val mockErrorCode = "invalid_grant"
        val mockErrorMessage = "invalid_grant"
        val mockUsername = "mock_username"

        val uiRequiredException = UiRequiredException(mockErrorCode, mockErrorMessage).apply {
            username = mockUsername
        }

        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromBaseException(uiRequiredException, null)

        assertEquals(false, resultBundle.getBoolean(AuthenticationConstants.Broker.BROKER_REQUEST_V2_SUCCESS))
        val brokerResult = resultAdapter.brokerResultFromBundle(resultBundle)

        assertEquals(mockErrorCode, brokerResult.errorCode)
        assertEquals(mockErrorMessage, brokerResult.errorMessage)
        assertEquals(mockUsername, brokerResult.userName)
        assertEquals(UiRequiredException.sName, brokerResult.exceptionType)

        val receivedException = resultAdapter.getBaseExceptionFromBundle(resultBundle) as UiRequiredException
        assertNotNull(receivedException)
        assertEquals(mockUsername, receivedException.username)
        assertEquals(mockErrorCode, receivedException.errorCode)
        assertEquals(mockErrorMessage, receivedException.message)
    }

    @Test
    @SneakyThrows
    fun testBundleFromBaseException_UiRequiredException_NoUsername() {
        val mockErrorCode = "invalid_grant"
        val mockErrorMessage = "invalid_grant"

        val uiRequiredException = UiRequiredException(mockErrorCode, mockErrorMessage)

        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromBaseException(uiRequiredException, null)

        assertEquals(false, resultBundle.getBoolean(AuthenticationConstants.Broker.BROKER_REQUEST_V2_SUCCESS))
        val brokerResult = resultAdapter.brokerResultFromBundle(resultBundle)

        assertEquals(mockErrorCode, brokerResult.errorCode)
        assertEquals(mockErrorMessage, brokerResult.errorMessage)
        assertNull(brokerResult.userName)
        assertEquals(UiRequiredException.sName, brokerResult.exceptionType)

        val receivedException = resultAdapter.getBaseExceptionFromBundle(resultBundle) as UiRequiredException
        assertNotNull(receivedException)
        assertNull(receivedException.username)
        assertEquals(mockErrorCode, receivedException.errorCode)
        assertEquals(mockErrorMessage, receivedException.message)
    }

    @Test
    fun testGetBrokerPerformanceMetricsFromBundle_WithValidTimestamps() {
        val mockRequestReceivedTimestamp = 123456789L
        val mockResponseGenerationTimestamp = 987654321L
        val resultAdapter = MsalBrokerResultAdapter()

        val resultBundle = android.os.Bundle().apply {
            putLong(
                com.microsoft.identity.common.java.AuthenticationConstants.Broker.BROKER_REQUEST_RECEIVED_TIMESTAMP,
                mockRequestReceivedTimestamp
            )
            putLong(
                com.microsoft.identity.common.java.AuthenticationConstants.Broker.BROKER_RESPONSE_GENERATION_TIMESTAMP,
                mockResponseGenerationTimestamp
            )
        }

        val metrics = resultAdapter.getBrokerPerformanceMetricsFromBundle(resultBundle)

        assertNotNull(metrics)

        // Validate timestamp values
        assertEquals(mockRequestReceivedTimestamp, metrics!!.brokerRequestReceivedTimestamp)
        assertEquals(mockResponseGenerationTimestamp, metrics.brokerResponseGenerationTimestamp)

        // Validate calculated broker handling time
        val expectedBrokerHandlingTime = mockResponseGenerationTimestamp - mockRequestReceivedTimestamp
        assertEquals(expectedBrokerHandlingTime, metrics.brokerHandlingTime)

        // Validate response latency (should be >= 0)
        assertNotNull(metrics.responseLatency)
        assertTrue(metrics.responseLatency >= 0)
    }

    @Test
    fun testGetBrokerPerformanceMetricsFromBundle_WithoutTimestamps() {
        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = android.os.Bundle() // Empty bundle, no timestamps
        val metrics = resultAdapter.getBrokerPerformanceMetricsFromBundle(resultBundle)
        assertNull(metrics)
    }

    @Test
    @SneakyThrows
    fun testGetBaseExceptionFromBundle_WithBrokerAppInfo() {
        val mockErrorCode = "test_error"
        val mockErrorMessage = "Test error message"
        val mockBrokerVersion = "1.2.3"
        val mockBrokerPackageName = "com.microsoft.broker"

        val clientException = ClientException(mockErrorCode, mockErrorMessage)
        val resultAdapter = MsalBrokerResultAdapter()

        val resultBundle = resultAdapter.bundleFromBaseException(clientException, null).apply {
            putString(AuthenticationConstants.Broker.BROKER_VERSION, mockBrokerVersion)
            putString(AuthenticationConstants.Broker.BROKER_PACKAGE_NAME, mockBrokerPackageName)
        }

        val receivedException = resultAdapter.getBaseExceptionFromBundle(resultBundle)

        assertNotNull(receivedException)
        assertEquals(mockErrorCode, receivedException.errorCode)
        assertEquals(mockErrorMessage, receivedException.message)
        assertEquals(mockBrokerVersion, receivedException.brokerAppVersion)
        assertEquals(mockBrokerPackageName, receivedException.brokerAppPackageName)
    }

    @Test
    @SneakyThrows
    fun testGetBaseExceptionFromBundle_PrefersActiveBrokerPackageName() {
        val activeBrokerPackageName = "com.microsoft.activebroker"
        val clientException = ClientException("test_error", "Test error message")
        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromBaseException(clientException, null).apply {
            putString(AuthenticationConstants.Broker.BROKER_PACKAGE_NAME, "com.microsoft.legacybroker")
            putString(ACTIVE_BROKER_PACKAGE_NAME_KEY, activeBrokerPackageName)
        }

        val receivedException = resultAdapter.getBaseExceptionFromBundle(resultBundle)

        assertEquals(activeBrokerPackageName, receivedException.brokerAppPackageName)
    }

    @Test
    @SneakyThrows
    fun testGetBaseExceptionFromBundle_FallsBackToBrokerPackageName() {
        val brokerPackageName = "com.microsoft.legacybroker"
        val clientException = ClientException("test_error", "Test error message").apply {
            powerOptimizationSettings = "UNKNOWN"
        }
        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromBaseException(clientException, null).apply {
            putString(AuthenticationConstants.Broker.BROKER_PACKAGE_NAME, brokerPackageName)
        }

        val receivedException = resultAdapter.getBaseExceptionFromBundle(resultBundle)

        assertEquals(brokerPackageName, receivedException.brokerAppPackageName)
    }

    @Test
    @SneakyThrows
    fun testGetBaseExceptionFromBundle_WithoutBrokerAppInfo() {
        val mockErrorCode = "test_error"
        val mockErrorMessage = "Test error message"

        val clientException = ClientException(mockErrorCode, mockErrorMessage)
        val resultAdapter = MsalBrokerResultAdapter()

        val resultBundle = resultAdapter.bundleFromBaseException(clientException, null)

        val receivedException = resultAdapter.getBaseExceptionFromBundle(resultBundle)

        assertNotNull(receivedException)
        assertEquals(mockErrorCode, receivedException.errorCode)
        assertEquals(mockErrorMessage, receivedException.message)
        assertNull(receivedException.brokerAppVersion)
        assertNull(receivedException.brokerAppPackageName)
    }

    // ==================== bundleFromAuthenticationResultForWebApps Tests ====================

    /**
     * Test that bundleFromAuthenticationResultForWebApps includes all required token fields
     */
    @Test
    @SneakyThrows
    fun testBundleFromAuthenticationResultForWebApps_ContainsAllRequiredFields() {
        val mockCacheRecord = CacheRecord.builder()
            .account(MockRecords.getMockAccountRecord_AAD())
            .idToken(MockRecords.getMockIdTokenRecord_AAD())
            .accessToken(MockRecords.getMockAccessTokenRecord_AAD())
            .refreshToken(MockRecords.getMockRefreshTokenRecord_AAD())
            .build()

        val cacheRecords: MutableList<ICacheRecord> = ArrayList()
        cacheRecords.add(mockCacheRecord)

        val mockResult = LocalAuthenticationResult(
            mockCacheRecord,
            cacheRecords,
            SdkType.MSAL,
            false
        )

        val resultAdapter = getInstance()
        val mockState = "field_validation_state"
        val protocolVersion = null // Use null to ensure no compression

        val resultBundle = resultAdapter.bundleFromAuthenticationResultForWebApps(
            mockResult,
            protocolVersion,
            mockState
        )

        assertNotNull(resultBundle)
        val resultString = resultBundle.getString(AuthenticationConstants.Broker.BROKER_WEB_APPS_SUCCESSFUL_RESULT)
        assertNotNull(resultString)

        // Verify the JSON contains expected fields
        assertTrue(resultString!!.contains(WebAppsGetTokenSubOperationResponse.FIELD_STATE))
        assertTrue(resultString.contains(WebAppsGetTokenSubOperationResponse.FIELD_EXPIRES_IN))
        assertTrue(resultString.contains(WebAppsGetTokenSubOperationResponse.FIELD_CLIENT_INFO))
        assertTrue(resultString.contains(WebAppsGetTokenSubOperationResponse.FIELD_ACCOUNT))
        assertTrue(resultString.contains(WebAppsGetTokenSubOperationResponse.FIELD_ID_TOKEN))
        assertTrue(resultString.contains(WebAppsGetTokenSubOperationResponse.FIELD_ACCESS_TOKEN))
        assertTrue(resultString.contains(WebAppsGetTokenSubOperationResponse.FIELD_SCOPES))
    }

    /**
     * Test that bundleFromAuthenticationResultForWebApps handles empty state string
     */
    @Test
    @SneakyThrows
    fun testBundleFromAuthenticationResultForWebApps_WithEmptyState_Success() {
        val mockCacheRecord = CacheRecord.builder()
            .account(MockRecords.getMockAccountRecord_AAD())
            .idToken(MockRecords.getMockIdTokenRecord_AAD())
            .accessToken(MockRecords.getMockAccessTokenRecord_AAD())
            .refreshToken(MockRecords.getMockRefreshTokenRecord_AAD())
            .build()

        val cacheRecords: MutableList<ICacheRecord> = ArrayList()
        cacheRecords.add(mockCacheRecord)

        val mockResult = LocalAuthenticationResult(
            mockCacheRecord,
            cacheRecords,
            SdkType.MSAL,
            false
        )

        val resultAdapter = getInstance()
        val protocolVersion = "10.0"

        val resultBundle = resultAdapter.bundleFromAuthenticationResultForWebApps(
            mockResult,
            protocolVersion,
            "" // empty state
        )

        assertNotNull(resultBundle)
        assertTrue(resultBundle.containsKey(AuthenticationConstants.Broker.BROKER_WEB_APPS_SUCCESSFUL_RESULT_COMPRESSED))
    }

    /**
     * Test that bundleFromAuthenticationResultForWebApps handles special characters in state
     */
    @Test
    @SneakyThrows
    fun testBundleFromAuthenticationResultForWebApps_WithSpecialCharactersInState_Success() {
        val mockCacheRecord = CacheRecord.builder()
            .account(MockRecords.getMockAccountRecord_AAD())
            .idToken(MockRecords.getMockIdTokenRecord_AAD())
            .accessToken(MockRecords.getMockAccessTokenRecord_AAD())
            .refreshToken(MockRecords.getMockRefreshTokenRecord_AAD())
            .build()

        val cacheRecords: MutableList<ICacheRecord> = ArrayList()
        cacheRecords.add(mockCacheRecord)

        val mockResult = LocalAuthenticationResult(
            mockCacheRecord,
            cacheRecords,
            SdkType.MSAL,
            false
        )

        val resultAdapter = getInstance()
        val mockState = "state_with_special_chars_!@#$%^&*()_+-={}[]|:;<>?,./"
        val protocolVersion = "10.0"

        val resultBundle = resultAdapter.bundleFromAuthenticationResultForWebApps(
            mockResult,
            protocolVersion,
            mockState
        )

        assertNotNull(resultBundle)
        assertTrue(resultBundle.containsKey(AuthenticationConstants.Broker.BROKER_WEB_APPS_SUCCESSFUL_RESULT_COMPRESSED))
    }

    /**
     * Test that bundleFromAuthenticationResultForWebApps handles username being ".MISSING_FROM_THE_TOKEN_RESPONSE"
     * In this case, username should be set to null in the WebAppsAccountItem
     * This scenario occurs during lookup mode requests where ESTS sets id token to "none"
     * and the username is not found in the cache
     */
    @Test
    @SneakyThrows
    fun testBundleFromAuthenticationResultForWebApps_WithMissingUsernameToken_SetsUsernameToNull() {
        // Create a custom account record with username set to the special "missing" value
        val accountRecordWithMissingUsername = AccountRecord()
        accountRecordWithMissingUsername.username = SchemaUtil.MISSING_FROM_THE_TOKEN_RESPONSE
        accountRecordWithMissingUsername.homeAccountId = "mock-home-account-id"
        accountRecordWithMissingUsername.localAccountId = "mock-local-account-id"
        accountRecordWithMissingUsername.clientInfo = "mock-client-info"
        accountRecordWithMissingUsername.environment = "login.microsoftonline.com"
        accountRecordWithMissingUsername.realm = "mock-tenant-id"

        val mockCacheRecord = CacheRecord.builder()
            .account(accountRecordWithMissingUsername)
            .idToken(MockRecords.getMockIdTokenRecord_AAD())
            .accessToken(MockRecords.getMockAccessTokenRecord_AAD())
            .refreshToken(MockRecords.getMockRefreshTokenRecord_AAD())
            .build()

        val cacheRecords: MutableList<ICacheRecord> = ArrayList()
        cacheRecords.add(mockCacheRecord)

        val mockResult = LocalAuthenticationResult(
            mockCacheRecord,
            cacheRecords,
            SdkType.MSAL,
            false
        )

        val resultAdapter = getInstance()
        val mockState = "lookup_mode_state"
        val protocolVersion = null // Use null to ensure no compression for easier inspection

        val resultBundle = resultAdapter.bundleFromAuthenticationResultForWebApps(
            mockResult,
            protocolVersion,
            mockState
        )

        assertNotNull(resultBundle)
        assertTrue(resultBundle.containsKey(AuthenticationConstants.Broker.BROKER_WEB_APPS_SUCCESSFUL_RESULT))

        val resultString = resultBundle.getString(AuthenticationConstants.Broker.BROKER_WEB_APPS_SUCCESSFUL_RESULT)
        assertNotNull(resultString)

        // Verify the JSON structure is valid and contains expected fields
        assertTrue(resultString!!.contains(WebAppsGetTokenSubOperationResponse.FIELD_STATE))
        assertTrue(resultString.contains(mockState))
        assertTrue(resultString.contains(WebAppsGetTokenSubOperationResponse.FIELD_ACCOUNT))
        assertTrue(resultString.contains(WebAppsAccountItem.FIELD_HOME_ACCOUNT_ID))

        // The username field in the account object should be null
        // We verify that the special MISSING_FROM_THE_TOKEN_RESPONSE value is NOT in the result
        Assert.assertFalse(
            "Username should be null/absent, not the MISSING_FROM_THE_TOKEN_RESPONSE value",
            resultString.contains(SchemaUtil.MISSING_FROM_THE_TOKEN_RESPONSE)
        )
    }

    // ==================== ClientDataInfo IPC round-trip tests (PR #3109) ====================

    private val clientDataRaw = "m|AADSTS50058|login_required|us|public"

    private fun newCacheRecord() = CacheRecord.builder()
        .account(MockRecords.getMockAccountRecord_AAD())
        .idToken(MockRecords.getMockIdTokenRecord_AAD())
        .accessToken(MockRecords.getMockAccessTokenRecord_AAD())
        .refreshToken(MockRecords.getMockRefreshTokenRecord_AAD())
        .build()

    @Test
    fun testClientDataInfo_RoundTripsThroughBrokerResult_OnSuccess() {
        val cacheRecord = newCacheRecord()
        val cacheRecords: MutableList<ICacheRecord> = arrayListOf(cacheRecord)
        val authResult = LocalAuthenticationResult(cacheRecord, cacheRecords, SdkType.MSAL, false)
        authResult.clientDataInfo = ClientDataInfo.fromPipeDelimited(clientDataRaw)

        val brokerResult = getInstance().buildBrokerResultFromAuthenticationResult(authResult, "16.0")
        assertEquals("Raw payload should be serialized into BrokerResult", clientDataRaw, brokerResult.clientDataInfoRaw)
    }

    @Test
    fun testClientDataInfo_NullOnLocalAuthResult_ResultsInNullOnBrokerResult() {
        val cacheRecord = newCacheRecord()
        val cacheRecords: MutableList<ICacheRecord> = arrayListOf(cacheRecord)
        val authResult = LocalAuthenticationResult(cacheRecord, cacheRecords, SdkType.MSAL, false)
        // No ClientDataInfo set

        val brokerResult = getInstance().buildBrokerResultFromAuthenticationResult(authResult, "16.0")
        assertNull(brokerResult.clientDataInfoRaw)
    }

    @Test
    fun testClientDataInfo_RoundTripsThroughBaseExceptionBundle() {
        val exception = ClientException("invalid_grant", "token failure")
        exception.clientDataInfo = ClientDataInfo.fromPipeDelimited(clientDataRaw)

        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromBaseException(exception, null)
        val brokerResult = resultAdapter.brokerResultFromBundle(resultBundle)
        assertEquals(clientDataRaw, brokerResult.clientDataInfoRaw)

        val received = resultAdapter.getBaseExceptionFromBundle(resultBundle)
        assertNotNull("ClientDataInfo should be reconstructed on the exception", received.clientDataInfo)
        assertEquals("AADSTS50058", received.clientDataInfo!!.error)
        assertEquals("login_required", received.clientDataInfo!!.subError)
        assertEquals(clientDataRaw, received.clientDataInfo!!.raw)
    }

    @Test
    fun testClientDataInfo_NullOnException_NotInBundle() {
        val exception = ClientException("invalid_grant", "token failure")
        // No ClientDataInfo set

        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromBaseException(exception, null)
        val received = resultAdapter.getBaseExceptionFromBundle(resultBundle)
        assertNull(received.clientDataInfo)
    }

    @Test
    fun testClientDataInfo_RoundTripsThroughGetAcquireTokenResultFromResultBundle() {
        val cacheRecord = newCacheRecord()
        val cacheRecords: MutableList<ICacheRecord> = arrayListOf(cacheRecord)
        val authResult = LocalAuthenticationResult(cacheRecord, cacheRecords, SdkType.MSAL, false)
        authResult.clientDataInfo = ClientDataInfo.fromPipeDelimited(clientDataRaw)

        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromAuthenticationResult(authResult, "16.0")

        val acquireTokenResult = resultAdapter.getAcquireTokenResultFromResultBundle(resultBundle)
        assertNotNull("ClientDataInfo should be present on AcquireTokenResult", acquireTokenResult.clientDataInfo)
        assertEquals("AADSTS50058", acquireTokenResult.clientDataInfo!!.error)
        assertEquals(clientDataRaw, acquireTokenResult.clientDataInfo!!.raw)
    }

    @Test
    fun testAcquireTokenResult_PrefersActiveBrokerPackageName() {
        val activeBrokerPackageName = "com.microsoft.activebroker"
        val cacheRecord = newCacheRecord()
        val cacheRecords: MutableList<ICacheRecord> = arrayListOf(cacheRecord)
        val authResult = LocalAuthenticationResult(
            cacheRecord,
            cacheRecords,
            SdkType.MSAL,
            false
        )
        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromAuthenticationResult(
            authResult,
            "16.0"
        ).apply {
            putString(AuthenticationConstants.Broker.BROKER_PACKAGE_NAME, "com.microsoft.legacybroker")
            putString(ACTIVE_BROKER_PACKAGE_NAME_KEY, activeBrokerPackageName)
        }

        val acquireTokenResult = resultAdapter.getAcquireTokenResultFromResultBundle(resultBundle)

        assertEquals(activeBrokerPackageName, acquireTokenResult.brokerAppPackageName)
    }

    @Test
    fun testPowerOptimizationSettings_RoundTripsOnSuccess() {
        val cacheRecord = newCacheRecord()
        val cacheRecords: MutableList<ICacheRecord> = arrayListOf(cacheRecord)
        val authResult = LocalAuthenticationResult(
            cacheRecord,
            cacheRecords,
            SdkType.MSAL,
            false
        )
        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromAuthenticationResult(
            authResult,
            null,
            "16.0",
            "NOT_EXEMPT"
        )

        val acquireTokenResult =
            resultAdapter.getAcquireTokenResultFromResultBundle(resultBundle)

        assertEquals("NOT_EXEMPT", acquireTokenResult.powerOptimizationSettings)
    }

    @Test
    fun testPowerOptimizationSettings_RoundTripsOnFailure() {
        val sourceException = ClientException("test_error", "Test error").apply {
            powerOptimizationSettings = "UNKNOWN"
        }
        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromBaseException(sourceException, "16.0")

        val receivedException = resultAdapter.getBaseExceptionFromBundle(resultBundle)

        assertEquals("UNKNOWN", receivedException.powerOptimizationSettings)
    }

    @Test
    fun testPowerOptimizationSettings_OmittedForLegacyResult() {
        val cacheRecord = newCacheRecord()
        val cacheRecords: MutableList<ICacheRecord> = arrayListOf(cacheRecord)
        val authResult = LocalAuthenticationResult(
            cacheRecord,
            cacheRecords,
            SdkType.MSAL,
            false
        )
        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromAuthenticationResult(authResult, "16.0")

        val acquireTokenResult =
            resultAdapter.getAcquireTokenResultFromResultBundle(resultBundle)

        assertNull(acquireTokenResult.powerOptimizationSettings)
    }

    @Test
    fun testOnboardingBlob_RoundTripsThroughBundle() {
        val blobJson = """{"schema_version":"1.0.0","session_correlation_id":"abc-123","onboarding_mode":"brokered","blocking_errors":["BROKER_INSTALLATION_TRIGGERED"]}"""
        val brokerResult = BrokerResult.Builder()
            .clientId("aClientId")
            .correlationId("987d8962-3f4d-4054-a852-ac0c4b6a602e")
            .onboardingBlob(blobJson)
            .build()

        val adapter = getInstance()
        val resultBundle = adapter.bundleFromBrokerResult(brokerResult, "10.0")
        val deserialized = adapter.brokerResultFromBundle(resultBundle)

        assertEquals(blobJson, deserialized.onboardingBlob)
    }

    @Test
    fun testOnboardingBlob_NotSet_DeserializesAsNull() {
        val brokerResult = BrokerResult.Builder()
            .clientId("aClientId")
            .correlationId("987d8962-3f4d-4054-a852-ac0c4b6a602e")
            .build()

        val adapter = getInstance()
        val resultBundle = adapter.bundleFromBrokerResult(brokerResult, "10.0")
        val deserialized = adapter.brokerResultFromBundle(resultBundle)

        assertNull(deserialized.onboardingBlob)
    }

    @Test
    fun testOnboardingBlob_RoundTripsThroughBaseExceptionBundle() {
        val blobJson = """{"schema_version":"1.0.0","session_correlation_id":"abc-123","onboarding_mode":"brokered","blocking_errors":["BROKER_INSTALLATION_TRIGGERED"]}"""
        val exception = ClientException("invalid_grant", "token failure")
        exception.onboardingBlob = blobJson

        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromBaseException(exception, null)
        val brokerResult = resultAdapter.brokerResultFromBundle(resultBundle)
        assertEquals(blobJson, brokerResult.onboardingBlob)

        val received = resultAdapter.getBaseExceptionFromBundle(resultBundle)
        assertEquals(
            "Onboarding blob should be reconstructed on the exception",
            blobJson,
            received.onboardingBlob
        )
    }

    @Test
    fun testOnboardingBlob_NullOnException_NotInBundle() {
        val exception = ClientException("invalid_grant", "token failure")
        // No onboarding blob set

        val resultAdapter = MsalBrokerResultAdapter()
        val resultBundle = resultAdapter.bundleFromBaseException(exception, null)
        val received = resultAdapter.getBaseExceptionFromBundle(resultBundle)
        assertNull(received.onboardingBlob)
    }

    @Test
    fun testOnboardingBlob_RoundTripsThroughAuthenticationResultBundle() {
        val blobJson = """{"schema_version":"1.0.0","session_correlation_id":"abc-123","onboarding_mode":"brokered","steps_list":[{"step_id":"TokenIssued","ts":"2026-05-18T00:00:00.000Z"}]}"""
        val cacheRecord = newCacheRecord()
        val cacheRecords: MutableList<ICacheRecord> = arrayListOf(cacheRecord)
        val authResult = LocalAuthenticationResult(cacheRecord, cacheRecords, SdkType.MSAL, false)

        val adapter = getInstance()
        val resultBundle = adapter.bundleFromAuthenticationResult(authResult, blobJson, "16.0")
        val deserialized = adapter.brokerResultFromBundle(resultBundle)

        assertEquals(blobJson, deserialized.onboardingBlob)
    }

    @Test
    fun testOnboardingBlob_NullOnAuthenticationResult_NotInBundle() {
        val cacheRecord = newCacheRecord()
        val cacheRecords: MutableList<ICacheRecord> = arrayListOf(cacheRecord)
        val authResult = LocalAuthenticationResult(cacheRecord, cacheRecords, SdkType.MSAL, false)

        val adapter = getInstance()
        val resultBundle = adapter.bundleFromAuthenticationResult(authResult, null, "16.0")
        val deserialized = adapter.brokerResultFromBundle(resultBundle)

        assertNull(deserialized.onboardingBlob)
    }

    // ==================== bundleFromAccounts refresh-token omission flight tests ====================

    private fun setOmitRefreshTokenFromAccountsBundleFlight(enabled: Boolean) {
        val provider = object : IFlightsProvider {
            override fun isFlightEnabled(flightConfig: IFlightConfig): Boolean =
                if (flightConfig === CommonFlight.OMIT_REFRESH_TOKEN_FROM_BROKER_ACCOUNTS_BUNDLE) {
                    enabled
                } else {
                    flightConfig.defaultValue as? Boolean ?: false
                }

            override fun getBooleanValue(flightConfig: IFlightConfig): Boolean = isFlightEnabled(flightConfig)
            override fun getIntValue(flightConfig: IFlightConfig): Int = flightConfig.defaultValue as Int
            override fun getDoubleValue(flightConfig: IFlightConfig): Double = flightConfig.defaultValue as Double
            override fun getStringValue(flightConfig: IFlightConfig): String = flightConfig.defaultValue as String
            override fun getJsonValue(flightConfig: IFlightConfig): JSONObject = flightConfig.defaultValue as JSONObject
        }
        val manager = object : IFlightsManager {
            override fun getFlightsProvider(): IFlightsProvider = provider
            override fun getFlightsProvider(waitForConfigsWithTimeoutInMs: Long): IFlightsProvider = provider
            override fun getFlightsProviderForTenant(tenantId: String): IFlightsProvider = provider
            override fun getFlightsProviderForTenant(tenantId: String, waitForConfigsWithTimeoutInMs: Long): IFlightsProvider = provider
        }
        CommonFlightsManager.initializeCommonFlightsManager(manager)
    }

    @Test
    fun testOmitRefreshTokenFromBrokerAccountsBundleFlight_DefaultIsTrue() {
        CommonFlightsManager.resetFlightsManager()
        assertEquals("OmitRefreshTokenFromBrokerAccountsBundle", CommonFlight.OMIT_REFRESH_TOKEN_FROM_BROKER_ACCOUNTS_BUNDLE.key)
        assertEquals(true, CommonFlight.OMIT_REFRESH_TOKEN_FROM_BROKER_ACCOUNTS_BUNDLE.defaultValue)
        assertTrue(
            CommonFlightsManager.getFlightsProvider()
                .isFlightEnabled(CommonFlight.OMIT_REFRESH_TOKEN_FROM_BROKER_ACCOUNTS_BUNDLE)
        )
    }

    @Test
    fun testBundleFromAccounts_FlightOff_PreservesLegacyRefreshTokenInBundle() {
        setOmitRefreshTokenFromAccountsBundleFlight(false)
        val msaIdToken = MockRecords.getMockIdTokenRecord_MSA().apply { secret = "MSA_ID_TOKEN_SECRET" }
        val msaRt = MockRecords.getMockRefreshTokenRecord_MSA().apply { secret = "MSA_REFRESH_TOKEN_SECRET" }
        val aadIdToken = MockRecords.getMockIdTokenRecord_AAD().apply { secret = "AAD_ID_TOKEN_SECRET" }
        val aadRt = MockRecords.getMockRefreshTokenRecord_AAD().apply { secret = "AAD_REFRESH_TOKEN_SECRET" }
        val msaRecord = CacheRecord.builder()
            .account(MockRecords.getMockAccountRecord_MSA())
            .idToken(msaIdToken)
            .refreshToken(msaRt)
            .build()
        val aadRecord = CacheRecord.builder()
            .account(MockRecords.getMockAccountRecord_AAD())
            .idToken(aadIdToken)
            .refreshToken(aadRt)
            .build()

        val adapter = MsalBrokerResultAdapter()

        // Uncompressed protocol version
        val uncompressedBundle = adapter.bundleFromAccounts(listOf(msaRecord, aadRecord), null)
        val uncompressedJson = uncompressedBundle.getString(AuthenticationConstants.Broker.BROKER_ACCOUNTS)
        assertNotNull(uncompressedJson)
        assertTrue(uncompressedJson!!.contains(msaRt.secret))
        assertTrue(uncompressedJson.contains(aadRt.secret))
        val roundTrippedUncompressed = adapter.getAccountsFromResultBundle(uncompressedBundle)
        assertEquals(2, roundTrippedUncompressed.size)
        assertNotNull(roundTrippedUncompressed[0].refreshToken)
        assertNotNull(roundTrippedUncompressed[1].refreshToken)

        // Compressed protocol version
        val compressedBundle = adapter.bundleFromAccounts(listOf(msaRecord, aadRecord), "18.0")
        val compressedBytes = compressedBundle.getByteArray(AuthenticationConstants.Broker.BROKER_ACCOUNTS_COMPRESSED)
        assertNotNull(compressedBytes)
        val decompressedJson = GzipUtil.decompressBytesToString(compressedBytes!!)
        assertTrue(decompressedJson.contains(msaRt.secret))
        assertTrue(decompressedJson.contains(aadRt.secret))
    }

    @Test
    fun testBundleFromAccounts_FlightOff_RecordWithoutRefreshTokenRoundTrips() {
        setOmitRefreshTokenFromAccountsBundleFlight(false)
        val accountRecord = MockRecords.getMockAccountRecord_AAD()
        val idTokenRecord = MockRecords.getMockIdTokenRecord_AAD()
        val recordWithoutRt = CacheRecord.builder()
            .account(accountRecord)
            .idToken(idTokenRecord)
            .build()

        val adapter = MsalBrokerResultAdapter()
        val bundle = adapter.bundleFromAccounts(listOf(recordWithoutRt), "18.0")
        val accounts = adapter.getAccountsFromResultBundle(bundle)

        assertEquals(1, accounts.size)
        assertEquals(accountRecord.homeAccountId, accounts[0].account.homeAccountId)
        assertEquals(idTokenRecord.secret, accounts[0].idToken.secret)
        assertNull(accounts[0].refreshToken)
    }

    @Test
    fun testBundleFromAccounts_FlightOn_OmitsRefreshTokenAcrossCompressedAndUncompressedBundles() {
        setOmitRefreshTokenFromAccountsBundleFlight(true)
        val msaRt = MockRecords.getMockRefreshTokenRecord_MSA().apply { secret = "MSA_REFRESH_TOKEN_SECRET" }
        val aadRt = MockRecords.getMockRefreshTokenRecord_AAD().apply { secret = "AAD_REFRESH_TOKEN_SECRET" }
        val msaAccount = MockRecords.getMockAccountRecord_MSA()
        val msaIdToken = MockRecords.getMockIdTokenRecord_MSA().apply { secret = "MSA_ID_TOKEN_SECRET" }
        val aadAccount = MockRecords.getMockAccountRecord_AAD()
        val aadIdToken = MockRecords.getMockIdTokenRecord_AAD().apply { secret = "AAD_ID_TOKEN_SECRET" }
        val msaRecord = CacheRecord.builder()
            .account(msaAccount)
            .idToken(msaIdToken)
            .refreshToken(msaRt)
            .build()
        val aadRecord = CacheRecord.builder()
            .account(aadAccount)
            .idToken(aadIdToken)
            .refreshToken(aadRt)
            .build()

        val adapter = MsalBrokerResultAdapter()

        // Uncompressed protocol version
        val uncompressedBundle = adapter.bundleFromAccounts(listOf(msaRecord, aadRecord), null)
        val uncompressedJson = uncompressedBundle.getString(AuthenticationConstants.Broker.BROKER_ACCOUNTS)
        assertNotNull(uncompressedJson)
        assertFalse(uncompressedJson!!.contains(msaRt.secret))
        assertFalse(uncompressedJson.contains(aadRt.secret))
        assertFalse(uncompressedJson.contains("mRefreshToken"))

        val roundTrippedUncompressed = adapter.getAccountsFromResultBundle(uncompressedBundle)
        assertEquals(2, roundTrippedUncompressed.size)
        assertEquals(msaAccount.homeAccountId, roundTrippedUncompressed[0].account.homeAccountId)
        assertEquals(msaIdToken.secret, roundTrippedUncompressed[0].idToken.secret)
        assertNull(roundTrippedUncompressed[0].refreshToken)
        assertEquals(aadAccount.homeAccountId, roundTrippedUncompressed[1].account.homeAccountId)
        assertEquals(aadIdToken.secret, roundTrippedUncompressed[1].idToken.secret)
        assertNull(roundTrippedUncompressed[1].refreshToken)

        // Compressed protocol version
        val compressedBundle = adapter.bundleFromAccounts(listOf(msaRecord, aadRecord), "18.0")
        val compressedBytes = compressedBundle.getByteArray(AuthenticationConstants.Broker.BROKER_ACCOUNTS_COMPRESSED)
        assertNotNull(compressedBytes)
        val decompressedJson = GzipUtil.decompressBytesToString(compressedBytes!!)
        assertFalse(decompressedJson.contains(msaRt.secret))
        assertFalse(decompressedJson.contains(aadRt.secret))
        assertFalse(decompressedJson.contains("mRefreshToken"))

        val roundTrippedCompressed = adapter.getAccountsFromResultBundle(compressedBundle)
        assertEquals(2, roundTrippedCompressed.size)
        assertNull(roundTrippedCompressed[0].refreshToken)
        assertNull(roundTrippedCompressed[1].refreshToken)
        assertEquals(msaAccount.homeAccountId, roundTrippedCompressed[0].account.homeAccountId)
        assertEquals(aadAccount.homeAccountId, roundTrippedCompressed[1].account.homeAccountId)
    }

    @Test
    fun testBundleFromAccounts_FlightOn_RecordWithoutRefreshTokenAndResourceAccountRoundTrip() {
        setOmitRefreshTokenFromAccountsBundleFlight(true)
        val accountRecord = MockRecords.getMockAccountRecord_AAD()
        val idTokenRecord = MockRecords.getMockIdTokenRecord_AAD()
        val recordWithoutRt = CacheRecord.builder()
            .account(accountRecord)
            .idToken(idTokenRecord)
            .build()

        val adapter = MsalBrokerResultAdapter()
        val bundle = adapter.bundleFromAccounts(listOf(recordWithoutRt), "18.0")

        val accounts = adapter.getAccountsFromResultBundle(bundle)
        assertEquals(1, accounts.size)
        assertEquals(accountRecord.homeAccountId, accounts[0].account.homeAccountId)
        assertEquals(idTokenRecord.secret, accounts[0].idToken.secret)
        assertNull(accounts[0].refreshToken)

        val resourceAccountRecord = adapter.resourceAccountRecordFromBundle(bundle)
        assertEquals(accountRecord.homeAccountId, resourceAccountRecord.account.homeAccountId)
        assertNull(resourceAccountRecord.refreshToken)
    }

    private class RecordingSpan(val name: String) : Span by Span.getInvalid() {
        val booleanAttributes = mutableMapOf<String, Boolean>()
        var recordedStatus: StatusCode? = null
        var recordedException: Throwable? = null
        var ended: Boolean = false

        override fun storeInContext(context: Context): Context = super.storeInContext(context)

        override fun setAttribute(key: String, value: Boolean): Span {
            booleanAttributes[key] = value
            return this
        }

        override fun setStatus(statusCode: StatusCode): Span {
            recordedStatus = statusCode
            return this
        }

        override fun setStatus(statusCode: StatusCode, description: String): Span {
            recordedStatus = statusCode
            return this
        }

        override fun recordException(exception: Throwable): Span {
            recordedException = exception
            return this
        }

        override fun end() {
            ended = true
        }
    }

    private class RecordingSpanFactory : IOTelSpanFactory {
        val createdSpans = mutableListOf<RecordingSpan>()

        override fun createSpan(name: String): Span =
            RecordingSpan(name).also { createdSpans.add(it) }

        override fun createSpan(name: String, callingPackageName: String): Span = createSpan(name)

        override fun createSpanFromParent(name: String, parentSpanContext: SpanContext?): Span =
            createSpan(name)

        override fun createSpanFromParent(
            name: String,
            parentSpanContext: SpanContext?,
            callingPackageName: String
        ): Span = createSpan(name)
    }

    @Test
    fun testBundleFromAccounts_EmitsDedicatedSpanWithFlightAndOmissionAttributes() {
        val spanFactory = RecordingSpanFactory()
        OTelUtility.setSpanFactory(spanFactory)
        val adapter = MsalBrokerResultAdapter()
        val recordWithRt = CacheRecord.builder()
            .account(MockRecords.getMockAccountRecord_AAD())
            .idToken(MockRecords.getMockIdTokenRecord_AAD())
            .refreshToken(MockRecords.getMockRefreshTokenRecord_AAD())
            .build()
        val recordWithoutRt = CacheRecord.builder()
            .account(MockRecords.getMockAccountRecord_AAD())
            .idToken(MockRecords.getMockIdTokenRecord_AAD())
            .build()

        // 1. Flight ON with RT present (no parent span installed)
        setOmitRefreshTokenFromAccountsBundleFlight(true)
        adapter.bundleFromAccounts(listOf(recordWithRt), "18.0")
        val onWithRtSpan = spanFactory.createdSpans.last()
        assertEquals(SpanName.BundleFromAccounts.name, onWithRtSpan.name)
        assertEquals(
            true,
            onWithRtSpan.booleanAttributes[
                AttributeName.omit_refresh_token_from_broker_accounts_bundle_flight_enabled.name
            ]
        )
        assertEquals(
            true,
            onWithRtSpan.booleanAttributes[
                AttributeName.refresh_token_omitted_from_broker_accounts_bundle.name
            ]
        )
        assertEquals(StatusCode.OK, onWithRtSpan.recordedStatus)
        assertTrue(onWithRtSpan.ended)

        // 2. Flight ON with no RT present
        adapter.bundleFromAccounts(listOf(recordWithoutRt), "18.0")
        val onWithoutRtSpan = spanFactory.createdSpans.last()
        assertEquals(
            true,
            onWithoutRtSpan.booleanAttributes[
                AttributeName.omit_refresh_token_from_broker_accounts_bundle_flight_enabled.name
            ]
        )
        assertEquals(
            false,
            onWithoutRtSpan.booleanAttributes[
                AttributeName.refresh_token_omitted_from_broker_accounts_bundle.name
            ]
        )
        assertEquals(StatusCode.OK, onWithoutRtSpan.recordedStatus)
        assertTrue(onWithoutRtSpan.ended)

        // 3. Flight OFF with RT present
        setOmitRefreshTokenFromAccountsBundleFlight(false)
        adapter.bundleFromAccounts(listOf(recordWithRt), "18.0")
        val offWithRtSpan = spanFactory.createdSpans.last()
        assertEquals(
            false,
            offWithRtSpan.booleanAttributes[
                AttributeName.omit_refresh_token_from_broker_accounts_bundle_flight_enabled.name
            ]
        )
        assertEquals(
            false,
            offWithRtSpan.booleanAttributes[
                AttributeName.refresh_token_omitted_from_broker_accounts_bundle.name
            ]
        )
        assertEquals(StatusCode.OK, offWithRtSpan.recordedStatus)
        assertTrue(offWithRtSpan.ended)
    }

    @Test
    fun testBundleFromAccounts_RecordsErrorStatusOnSerializationFailure() {
        val spanFactory = RecordingSpanFactory()
        OTelUtility.setSpanFactory(spanFactory)
        setOmitRefreshTokenFromAccountsBundleFlight(true)

        val failingList = object : java.util.AbstractList<ICacheRecord>() {
            override val size: Int = 1
            override fun get(index: Int): ICacheRecord =
                throw IllegalStateException("Simulated serialization failure")
        }

        val adapter = MsalBrokerResultAdapter()
        try {
            adapter.bundleFromAccounts(failingList, "18.0")
            Assert.fail("Expected IllegalStateException to be rethrown")
        } catch (expected: IllegalStateException) {
            assertEquals("Simulated serialization failure", expected.message)
        }

        val errorSpan = spanFactory.createdSpans.single()
        assertEquals(SpanName.BundleFromAccounts.name, errorSpan.name)
        assertEquals(
            true,
            errorSpan.booleanAttributes[
                AttributeName.omit_refresh_token_from_broker_accounts_bundle_flight_enabled.name
            ]
        )
        assertEquals(StatusCode.ERROR, errorSpan.recordedStatus)
        assertTrue(errorSpan.recordedException is IllegalStateException)
        assertTrue(errorSpan.ended)
    }

}