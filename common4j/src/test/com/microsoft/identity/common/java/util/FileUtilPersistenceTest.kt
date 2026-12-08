// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.util

import com.microsoft.identity.common.java.exception.ClientException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Covers persisted binary data, replacement, cleanup, and IO error translation. */
class FileUtilPersistenceTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun binaryDataLargerThanReadBufferRoundTripsWithoutTruncation() {
        val file = temporaryFolder.newFile()
        val data = ByteArray(4099) { (it * 31).toByte() }
        FileUtil.writeDataToFile(data, file)
        assertArrayEquals(data, FileUtil.readFromFile(file, 17))
    }

    @Test
    fun shorterReplacementTruncatesPreviouslyPersistedData() {
        val file = temporaryFolder.newFile()
        FileUtil.writeDataToFile(ByteArray(200) { 42 }, file)
        FileUtil.writeDataToFile(byteArrayOf(0, -1, 3), file)
        assertArrayEquals(byteArrayOf(0, -1, 3), FileUtil.readFromFile(file, 32))
        assertEquals(3L, file.length())
    }

    @Test
    fun emptyDataIsDistinctFromMissingFile() {
        val file = temporaryFolder.newFile()
        FileUtil.writeDataToFile(byteArrayOf(), file)
        assertArrayEquals(byteArrayOf(), FileUtil.readFromFile(file, 8))
        assertNull(FileUtil.readFromFile(File(temporaryFolder.root, "absent"), 8))
    }

    @Test
    fun missingParentWritePreservesIoCauseAndDoesNotCreateFile() {
        val file = File(File(temporaryFolder.root, "absent-parent"), "data")
        val failure = assertThrows(ClientException::class.java) {
            FileUtil.writeDataToFile(byteArrayOf(1), file)
        }
        assertEquals(ClientException.IO_ERROR, failure.errorCode)
        assertTrue(failure.cause is IOException)
        assertFalse(file.exists())
    }

    @Test
    fun directoryReadMapsIoFailure() {
        val failure = assertThrows(ClientException::class.java) {
            FileUtil.readFromFile(temporaryFolder.newFolder(), 16)
        }
        assertEquals(ClientException.IO_ERROR, failure.errorCode)
        assertTrue(failure.cause is IOException)
    }

    @Test
    fun deletionRemovesDataAndRepeatedDeletionIsSafe() {
        val file = temporaryFolder.newFile()
        FileUtil.writeDataToFile(byteArrayOf(5), file)
        FileUtil.deleteFile(file)
        FileUtil.deleteFile(file)
        assertNull(FileUtil.readFromFile(file, 16))
    }

    @Test
    fun unsuccessfulDirectoryDeletionPreservesContents() {
        val directory = temporaryFolder.newFolder()
        val child = File(directory, "retained")
        FileUtil.writeDataToFile(byteArrayOf(7), child)
        FileUtil.deleteFile(directory)
        assertArrayEquals(byteArrayOf(7), FileUtil.readFromFile(child, 8))
    }
}
