// Copyright (c) Microsoft Corporation.
// All rights reserved.
//
// This code is licensed under the MIT License.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files(the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and / or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions :
//
// The above copyright notice and this permission notice shall be included in
// all copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
// THE SOFTWARE.
package com.microsoft.identity.common.java.crypto.key

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.PrintWriter
import java.io.RandomAccessFile
import java.net.URL
import java.net.URLClassLoader
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Real subprocess coverage of JVM/OS fencing, not Android Keystore or power-loss durability. */
class FileStorageKeyRegistryCoordinatorTest {
    private val directory = File("build/storage-key-process-tests/${UUID.randomUUID()}")
        .apply { check(mkdirs()) }
    private val children = mutableListOf<LeaseChild>()

    @After
    fun cleanUp() {
        var failure: Throwable? = null
        children.asReversed().forEach {
            try {
                it.close()
            } catch (e: Throwable) {
                if (failure == null) failure = e else failure?.addSuppressed(e)
            }
        }
        if (failure == null) assertTrue(directory.deleteRecursively())
        failure?.let { throw it }
    }

    @Test(timeout = 90_000)
    fun sharedLeaseBlocksAnotherProcessActivationUntilReleased() {
        assertConflictUntilRelease(holderMode = "shared", contenderMode = "exclusive")
    }

    @Test(timeout = 90_000)
    fun activationFenceBlocksAnotherProcessSharedLeaseUntilReleased() {
        assertConflictUntilRelease(holderMode = "exclusive", contenderMode = "shared")
    }

    @Test(timeout = 90_000)
    fun terminatingLeaseHolderReleasesOsLockForAnotherProcess() {
        val holder = start("shared")
        holder.expect("ACQUIRED")
        val contender = start("exclusive", probeConflict = true)
        contender.expect("CONFLICT")
        contender.expect("ATTEMPTING")
        val acquisition = contender.nextEvent()
        assertThrows(TimeoutException::class.java) {
            acquisition.get(300, TimeUnit.MILLISECONDS)
        }

        holder.terminate()

        assertEquals("ACQUIRED", acquisition.get(WAIT_SECONDS, TimeUnit.SECONDS))
        contender.releaseAndAwaitExit()
    }

    private fun assertConflictUntilRelease(holderMode: String, contenderMode: String) {
        val holder = start(holderMode)
        holder.expect("ACQUIRED")
        val contender = start(contenderMode, probeConflict = true)
        contender.expect("CONFLICT")
        contender.expect("ATTEMPTING")
        val acquisition = contender.nextEvent()
        assertThrows(TimeoutException::class.java) {
            acquisition.get(300, TimeUnit.MILLISECONDS)
        }

        holder.releaseAndAwaitExit()

        assertEquals("ACQUIRED", acquisition.get(WAIT_SECONDS, TimeUnit.SECONDS))
        contender.releaseAndAwaitExit()
    }

    private fun start(mode: String, probeConflict: Boolean = false): LeaseChild {
        val executable = if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java"
        val java = File(File(System.getProperty("java.home"), "bin"), executable)
        val process = ProcessBuilder(
            java.absolutePath,
            "-cp",
            childClasspath(),
            StorageKeyRegistryLockProcess::class.java.name,
            directory.canonicalPath,
            mode,
            probeConflict.toString()
        ).redirectErrorStream(true).start()
        val child = LeaseChild(process)
        children.add(child)
        child.expect(if (probeConflict) "READY_TO_PROBE" else "ATTEMPTING")
        return child
    }

    private fun childClasspath(): String {
        val locations = linkedSetOf<URL>()
        // Gradle's worker java.class.path may contain only its bootstrap jar.
        listOf(
            StorageKeyRegistryLockProcess::class.java,
            FileStorageKeyRegistryCoordinator::class.java,
            StorageKeyRegistryCoordinator::class.java,
            Unit::class.java
        ).forEach { type ->
            type.protectionDomain?.codeSource?.location?.let { locations.add(it) }
        }
        var loader: ClassLoader? = javaClass.classLoader
        while (loader != null) {
            if (loader is URLClassLoader) locations.addAll(loader.getURLs())
            loader = loader.parent
        }
        val entries = locations.filter { it.protocol == "file" }
            .map { File(it.toURI()).absolutePath }
        check(entries.isNotEmpty()) { "Child classpath could not be resolved." }
        return entries.distinct().joinToString(File.pathSeparator)
    }

    private class LeaseChild(private val process: Process) : AutoCloseable {
        private val reader = process.inputStream.bufferedReader()
        private val writer = PrintWriter(process.outputStream, true)
        private val reads = Executors.newSingleThreadExecutor()

        fun expect(event: String) {
            assertEquals(event, nextEvent().get(WAIT_SECONDS, TimeUnit.SECONDS))
        }

        fun nextEvent(): Future<String> = reads.submit<String> {
            val diagnosticLines = ArrayList<String>()
            while (true) {
                val line = reader.readLine()
                    ?: error("Child exited before signaling: ${diagnosticLines.joinToString("\n")}")
                if (line.startsWith(EVENT_PREFIX)) return@submit line.removePrefix(EVENT_PREFIX)
                // Preserve startup diagnostics without allowing unbounded captured output.
                if (diagnosticLines.size < 20) diagnosticLines.add(line)
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
        }

        fun releaseAndAwaitExit() {
            writer.println("RELEASE")
            check(!writer.checkError()) { "Child command stream failed." }
            expect("RELEASED")
            assertTrue("Child did not exit after release.", process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
        }

        fun terminate() {
            process.destroyForcibly()
            assertTrue("Child could not be terminated.", process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS))
        }

        override fun close() {
            try {
                if (process.isAlive) terminate()
            } finally {
                try {
                    writer.close()
                    reader.close()
                } finally {
                    reads.shutdownNow()
                    assertTrue(
                        "Child reader did not stop.",
                        reads.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS)
                    )
                }
            }
        }
    }

    private companion object {
        const val WAIT_SECONDS = 20L
        const val EVENT_PREFIX = "storage-key-lock-test:"
    }
}

/** Child JVM entry point, intentionally independent of JUnit and Gradle worker launch classes. */
object StorageKeyRegistryLockProcess {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 3)
        val directory = File(args[0])
        val shared = when (args[1]) {
            "shared" -> true
            "exclusive" -> false
            else -> error("Unknown lease mode.")
        }
        val coordinator = FileStorageKeyRegistryCoordinator.forDirectory(directory)
        if (args[2].toBoolean()) {
            signal("READY_TO_PROBE")
            // This nonblocking probe proves a real conflicting OS lock exists, rather than merely
            // relying on the contender being slow to start during the bounded blocking assertion.
            RandomAccessFile(File(directory, "usage.lock"), "rw").use { file ->
                val probe = file.channel.tryLock(0, Long.MAX_VALUE, shared)
                if (probe == null) {
                    signal("CONFLICT")
                } else {
                    probe.release()
                    error("Conflicting cross-process lock was not held.")
                }
            }
        }
        signal("ATTEMPTING")
        val hold: () -> Unit = {
            signal("ACQUIRED")
            check(System.`in`.bufferedReader().readLine() == "RELEASE") { "Missing release command." }
        }
        if (shared) coordinator.shared(hold) else coordinator.exclusive(hold)
        signal("RELEASED")
    }

    private fun signal(event: String) {
        println("storage-key-lock-test:$event")
        System.out.flush()
    }
}
