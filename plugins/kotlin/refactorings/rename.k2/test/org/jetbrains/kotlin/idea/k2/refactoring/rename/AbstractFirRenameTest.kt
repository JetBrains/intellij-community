// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.rename

import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

/**
 * Runs the rename test data with the legacy rename. See [doFirRenameTest] for the test.
 * The configuration file of each test selects its descriptor with [firRenameProjectDescriptor].
 */
abstract class AbstractFirRenameTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = ::firRenameProjectDescriptor)

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doFirRenameTest(fixture, it) }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        fixture.project.invalidateCaches()
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(FIR_RENAME_DESCRIPTOR)
    }
}
