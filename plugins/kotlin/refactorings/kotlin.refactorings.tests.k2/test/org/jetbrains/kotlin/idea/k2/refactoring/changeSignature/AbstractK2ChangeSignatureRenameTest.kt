// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.changeSignature

import com.intellij.lang.LanguageRefactoringSupport
import com.intellij.openapi.application.runReadAction
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.refactoring.rename.checkMarkedRenameResult
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import java.io.File

/**
 * Renames the declaration at the caret with [KotlinChangeSignatureProcessor], and compares the result with the `.after` file.
 * The `// NEW_NAME:` directive gives the new name.
 * The `// SHOULD_FAIL_WITH:` directive gives the expected conflicts. Then the test makes no comparison.
 *
 * Only the processor runs on the EDT. The target search and the checks of the result run in a read action.
 */
abstract class AbstractK2ChangeSignatureRenameTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        val dataFile = File(path)
        val fileName = dataFile.name
        val project = fixture.project
        withCustomCompilerOptions(dataFile.readText(), project, fixture.module) {
            val file = fixture.configureByFile(fileName)
            val editor = fixture.editor
            val (expectedConflict, changeInfo) = runReadAction {
                val newName = InTextDirectivesUtils.findStringWithPrefixes(file.text, "// NEW_NAME: ")
                    ?: error("NEW_NAME is not specified")
                val expectedConflict = InTextDirectivesUtils.findStringWithPrefixes(file.text, "// SHOULD_FAIL_WITH: ")
                val handler = LanguageRefactoringSupport.getInstance().forContext(file)?.changeSignatureHandler
                    ?: error("Change signature handler is not available")
                val element = handler.findTargetMember(file, editor) as KtElement
                val declaration = KotlinChangeSignatureHandler.findDeclaration(element, element, project, editor) as KtNamedDeclaration
                expectedConflict to KotlinChangeInfo(KotlinMethodDescriptor(declaration)).apply { this.newName = newName }
            }

            try {
                runInEdtAndWait {
                    KotlinChangeSignatureProcessor(project, changeInfo).run()
                }
            }
            catch (e: BaseRefactoringProcessor.ConflictsInTestsException) {
                assertEquals(expectedConflict, e.messages.joinToString())
                return@withCustomCompilerOptions
            }

            if (expectedConflict != null) {
                fail<Unit>("Expected conflict: $expectedConflict")
            }
            fixture.checkResultByFile("$fileName.after")
            runReadAction { checkMarkedRenameResult(file as KtFile) }
        }
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
