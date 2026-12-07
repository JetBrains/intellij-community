// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.rename

import org.jetbrains.kotlin.idea.refactoring.rename.doMultiModuleRenameTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleProjectFixture

/**
 * Runs the rename test data in several modules with the legacy rename. See [doMultiModuleRenameTest].
 * The tests of a class share one project.
 */
abstract class AbstractFirMultiModuleRenameTest {
    private val fixture by kotlinMultiModuleFixture(projectFixture)

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doMultiModuleRenameTest(fixture, it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinMultiModuleProjectFixture()
    }
}
