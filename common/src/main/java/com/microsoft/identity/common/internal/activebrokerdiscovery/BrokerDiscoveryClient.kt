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
package com.microsoft.identity.common.internal.activebrokerdiscovery

import android.content.Context
import android.os.Bundle
import androidx.annotation.VisibleForTesting
import com.microsoft.identity.common.exception.BrokerCommunicationException
import com.microsoft.identity.common.internal.broker.BrokerData
import com.microsoft.identity.common.internal.broker.BrokerValidator
import com.microsoft.identity.common.internal.broker.PackageHelper
import com.microsoft.identity.common.internal.broker.ipc.BrokerOperationBundle
import com.microsoft.identity.common.internal.broker.ipc.ContentProviderStrategy
import com.microsoft.identity.common.internal.broker.ipc.IIpcStrategy
import com.microsoft.identity.common.internal.cache.IClientActiveBrokerCache
import com.microsoft.identity.common.java.exception.BaseException
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.ClientException.ONLY_SUPPORTS_ACCOUNT_MANAGER_ERROR_CODE
import com.microsoft.identity.common.java.exception.ErrorStrings
import com.microsoft.identity.common.java.flighting.CommonFlight
import com.microsoft.identity.common.java.flighting.CommonFlightsManager
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.logging.Logger
import com.microsoft.identity.common.java.opentelemetry.AttributeName
import com.microsoft.identity.common.java.opentelemetry.BrokerDiscoveryTelemetryConstants
import com.microsoft.identity.common.java.opentelemetry.OTelUtility
import com.microsoft.identity.common.java.opentelemetry.SpanExtension
import com.microsoft.identity.common.java.opentelemetry.SpanName
import io.opentelemetry.api.trace.StatusCode
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit


/**
 * A class for figuring out which Broker app the caller should communicate with.
 *
 * This class will try pinging each installed apps provided in [brokerCandidates], which will
 * essentially trigger Broker Discovery on that side (and subsequently returned result).
 *
 * If none of the installed app supports the Broker Discovery protocol, this class will fall back
 * to the legacy AccountManager method.
 *
 * @param brokerCandidates                  list of (Broker hosting) candidate apps to perform discovery with.
 * @param getActiveBrokerFromAccountManager a function which returns a validated [BrokerData]
 *                                          based on Android's AccountManager API
 * @param ipcStrategy                       An [IIpcStrategy] to aggregate data with.
 * @param cache                             A local cache for storing active broker discovery results.
 * @param isPackageInstalled                a function to determine if any given broker app is installed.
 * @param isValidBroker                     a function to determine if the installed broker app contains a matching signature hash.
 **/
