// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.intentions.declarations

import com.intellij.codeInsight.editorActions.JoinLinesHandler
import com.intellij.ide.DataManager
import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtFile
import java.io.File

/**
 * Runs a "Join Lines" test on [fixture].
 *
 * The main file of a test holds `<caret>`. The tester joins the lines at the caret and compares the result with the `.after` file.
 * Then [checkForErrorsAfter] checks the result in a read action.
 * A directive of [skipErrorsAfterCheckDirectives] in the result skips this check.
 *
 * The tester runs on a background thread. It joins the lines on the EDT.
 */
@TestOnly
class KotlinJoinLinesTester(
    private val fixture: JavaCodeInsightTestFixture,
    private val checkForErrorsAfter: (mainFile: File, ktFile: KtFile, fileText: String) -> Unit,
    private val skipErrorsAfterCheckDirectives: List<String> = DEFAULT_SKIP_ERRORS_AFTER_CHECK_DIRECTIVES,
) {
    /**
     * Runs the test of the main file [path].
     */
    fun doTest(path: String) {
        val testFile = File(path)
        fixture.testDataPath = testFile.parent
        fixture.configureByFile(testFile.name)

        runInEdtAndWait {
            val editor = fixture.editor
            val dataContext = DataManager.getInstance().getDataContext(editor.contentComponent)

            fixture.project.executeWriteCommand("Join lines") {
                JoinLinesHandler(null).execute(editor, editor.caretModel.currentCaret, dataContext)
            }
        }

        fixture.checkResultByFile(testFile.name + ".after")
        runReadAction {
            val ktFile = fixture.file as KtFile
            checkForUnexpectedErrors(testFile, ktFile, ktFile.text)
        }
    }

    private fun checkForUnexpectedErrors(mainFile: File, ktFile: KtFile, fileText: String) {
        val skipErrorsAfterCheck = InTextDirectivesUtils.findLinesWithPrefixesRemoved(
            fileText,
            *skipErrorsAfterCheckDirectives.toTypedArray()
        ).isNotEmpty()
        if (!skipErrorsAfterCheck) {
            checkForErrorsAfter(mainFile, ktFile, fileText)
        }
    }

    companion object {
        val DEFAULT_SKIP_ERRORS_AFTER_CHECK_DIRECTIVES: List<String> =
            listOf(IgnoreTests.DIRECTIVES.IGNORE_K2, DirectiveBasedActionUtils.DISABLE_ERRORS_DIRECTIVE, "// SKIP_ERRORS_AFTER")
    }
}
