// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.authorities

import com.google.gson.Gson
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ServiceException
import com.microsoft.identity.common.java.providers.oauth2.OpenIdProviderConfiguration
import com.microsoft.identity.common.java.providers.oauth2.OpenIdProviderConfigurationClient
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.*
import java.net.URISyntaxException

/** Covers tenant alias resolution and validation at the metadata trust boundary. */
class AudienceMetadataContractTest {
    private val tenant = "9c644a65-086b-4bb5-8561-fd21918e85af"
    private val authority = "https://login.example.test/synthetic-tenant"

    @Test
    fun uuidTenantDoesNotConsultOpenIdMetadata() {
        Mockito.mockConstruction(OpenIdProviderConfigurationClient::class.java).use { clients ->
            assertEquals(tenant, AccountsInOneOrganization("https://login.example.test", tenant)
                .getTenantUuidForAlias(authority))
            assertTrue(clients.constructed().isEmpty())
        }
    }

    @Test
    fun aliasLoadsRequestedAuthorityAndExtractsIssuerTenant() {
        Mockito.mockConstruction(OpenIdProviderConfigurationClient::class.java) { client, _ ->
            whenever(client.loadOpenIdProviderConfigurationFromAuthority(authority))
                .thenReturn(configuration("https://issuer.example.test/$tenant/v2.0"))
        }.use { clients ->
            assertEquals(tenant, AccountsInOneOrganization("https://login.example.test", "alias.test")
                .getTenantUuidForAlias(authority))
            verify(clients.constructed().single()).loadOpenIdProviderConfigurationFromAuthority(authority)
        }
    }

    @Test
    fun metadataServiceFailureIsNotReplacedByAnAlias() {
        val failure = ServiceException("synthetic_metadata_failure", "metadata unavailable", null)
        Mockito.mockConstruction(OpenIdProviderConfigurationClient::class.java) { client, _ ->
            whenever(client.loadOpenIdProviderConfigurationFromAuthority(authority)).thenThrow(failure)
        }.use {
            assertSame(failure, assertThrows(ServiceException::class.java) {
                AccountsInOneOrganization("https://login.example.test", "alias.test")
                    .getTenantUuidForAlias(authority)
            })
        }
    }

    @Test
    fun issuerWithoutTenantPathIsRejected() {
        val failure = assertThrows(ClientException::class.java) {
            AzureActiveDirectoryAudience.getTenantIdFromOpenIdProviderConfiguration(
                configuration("https://issuer.example.test"))
        }
        assertTrue(failure.errorCode.contains("path to the tenant"))
    }

    @Test
    fun issuerWithAliasInsteadOfUuidIsRejected() {
        val failure = assertThrows(ClientException::class.java) {
            AzureActiveDirectoryAudience.getTenantIdFromOpenIdProviderConfiguration(
                configuration("https://issuer.example.test/common/v2.0"))
        }
        assertTrue(failure.errorCode.contains("UUID"))
    }

    @Test
    fun malformedIssuerPreservesUriSyntaxCause() {
        val failure = assertThrows(ClientException::class.java) {
            AzureActiveDirectoryAudience.getTenantIdFromOpenIdProviderConfiguration(
                configuration("https://invalid host/$tenant"))
        }
        assertEquals(ClientException.MALFORMED_URL, failure.errorCode)
        assertTrue(failure.cause is URISyntaxException)
    }

    @Test
    fun audienceAliasesAreCaseInsensitiveButCustomTenantIsPreserved() {
        val cloud = "https://login.example.test"
        assertTrue(AzureActiveDirectoryAudience.getAzureActiveDirectoryAudience(cloud, "OrGaNiZaTiOnS")
            is AnyOrganizationalAccount)
        assertTrue(AzureActiveDirectoryAudience.getAzureActiveDirectoryAudience(cloud, "CoNsUmErS")
            is AnyPersonalAccount)
        assertTrue(AzureActiveDirectoryAudience.getAzureActiveDirectoryAudience(cloud, "CoMmOn")
            is AllAccounts)
        val specific = AzureActiveDirectoryAudience.getAzureActiveDirectoryAudience(cloud, "Tenant.Example")
        assertTrue(specific is AccountsInOneOrganization)
        assertEquals("Tenant.Example", specific.tenantId)
        assertEquals(cloud, specific.cloudUrl)
        for (alias in listOf("COMMON", "Consumers", "organizations")) {
            assertTrue(AzureActiveDirectoryAudience.isHomeTenantAlias(alias))
        }
        assertFalse(AzureActiveDirectoryAudience.isHomeTenantAlias(tenant))
    }

    private fun configuration(issuerValue: String): OpenIdProviderConfiguration =
        Gson().fromJson("""{"issuer":"$issuerValue"}""", OpenIdProviderConfiguration::class.java)
}
