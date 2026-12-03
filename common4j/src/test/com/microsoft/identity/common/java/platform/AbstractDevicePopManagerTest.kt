// Copyright (c) Microsoft Corporation.
// All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.platform

import com.microsoft.identity.common.java.crypto.IDevicePopManager.Cipher
import com.microsoft.identity.common.java.crypto.IDevicePopManager.PublicKeyFormat
import com.microsoft.identity.common.java.crypto.IKeyStoreKeyManager
import com.microsoft.identity.common.java.crypto.SecureHardwareState
import com.microsoft.identity.common.java.crypto.SigningAlgorithm
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.util.TaskCompletedCallbackWithError
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jwt.SignedJWT
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.net.URL
import java.security.InvalidAlgorithmParameterException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.NoSuchAlgorithmException
import java.security.NoSuchProviderException
import java.security.UnrecoverableEntryException
import java.security.cert.Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Exercises PoP signing, encryption, key export, and keystore failure handling on the JVM. */
class AbstractDevicePopManagerTest {
    private val keyManager = mock<IKeyStoreKeyManager<KeyStore.PrivateKeyEntry>>()
    private lateinit var manager: TestDevicePopManager

    @Before
    fun setUp() {
        val certificate = mock<Certificate>()
        whenever(certificate.publicKey).thenReturn(keyPair.public)
        whenever(certificate.type).thenReturn("X.509")
        val entry = KeyStore.PrivateKeyEntry(keyPair.private, arrayOf(certificate))
        whenever(keyManager.entry).thenReturn(entry)
        whenever(keyManager.thumbprint).thenReturn(thumbprint.toByteArray(Charsets.UTF_8))
        manager = TestDevicePopManager(keyManager)
    }

    @Test
    fun signAndVerify_validSignatureSucceedsAndTamperedPayloadFails() {
        val signature = manager.sign(SigningAlgorithm.SHA_256_WITH_RSA, "payload")

        assertTrue(manager.verify(SigningAlgorithm.SHA_256_WITH_RSA, "payload", signature))
        assertFalse(manager.verify(SigningAlgorithm.SHA_256_WITH_RSA, "tampered", signature))
    }

    @Test
    fun signAndVerify_missingKeyIsReportedWithoutSuccessfulVerification() {
        whenever(keyManager.entry).thenReturn(null)

        assertClientError(ClientException.INVALID_KEY_MISSING) {
            manager.sign(SigningAlgorithm.SHA_256_WITH_RSA, byteArrayOf(1))
        }
        assertFalse(manager.verify(SigningAlgorithm.SHA_256_WITH_RSA, byteArrayOf(1), byteArrayOf(2)))
    }

    @Test
    fun encryptAndDecrypt_supportedCiphersRoundTripUnicode() {
        for (cipher in listOf(
            Cipher.RSA_ECB_PKCS1_PADDING,
            Cipher.RSA_ECB_OAEPWithSHA_256AndMGF1Padding
        )) {
            val plaintext = "payload \u00e9 \u4e2d"
            val encrypted = manager.encrypt(cipher, plaintext)

            assertNotEquals(plaintext, encrypted)
            assertEquals(plaintext, manager.decrypt(cipher, encrypted))
        }
    }

    @Test
    fun encrypt_oversizedPayloadReportsInvalidBlockSize() {
        assertClientError(ClientException.INVALID_BLOCK_SIZE) {
            manager.encrypt(Cipher.RSA_ECB_PKCS1_PADDING, ByteArray(300))
        }
    }

    @Test
    fun decrypt_ciphertextFromAnotherKeyReportsBadPadding() {
        val ciphertext = manager.encrypt(Cipher.RSA_ECB_PKCS1_PADDING, "payload")
        val otherKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val certificate = mock<Certificate>()
        whenever(certificate.publicKey).thenReturn(otherKey.public)
        whenever(certificate.type).thenReturn("X.509")
        val entry = KeyStore.PrivateKeyEntry(otherKey.private, arrayOf(certificate))
        whenever(keyManager.entry).thenReturn(entry)

        assertClientError(ClientException.BAD_PADDING) {
            manager.decrypt(Cipher.RSA_ECB_PKCS1_PADDING, ciphertext)
        }
    }

