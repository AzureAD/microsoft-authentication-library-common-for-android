// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.eststelemetry

import com.microsoft.identity.common.java.eststelemetry.SchemaConstants.Key
import com.microsoft.identity.common.java.interfaces.INameValueStorage
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.*

/** Covers the ordered server header and its persisted failed-request lifecycle. */
class RequestTelemetryPersistenceContractTest {
    @Test
    fun currentHeaderSerializesMultipleRegistrationAndCacheFieldsInProtocolOrder() {
        val telemetry = CurrentRequestTelemetry()
        telemetry.put(Key.API_ID, "101")
        telemetry.put(Key.FORCE_REFRESH, "1")
        linkedMapOf(
            Key.IS_SHARED_DEVICE to "0", Key.REG_NUM to "3", Key.CLOUD_NUM to "2",
            Key.REG_SEQ_NUM to "4", Key.REQ_PURPOSE to "purpose", Key.REG_SOURCE to "source",
            Key.ACCOUNT_STATUS to "account", Key.ID_TOKEN_STATUS to "id",
            Key.AT_STATUS to "at", Key.RT_STATUS to "rt", Key.FRT_STATUS to "frt",
            Key.MRRT_STATUS to "mrrt"
        ).forEach { (key, value) -> telemetry.put(key, value) }

        assertEquals("2|101,1|2,0,3,2,4,purpose,source,account,id,at,rt,frt,mrrt",
            telemetry.completeHeaderString)
    }

    @Test
    fun sharedDeviceHeaderSelectsFlwFieldsInsteadOfMultipleRegistrationFields() {
        val telemetry = CurrentRequestTelemetry()
        telemetry.put(Key.IS_SHARED_DEVICE, "1")
        telemetry.put(Key.REG_TYPE, "type")
        telemetry.put(Key.REG_SOURCE, "source")
        telemetry.put(Key.FLW_SIGNOUT_APP, "signout")
        telemetry.put(Key.FLW_SIGNIN_APP, "signin")
        telemetry.put(Key.REG_NUM, "must-not-appear")
        telemetry.put(Key.API_ID, "102")

        assertEquals("2|102,0|2,1,type,source,signout,signin,,,,,,",
            telemetry.completeHeaderString)
    }

    @Test
    fun platformValuesKeepFirstObservationAndIgnoreUnknownFields() {
        val telemetry = CurrentRequestTelemetry()
        telemetry.put(Key.REG_SOURCE, "first")
        telemetry.put(Key.REG_SOURCE, "second")
        telemetry.put("unrecognized-field", "must-not-appear")
        telemetry.put(Key.ACCOUNT_STATUS, "true")
        telemetry.put(Key.AT_STATUS, "false")

        assertEquals("2|,0|2,,,,,,first,1,,0,,,", telemetry.completeHeaderString)
    }

    @Test
    fun forceRefreshFlagCanBeResetWithoutChangingTheApiId() {
        val telemetry = CurrentRequestTelemetry()
        telemetry.put(Key.API_ID, "103")
        telemetry.put(Key.FORCE_REFRESH, "1")
        assertEquals("103,1", telemetry.headerStringForFields)

        telemetry.put(Key.FORCE_REFRESH, "0")

        assertEquals("103,0", telemetry.headerStringForFields)
    }

    @Test
    fun emptyLastRequestPreservesAllProtocolSeparators() {
        assertEquals("2|0|||2,", LastRequestTelemetry("2").completeHeaderString)
    }

    @Test
    fun failedRequestHeaderKeepsApiAndCorrelationPairsAlignedWithErrors() {
        val telemetry = LastRequestTelemetry("2")
        telemetry.incrementSilentSuccessCount()
        telemetry.incrementSilentSuccessCount()
        telemetry.appendFailedRequest("101", "correlation-one", "invalid_grant")
        telemetry.appendFailedRequest("102", "correlation-two", "network_error")
        telemetry.putInPlatformTelemetry(Key.ALL_TELEMETRY_DATA_SENT, "true")

        assertEquals("2|2|101,correlation-one,102,correlation-two|invalid_grant,network_error|2,1",
            telemetry.completeHeaderString)
    }

    @Test
    fun failedRequestCapEvictsOldestWhileKeepingRecentFailuresInOrder() {
        val telemetry = LastRequestTelemetry("2")
        repeat(103) { telemetry.appendFailedRequest("101", "correlation-$it", "error-$it") }

        assertEquals(100, telemetry.failedRequests.size)
        assertEquals("101,correlation-3", telemetry.failedRequests.first().toApiIdCorrelationString())
        assertEquals("101,correlation-102", telemetry.failedRequests.last().toApiIdCorrelationString())
        assertEquals("error-102", telemetry.failedRequests.last().toErrorCodeString())
    }

    @Test
    fun acknowledgementRemovesOnlyMatchingCorrelationIds() {
        val telemetry = LastRequestTelemetry("2")
        telemetry.appendFailedRequest("101", "acknowledged", "invalid_grant")
        telemetry.appendFailedRequest("102", "pending", "network_error")

        telemetry.wipeFailedRequestAndErrorForSubList(listOf(
            FailedRequest("different-api", "acknowledged", "different-error")))

        assertEquals("0|102,pending|network_error", telemetry.headerStringForFields)
    }

