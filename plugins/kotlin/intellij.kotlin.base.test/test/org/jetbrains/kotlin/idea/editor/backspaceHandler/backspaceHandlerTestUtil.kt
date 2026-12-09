// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.editor.backspaceHandler

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the backspace handler test of [path] on [fixture].
 * The test configures `a.kt` with the text of [path], types Backspace at the caret,
 * and compares the result with the text of the `<path>.after` file.
 */
@TestOnly
fun doBackspaceHandlerTest(fixture: CodeInsightTestFixture, path: String) {
    fixture.configureByText("a.kt", loadFile(path))
    timeoutRunBlocking(timeout = 1.minutes) {
        withContext(Dispatchers.EDT) {
            EditorTestUtil.executeAction(fixture.editor, IdeActions.ACTION_EDITOR_BACKSPACE)
        }
    }
    fixture.checkResult(loadFile("$path.after"))
}

private fun loadFile(path: String) = FileUtil.loadFile(File(path), true)
