// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.safeDelete

import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.testFramework.SafeDeleteTestSupport.headlessSafeDelete
import org.jetbrains.kotlin.idea.refactoring.safeDelete.SafeDeleteAction
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleProjectFixture

/**
 * Runs the data of [AbstractFirMultiModuleSafeDeleteTest] through [headlessSafeDelete], as the MCP tool runs it.
 */
abstract class AbstractK2HeadlessMultiModuleSafeDeleteTest {
    private val fixture by kotlinMultiModuleFixture(projectFixture)

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        val action = SafeDeleteAction(headlessRunner = { element, config ->
            val liftParameterToExpected = config.get("liftParameterToExpected")?.asBoolean ?: true
            val optionValues = ModPlanOptionValues.EMPTY.with(ModPlanKotlinSafeDeleteOptions.DELETE_EXPECT_ACTUAL, liftParameterToExpected)
            // The second run of runRefactoringTest ignores the conflicts, as `force` would: the write leaves the blocking usages.
            headlessSafeDelete(fixture.project, listOf(element), optionValues, ignoreConflicts = BaseRefactoringProcessor.ConflictsInTestsException.isTestIgnore())
        })
        KotlinTestUtils.runTest({ doFirMultiModuleSafeDeleteTest(fixture, it, action) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinMultiModuleProjectFixture()
    }
}
