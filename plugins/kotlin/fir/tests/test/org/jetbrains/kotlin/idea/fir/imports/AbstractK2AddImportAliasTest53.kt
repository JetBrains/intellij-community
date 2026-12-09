// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.imports

import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.ImportsTestResult
import org.jetbrains.kotlin.doImportsTest
import org.jetbrains.kotlin.idea.k2.refactoring.introduceImportAlias.KotlinIntroduceImportAliasHandler
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression

/**
 * Runs the import tests of [doImportsTest]: the test introduces an import alias for the reference at the caret.
 */
abstract class AbstractK2AddImportAliasTest53 {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        doImportsTest(myFixture, path, runInWriteCommand = false) { file ->
            val element = findNameReferenceExpression(myFixture, file)
            KotlinIntroduceImportAliasHandler.doRefactoring(myFixture.project, myFixture.editor, element)
            ImportsTestResult()
        }
    }

    private fun findNameReferenceExpression(fixture: JavaCodeInsightTestFixture, file: KtFile): KtNameReferenceExpression {
        val offset = fixture.caretOffset
        var element = file.findElementAt(offset)
        while (element != null) {
            if (element is KtNameReferenceExpression || element is KtFile) break
            if (offset !in element.textRange) break
            element = element.parent
        }
        return element as? KtNameReferenceExpression
            ?: throw AssertionError("caret has to be placed at KtNameReferenceExpression, current position at $offset")
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
