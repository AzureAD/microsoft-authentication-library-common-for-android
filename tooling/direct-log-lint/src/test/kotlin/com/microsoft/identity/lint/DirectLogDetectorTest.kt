// Copyright (c) Microsoft Corporation.
// All rights reserved.
//
// This code is licensed under the MIT License.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files (the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions:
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
package com.microsoft.identity.lint

import com.android.tools.lint.checks.infrastructure.TestFiles.java
import com.android.tools.lint.checks.infrastructure.TestFiles.kotlin
import com.android.tools.lint.checks.infrastructure.TestLintTask.lint
import org.junit.Test

class DirectLogDetectorTest {
    private val androidLog = java(
        """
        package android.util;
        public class Log {
            public static int d(String tag, String message) { return 0; }
            public static int e(String tag, String message) { return 0; }
            public static int i(String tag, String message) { return 0; }
            public static int w(String tag, String message) { return 0; }
            public static String getStackTraceString(Throwable t) { return ""; }
        }
        """
    ).indented()

    private val suppressLint = java(
        """
        package android.annotation;
        public @interface SuppressLint { String[] value(); }
        """
    ).indented()

    @Test
    fun detectsQualifiedStaticAndAliasedEmissions() {
        lint()
            .files(
                androidLog,
                java(
                    """
                    package test;
                    import static android.util.Log.e;
                    class JavaUse {
                        void run() {
                            android.util.Log.d("tag", "message");
                            e("tag", "message");
                        }
                    }
                    """
                ).indented(),
                kotlin(
                    """
                    package test
                    import android.util.Log as AndroidLog
                    import android.util.Log.w as warning
                    class KotlinUse {
                        fun run() {
                            AndroidLog.d("tag", "message")
                            warning("tag", "message")
                        }
                    }
                    """
                ).indented()
            )
            .issues(DirectLogDetector.ISSUE)
            .allowMissingSdk()
            .run()
            .expectErrorCount(4)
    }

    @Test
    fun allowsDocumentedSinksMarkerFlightOffAndStackTraceHelper() {
        lint()
            .files(
                androidLog,
                suppressLint,
                java(
                    """
                    package test;
                    import android.annotation.SuppressLint;
                    import android.util.Log;
                    class Sinks {
                        @SuppressLint("DirectAndroidLog")
                        void logcatSink() {
                            Runnable callback = new Runnable() {
                                public void run() { Log.e("tag", "message"); }
                            };
                        }
                        @SuppressLint("DirectAndroidLog")
                        void automationBootstrap() { Log.i("tag", "Adding AutomationLoggingRule"); }
                        void flightOff() {
                            //noinspection DirectAndroidLog
                            Log.d("tag", "legacy");
                        }
                        String helper(Throwable error) { return Log.getStackTraceString(error); }
                    }
                    """
                ).indented(),
                kotlin(
                    """
                    package test
                    import android.annotation.SuppressLint
                    import android.util.Log
                    class Marker {
                        fun emit() {
                            // CI reads the marker directly from Logcat.
                            //noinspection DirectAndroidLog
                            Log.w("tag", "FLAKY_TEST_PASSED_AFTER_RETRY:")
                        }
                        @SuppressLint("DirectAndroidLog")
                        fun failureSink() { Log.e("tag", "failure") }
                    }
                    """
                ).indented()
            )
            .issues(DirectLogDetector.ISSUE)
            .allowMissingSdk()
            .run()
            .expectClean()
    }

    @Test
    fun suppressionDoesNotExemptOtherMethodsOrUnrelatedLoggers() {
        lint()
            .files(
                androidLog,
                suppressLint,
                java(
                    """
                    package test;
                    import android.annotation.SuppressLint;
                    import android.util.Log;
                    class Scope {
                        @SuppressLint("DirectAndroidLog")
                        void approvedSink() { Log.e("tag", "message"); }
                        void unapproved() { Log.e("tag", "message"); }
                        void otherLogger() { OtherLog.e("tag", "message"); }
                    }
                    class OtherLog {
                        static void e(String tag, String message) {}
                    }
                    """
                ).indented()
            )
            .issues(DirectLogDetector.ISSUE)
            .allowMissingSdk()
            .run()
            .expectErrorCount(1)
    }
}
