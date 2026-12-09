// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.imports

import org.jetbrains.kotlin.ImportsTestResult
import org.jetbrains.kotlin.doImportsTest
import org.jetbrains.kotlin.idea.base.psi.imports.addImport
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.name.FqName

/**
 * Runs the import tests of [doImportsTest]: the test adds the import of the `// IMPORT:` directive to the test file.
 */
abstract class AbstractK2AddImportTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        doImportsTest(myFixture, path) { file ->
            var descriptorName = InTextDirectivesUtils.stringWithDirective(file.text, "IMPORT")
            if (descriptorName.startsWith("class:")) {
                descriptorName = descriptorName.substring("class:".length).trim()
            }

            file.addImport(FqName(descriptorName))
            ImportsTestResult()
        }
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
