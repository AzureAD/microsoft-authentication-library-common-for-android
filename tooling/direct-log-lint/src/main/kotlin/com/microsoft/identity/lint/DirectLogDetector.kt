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

import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.client.api.UElementHandler
import com.intellij.psi.PsiMethod
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UCallableReferenceExpression
import org.jetbrains.uast.UElement

/**
 * Detects direct Android Log emissions, including static imports and Kotlin aliases.
 */
class DirectLogDetector : Detector(), Detector.UastScanner {
    override fun getApplicableUastTypes(): List<Class<out UElement>> =
        listOf(UCallExpression::class.java, UCallableReferenceExpression::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler? {
        if (context.isTestSource) return null

        return object : UElementHandler() {
            override fun visitCallExpression(node: UCallExpression) {
                reportIfDirectLog(node, node.resolve())
            }

            override fun visitCallableReferenceExpression(node: UCallableReferenceExpression) {
                reportIfDirectLog(node, node.resolve() as? PsiMethod)
            }

            private fun reportIfDirectLog(node: UElement, method: PsiMethod?) {
                if (method == null) return
                if (method.containingClass?.qualifiedName == "android.util.Log" &&
                    method.name in EMISSION_METHODS
                ) {
                    context.report(
                        ISSUE,
                        node,
                        context.getLocation(node),
                        "Use the appropriate Logger instead of emitting directly to android.util.Log."
                    )
                }
            }
        }
    }

    companion object {
        private val EMISSION_METHODS = setOf("v", "d", "i", "w", "e", "wtf", "println")

        /** Direct Android Log emission issue. */
        @JvmField
        val ISSUE: Issue = Issue.create(
            id = "DirectAndroidLog",
            briefDescription = "Direct Android Log emission",
            explanation = "Use the appropriate Logger so logging follows the configured pipeline. " +
                "Only documented logging sinks should suppress this issue.",
            category = Category.CORRECTNESS,
            priority = 7,
            severity = Severity.ERROR,
            implementation = Implementation(DirectLogDetector::class.java, Scope.JAVA_FILE_SCOPE)
        )
    }
}