    @Test
    fun exportPublicKey_jwkContainsOnlyPublicMaterialAndMatchesSigningKey() {
        val exported = RSAKey.parse(manager.getPublicKey(PublicKeyFormat.JWK))

        assertEquals(keyPair.public, exported.toRSAPublicKey())
        assertFalse(exported.isPrivate)
        assertEquals(thumbprint, exported.computeThumbprint().toString())
    }

    @Test
    fun exportPublicKey_x509ContainsTheEncodedPublicKey() {
        val exported = manager.getPublicKey(PublicKeyFormat.X_509_SubjectPublicKeyInfo_ASN_1)

        assertArrayEquals(keyPair.public.encoded, Base64.getMimeDecoder().decode(exported))
    }

    @Test
    fun requestConfirmation_containsTheSigningKeyThumbprint() {
        val confirmation = manager.requestConfirmation
        val json = JSONObject(String(Base64.getUrlDecoder().decode(confirmation), Charsets.UTF_8))

        assertEquals(thumbprint, json.getString("kid"))
        assertEquals(1, json.length())
    }

    @Test
    fun mintSignedAccessToken_preservesRequestClaimsAndHasVerifiableSignature() {
        val token = manager.mintSignedAccessToken(
            "POST", 1234L, URL("https://example.com:8443/resource?not-signed=value"),
            "synthetic-access-token", "nonce-value", """{"custom":"claim"}"""
        )
        val jwt = SignedJWT.parse(token)
        val claims = jwt.jwtClaimsSet

        assertTrue(jwt.verify(RSASSAVerifier(keyPair.public as RSAPublicKey)))
        assertEquals(thumbprint, jwt.header.keyID)
        assertEquals("synthetic-access-token", claims.getStringClaim("at"))
        assertEquals(1234L, claims.getLongClaim("ts"))
        assertEquals("example.com:8443", claims.getStringClaim("u"))
        assertEquals("/resource", claims.getStringClaim("p"))
        assertEquals("POST", claims.getStringClaim("m"))
        assertEquals("nonce-value", claims.getStringClaim("nonce"))
        assertEquals("""{"custom":"claim"}""", claims.getStringClaim("client_claims"))
        val jwk = RSAKey.parse(
            AbstractDevicePopManager.GSON.toJson(claims.getJSONObjectClaim("cnf")["jwk"])
        )
        assertEquals(keyPair.public, jwk.toRSAPublicKey())
        assertFalse(jwk.isPrivate)
    }

    @Test
    fun mintSignedHttpRequest_omitsAbsentOptionalClaimsAndAccessToken() {
        val jwt = SignedJWT.parse(
            manager.mintSignedHttpRequest(null, 42L, URL("https://example.com"), null, "")
        )

        assertTrue(jwt.verify(RSASSAVerifier(keyPair.public as RSAPublicKey)))
        for (claim in listOf("at", "m", "p", "nonce", "client_claims")) {
            assertNull(claim, jwt.jwtClaimsSet.getClaim(claim))
        }
        assertEquals(42L, jwt.jwtClaimsSet.getLongClaim("ts"))
    }

    @Test
    fun mintSignedAccessToken_shortOverloadSignsWithoutClientClaims() {
        val jwt = SignedJWT.parse(
            manager.mintSignedAccessToken("GET", 42L, URL("https://example.com"), "synthetic", null)
        )

        assertTrue(jwt.verify(RSASSAVerifier(keyPair.public as RSAPublicKey)))
        assertEquals("synthetic", jwt.jwtClaimsSet.getStringClaim("at"))
        assertNull(jwt.jwtClaimsSet.getClaim("client_claims"))
    }

    @Test
    fun generateAsymmetricKey_returnsThumbprintForGeneratedKey() {
        assertEquals(thumbprint, manager.generateAsymmetricKey())
        assertEquals(2048, manager.requestedKeySize)
    }

