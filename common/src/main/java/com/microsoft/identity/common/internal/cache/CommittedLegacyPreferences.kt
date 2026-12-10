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

package com.microsoft.identity.common.internal.cache

import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File

/** Reads the committed XML, never SharedPreferences' process-local snapshot. */
internal object CommittedLegacyPreferences {
    private const val RETIRED = "__broker_app_private_sqlite_source_retired__"
    private val tokenPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    /**
     * The marker lives in the original backup domain, not beside the no-backup database.
     * A restored marker with no matching database fails closed instead of reviving old secrets.
     */
    fun readMarker(context: Context, store: String): String? {
        val committed = committedFile(context, store)
        if (!committed.exists()) return null
        committed.inputStream().use { input ->
            val parser = Xml.newPullParser()
            parser.setInput(input, "UTF-8")
            check(nextTag(parser) == XmlPullParser.START_TAG && parser.name == "map" &&
                parser.attributeCount == 0) { "Unsupported legacy storage document." }
            if (nextTag(parser) != XmlPullParser.START_TAG || parser.name != "string" ||
                parser.getAttributeValue(null, "name") != RETIRED) return null
        }
        val values = readValues(context, store)
        check(values.size == 1) { "Mixed retired and legacy storage." }
        return checkNotNull(values[RETIRED]).also {
            check(tokenPattern.matches(it)) { "Invalid source retirement token." }
        }
    }

    fun retiredStores(context: Context): Map<String, String> {
        val directory = File(context.applicationInfo.dataDir, "shared_prefs")
        if (!directory.exists()) return emptyMap()
        val files = checkNotNull(directory.listFiles()) { "Legacy storage inventory unavailable." }
        val names = files.mapNotNull {
            when {
                it.name.endsWith(".xml.bak") -> it.name.removeSuffix(".xml.bak")
                it.name.endsWith(".xml") -> it.name.removeSuffix(".xml")
                else -> null
            }
        }.toSet()
        return names.mapNotNull { name -> readMarker(context, name)?.let { name to it } }.toMap()
    }

    /** Called under the exclusive fence, only after the SQL import has been durably verified. */
    fun retire(
        context: Context,
        store: String,
        token: String,
        directorySync: (File) -> Unit = ::syncDirectory
    ) {
        check(tokenPattern.matches(token)) { "Invalid source retirement token." }
        val file = sourceFile(context, store)
        val directory = checkNotNull(file.parentFile)
        check(directory.isDirectory || directory.mkdirs()) { "Legacy storage directory unavailable." }
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>" +
                "<map><string name=\"$RETIRED\">$token</string></map>").toByteArray(Charsets.UTF_8))
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (failure: Throwable) {
            atomic.failWrite(stream)
            throw failure
        }
        directorySync(directory)
        check(readMarker(context, store) == token) { "Source retirement commit failed." }
    }

    /** Production directory durability barrier; failures must never be treated as success. */
    fun syncDirectory(directory: File) {
        // O_DIRECTORY is not in the public Android SDK; verify the opened descriptor instead.
        val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
        try {
            check(OsConstants.S_ISDIR(Os.fstat(descriptor).st_mode)) {
                "Source retirement directory is unavailable."
            }
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }

    fun read(context: Context, store: String): Map<String, String> {
        val result = readValues(context, store)
        check(!result.containsKey(RETIRED)) { "Retired source cannot be imported again." }
        return result
    }

    private fun sourceFile(context: Context, store: String) =
        File(File(context.applicationInfo.dataDir, "shared_prefs"), "$store.xml")

    private fun committedFile(context: Context, store: String): File {
        val file = sourceFile(context, store)
        val backup = File(file.path + ".bak")
        return if (backup.exists()) backup else file
    }

    private fun readValues(context: Context, store: String): Map<String, String> {
        val committed = committedFile(context, store)
        if (!committed.exists()) return emptyMap()
        val result = linkedMapOf<String, String>()
        committed.inputStream().use { input ->
            val parser = Xml.newPullParser()
            parser.setInput(input, "UTF-8")
            check(nextTag(parser) == XmlPullParser.START_TAG && parser.name == "map" &&
                parser.attributeCount == 0) { "Unsupported legacy storage document." }
            while (nextTag(parser) == XmlPullParser.START_TAG) {
                check(parser.name == "string" && parser.attributeCount == 1 &&
                    parser.getAttributeName(0) == "name") { "Unsupported legacy storage value." }
                val key = requireNotNull(parser.getAttributeValue(null, "name"))
                check(!result.containsKey(key)) { "Duplicate legacy storage key." }
                val text = StringBuilder()
                while (true) {
                    when (parser.nextToken()) {
                        XmlPullParser.TEXT, XmlPullParser.CDSECT,
                        XmlPullParser.IGNORABLE_WHITESPACE -> text.append(parser.text)
                        XmlPullParser.ENTITY_REF -> text.append(
                            checkNotNull(parser.text) { "Unsupported legacy storage entity." })
                        XmlPullParser.END_TAG -> {
                            check(parser.name == "string") { "Malformed legacy storage value." }
                            break
                        }
                        else -> error("Unsupported legacy storage content.")
                    }
                }
                result[key] = text.toString()
            }
            check(parser.eventType == XmlPullParser.END_TAG && parser.name == "map") {
                "Malformed legacy storage document."
            }
            check(nextTag(parser) == XmlPullParser.END_DOCUMENT) {
                "Trailing legacy storage content."
            }
        }
        return result
    }

    private fun nextTag(parser: XmlPullParser): Int {
        while (true) {
            val event = parser.nextToken()
            when (event) {
                XmlPullParser.START_TAG, XmlPullParser.END_TAG, XmlPullParser.END_DOCUMENT -> return event
                XmlPullParser.TEXT, XmlPullParser.IGNORABLE_WHITESPACE ->
                    check(parser.isWhitespace) { "Unexpected legacy storage text." }
                XmlPullParser.START_DOCUMENT -> Unit
                else -> error("Unsupported legacy storage XML.")
            }
        }
    }
}
