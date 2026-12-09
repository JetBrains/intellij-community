// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.editor.commenter

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.configureCodeStyleAndRun
import org.jetbrains.kotlin.idea.base.test.formatter.FormatSettingsUtil
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils.ACTION_DIRECTIVE
import org.jetbrains.kotlin.test.InTextDirectivesUtils
import java.io.File

/**
 * Runs the commenter test of [testPath] on [fixture].
 * The [ACTION_DIRECTIVE] directive of the file selects the line comment action (`line`) or the block comment action (`block`).
 * The [FormatSettingsUtil] directives set the code style.
 * The test runs the action at the caret, and compares the result with the `<testPath>.after` file.
 */
@TestOnly
fun doCommenterTest(fixture: CodeInsightTestFixture, testPath: String) {
    val fileText = FileUtil.loadFile(File(testPath))
    configureCodeStyleAndRun(
        project = fixture.project,
        configurator = {
            FormatSettingsUtil.createConfigurator(fileText, it).configureSettings()
        },
        body = {
            doTest(fixture, fileText, testPath)
        }
    )
}

private fun doTest(fixture: CodeInsightTestFixture, text: String, testPath: String) {
    val action = InTextDirectivesUtils.findStringWithPrefixes(text, ACTION_DIRECTIVE)
        ?: error("'${ACTION_DIRECTIVE}' directive is not found")

    val actionId = when (action) {
        "line" -> IdeActions.ACTION_COMMENT_LINE
        "block" -> IdeActions.ACTION_COMMENT_BLOCK
        else -> error("unexpected '$action' action")
    }

    fixture.configureByFile(testPath)
    // The fixture runs the action on the EDT.
    fixture.performEditorAction(actionId)
    fixture.checkResultByFile(File("$testPath.after").toRelativeString(File(fixture.testDataPath)))
}
