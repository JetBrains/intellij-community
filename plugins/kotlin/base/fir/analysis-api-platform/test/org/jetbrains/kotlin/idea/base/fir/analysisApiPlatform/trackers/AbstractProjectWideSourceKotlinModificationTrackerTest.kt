// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.trackers

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.platform.modification.createProjectWideSourceModificationTracker
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File
import kotlin.time.Duration.Companion.minutes

abstract class AbstractProjectWideSourceKotlinModificationTrackerTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs [doTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest(it) } }, javaClass, testDataFilePath)
    }

    private suspend fun doTest(path: String) {
        val testDataFile = File(path)
        val fileText = FileUtil.loadFile(testDataFile)
        val project = myFixture.project

        // The modification count is read before and after the edit in the editor of the test, so the whole sequence runs on the EDT.
        val (outOfBlock, isModified) = withContext(Dispatchers.EDT) {
            myFixture.configureByText(testDataFile.name, fileText)

            val outOfBlock = InTextDirectivesUtils.getPrefixedBoolean(fileText, "// OUT_OF_BLOCK:")
                ?: error("Please, specify should out of block change happen or not by `// OUT_OF_BLOCK:` directive")

            val tracker = project.createProjectWideSourceModificationTracker()
            val initialModificationCount = tracker.modificationCount

            applyModificationCommand(fileText)
            PsiDocumentManager.getInstance(project).commitAllDocuments()

            val afterTypingModificationCount = tracker.modificationCount
            outOfBlock to (initialModificationCount != afterTypingModificationCount)
        }
        assertEquals(outOfBlock, isModified)
    }

    private fun applyModificationCommand(fileText: String) {
        val shouldDeleteLine = InTextDirectivesUtils.isDirectiveDefined(fileText, "// DELETE_LINE")
        val textToType = InTextDirectivesUtils.findLineWithPrefixRemoved(fileText, "// TYPE:")

        if (shouldDeleteLine && textToType != null) {
            error("Cannot both delete a line and type text in the same test (as the order would be undefined).")
        }

        if (shouldDeleteLine) {
            val editor = myFixture.editor
            CommandProcessor.getInstance().executeCommand(
                myFixture.project,
                { EditorTestUtil.executeAction(editor, IdeActions.ACTION_EDITOR_DELETE_LINE, true) },
                "",
                null,
                editor.document,
            )
        } else {
            myFixture.type(textToType ?: DEFAULT_TEXT_TO_TYPE)
        }
    }

    companion object {
        const val DEFAULT_TEXT_TO_TYPE = "hello"

        private val projectFixture = kotlinProjectFixture()
    }
}