class BrokerDiscoveryClient(private val brokerCandidates: Set<BrokerData>,
                            private val getActiveBrokerFromAccountManager: () -> BrokerData?,
                            private val ipcStrategy: IIpcStrategy,
                            private val cache: IClientActiveBrokerCache,
                            private val isPackageInstalled: (BrokerData) -> Boolean,
                            private val isValidBroker: (BrokerData) -> Boolean) : IBrokerDiscoveryClient {

    companion object {
        val TAG = BrokerDiscoveryClient::class.simpleName

        @OptIn(ExperimentalCoroutinesApi::class)
        val dispatcher = Dispatchers.IO.limitedParallelism(10)

        const val ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY = "ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY"
        const val ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY =
            "ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY"

        const val FORCE_TRIGGER_BROKER_DISCOVERY_BUNDLE_KEY =
            "FORCE_TRIGGER_BROKER_DISCOVERY_BUNDLE_KEY"
        const val FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_EXECUTED_BUNDLE_KEY =
            "FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_EXECUTED_BUNDLE_KEY"

        // the broker service is too old and doesn't support this API.
        const val FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_NOT_SUPPORTED =
            "OPERATION_NOT_SUPPORTED"

        // the broker service recognizes this API, but the feature is disabled (e.g. behind a flight).
        const val FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_DISABLED = "OPERATION_DISABLED"

        // the broker app you're communicating to is not installed.
        const val FORCE_TRIGGER_BROKER_DISCOVERY_PACKAGE_NOT_INSTALLED = "PACKAGE_NOT_INSTALLED"

        // the broker service you're communicating to is not a valid broker app. (e.g. not signed by proper keys)
        const val FORCE_TRIGGER_BROKER_DISCOVERY_NOT_VALID_BROKER = "NOT_VALID_BROKER"

        // Unexpected error.
        const val FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_UNEXPECTED_ERROR = "UNEXPECTED_ERROR"

        const val ERROR_BUNDLE_KEY = "ERROR_BUNDLE_KEY"

        const val BROKER_DISCOVERY_PROTOCOL_VERSION_BUNDLE_KEY =
            "BROKER_DISCOVERY_PROTOCOL_VERSION_BUNDLE_KEY"

        /**
         * Per-process Thread-safe, coroutine-safe Mutex of this class.
         * This is to prevent the IPC mechanism from being unnecessarily triggered due to race condition.
         *
         * The object here must be both coroutine-safe and thread-safe.
         **/
        private val classLevelLock = Mutex()

        internal data class ExtractedBrokerResult(
            val brokerData: BrokerData,
            val protocolVersion: String?
        )

        internal data class BrokerQueryResult(
            val brokerData: BrokerData?,
            val protocolVersion: String?,
            val candidateCount: Int
        )

        /**
         * Performs an IPC operation to get a result from the provided [brokerCandidates].
         *
         * @param brokerCandidates          the candidate(s) to query from.
         * @param ipcStrategy               the ipc mechanism to query with.
         * @param isPackageInstalled        a method which returns true if the provided [BrokerData] is installed.
         * @param isValidBroker             a method which returns true if the provided [BrokerData] has a valid signature.
         **/
        internal suspend fun queryFromBroker(
            brokerCandidates: Set<BrokerData>,
            ipcStrategy: IIpcStrategy,
            isPackageInstalled: (BrokerData) -> Boolean,
            isValidBroker: (BrokerData) -> Boolean
        ): BrokerData? {
            return queryFromBrokerWithMetadata(
                brokerCandidates = brokerCandidates,
                ipcStrategy = ipcStrategy,
                isPackageInstalled = isPackageInstalled,
                isValidBroker = isValidBroker,
                readProtocolVersion = false
            ).brokerData
        }

        /**
         * Performs an IPC operation to get a result and telemetry metadata from the provided [brokerCandidates].
         */
        internal suspend fun queryFromBrokerWithMetadata(
            brokerCandidates: Set<BrokerData>,
            ipcStrategy: IIpcStrategy,
            isPackageInstalled: (BrokerData) -> Boolean,
            isValidBroker: (BrokerData) -> Boolean,
            readProtocolVersion: Boolean,
            onCandidateCountResolved: ((Int) -> Unit)? = null
        ): BrokerQueryResult {
            return coroutineScope {
                val installedCandidates =
                    brokerCandidates.filter(isPackageInstalled).filter(isValidBroker)
                onCandidateCountResolved?.invoke(installedCandidates.size)
                val deferredResults = installedCandidates.map { candidate ->
                    async(dispatcher) {
                        return@async makeRequest(candidate, ipcStrategy, readProtocolVersion)
                    }
                }
                val firstResult = deferredResults.awaitAll().filterNotNull().firstOrNull()
                return@coroutineScope BrokerQueryResult(
                    brokerData = firstResult?.brokerData,
                    protocolVersion = firstResult?.protocolVersion,
                    candidateCount = installedCandidates.size
                )
            }
        }

        private fun makeRequest(
            candidate: BrokerData,
            ipcStrategy: IIpcStrategy,
            readProtocolVersion: Boolean
        ): ExtractedBrokerResult? {
            val methodTag = "$TAG:makeRequest"
            val operationBundle = BrokerOperationBundle(
                BrokerOperationBundle.Operation.BROKER_DISCOVERY_FROM_SDK,
                candidate.packageName,
                Bundle()
            )

            return try {
                val result = ipcStrategy.communicateToBroker(operationBundle)
                if (readProtocolVersion) {
                    extractResultWithProtocolVersion(
                        bundle = result,
                        forceTriggerDiscoveryFlow = false,
                        readProtocolVersion = true
                    )
                } else {
                    extractResult(result, forceTriggerDiscoveryFlow = false)?.let {
                        ExtractedBrokerResult(brokerData = it, protocolVersion = null)
                    }
                }
            } catch (t: Throwable) {
                if (t is BrokerCommunicationException &&
                    BrokerCommunicationException.Category.OPERATION_NOT_SUPPORTED_ON_SERVER_SIDE == t.category
                ) {
                    Logger.info(
                        methodTag,
                        "Tried broker discovery on ${candidate}. It doesn't support the IPC mechanism."
                    )
                } else if (t is ClientException && ONLY_SUPPORTS_ACCOUNT_MANAGER_ERROR_CODE == t.errorCode) {
                    Logger.info(
                        methodTag,
                        "Tried broker discovery on ${candidate}. " +
                                "The Broker side indicates that only AccountManager is supported."
                    )
                } else {
                    Logger.error(
                        methodTag,
                        "Tried broker discovery on ${candidate}, get an error", t
                    )
                }
                null
            }
        }

        /**
         * Extract the result returned via the IPC operation
         **/
        @Throws(NoSuchElementException::class)
        private fun extractResult(bundle: Bundle?,
                                  forceTriggerDiscoveryFlow: Boolean): BrokerData? {
            return extractResultWithProtocolVersion(
                bundle = bundle,
                forceTriggerDiscoveryFlow = forceTriggerDiscoveryFlow,
                readProtocolVersion = false
            )?.brokerData
        }

        @Throws(NoSuchElementException::class)
        private fun extractResultWithProtocolVersion(
            bundle: Bundle?,
            forceTriggerDiscoveryFlow: Boolean,
            readProtocolVersion: Boolean
        ): ExtractedBrokerResult? {
            if (bundle == null) {
                return null
            }

            val errorData = bundle.getSerializable(ERROR_BUNDLE_KEY)
            if (errorData != null) {
                throw errorData as Throwable
            }

            if (forceTriggerDiscoveryFlow &&
                !bundle.containsKey(FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_EXECUTED_BUNDLE_KEY)) {
                throw ClientException(
                    FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_NOT_SUPPORTED,
                    "Force Broker Discovery is not supported by the broker side. Please update the app."
                )
            }

            val pkgName = bundle.getString(ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY)
                ?: throw NoSuchElementException("ACTIVE_BROKER_PACKAGE_NAME_BUNDLE_KEY must not be null")

            val signatureHash =
                bundle.getString(ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY)
                    ?: throw NoSuchElementException("ACTIVE_BROKER_SIGNING_CERTIFICATE_THUMBPRINT_BUNDLE_KEY must not be null")

            val protocolVersion = if (readProtocolVersion) {
                val rawProtocolVersion = runCatching {
                    bundle.getString(BROKER_DISCOVERY_PROTOCOL_VERSION_BUNDLE_KEY)
                }.getOrNull()
                BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion(rawProtocolVersion)
            } else {
                null
            }

            return ExtractedBrokerResult(
                brokerData = BrokerData(pkgName, signatureHash),
                protocolVersion = protocolVersion
            )
        }
    }

    private class DiscoveryTelemetryRecorder(
        var protocolVersion: String = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_UNKNOWN,
        var candidateCount: Long = 0L
    )

    private fun isLatencyTelemetryEnabled(): Boolean {
        return runCatching {
            CommonFlightsManager.getFlightsProvider()
                .isFlightEnabled(CommonFlight.ENABLE_BROKER_DISCOVERY_LATENCY_TELEMETRY)
        }.getOrDefault(false)
    }

    private fun sanitizeTelemetryErrorCode(errorCode: String?): String? {
        return when (errorCode) {
            FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_NOT_SUPPORTED,
            FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_OPERATION_DISABLED,
            FORCE_TRIGGER_BROKER_DISCOVERY_PACKAGE_NOT_INSTALLED,
            FORCE_TRIGGER_BROKER_DISCOVERY_NOT_VALID_BROKER,
            FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_UNEXPECTED_ERROR,
            ONLY_SUPPORTS_ACCOUNT_MANAGER_ERROR_CODE,
            ClientException.ACCOUNT_MANAGER_FAILED,
            ErrorStrings.UNAUTHORIZED_CLIENT -> errorCode
            else -> null
        }
    }

    private fun <T> executeWithDiscoveryTelemetry(
        block: (DiscoveryTelemetryRecorder?) -> T
    ): T {
        if (!isLatencyTelemetryEnabled()) {
            return block(null)
        }

        val startNanos = System.nanoTime()
        val recorder = DiscoveryTelemetryRecorder()
        val span = runCatching {
            OTelUtility.createSpanFromParent(
                SpanName.BrokerDiscoveryClientDiscovery.name,
                SpanExtension.current().spanContext
            )
        }.getOrNull()

        try {
            val result = block(recorder)
            runCatching { span?.setStatus(StatusCode.OK) }
            return result
        } catch (t: Throwable) {
            runCatching { span?.setStatus(StatusCode.ERROR) }
            if (t is BaseException) {
                val sanitizedErrorCode = sanitizeTelemetryErrorCode(t.errorCode)
                if (sanitizedErrorCode != null) {
                    runCatching {
                        span?.setAttribute(AttributeName.error_code.name, sanitizedErrorCode)
                    }
                }
            }
            throw t
        } finally {
            span?.let {
                runCatching {
                    val durationMs = TimeUnit.NANOSECONDS.toMillis(
                        System.nanoTime() - startNanos
                    ).coerceAtLeast(0L)
                    it.setAttribute(
                        AttributeName.broker_discovery_protocol_version.name,
                        BrokerDiscoveryTelemetryConstants.sanitizeProtocolVersion(recorder.protocolVersion)
                    )
                    it.setAttribute(
                        AttributeName.broker_discovery_candidate_count.name,
                        recorder.candidateCount
                    )
                    it.setAttribute(
                        AttributeName.broker_discovery_total_duration_ms.name,
                        durationMs
                    )
                }
                runCatching { it.end() }
            }
        }
    }

    data class CachedBrokerData (
        val brokerData: BrokerData?
    )

    /**
     * In-memory cache for the active broker data.
     * There are 3 possible states:
     * 1. null: the cache hasn't been initialized (needs to read from storage or query from broker first).
     * 2. CachedBrokerData with null brokerData: no active broker found.
     * 3. CachedBrokerData with non-null brokerData: found an active broker.
     **/
    @Volatile
    @VisibleForTesting
    var cachedData: CachedBrokerData? = null

    constructor(context: Context,
                components: IPlatformComponents,
                cache: IClientActiveBrokerCache) : this(
        brokerCandidates = BrokerData.getKnownBrokerApps(),
        getActiveBrokerFromAccountManager = {
            AccountManagerBrokerDiscoveryUtil(context).getActiveBrokerFromAccountManager()
        },
        ipcStrategy = ContentProviderStrategy(context, components),
        cache = cache,
        isPackageInstalled = { brokerData ->
            PackageHelper(context).isPackageInstalledAndEnabled(brokerData.packageName)
        },
        isValidBroker = { brokerData ->
            BrokerValidator(context).isSignedByKnownKeys(brokerData)
        })

    @kotlin.jvm.Throws(ClientException::class)
    override fun forceBrokerRediscovery(brokerCandidate: BrokerData): BrokerData {
        val methodTag = "$TAG:forceBrokerRediscovery"
        return executeWithDiscoveryTelemetry { recorder ->
            runBlocking {
                classLevelLock.withLock {
                    try {
                        if (!isPackageInstalled(brokerCandidate)) {
                            throw ClientException(
                                FORCE_TRIGGER_BROKER_DISCOVERY_PACKAGE_NOT_INSTALLED,
                                "${brokerCandidate.packageName} is not installed."
                            )
                        }

                        if (!isValidBroker(brokerCandidate)) {
                            throw ClientException(
                                FORCE_TRIGGER_BROKER_DISCOVERY_NOT_VALID_BROKER,
                                "${brokerCandidate.packageName} is not signed with valid key."
                            )
                        }

                        recorder?.candidateCount = 1L

                        val operationBundle = BrokerOperationBundle(
                            BrokerOperationBundle.Operation.BROKER_DISCOVERY_FROM_SDK,
                            brokerCandidate.packageName,
                            Bundle().apply {
                                putBoolean(FORCE_TRIGGER_BROKER_DISCOVERY_BUNDLE_KEY, true)
                            }
                        )

                        val bundleResult = ipcStrategy.communicateToBroker(operationBundle)
                        val extracted = extractResultWithProtocolVersion(
                            bundle = bundleResult,
                            forceTriggerDiscoveryFlow = true,
                            readProtocolVersion = recorder != null
                        ) ?: throw ClientException(
                            FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_UNEXPECTED_ERROR,
                            "Result bundle should not be null."
                        )
                        cache.setCachedActiveBroker(extracted.brokerData)
                        recorder?.protocolVersion =
                            extracted.protocolVersion ?: BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_UNKNOWN
                        return@runBlocking extracted.brokerData
                    } catch (c: ClientException) {
                        if (ONLY_SUPPORTS_ACCOUNT_MANAGER_ERROR_CODE == c.errorCode) {
                            recorder?.protocolVersion = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_V0
                        }
                        Logger.error(methodTag, "forceBrokerRediscovery Failed.", c)
                        throw c
                    } catch (t: Throwable) {
                        Logger.error(methodTag, "forceBrokerRediscovery Failed with unknown error.", t)
                        throw ClientException(
                            FORCE_TRIGGER_BROKER_DISCOVERY_RESULT_UNEXPECTED_ERROR,
                            "Unexpected result: ${t.message}",
                            t
                        )
                    }
                }
            }
        }
    }

    override fun getActiveBrokerWithInMemoryCache(telemetryCallback: IBrokerDiscoveryClientTelemetryCallback?): BrokerData? {
        return executeWithDiscoveryTelemetry { recorder ->
            cachedData?.let {
                if (it.brokerData == null) {
                    recorder?.protocolVersion = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_CACHE
                    return@executeWithDiscoveryTelemetry null
                }
                if (validateInMemoryCacheValue(it.brokerData, telemetryCallback)) {
                    recorder?.protocolVersion = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_CACHE
                    return@executeWithDiscoveryTelemetry it.brokerData
                }

                // Even if the value is not valid, we don't modify (invalidate) the class variable here since we're not in the lock.
                // The variable will be updated in the block below.
            }

            runBlocking {
                val timeStartAcquiringLock = System.nanoTime()
                classLevelLock.withLock {
                    telemetryCallback?.onLockAcquired(System.nanoTime() - timeStartAcquiringLock)

                    // just in case the value is already populated while waiting for the lock.
                    cachedData?.let {
                        if (it.brokerData == null) {
                            recorder?.protocolVersion = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_CACHE
                            return@runBlocking null
                        }
                        if (validateInMemoryCacheValue(it.brokerData, telemetryCallback)) {
                            recorder?.protocolVersion = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_CACHE
                            return@runBlocking it.brokerData
                        }
                    }

                    val brokerData = getActiveBrokerAsync(
                        shouldSkipCache = false,
                        telemetryCallback = telemetryCallback,
                        recorder = recorder
                    )
                    cachedData = CachedBrokerData(brokerData)
                    return@runBlocking brokerData
                }
            }
        }
    }

    /**
     * Make sure the [BrokerData] that stays in the memory cache (if any) is valid.
     **/
    private fun validateInMemoryCacheValue(
        data: BrokerData,
        telemetryCallback: IBrokerDiscoveryClientTelemetryCallback?,
    ): Boolean {
        val timeStartIsValidBroker = System.nanoTime()
        val isValidBroker = isValidBroker(data)
        telemetryCallback?.onFinishCheckingIfValidBroker(System.nanoTime() - timeStartIsValidBroker)
        return isValidBroker
    }

    override fun getActiveBroker(shouldSkipCache: Boolean): BrokerData? {
        return executeWithDiscoveryTelemetry { recorder ->
            runBlocking {
                classLevelLock.withLock {
                    return@runBlocking getActiveBrokerAsync(shouldSkipCache, null, recorder)
                }
            }
        }
    }

    override fun getActiveBroker(
        shouldSkipCache: Boolean,
        telemetryCallback: IBrokerDiscoveryClientTelemetryCallback
    ): BrokerData? {
        return executeWithDiscoveryTelemetry { recorder ->
            runBlocking {
                val timeStartAcquiringLock = System.nanoTime()
                classLevelLock.withLock {
                    telemetryCallback.onLockAcquired(System.nanoTime() - timeStartAcquiringLock)
                    return@runBlocking getActiveBrokerAsync(shouldSkipCache, telemetryCallback, recorder)
                }
            }
        }
    }

    private suspend fun getActiveBrokerAsync(
        shouldSkipCache: Boolean,
        telemetryCallback: IBrokerDiscoveryClientTelemetryCallback?,
        recorder: DiscoveryTelemetryRecorder?
    ): BrokerData? {
        val methodTag = "$TAG:getActiveBrokerAsync"
        if (!shouldSkipCache) {
            if (cache.shouldUseAccountManager()) {
                telemetryCallback?.onUseAccountManager()
                recorder?.protocolVersion = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_ACCOUNT_MANAGER
                return getActiveBrokerFromAccountManager()
            }
            val timeStartReadingFromCache = System.nanoTime()
            cache.getCachedActiveBroker()?.let {
                telemetryCallback?.onReadFromCache(System.nanoTime() - timeStartReadingFromCache)

                val timeStartIsPackageInstalled = System.nanoTime()
                val isPackageInstalled = isPackageInstalled(it)
                telemetryCallback?.onFinishCheckingIfPackageIsInstalled(System.nanoTime() - timeStartIsPackageInstalled)
                if (!isPackageInstalled) {
                    Logger.info(
                        methodTag,
                        "There is a cached broker: $it, but the app is no longer installed."
                    )
                    cache.clearCachedActiveBroker()
                    return@let
                }

                val timeStartIsValidBroker = System.nanoTime()
                val isValidBroker = isValidBroker(it)
                telemetryCallback?.onFinishCheckingIfValidBroker(System.nanoTime() - timeStartIsValidBroker)
                if (!isValidBroker) {
                    Logger.info(
                        methodTag,
                        "Clearing cache as the installed app does not have a matching signature hash."
                    )
                    cache.clearCachedActiveBroker()
                    return@let
                }

                val timeStartIsSupportedByTargetedBroker = System.nanoTime()
                val isSupportedByTargetedBroker =
                    ipcStrategy.isSupportedByTargetedBroker(it.packageName)
                telemetryCallback?.onFinishCheckingIfSupportedByTargetedBroker(
                    System.nanoTime() - timeStartIsSupportedByTargetedBroker
                )
                if (!isSupportedByTargetedBroker) {
                    Logger.info(
                        methodTag,
                        "Clearing cache as the installed app cannot service IPC strategy ${ipcStrategy.getType()}."
                    )
                    cache.clearCachedActiveBroker()
                    return@let
                }

                Logger.info(methodTag, "Returning cached broker: $it")
                recorder?.protocolVersion = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_CACHE
                return it
            }
        }

        val timeStartQueryFromBroker = System.nanoTime()
        val brokerData: BrokerData?
        val queryProtocolVersion: String?
        if (recorder != null) {
            val queryResult = queryFromBrokerWithMetadata(
                brokerCandidates = brokerCandidates,
                ipcStrategy = ipcStrategy,
                isPackageInstalled = isPackageInstalled,
                isValidBroker = isValidBroker,
                readProtocolVersion = true,
                onCandidateCountResolved = { count ->
                    recorder.candidateCount = count.toLong()
                }
            )
            brokerData = queryResult.brokerData
            queryProtocolVersion = queryResult.protocolVersion
        } else {
            brokerData = queryFromBroker(
                brokerCandidates = brokerCandidates,
                ipcStrategy = ipcStrategy,
                isPackageInstalled = isPackageInstalled,
                isValidBroker = isValidBroker
            )
            queryProtocolVersion = null
        }
        telemetryCallback?.onFinishQueryingResultFromBroker(System.nanoTime() - timeStartQueryFromBroker)

        if (brokerData != null) {
            cache.setCachedActiveBroker(brokerData)
            recorder?.protocolVersion =
                queryProtocolVersion ?: BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_UNKNOWN
            return brokerData
        }

        Logger.info(
            methodTag,
            "Will skip broker discovery via IPC and fall back to AccountManager " +
                    "for the next 60 minutes."
        )
        cache.clearCachedActiveBroker()
        cache.setShouldUseAccountManagerForTheNextMilliseconds(
            TimeUnit.MINUTES.toMillis(
                60
            )
        )

        telemetryCallback?.onUseAccountManager()
        recorder?.protocolVersion = BrokerDiscoveryTelemetryConstants.PROTOCOL_VERSION_ACCOUNT_MANAGER
        val accountManagerResult = getActiveBrokerFromAccountManager()
        Logger.info(
            methodTag, "Tried getting active broker from account manager, " +
                    "get ${accountManagerResult?.packageName}."
        )

        return accountManagerResult
    }
}