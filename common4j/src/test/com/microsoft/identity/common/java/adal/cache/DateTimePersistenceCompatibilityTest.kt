// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.adal.cache

import com.google.gson.GsonBuilder
import com.google.gson.JsonParseException
import org.junit.Assert.*
import org.junit.Test
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Covers legacy cache timestamps and locale-independent UTC serialization. */
class DateTimePersistenceCompatibilityTest {
    @Test
    fun serializationUsesUtcRegardlessOfLocalTimeZone() = withLocale(Locale.US) {
        val gson = gson()
        val value = Date(1704164645000L)
        assertEquals("\"2024-01-02T03:04:05Z\"", gson.toJson(value))
        assertEquals(value, gson.fromJson("\"2024-01-02T03:04:05Z\"", Date::class.java))
    }

    @Test
    fun legacyLocalTwelveHourTimestampRemainsReadable() = withLocale(Locale.US) {
        val value = Date(1704164645000L)
        val oldFormat = DateFormat.getDateTimeInstance(DateFormat.DEFAULT, DateFormat.DEFAULT)
        assertEquals(value, gson().fromJson("\"${oldFormat.format(value)}\"", Date::class.java))
    }

    @Test
    fun legacyLocalTwentyFourHourTimestampRemainsReadable() = withLocale(Locale.FRANCE) {
        val value = Date(1704164645000L)
        val oldFormat = SimpleDateFormat("MMM dd, yyyy HH:mm:ss", Locale.FRANCE)
        assertEquals(value, gson().fromJson("\"${oldFormat.format(value)}\"", Date::class.java))
    }

    @Test
    fun englishTimestampIsReadableAfterDeviceLocaleChanges() = withLocale(Locale.JAPAN) {
        val value = Date(1704164645000L)
        val oldFormat = DateFormat.getDateTimeInstance(DateFormat.DEFAULT, DateFormat.DEFAULT, Locale.US)
        assertEquals(value, gson().fromJson("\"${oldFormat.format(value)}\"", Date::class.java))
    }

    @Test
    fun englishTwentyFourHourTimestampIsReadableAfterDeviceLocaleChanges() = withLocale(Locale.JAPAN) {
        val value = Date(1704164645000L)
        val oldFormat = SimpleDateFormat("MMM dd, yyyy HH:mm:ss", Locale.US)
        assertEquals(value, gson().fromJson("\"${oldFormat.format(value)}\"", Date::class.java))
    }

    @Test
    fun unparseableTimestampFailsRatherThanInventingAnExpiry() = withLocale(Locale.US) {
        val failure = assertThrows(JsonParseException::class.java) {
            gson().fromJson("\"synthetic-not-a-date\"", Date::class.java)
        }
        assertTrue(requireNotNull(failure.message).contains("synthetic-not-a-date"))
    }

    private fun gson() = GsonBuilder().registerTypeAdapter(Date::class.java, DateTimeAdapter()).create()

    private fun withLocale(locale: Locale, operation: () -> Unit) {
        val oldLocale = Locale.getDefault()
        val oldZone = TimeZone.getDefault()
        try {
            Locale.setDefault(locale)
            TimeZone.setDefault(TimeZone.getTimeZone("GMT+09:00"))
            operation()
        } finally {
            Locale.setDefault(oldLocale)
            TimeZone.setDefault(oldZone)
        }
    }
}
