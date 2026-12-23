// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.internal.authapp

import android.content.Intent
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.webkit.WebView
import com.microsoft.identity.common.java.authapp.IAuthAppLocalAvailability
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference

/**
 * Common-owned local handle. Only this in-process Binder carries the value, and it is atomically
 * discarded before the first matching WebView handoff.
 */
internal class AuthAppLocalHeader(
    destination: String,
    value: String,
    private val attempt: AvailabilityAttempt?
) : Binder(), IAuthAppLocalAvailability {

    private data class Pending(val destination: String, val value: String)

    private val pending = AtomicReference(Pending(destination, value))

    override fun reportAttachFailed() {
        if (pending.getAndSet(null) != null) {
            attempt?.handoff(AvailabilityOutcome.HEADER_ATTACH_FAILED)
        }
    }

    override fun toString(): String = "AuthAppLocalHeader"

    companion object {
        private const val EXTRA_LOCAL_HANDLE = "com.microsoft.identity.common.authapp.LOCAL_AVAILABILITY"
        private const val HEADER_NAME = "x-ms-authapp-local"
        private const val MAX_HEADER_BYTES = 512
        private val HEADER_PREFIX_BYTES = "$HEADER_NAME: ".toByteArray(StandardCharsets.UTF_8).size

        /** Serializes distinct qualifying accounts and returns the valid-empty sentinel only for none. */
        fun serialize(accounts: Set<String>): AvailabilityResult {
            if (accounts.isEmpty()) return AvailabilityResult.Header("empty")

            val value = StringBuilder()
            for (account in accounts) {
                if (value.isNotEmpty()) value.append(", ")
                value.append('"').append(Uri.encode(account)).append('"')
                if (HEADER_PREFIX_BYTES + value.toString().toByteArray(StandardCharsets.UTF_8).size >
                    MAX_HEADER_BYTES
                ) return AvailabilityResult.Omitted(AvailabilityOutcome.OVERSIZED)
            }
            return AvailabilityResult.Header(value.toString())
        }

        /** Attaches only a Common-created local Binder handle, never its header value. */
        @JvmStatic
        fun attach(intent: Intent, availability: IAuthAppLocalAvailability): Boolean {
            if (availability !is AuthAppLocalHeader) return false
            return try {
                intent.putExtras(Bundle().apply { putBinder(EXTRA_LOCAL_HANDLE, availability) })
                true
            } catch (_: RuntimeException) {
                false
            }
        }

        /** Reads the local handle only from the initial activity arguments, not saved request data. */
        @JvmStatic
        fun from(state: Bundle): AuthAppLocalHeader? =
            state.getBinder(EXTRA_LOCAL_HANDLE) as? AuthAppLocalHeader

        /** Removes reserved-name copies from reusable headers without mutating caller-owned data. */
        @JvmStatic
        fun reusableHeaders(headers: HashMap<String, String>?): HashMap<String, String> {
            if (headers == null) return HashMap()
            if (headers.keys.none { it.equals(HEADER_NAME, ignoreCase = true) }) return headers
            return HashMap(headers).apply {
                keys.removeAll { it.equals(HEADER_NAME, ignoreCase = true) }
            }
        }

        /**
         * Uses the handle at most once, at the initial WebView load. The first call always discards
         * the pending value, even when the master switch is off, so a recreated activity can never
         * send it later. Later calls, a disabled master switch and failures load only the reusable
         * headers; only a destination mismatch or a failed handoff overwrites the recorded outcome.
         * After the handoff, WebView treats the header like the existing reusable headers: it keeps
         * them on same-origin redirects and on Back or reload of this entry, and drops them on
         * cross-origin redirects in WebView 88 and later, which eligibility requires.
         */
        @JvmStatic
        fun loadInitial(
            webView: WebView,
            destination: String,
            headers: HashMap<String, String>,
            handle: AuthAppLocalHeader?
        ) = loadInitial(webView, destination, headers, handle, AuthAppAvailabilityConsumer::isEnabled)

        internal fun loadInitial(
            webView: WebView,
            destination: String,
            headers: HashMap<String, String>,
            handle: AuthAppLocalHeader?,
            consumerEnabled: () -> Boolean
        ) {
            val safeHeaders = reusableHeaders(headers)
            val pendingHeader = handle?.pending?.getAndSet(null)
            if (handle == null || pendingHeader == null || !consumerEnabled()) {
                webView.loadUrl(destination, safeHeaders)
                return
            }
            if (pendingHeader.destination != destination) {
                handle.attempt?.handoff(AvailabilityOutcome.HEADER_ATTACH_FAILED)
                webView.loadUrl(destination, safeHeaders)
                return
            }

            val initialHeaders = HashMap(safeHeaders).apply {
                put(HEADER_NAME, pendingHeader.value)
            }
            try {
                webView.loadUrl(destination, initialHeaders)
                handle.attempt?.handoff(AvailabilityOutcome.HEADER_SENT)
            } catch (_: RuntimeException) {
                handle.attempt?.handoff(AvailabilityOutcome.HEADER_ATTACH_FAILED)
                webView.loadUrl(destination, safeHeaders)
            }
        }
    }
}
