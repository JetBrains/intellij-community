// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import junit.framework.TestCase.fail

/** Checks the PROBLEM directive against descriptions of problems at the caret. */
class LocalInspectionExpectation(private val expectedProblem: String?) {
    private val problemExpected: Boolean get() = expectedProblem != "none"

    fun <T> check(actualProblems: List<T>, description: (T) -> String?) {
        if (!problemExpected) {
            if (actualProblems.isNotEmpty()) {
                fail(
                    "No problems should have been detected at caret, but got ${actualProblems.size} problems:\n " +
                            actualProblems.joinToString(separator = "\n")
                )
            }
            return
        }

        if (actualProblems.isEmpty()) {
            fail("Expected at least one problem at caret, but got none")
        }

        if (expectedProblem != null && actualProblems.none { description(it) == expectedProblem }) {
            fail(
                "Expected the following problem at caret: $expectedProblem\n" +
                        "Active problems: ${actualProblems.joinToString(separator = "\n")}"
            )
        }
    }
}
