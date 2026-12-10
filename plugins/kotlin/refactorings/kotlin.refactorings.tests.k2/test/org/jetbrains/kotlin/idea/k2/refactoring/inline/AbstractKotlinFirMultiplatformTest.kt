// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.inline

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.lang.refactoring.InlineActionHandler
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.configureMultiPlatformModuleStructure
import org.jetbrains.kotlin.idea.test.kotlinLightMultiplatformCodeInsightFixture
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.fail
import java.io.File

/**
 * Runs the inline refactoring at the caret of the main file of a multiplatform test on the light multiplatform project.
 * Without a `// CONFLICT: ` directive, it compares the result with `<test name>.after.kt`.
 * With such directives, it expects a conflict whose message contains each of them.
 */
abstract class AbstractKotlinFirMultiplatformTest {
    private val myFixture by kotlinLightMultiplatformCodeInsightFixture()

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String): Unit = timeoutRunBlocking {
        val expectedConflicts = InTextDirectivesUtils.findLinesWithPrefixesRemoved(File(path).readText(), "// CONFLICT: ")
        val virtualFile = withContext(Dispatchers.EDT) {
            myFixture.configureMultiPlatformModuleStructure(path).mainFile
        }
        require(virtualFile != null)

        myFixture.configureFromExistingVirtualFile(virtualFile)
        val (targetElement, handler) = readAction {
            val targetElement = TargetElementUtil.findTargetElement(
                myFixture.editor,
                TargetElementUtil.ELEMENT_NAME_ACCEPTED or TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED
            )
            val handler = if (targetElement != null)
                InlineActionHandler.EP_NAME.extensions.firstOrNull { it.canInlineElement(targetElement) }
            else
                null
            targetElement to handler
        }

        if (handler != null) {
            if (expectedConflicts.isEmpty()) {
                withContext(Dispatchers.EDT) {
                    handler.inlineElement(myFixture.project, myFixture.editor, targetElement)
                }
                myFixture.checkResultByFile("${File(path).nameWithoutExtension}.after.kt")
            }
            else {
                try {
                    withContext(Dispatchers.EDT) {
                        handler.inlineElement(myFixture.project, myFixture.editor, targetElement)
                    }
                    fail("Expected a conflict")
                }
                catch (e: BaseRefactoringProcessor.ConflictsInTestsException) {
                    assertTrue(expectedConflicts.all { it in e.message.orEmpty() }, "Conflicts: ${e.message}")
                }
            }
        } else {
            fail("No refactoring handler available")
        }
    }
}