    @Test
    fun generateAsymmetricKey_mapsGenerationFailuresAndPreservesCause() {
        val failures = listOf(
            UnsupportedOperationException("size") to ClientException.BAD_KEY_SIZE,
            NoSuchAlgorithmException("algorithm") to ClientException.NO_SUCH_ALGORITHM,
            NoSuchProviderException("provider") to ClientException.ANDROID_KEYSTORE_UNAVAILABLE,
            InvalidAlgorithmParameterException("parameters") to ClientException.INVALID_ALG,
            KeyStoreException("keystore") to ClientException.KEYSTORE_NOT_INITIALIZED
        )
        for ((failure, code) in failures) {
            manager.generationFailure = failure

            assertSame(failure, assertClientError(code) { manager.generateAsymmetricKey() }.cause)
        }
    }

    @Test
    fun generateAsymmetricKey_asyncCompletesWithThumbprintOrOriginalError() {
        val result = CompletableFuture<String>()
        manager.generateAsymmetricKey(callback(result))
        assertEquals(thumbprint, result.get(10, TimeUnit.SECONDS))

        manager.generationFailure = KeyStoreException("unavailable")
        val error = CompletableFuture<String>()
        manager.generateAsymmetricKey(callback(error))
        val failure = assertThrows(java.util.concurrent.ExecutionException::class.java) {
            error.get(10, TimeUnit.SECONDS)
        }
        assertEquals(ClientException.KEYSTORE_NOT_INITIALIZED, (failure.cause as ClientException).errorCode)
    }

    @Test
    fun keyStoreReadFailures_mapConsistentlyAcrossCryptoOperations() {
        val failures = listOf(
            KeyStoreException("keystore") to ClientException.KEYSTORE_NOT_INITIALIZED,
            NoSuchAlgorithmException("algorithm") to ClientException.NO_SUCH_ALGORITHM,
            UnrecoverableEntryException("entry") to ClientException.INVALID_PROTECTION_PARAMS
        )
        for ((failure, code) in failures) {
            whenever(keyManager.entry).thenThrow(failure)
            val operations = listOf<() -> Unit>(
                { manager.sign(SigningAlgorithm.SHA_256_WITH_RSA, "payload") },
                { manager.encrypt(Cipher.RSA_ECB_PKCS1_PADDING, byteArrayOf(1)) },
                { manager.decrypt(Cipher.RSA_ECB_PKCS1_PADDING, byteArrayOf(1)) },
                { manager.getPublicKey(PublicKeyFormat.JWK) },
                { manager.getPublicKey(PublicKeyFormat.X_509_SubjectPublicKeyInfo_ASN_1) },
                { manager.secureHardwareState },
                { manager.requestConfirmation },
                {
                    manager.mintSignedHttpRequest(
                        "GET", 42L, URL("https://example.com"), null, null
                    )
                }
            )
            for (operation in operations) {
                assertSame(failure, assertClientError(code, operation).cause)
            }
            assertFalse(manager.verify(SigningAlgorithm.SHA_256_WITH_RSA, "payload", "AA=="))
            assertSame(failure, manager.cleanupFailure)
            org.mockito.Mockito.reset(keyManager)
        }
    }

    private fun assertClientError(code: String, operation: () -> Unit): ClientException {
        val error = assertThrows(ClientException::class.java) { operation() }
        assertEquals(code, error.errorCode)
        return error
    }

    private fun callback(result: CompletableFuture<String>) =
        object : TaskCompletedCallbackWithError<String, ClientException> {
            override fun onTaskCompleted(value: String) {
                result.complete(value)
            }

            override fun onError(error: ClientException) {
                result.completeExceptionally(error)
            }
        }

    private class TestDevicePopManager(keyManager: IKeyStoreKeyManager<KeyStore.PrivateKeyEntry>) :
        AbstractDevicePopManager(keyManager) {
        var generationFailure: Exception? = null
        var cleanupFailure: Exception? = null
        var requestedKeySize: Int? = null

        override fun generateNewRsaKeyPair(keySize: Int): KeyPair {
            requestedKeySize = keySize
            generationFailure?.let { throw it }
            return keyPair
        }

        override fun getSecureHardwareState(kp: KeyPair) = SecureHardwareState.FALSE

        override fun performCleanupIfMintShrFails(e: Exception) {
            cleanupFailure = e
        }
    }

    private companion object {
        val keyPair: KeyPair by lazy {
            KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        }
        val thumbprint: String by lazy {
            RSAKey.Builder(keyPair.public as RSAPublicKey).build().computeThumbprint().toString()
        }
    }
}
