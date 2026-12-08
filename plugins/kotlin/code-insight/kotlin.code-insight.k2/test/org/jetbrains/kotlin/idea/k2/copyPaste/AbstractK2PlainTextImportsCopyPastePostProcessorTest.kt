// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.copyPaste

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.KotlinCopyPasteTestUtil
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

/**
 * Runs the tests of the imports that a paste of plain text adds.
 *
 * The test file holds the target file name, the copied text, the target text and the expected text.
 * The test copies the text as plain text, pastes it into the target file, and compares the result with the expected text.
 * The copy and the paste run on the EDT.
 */
abstract class AbstractK2PlainTextImportsCopyPastePostProcessorTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        val testData = TestData.parse(File(path))

        KotlinCopyPasteTestUtil.withImportsOnPaste {
            fixture.configureByText("Copied.txt", testData.copiedText)
            runInEdtAndWait {
                fixture.editor.selectionModel.setSelection(0, fixture.editor.document.textLength)
                fixture.performEditorAction(IdeActions.ACTION_COPY)
            }

            fixture.configureByText(testData.targetFileName, testData.targetText)
            runInEdtAndWait { fixture.performEditorAction(IdeActions.ACTION_PASTE) }

            assertEquals(testData.expectedText, runReadAction { fixture.file.text })
        }
    }

    private data class TestData(
        val targetFileName: String,
        val copiedText: String,
        val targetText: String,
        val expectedText: String,
    ) {
        companion object {
            private const val TARGET_FILE_NAME_DIRECTIVE = "// TARGET_FILE_NAME:"
            private const val COPIED_TEXT_DIRECTIVE = "// COPIED_TEXT"
            private const val TARGET_TEXT_DIRECTIVE = "// TARGET_TEXT"
            private const val EXPECTED_TEXT_DIRECTIVE = "// EXPECTED_TEXT"

            fun parse(file: File): TestData {
                val text = FileUtil.loadFile(file, true)
                val targetFileName = text.lines()
                    .first { it.startsWith(TARGET_FILE_NAME_DIRECTIVE) }
                    .removePrefix(TARGET_FILE_NAME_DIRECTIVE)
                    .trim()

                return TestData(
                    targetFileName,
                    text.section(COPIED_TEXT_DIRECTIVE, TARGET_TEXT_DIRECTIVE),
                    text.section(TARGET_TEXT_DIRECTIVE, EXPECTED_TEXT_DIRECTIVE),
                    text.section(EXPECTED_TEXT_DIRECTIVE, endDirective = null),
                )
            }

            private fun String.section(startDirective: String, endDirective: String?): String {
                val sectionStart = indexOf(startDirective).takeIf { it >= 0 } ?: error("Missing $startDirective")
                val contentStart = indexOf('\n', sectionStart).takeIf { it >= 0 }?.plus(1) ?: length
                val contentEnd = if (endDirective == null) {
                    length
                } else {
                    indexOf(endDirective, contentStart).takeIf { it >= 0 } ?: error("Missing $endDirective")
                }

                return substring(contentStart, contentEnd).trimLineBreaks()
            }

            private fun String.trimLineBreaks(): String = trim('\n', '\r')
        }
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
