// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.imports

import org.jetbrains.kotlin.idea.imports.autoImportTestDescriptor
import org.jetbrains.kotlin.idea.imports.doAutoImportTest
import org.jetbrains.kotlin.idea.imports.setupFilteringAutoImportEnvironment
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import java.io.File

/**
 * Runs the auto-import tests of [doAutoImportTest] with a test [org.jetbrains.kotlin.idea.codeInsight.KotlinAutoImportsFilter].
 * The directives of the main file of the test directory select the descriptor.
 */
abstract class AbstractK2FilteringAutoImportTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = ::autoImportTestDescriptor)

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            doAutoImportTest(myFixture, path, autoImportTestDescriptor(File(path)), ::setupFilteringAutoImportEnvironment)
        }, javaClass, testDataFilePath)
    }

    private companion object {
        val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }
}
