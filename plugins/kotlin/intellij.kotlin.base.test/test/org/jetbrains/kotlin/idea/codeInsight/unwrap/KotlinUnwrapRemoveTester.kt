// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.unwrap

import com.intellij.codeInsight.unwrap.Unwrapper
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.executeCommand
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File

/**
 * Runs an "Unwrap/Remove" test on [fixture].
 *
 * The main file of a test holds `<caret>`. The tester applies the unwrapper of the `// OPTION:` index, or the first one,
 * and compares the result with the `.after` file.
 * The `// IS_APPLICABLE: false` directive expects no unwrapper of the expected class.
 *
 * The tester runs on a background thread. It unwraps on the EDT.
 */
@TestOnly
class KotlinUnwrapRemoveTester(private val fixture: JavaCodeInsightTestFixture) {
    /**
     * Runs the test of the main file [path]. The applied unwrapper must be of [unwrapperClass].
     */
    fun doTest(path: String, unwrapperClass: Class<out Unwrapper>) {
        val testFile = File(path)
        fixture.testDataPath = testFile.parent
        fixture.configureByFile(testFile.name)

        val project = fixture.project
        val editor = fixture.editor
        val file = fixture.file
        val fileText = runReadAction { file.text }
        val isApplicableString = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// IS_APPLICABLE: ")
        val isApplicableExpected = isApplicableString == null || isApplicableString == "true"
        val option = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// OPTION: ")
        val optionIndex = option?.toInt() ?: 0

        val unwrappersWithPsi = runReadAction { KotlinUnwrapDescriptor().collectUnwrappers(project, editor, file) }
        if (isApplicableExpected) {
            val selectedUnwrapperWithPsi = unwrappersWithPsi[optionIndex]
            assertEquals(unwrapperClass, selectedUnwrapperWithPsi.second.javaClass)
            val first = selectedUnwrapperWithPsi.first

            runInEdtAndWait {
                executeCommand(project, "Test") {
                    runWriteAction {
                        selectedUnwrapperWithPsi.second.unwrap(editor, first)
                    }
                }
            }

            fixture.checkResultByFile(testFile.name + ".after")
        } else {
            assertTrue(unwrappersWithPsi.all { it.second.javaClass != unwrapperClass })
        }
    }
}
