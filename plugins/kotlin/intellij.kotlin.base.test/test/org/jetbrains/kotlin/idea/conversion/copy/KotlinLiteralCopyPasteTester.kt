// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.conversion.copy

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.KotlinCopyPasteTestUtil
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import java.io.File

/**
 * Runs a test of the paste into a Kotlin string literal on [fixture].
 *
 * The tester copies the text of the test file, pastes it into the `.to.kt` or `.kt` target file,
 * and compares the result with the expected file.
 * Without the target file, the target is an empty file of the `to` package.
 * The tester turns on the imports on paste for the test.
 *
 * The tester runs on a background thread. The copy and the paste run on the EDT.
 * After the paste, the tester waits for the jobs of the paste.
 */
@TestOnly
class KotlinLiteralCopyPasteTester(private val fixture: JavaCodeInsightTestFixture) {
    /**
     * Runs the test of the text file [path]. The tester copies the selection of the file, or all the text without a selection.
     * The target is the `.kt` file of the same name.
     * [expectedFile] gives the expected file of the test file. By default, it is the `.expected.kt` file.
     */
    fun doTextToKotlinTest(path: String, expectedFile: (testFile: File) -> File = ::defaultExpectedFile) {
        val testFile = File(path)
        val fileName = testFile.name
        val targetFileName = fileName.replace(".txt", ".kt")
        fixture.testDataPath = testFile.parent

        KotlinCopyPasteTestUtil.withImportsOnPaste {
            fixture.configureByFile(fileName)

            runInEdtAndWait {
                val editor = fixture.editor
                val fileText = editor.document.text
                if (!editor.selectionModel.hasSelection())
                    editor.selectionModel.setSelection(0, fileText.length)

                fixture.performEditorAction(IdeActions.ACTION_COPY)
            }

            KotlinCopyPasteTestUtil.configureTargetFile(fixture, testFile.parentFile, targetFileName)

            runInEdtAndWait { fixture.performEditorAction(IdeActions.ACTION_PASTE) }
            KotlinCopyPasteTestUtil.waitForAsyncPasteCompletion(fixture.project)

            KotlinTestUtils.assertEqualsToFile(expectedFile(testFile), runReadAction { fixture.file.text })
        }
    }

    /**
     * Runs the test of the Kotlin file [path]. The tester copies the selection of the file.
     * The target is the `.to.kt` file of the same name. The expected file is the `.expected.kt` file.
     */
    fun doKotlinToKotlinTest(path: String) {
        val testFile = File(path)
        val fileName = testFile.name
        fixture.testDataPath = testFile.parent

        KotlinCopyPasteTestUtil.withImportsOnPaste {
            fixture.configureByFile(fileName)

            runInEdtAndWait { fixture.performEditorAction(IdeActions.ACTION_COPY) }

            KotlinCopyPasteTestUtil.configureTargetFile(fixture, testFile.parentFile, fileName.replace(".kt", ".to.kt"))

            runInEdtAndWait { fixture.performEditorAction(IdeActions.ACTION_PASTE) }
            KotlinCopyPasteTestUtil.waitForAsyncPasteCompletion(fixture.project)

            KotlinTestUtils.assertEqualsToFile(defaultExpectedFile(testFile), runReadAction { fixture.file.text })
        }
    }

    private fun defaultExpectedFile(testFile: File): File = File(testFile.parent, testFile.nameWithoutExtension + ".expected.kt")
}
