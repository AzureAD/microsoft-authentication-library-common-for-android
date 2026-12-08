// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.marker

import org.junit.Assert.*
import org.junit.Test

/** Covers bounded scenario recording and the CSV emitted for performance diagnostics. */
class CodeMarkerRecordingContractTest {
    private val manager = CodeMarkerManager::class.java.getDeclaredConstructor().run {
        isAccessible = true
        newInstance().apply { setEnableCodeMarker(true) }
    }

    @Test
    fun disabledRecordingDoesNotCreateOutput() {
        manager.setEnableCodeMarker(false)
        manager.markCode("synthetic-disabled")
        assertEquals("", manager.csvContent)
    }

    @Test
    fun scenarioPrefixAndMarkerOrderArePreservedInCsv() {
        manager.setPrefixScenarioCode("synthetic-scenario:")
        manager.markCode("start")
        manager.markCode("finish")
        val lines = manager.csvContent.lines()
        assertEquals(3, lines.size)
        val first = lines[1].split(',')
        val second = lines[2].split(',')
        assertEquals("synthetic-scenario:start", first[1])
        assertEquals("synthetic-scenario:finish", second[1])
        assertEquals("0", first[2])
        assertTrue(second[2].toLong() >= first[2].toLong())
        assertEquals(Thread.currentThread().id.toString(), first[3])
        assertEquals(lines[0].split(',').size, first.size)
        assertEquals(manager.csvContent, manager.fileContent)
    }

    @Test
    fun clearMarkersRetainsScenarioButResetsRelativeTimeOrigin() {
        manager.setPrefixScenarioCode("synthetic:")
        manager.markCode("old")
        manager.clearMarkers()
        manager.markCode("new")
        val rows = manager.csvContent.lines()
        assertEquals(2, rows.size)
        assertEquals("synthetic:new", rows[1].split(',')[1])
        assertEquals("0", rows[1].split(',')[2])
    }

    @Test
    fun clearAllRemovesScenarioPrefixAsWellAsRecordedEvents() {
        manager.setPrefixScenarioCode("synthetic:")
        manager.markCode("old")
        manager.clearAll()
        assertEquals("", manager.csvContent)
        manager.markCode("new")
        assertEquals("new", manager.csvContent.lines()[1].split(',')[1])
    }

    @Test
    fun reachingCapacityDropsPreviousScenarioBufferAndStartsNewTimeOrigin() {
        repeat(1000) { manager.markCode("event-$it") }
        assertEquals(1001, manager.csvContent.lines().size)
        manager.markCode("overflow-event")
        val rows = manager.csvContent.lines()
        assertEquals(2, rows.size)
        assertEquals("overflow-event", rows[1].split(',')[1])
        assertEquals("0", rows[1].split(',')[2])
    }

    @Test
    fun unavailableMeasurementsUseCsvPlaceholdersWithoutBreakingColumnAlignment() {
        val marker = CodeMarker(null, 0, null, 17)
        val headings = marker.csvHeader.split(',')
        val values = marker.csvLine.split(',')
        assertEquals(headings.size, values.size)
        assertEquals(listOf("NA", "NA", "0", "17"), values.take(4))
        assertTrue(values.drop(4).all { it == "NA" })
        assertFalse(marker.csvLine.endsWith(","))
    }
}
