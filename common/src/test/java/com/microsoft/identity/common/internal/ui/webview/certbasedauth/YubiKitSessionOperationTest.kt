// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.ui.webview.certbasedauth

import com.yubico.yubikit.core.smartcard.ApduException
import com.yubico.yubikit.piv.InvalidPinException
import com.yubico.yubikit.piv.PivSession
import com.yubico.yubikit.piv.Slot
import com.yubico.yubikit.piv.jca.PivPrivateKey
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** Covers card certificate enumeration, PIN validation, and provider-backed private-key selection. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.P])
class YubiKitSessionOperationTest {
    private val piv = mock<PivSession>()
    private val session = YubiKitSmartcardSession(piv)
    private val slots = listOf(Slot.AUTHENTICATION, Slot.SIGNATURE, Slot.KEY_MANAGEMENT, Slot.CARD_AUTH)

    @Test
    fun allFourAuthenticationSlotsAreReturnedInPickerOrder() {
        val certificates = slots.map { mock<X509Certificate>() }
        slots.zip(certificates).forEach { (slot, certificate) ->
            whenever(piv.getCertificate(slot)).thenReturn(certificate)
        }
        val details = session.certDetailsList.map { it as YubiKitCertDetails }
        assertEquals(slots, details.map { it.slot })
        assertEquals(certificates, details.map { it.certificate })
    }

    @Test
    fun emptySlotsAreSkippedWithoutDroppingLaterCertificates() {
        val missing = mock<ApduException>()
        whenever(missing.sw).thenReturn(0x6a82.toShort())
        val certificate = mock<X509Certificate>()
        slots.forEach { whenever(piv.getCertificate(it)).thenThrow(missing) }
        doReturn(certificate).whenever(piv).getCertificate(Slot.CARD_AUTH)
        val details = session.certDetailsList.single() as YubiKitCertDetails
        assertSame(certificate, details.certificate)
        assertEquals(Slot.CARD_AUTH, details.slot)
    }

    @Test
    fun unexpectedCardStatusIsPropagatedAndStopsEnumeration() {
        val failure = mock<ApduException>()
        whenever(failure.sw).thenReturn(0x6982.toShort())
        whenever(piv.getCertificate(Slot.AUTHENTICATION)).thenThrow(failure)
        assertSame(failure, assertThrows(ApduException::class.java) { session.certDetailsList })
        verify(piv, never()).getCertificate(Slot.SIGNATURE)
    }

    @Test
    fun disconnectedCardDoesNotReturnPartialCertificateList() {
        val failure = IOException("synthetic transport loss")
        whenever(piv.getCertificate(Slot.AUTHENTICATION)).thenThrow(failure)
        assertSame(failure, assertThrows(IOException::class.java) { session.certDetailsList })
    }

    @Test
    fun validPinIsSubmittedToCardWithoutChangingCharacters() {
        val pin = "synthetic-pin".toCharArray()
        val original = pin.copyOf()
        assertTrue(session.verifyPin(pin))
        verify(piv).verifyPin(same(pin))
        assertArrayEquals(original, pin)
    }

    @Test
    fun invalidPinReturnsFalseButTransportFailureStillPropagates() {
        val pin = "synthetic-pin".toCharArray()
        doThrow(mock<InvalidPinException>()).whenever(piv).verifyPin(pin)
        assertFalse(session.verifyPin(pin))
        val failure = IOException("synthetic transport failure")
        doThrow(failure).whenever(piv).verifyPin(pin)
        assertSame(failure, assertThrows(IOException::class.java) { session.verifyPin(pin) })
    }

    @Test
    fun foreignCertificateDetailsAreRejectedBeforeOpeningProviderKeyStore() {
        val failure = assertThrows(Exception::class.java) {
            session.getKeyForAuth(mock<ICertDetails>(), charArrayOf('1'))
        }
        assertEquals("certDetails is not of type YubiKitCertDetails.", failure.message)
    }

    @Test
    fun selectedSlotAndPinAreUsedToRetrievePivPrivateKey() {
        val store = mock<KeyStore>()
        val key = mock<PivPrivateKey>()
        val pin = charArrayOf('1', '2', '3')
        val details = YubiKitCertDetails(mock<X509Certificate>(), Slot.SIGNATURE)
        whenever(store.getKey(Slot.SIGNATURE.stringAlias, pin)).thenReturn(key)
        Mockito.mockStatic(KeyStore::class.java).use { stores ->
            stores.`when`<KeyStore> { KeyStore.getInstance(eq("YKPiv"), any<java.security.Provider>()) }
                .thenReturn(store)
            assertSame(key, session.getKeyForAuth(details, pin))
            verify(store).load(null)
            verify(store).getKey(Slot.SIGNATURE.stringAlias, pin)
        }
    }

    @Test
    fun unexpectedKeyTypeDoesNotEscapeAsAuthenticationKey() {
        val store = mock<KeyStore>()
        whenever(store.getKey(any(), any())).thenReturn(mock<PrivateKey>())
        Mockito.mockStatic(KeyStore::class.java).use { stores ->
            stores.`when`<KeyStore> { KeyStore.getInstance(eq("YKPiv"), any<java.security.Provider>()) }
                .thenReturn(store)
            val failure = assertThrows(Exception::class.java) {
                session.getKeyForAuth(YubiKitCertDetails(mock<X509Certificate>(), Slot.AUTHENTICATION), charArrayOf('1'))
            }
            assertTrue(requireNotNull(failure.message).contains("not of type PivPrivateKey"))
        }
    }
}
