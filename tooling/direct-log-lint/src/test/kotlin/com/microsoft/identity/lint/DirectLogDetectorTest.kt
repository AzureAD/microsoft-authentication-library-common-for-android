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

import com.android.tools.lint.checks.infrastructure.TestFiles.gradle
import com.android.tools.lint.checks.infrastructure.TestFiles.java
import com.android.tools.lint.checks.infrastructure.TestFiles.kotlin
import com.android.tools.lint.checks.infrastructure.TestFiles.manifest
import com.android.tools.lint.checks.infrastructure.TestFiles.source
import com.android.tools.lint.checks.infrastructure.TestFiles.xml
import com.android.tools.lint.checks.infrastructure.TestLintTask.lint
import com.android.tools.lint.client.api.IssueRegistry
import com.android.tools.lint.client.api.LintDriver
import com.android.tools.lint.client.api.LintListener
import com.android.tools.lint.detector.api.Context
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Project
import java.util.jar.JarFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectLogDetectorTest {
    private val androidLog = source(
        "src/main/java/android/util/Log.java",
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
    ).indented().to("src/main/java/android/annotation/SuppressLint.java")

    @Test
    fun packagedRegistryRegistersDirectLogIssue() {
        val registry = JarFile(System.getProperty("directLogLintJar")).use { jar ->
            val registryName = jar.manifest.mainAttributes.getValue("Lint-Registry-v2")
            assertEquals(DirectLogIssueRegistry::class.java.name, registryName)
            assertNotNull(jar.getJarEntry(registryName.replace('.', '/') + ".class"))
            Class.forName(registryName).getDeclaredConstructor().newInstance() as IssueRegistry
        }
        assertTrue(registry.issues.contains(DirectLogDetector.ISSUE))

        lint()
            .files(
                androidLog,
                java(
                    """
                    package test;
                    class Production {
                        void run() { android.util.Log.e("tag", "message"); }
                    }
                    """
                ).indented().to("src/main/java/test/Production.java")
            )
            .issues(*registry.issues.toTypedArray())
            .allowMissingSdk()
            .run()
            .expectErrorCount(1)
    }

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
                ).indented().to("src/main/java/test/JavaUse.java"),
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
                ).indented().to("src/main/java/test/KotlinUse.kt")
            )
            .issues(DirectLogDetector.ISSUE)
            .allowMissingSdk()
            .run()
            .expectErrorCount(4)
    }

    @Test
    fun detectsJavaAndKotlinCallableReferences() {
        lint()
            .files(
                androidLog,
                java(
                    """
                    package test;
                    import android.util.Log;
                    import java.util.function.BiFunction;
                    class JavaReferences {
                        BiFunction<String, String, Integer> imported = Log::e;
                        BiFunction<String, String, Integer> qualified = android.util.Log::d;
                    }
                    """
                ).indented().to("src/main/java/test/JavaReferences.java"),
                kotlin(
                    """
                    package test
                    import android.util.Log as AndroidLog
                    class KotlinReferences {
                        val imported: (String, String) -> Int = AndroidLog::e
                        val qualified: (String, String) -> Int = android.util.Log::d
                    }
                    """
                ).indented().to("src/main/java/test/KotlinReferences.kt")
            )
            .issues(DirectLogDetector.ISSUE)
            .allowMissingSdk()
            .run()
            .expectErrorCount(4)
    }

    @Test
    fun allowsNonEmissionAndSuppressedCallableReferences() {
        lint()
            .files(
                androidLog,
                suppressLint,
                java(
                    """
                    package test;
                    import android.annotation.SuppressLint;
                    import android.util.Log;
                    import java.util.function.BiFunction;
                    import java.util.function.Function;
                    class SafeReferences {
                        Function<Throwable, String> helper = Log::getStackTraceString;
                        BiFunction<String, String, Integer> other = OtherLog::e;
                        @SuppressLint("DirectAndroidLog")
                        BiFunction<String, String, Integer> sink = Log::e;
                    }
                    class OtherLog {
                        static int e(String tag, String message) { return 0; }
                    }
                    """
                ).indented().to("src/main/java/test/SafeReferences.java")
            )
            .issues(DirectLogDetector.ISSUE)
            .allowMissingSdk()
            .run()
            .expectClean()
    }

    @Test
    fun allowsDocumentedSinkAndStackTraceHelper() {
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
                        String helper(Throwable error) { return Log.getStackTraceString(error); }
                    }
                    """
                ).indented().to("src/main/java/test/Sinks.java")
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
                ).indented().to("src/main/java/test/Scope.java")
            )
            .issues(DirectLogDetector.ISSUE)
            .allowMissingSdk()
            .run()
            .expectErrorCount(1)
    }

    @Test
    fun reportsMainButAllowsJavaAndKotlinTestSources() {
        lint()
            .files(
                gradle(
                    "build.gradle",
                    """
                    apply plugin: 'com.android.library'
                    android {
                        compileSdkVersion 36
                        flavorDimensions "mode"
                        productFlavors {
                            local { dimension "mode" }
                        }
                    }
                    """
                ).indented(),
                manifest().minSdk(24),
                androidLog,
                source(
                    "src/main/java/test/Production.java",
                    """
                    package test;
                    class Production {
                        void run() { android.util.Log.e("tag", "production"); }
                    }
                    """
                ).indented(),
                source(
                    "src/local/java/test/FlavoredProduction.java",
                    """
                    package test;
                    class FlavoredProduction {
                        void run() { android.util.Log.e("tag", "flavor"); }
                    }
                    """
                ).indented(),
                source(
                    "src/test/java/test/JavaTest.java",
                    """
                    package test;
                    class JavaTest {
                        void run() { android.util.Log.e("tag", "test"); }
                    }
                    """
                ).indented(),
                source(
                    "src/androidTest/java/test/KotlinTest.kt",
                    """
                    package test
                    class KotlinTest {
                        fun run() { android.util.Log.e("tag", "test") }
                    }
                    """
                ).indented()
            )
            .overrideConfig(xml("lint.xml", """<lint><issue id="DirectAndroidLog" tests="true" /></lint>"""))
            // The lint test harness does not classify these fixture roots like the Android Gradle model.
            .listener(object : LintListener {
                override fun update(
                    driver: LintDriver,
                    type: LintListener.EventType,
                    project: Project?,
                    context: Context?
                ) {
                    if (type == LintListener.EventType.SCANNING_FILE && context is JavaContext) {
                        val path = context.file.path.replace('\\', '/')
                        context.isTestSource = path.contains("/src/test/") || path.contains("/src/androidTest/")
                    }
                }
            })
            .issues(DirectLogDetector.ISSUE)
            .variant("localDebug")
            .allowMissingSdk()
            .run()
            .expect(
                """
                src/local/java/test/FlavoredProduction.java:3: Error: Use the appropriate Logger instead of emitting directly to android.util.Log. [DirectAndroidLog]
                    void run() { android.util.Log.e("tag", "flavor"); }
                                 ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
                src/main/java/test/Production.java:3: Error: Use the appropriate Logger instead of emitting directly to android.util.Log. [DirectAndroidLog]
                    void run() { android.util.Log.e("tag", "production"); }
                                 ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
                2 errors, 0 warnings
                """
            )
    }
}