    @Test
    fun nullAcknowledgementDoesNotDiscardPendingFailures() {
        val telemetry = LastRequestTelemetry("2")
        telemetry.appendFailedRequest("101", "pending", "network_error")

        telemetry.wipeFailedRequestAndErrorForSubList(null)

        assertEquals("0|101,pending|network_error", telemetry.headerStringForFields)
    }

    @Test
    fun resettingSuccessCountRetainsUnacknowledgedFailures() {
        val telemetry = LastRequestTelemetry("2")
        telemetry.incrementSilentSuccessCount()
        telemetry.appendFailedRequest("101", "pending", "network_error")

        telemetry.resetSilentSuccessCount()

        assertEquals("0|101,pending|network_error", telemetry.headerStringForFields)
    }

    @Test
    fun copyingSharedValuesCopiesSuccessCountButNotFailedRequests() {
        val source = LastRequestTelemetry("2")
        source.incrementSilentSuccessCount()
        source.incrementSilentSuccessCount()
        source.appendFailedRequest("101", "source-only", "network_error")
        val destination = LastRequestTelemetry("2")
        destination.appendFailedRequest("102", "destination-only", "invalid_grant")

        assertSame(destination, destination.copySharedValues(source))
        source.incrementSilentSuccessCount()

        assertEquals("2|102,destination-only|invalid_grant", destination.headerStringForFields)
    }

    @Test
    fun copyingCurrentRequestDoesNotResetLastRequestSuccessCount() {
        val telemetry = LastRequestTelemetry("2")
        telemetry.incrementSilentSuccessCount()

        telemetry.copySharedValues(CurrentRequestTelemetry())

        assertEquals("1||", telemetry.headerStringForFields)
    }

    @Test
    fun failedRequestViewCannotMutatePendingTelemetry() {
        val telemetry = LastRequestTelemetry("2")
        telemetry.appendFailedRequest("101", "pending", "network_error")

        assertThrows(UnsupportedOperationException::class.java) {
            telemetry.failedRequests.clear()
        }
        assertEquals("0|101,pending|network_error", telemetry.headerStringForFields)
    }

    @Test
    fun cacheRoundTripRestoresCountFailuresPlatformHeaderAndSchemaVersion() {
        val values = mutableMapOf<String, String>()
        val storage = mock<INameValueStorage<String>>()
        whenever(storage.get(any())).thenAnswer { values[it.getArgument<String>(0)] }
        doAnswer {
            values[it.getArgument(0)] = it.getArgument(1)
            null
        }.whenever(storage).put(any(), any())
        val telemetry = LastRequestTelemetry("2")
        telemetry.incrementSilentSuccessCount()
        telemetry.appendFailedRequest("101", "pending", "invalid_grant")
        telemetry.putInPlatformTelemetry(Key.ALL_TELEMETRY_DATA_SENT, "0")
        val cache = LastRequestTelemetryCache(storage)

        cache.saveRequestTelemetryToCache(telemetry)
        val restored = requireNotNull(LastRequestTelemetryCache(storage).requestTelemetryFromCache)

        assertNotSame(telemetry, restored)
        assertEquals("2|1|101,pending|invalid_grant|2,0", restored.completeHeaderString)
        assertEquals(restored.completeHeaderString,
            values[LastRequestTelemetryCache.LAST_TELEMETRY_HEADER_STRING_CACHE_KEY])
        assertEquals("2", values[LastRequestTelemetryCache.LAST_TELEMETRY_SCHEMA_VERSION_CACHE_KEY])
        assertEquals(3, values.size)
    }

    @Test
    fun missingCacheEntryReturnsNoTelemetryWithoutClearingStorage() {
        val storage = mock<INameValueStorage<String>>()

        assertNull(LastRequestTelemetryCache(storage).requestTelemetryFromCache)

        verify(storage, never()).clear()
        verify(storage, never()).put(any(), any())
    }

    @Test
    fun malformedCacheEntryDoesNotProducePartialTelemetry() {
        val storage = mock<INameValueStorage<String>>()
        whenever(storage.get(any())).thenReturn("{not-json")

        assertNull(LastRequestTelemetryCache(storage).requestTelemetryFromCache)

        verify(storage, never()).clear()
    }

    @Test
    fun jsonNullCacheEntryReturnsNoTelemetry() {
        val storage = mock<INameValueStorage<String>>()
        whenever(storage.get(any())).thenReturn("null")

        assertNull(LastRequestTelemetryCache(storage).requestTelemetryFromCache)
    }

    @Test
    fun memoryFailureClearsOversizedCacheAndRethrowsOriginalError() {
        val storage = mock<INameValueStorage<String>>()
        val failure = OutOfMemoryError("synthetic cache allocation failure")
        whenever(storage.get(any())).thenThrow(failure)

        assertSame(failure, assertThrows(OutOfMemoryError::class.java) {
            LastRequestTelemetryCache(storage).requestTelemetryFromCache
        })
        verify(storage).clear()
    }

    @Test
    fun storageFailureIsNotMisreportedAsMissingTelemetry() {
        val storage = mock<INameValueStorage<String>>()
        val failure = IllegalStateException("synthetic storage failure")
        whenever(storage.get(any())).thenThrow(failure)

        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            LastRequestTelemetryCache(storage).requestTelemetryFromCache
        })
        verify(storage, never()).clear()
    }

    @Test
    fun explicitClearRemovesPersistedTelemetry() {
        val storage = mock<INameValueStorage<String>>()

        LastRequestTelemetryCache(storage).clear()

        verify(storage).clear()
        verifyNoMoreInteractions(storage)
    }
}
