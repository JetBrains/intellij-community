// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.rename

import org.jetbrains.kotlin.idea.refactoring.rename.doMultiModuleRenameTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleProjectFixture
import org.junit.jupiter.api.Assertions.assertNotNull

/**
 * The tests of the legacy rename of Kotlin in several modules, run on the ModPlan engine. The known differences are in [KNOWN_GAPS], by
 * their reason, and such a test fails once the gap is gone.
 */
abstract class AbstractFirMultiModuleRenameOnModPlanTest {
    private val fixture by kotlinMultiModuleFixture(projectFixture)

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        val testName = fixture.heavyFixture.getTestName(false)
        if (testName.removePrefix("test") !in KNOWN_GAPS.values.flatten()) {
            doMultiModuleRenameTest(fixture, path, ::runRenameOnModPlan)
            return
        }
        val failure = runCatching { doMultiModuleRenameTest(fixture, path, ::runRenameOnModPlan) }.exceptionOrNull()
        assertNotNull(failure, "The known gap is gone: remove $testName from KNOWN_GAPS")
    }

    companion object {
        private val projectFixture = kotlinMultiModuleProjectFixture()
    }
}

private val KNOWN_GAPS: Map<String, List<String>> = mapOf(
)
