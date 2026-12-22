// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.internal.authapp

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import androidx.webkit.WebViewCompat
import com.microsoft.identity.common.adal.internal.AuthenticationConstants.Broker.COMPANY_PORTAL_APP_PACKAGE_NAME
import com.microsoft.identity.common.internal.broker.BrokerData
import com.microsoft.identity.common.internal.broker.BrokerValidator
import com.microsoft.identity.common.internal.broker.IBrokerValidator
import com.microsoft.identity.common.java.authapp.AuthAppAvailabilityFlow
import com.microsoft.identity.common.java.authapp.AuthAppAvailabilityLaunch
import com.microsoft.identity.common.java.authapp.IAuthAppAvailabilityEvaluator
import com.microsoft.identity.common.java.authapp.IAuthAppLocalAvailability
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.providers.microsoft.azureactivedirectory.AzureActiveDirectoryCloud.PUBLIC_CLOUD_HOST
import com.microsoft.identity.common.java.ui.AuthorizationAgent
import io.opentelemetry.api.trace.Span
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * Android evaluator for the local Authenticator availability header.
 *
 * Launch owners call [evaluate] on a worker thread after the final request and flow decision are
 * known. This class never launches authorization and never modifies OAuth parameters.
 */
class AuthAppAvailabilityHelper internal constructor(
    private val context: Context,
    private val validator: IBrokerValidator,
    private val consumerEnabled: () -> Boolean,
    private val client: AndroidAuthAppAvailabilityClient,
    private val sdkInt: Int,
    private val clock: () -> Long,
    private val webViewVersionName: () -> String?
) : IAuthAppAvailabilityEvaluator {

    // BrokerValidator's default allow-list follows BrokerData's shared debug-trust setting.
    constructor(context: Context) : this(context, BrokerValidator(context))

    private constructor(context: Context, validator: IBrokerValidator) : this(
        context = context,
        validator = validator,
        consumerEnabled = AuthAppAvailabilityConsumer::isEnabled,
        client = AndroidAuthAppAvailabilityClient(context, validator),
        sdkInt = Build.VERSION.SDK_INT,
        clock = SystemClock::elapsedRealtime,
        webViewVersionName = { WebViewCompat.getCurrentWebViewPackage(context)?.versionName }
    )

    @Throws(ClientException::class)
    override fun evaluate(launch: AuthAppAvailabilityLaunch): IAuthAppLocalAvailability? {
        if (!isConsumerEnabled()) return null

        val startedAt = clock()
        val attempt = launch.interactiveSpan?.takeIf {
            launch.flow == AuthAppAvailabilityFlow.BROKERED
        }?.let(AvailabilityAttempt::begin)
        var outcome = AvailabilityOutcome.NOT_ELIGIBLE
        try {
            val check = eligibleDestination(launch)
            val destination = check.destination
            if (destination == null) {
                outcome = check.outcome
                return null
            }

            val cohort = attempt?.assignCohort(launch.flowEnabled)
            if (!launch.flowEnabled || cohort == AvailabilityAttempt.CONTROL) {
                outcome = AvailabilityOutcome.FLIGHT_OFF
                return null
            }

            // eligibleDestination() returns before this point when the injected sdkInt is below O.
            @SuppressLint("NewApi")
            val result = runBlocking { client.query(destination.upn) }
            return when (result) {
                is AvailabilityResult.Omitted -> {
                    outcome = result.outcome
                    null
                }
                is AvailabilityResult.Header -> {
                    outcome = AvailabilityOutcome.HEADER_READY
                    AuthAppLocalHeader(destination.url, result.value, attempt)
                }
            }
        } catch (e: InterruptedException) {
            outcome = AvailabilityOutcome.CANCELLED
            Thread.currentThread().interrupt()
            throw ClientException(ClientException.INTERRUPTED_OPERATION, "Authorization interrupted", e)
        } catch (e: CancellationException) {
            outcome = AvailabilityOutcome.CANCELLED
            throw e
        } finally {
            attempt?.finish(outcome, (clock() - startedAt).coerceAtLeast(0L))
        }
    }

    private fun isConsumerEnabled(): Boolean = try {
        consumerEnabled()
    } catch (_: RuntimeException) {
        false
    }

    private fun eligibleDestination(launch: AuthAppAvailabilityLaunch): DestinationCheck {
        if (sdkInt < Build.VERSION_CODES.O) {
            return DestinationCheck(null, AvailabilityOutcome.UNSUPPORTED)
        }
        if (Looper.myLooper() == Looper.getMainLooper() ||
            launch.authorizationAgent != AuthorizationAgent.WEBVIEW
        ) return DestinationCheck(null, AvailabilityOutcome.NOT_ELIGIBLE)
        if (!isWebViewSupported()) {
            return DestinationCheck(null, AvailabilityOutcome.UNSUPPORTED)
        }
        if (!isTrustedHost(launch)) {
            return DestinationCheck(null, AvailabilityOutcome.REJECTED)
        }

        val url = try {
            launch.request.authorizationRequestAsHttpRequest.toString()
        } catch (_: ClientException) {
            return DestinationCheck(null, AvailabilityOutcome.REJECTED)
        }
        val destination = AuthAppAvailabilityRequestValidator.parse(url)
            ?: return DestinationCheck(null, AvailabilityOutcome.REJECTED)
        return DestinationCheck(destination, AvailabilityOutcome.NOT_ELIGIBLE)
    }

    private fun isTrustedHost(launch: AuthAppAvailabilityLaunch): Boolean {
        val hostPackage = context.packageName
        val hostAllowed = when (launch.flow) {
            AuthAppAvailabilityFlow.BROKERED ->
                BrokerData.prodBrokers.any { it.packageName.equals(hostPackage, ignoreCase = true) }
            AuthAppAvailabilityFlow.COMPANY_PORTAL_LOCAL ->
                hostPackage.equals(COMPANY_PORTAL_APP_PACKAGE_NAME, ignoreCase = true) &&
                    launch.verifiedPackage.equals(hostPackage, ignoreCase = true)
        }
        if (!hostAllowed || !validator.isValidBrokerPackage(hostPackage)) return false
        return launch.flow != AuthAppAvailabilityFlow.BROKERED || launch.verifiedPackage.isNotBlank()
    }

    /**
     * WebView before Chromium 88 forwarded loadUrl() headers to cross-origin redirect targets,
     * so the header could reach a federation host. An unknown version is treated as unsupported.
     */
    private fun isWebViewSupported(): Boolean = try {
        val major = webViewVersionName()?.substringBefore('.')?.toIntOrNull()
        major != null && major >= MIN_WEBVIEW_MAJOR_VERSION
    } catch (_: RuntimeException) {
        false
    }

    private class DestinationCheck(val destination: AuthAppAvailabilityDestination?, val outcome: String)

    private companion object {
        const val MIN_WEBVIEW_MAJOR_VERSION = 88
    }
}

