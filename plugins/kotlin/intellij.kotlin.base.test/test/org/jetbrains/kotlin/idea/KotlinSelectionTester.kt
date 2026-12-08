// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea

import com.intellij.openapi.application.runReadAction
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.fixtures.CodeInsightTestUtil
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.codeinsight.utils.getExpressionShortText
import org.jetbrains.kotlin.idea.refactoring.getSmartSelectSuggestions
import org.jetbrains.kotlin.idea.refactoring.introduce.IntroduceRefactoringException
import org.jetbrains.kotlin.idea.refactoring.selectElement
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.util.ElementKind
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import java.io.File

/**
 * Runs the expression selection, smart selection and word selection tests on [fixture].
 *
 * The tester runs on a background thread. It runs the selection actions on the EDT.
 */
@TestOnly
class KotlinSelectionTester(private val fixture: CodeInsightTestFixture) {
    /**
     * Runs the expression selection test of the file [path].
     * The last comment of the file holds the expected expression. An empty comment expects no expression.
     */
    fun doTestExpressionSelection(path: String) {
        val testFile = File(path)
        fixture.testDataPath = testFile.parent
        fixture.configureByFile(testFile.name)
        val ktFile = fixture.file as KtFile
        val expectedExpression = runReadAction { KotlinTestUtils.getLastCommentInFile(ktFile) }

        runInEdtAndWait {
            try {
                selectElement(fixture.editor, ktFile, ElementKind.EXPRESSION) {
                    assertNotNull(it, "Selected expression mustn't be null")
                    assertEquals(expectedExpression, it?.text)
                }
            } catch (e: IntroduceRefactoringException) {
                assertEquals(expectedExpression, "")
            }
        }
    }

    /**
     * Runs the smart selection test of the file [path].
     * The last comment of the file holds the expected suggestions at the caret, one on each line.
     */
    fun doTestSmartSelection(path: String) {
        val testFile = File(path)
        fixture.testDataPath = testFile.parent
        fixture.configureByFile(testFile.name)

        runReadAction {
            val ktFile = fixture.file as KtFile
            val expectedResultText = KotlinTestUtils.getLastCommentInFile(ktFile)
            val elements = getSmartSelectSuggestions(ktFile, fixture.editor.caretModel.offset, ElementKind.EXPRESSION)
            assertEquals(expectedResultText, elements.joinToString(separator = "\n", transform = ::getExpressionShortText))
        }
    }

    /**
     * Runs the word selection test of the directory [path].
     * The directory holds `0.kt` with the caret, and `1.kt`, `2.kt` and so on with the expected selection after each step.
     *
     * When a step differs from its file, [KotlinTestUtils.assertEqualsToFile] compares the editor with the file again.
     */
    fun doTestWordSelection(path: String) {
        val dir = File(path)
        val dirName = dir.name
        fixture.testDataPath = dir.parent
        val filesCount = dir.listFiles()!!.size
        val afterFiles = arrayOfNulls<String>(filesCount - 1)
        for (i in 1 until filesCount) {
            afterFiles[i - 1] = dirName + File.separator + i + ".kt"
        }

        runInEdtAndWait {
            try {
                CodeInsightTestUtil.doWordSelectionTest(fixture, dirName + File.separator + "0.kt", *afterFiles)
            } catch (error: FileComparisonFailedError) {
                KotlinTestUtils.assertEqualsToFile(File(error.filePath!!), fixture.editor)
            } catch (error: AssertionError) {
                val message = error.message
                val failedFilePath = message!!.substring(0, message.indexOf(":"))
                KotlinTestUtils.assertEqualsToFile(File(failedFilePath), fixture.editor)
            }
        }
    }
}
