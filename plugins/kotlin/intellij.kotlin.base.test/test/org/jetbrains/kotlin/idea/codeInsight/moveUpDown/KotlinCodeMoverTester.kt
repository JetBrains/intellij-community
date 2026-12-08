// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.moveUpDown

import com.intellij.codeInsight.editorActions.moveLeftRight.MoveElementLeftAction
import com.intellij.codeInsight.editorActions.moveLeftRight.MoveElementRightAction
import com.intellij.codeInsight.editorActions.moveUpDown.LineMover
import com.intellij.codeInsight.editorActions.moveUpDown.MoveStatementDownAction
import com.intellij.codeInsight.editorActions.moveUpDown.MoveStatementUpAction
import com.intellij.codeInsight.editorActions.moveUpDown.StatementUpDownMover
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.actionSystem.EditorAction
import com.intellij.openapi.extensions.Extensions
import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.configureCodeStyleAndRun
import org.jetbrains.kotlin.idea.base.test.formatter.FormatSettingsUtil
import org.jetbrains.kotlin.idea.codeInsight.upDownMover.KotlinDeclarationMover
import org.jetbrains.kotlin.idea.codeInsight.upDownMover.KotlinExpressionMover
import org.jetbrains.kotlin.idea.formatter.kotlinCustomSettings
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

/**
 * Runs a "Move Statement" or a "Move Element Left/Right" test on [fixture].
 *
 * The main file of a test holds `<caret>` and the `// MOVE: up`, `down`, `left` or `right` directive.
 * The tester runs the action of the direction and compares the result with the `.after` file.
 * The `// IS_APPLICABLE: false` directive expects an action that changes nothing.
 * The formatter directives of the main file configure the code style for the action.
 *
 * When the result differs from the `.after` file, [KotlinTestUtils.assertEqualsToFile] compares it again.
 *
 * The tester runs on a background thread. It runs the action and the result check on the EDT.
 * Off the EDT, `checkResultByFile` wraps the comparison failure in a `RuntimeException`, and the second comparison does not run.
 */
@TestOnly
class KotlinCodeMoverTester(private val fixture: JavaCodeInsightTestFixture) {
    /**
     * Runs a "Move Statement" test of [path] that expects [KotlinDeclarationMover].
     */
    fun doTestClassBodyDeclaration(path: String) {
        doMoveStatementTest(path, KotlinDeclarationMover::class.java)
    }

    /**
     * Runs a "Move Statement" test of [path] that expects [KotlinExpressionMover].
     */
    fun doTestExpression(path: String) {
        doMoveStatementTest(path, KotlinExpressionMover::class.java)
    }

    /**
     * Runs a "Move Statement" test of [path] that expects [KotlinExpressionMover], with trailing commas allowed.
     */
    fun doTestExpressionWithTrailingComma(path: String) {
        doMoveStatementTest(path, KotlinExpressionMover::class.java, trailingComma = true)
    }

    /**
     * Runs a "Move Statement" test of [path] that expects [LineMover].
     */
    fun doTestLine(path: String) {
        doMoveStatementTest(path, LineMover::class.java)
    }

    /**
     * Runs a "Move Element Left/Right" test of [path].
     */
    fun doTestMoveLeftRight(path: String) {
        doTest(path) { _, _ -> }
    }

    private fun doMoveStatementTest(path: String, defaultMoverClass: Class<out StatementUpDownMover>, trailingComma: Boolean = false) {
        IgnoreTests.runTestIfNotDisabledByFileDirective(File(path).toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) {
            doTest(path, trailingComma) { isApplicableExpected, direction ->
                val movers = Extensions.getExtensions(StatementUpDownMover.STATEMENT_UP_DOWN_MOVER_EP)
                val info = StatementUpDownMover.MoveInfo()
                val actualMover = runReadAction {
                    movers.firstOrNull {
                        it.checkAvailable(fixture.editor, fixture.file, info, direction == "down")
                    }
                } ?: error("No mover found")

                assertEquals(defaultMoverClass.name, actualMover::class.java.name, "Unmatched movers")
                assertEquals(isApplicableExpected, info.toMove2 != null, "Invalid applicability")
            }
        }
    }

    private fun doTest(
        path: String,
        trailingComma: Boolean = false,
        isApplicableChecker: (isApplicableExpected: Boolean, direction: String) -> Unit,
    ) {
        val testFile = File(path)
        fixture.testDataPath = testFile.parent
        fixture.configureByFile(testFile.name)

        val fileText = FileUtil.loadFile(testFile, true)
        val direction = InTextDirectivesUtils.stringWithDirective(fileText, "MOVE")

        val action = when (direction) {
            "up" -> MoveStatementUpAction()
            "down" -> MoveStatementDownAction()
            "left" -> MoveElementLeftAction()
            "right" -> MoveElementRightAction()
            else -> error("Unknown direction: $direction")
        }

        val isApplicableString = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// IS_APPLICABLE: ")
        val isApplicableExpected = isApplicableString == null || isApplicableString == "true"

        isApplicableChecker(isApplicableExpected, direction)

        configureCodeStyleAndRun(
            project = fixture.project,
            configurator = {
                FormatSettingsUtil.createConfigurator(fileText, it).configureSettings()
                if (trailingComma) it.kotlinCustomSettings.ALLOW_TRAILING_COMMA = true
            }
        ) { invokeAndCheck(testFile, action, isApplicableExpected) }
    }

    private fun invokeAndCheck(testFile: File, action: EditorAction, isApplicableExpected: Boolean) {
        val editor = fixture.editor

        val actionDoesNothing = runInEdtAndGet {
            val before = editor.document.text
            runWriteAction { action.actionPerformed(editor, DataContext.EMPTY_CONTEXT) }
            editor.document.text == before
        }

        assertEquals(isApplicableExpected, !actionDoesNothing)

        if (isApplicableExpected) {
            val afterFile = File(testFile.parentFile, testFile.name + ".after")
            runInEdtAndWait {
                try {
                    fixture.checkResultByFile(afterFile.name)
                } catch (_: FileComparisonFailedError) {
                    KotlinTestUtils.assertEqualsToFile(afterFile, editor)
                }
            }
        }
    }
}