internal data class AuthAppAvailabilityDestination(val url: String, val upn: String?)

internal object AuthAppAvailabilityRequestValidator {
    private val authorizePath = Regex("/[^/]+/oauth2/(?:v2\\.0/)?authorize", RegexOption.IGNORE_CASE)

    fun parse(url: String): AuthAppAvailabilityDestination? {
        return try {
            val uri = URI(url)
            val host = uri.host
            if (!uri.isAbsolute ||
                !uri.scheme.equals("https", ignoreCase = true) ||
                host == null ||
                !host.equals(PUBLIC_CLOUD_HOST, ignoreCase = true) ||
                uri.userInfo != null ||
                uri.port !in setOf(-1, 443) ||
                uri.rawFragment != null ||
                uri.rawPath == null ||
                !authorizePath.matches(uri.rawPath)
            ) {
                null
            } else {
                val query = parseQuery(uri.rawQuery.orEmpty()) ?: return null
                AuthAppAvailabilityDestination(url, query.upn)
            }
        } catch (_: java.net.URISyntaxException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun parseQuery(query: String): ParsedAvailabilityQuery? {
        var hint: String? = null
        var loginHintSeen = false
        for (parameter in query.split('&')) {
            val rawKey = parameter.substringBefore('=')
            val rawValue = parameter.substringAfter('=', "")
            val key = decodeQueryComponent(rawKey)?.lowercase(Locale.ROOT) ?: return null
            val value = decodeQueryComponent(rawValue, preservePlus = key == "login_hint") ?: return null
            when (key) {
                "login_hint" -> {
                    if (loginHintSeen) return null
                    loginHintSeen = true
                    if (value.isNotEmpty()) {
                        hint = normalizeUpn(value) ?: return null
                    }
                }
                "prompt" -> if (value.split(Regex("\\s+")).any { it.equals("none", true) }) return null
            }
        }
        return ParsedAvailabilityQuery(hint)
    }

    private fun decodeQueryComponent(value: String, preservePlus: Boolean = false): String? = try {
        URLDecoder.decode(
            if (preservePlus) value.replace("+", "%2B") else value,
            Charsets.UTF_8.name()
        )
    } catch (_: IllegalArgumentException) {
        null
    }

    // Trim like Authenticator's provider so a padded hint still names its account;
    // a whitespace-only hint trims to empty and stays rejected.
    private fun normalizeUpn(rawValue: String): String? {
        val value = rawValue.trim()
        val at = value.indexOf('@')
        if (value.length !in 3..MAX_UPN_LENGTH ||
            at <= 0 ||
            at != value.lastIndexOf('@') ||
            at == value.lastIndex ||
            value.any { it.isWhitespace() || it.isISOControl() || it == '\uFFFD' }
        ) return null
        return value.lowercase(Locale.ROOT)
    }
}

private const val MAX_UPN_LENGTH = 320
private data class ParsedAvailabilityQuery(val upn: String?)
