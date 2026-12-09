// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.navigation

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.util.TextRange
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

/**
 * The action of the "Go to Declaration" tests.
 */
const val GOTO_DECLARATION_ACTION: String = "GotoDeclaration"

/**
 * The action of the "Go to Type Declaration" tests.
 */
const val GOTO_TYPE_DECLARATION_ACTION: String = IdeActions.ACTION_GOTO_TYPE_DECLARATION

/**
 * The action of the "Move to Next Method" tests, see [com.intellij.codeInsight.navigation.actions.MethodDownAction].
 */
const val MOVE_TO_NEXT_METHOD_ACTION: String = "MethodDown"

/**
 * Returns the descriptor of a goto action test from the name of its [mainFile].
 * A name that ends with `Runtime` selects the Kotlin runtime, and a name that ends with `Stdlib` selects the stdlib with sources.
 * Any other name selects [defaultDescriptor]. The file directives select no descriptor.
 */
@TestOnly
fun gotoActionTestDescriptor(mainFile: File, defaultDescriptor: LightProjectDescriptor): LightProjectDescriptor {
    val testName = mainFile.nameWithoutExtension.lowercase()
    return when {
        testName.endsWith("runtime") -> KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        testName.endsWith("stdlib") -> ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
        else -> defaultDescriptor
    }
}

/**
 * Runs the goto action test of the `.test` file [testPath] on [fixture].
 *
 * The first part of the test file holds the caret, and the last part is the expected result.
 * The parts between them are the dependencies, and the fixture opens them first.
 * After the action [actionName], the test compares the text with the caret of the selected editor with the expected result.
 * When the action selects another editor, the test compares only the line with the caret.
 * A test with the `IGNORE_K2` directive must fail.
 *
 * [beforeAction] runs on the EDT just before the action, in the same EDT block.
 */
@TestOnly
fun doGotoActionTest(
    fixture: JavaCodeInsightTestFixture,
    testPath: String,
    actionName: String,
    beforeAction: (JavaCodeInsightTestFixture) -> Unit = {},
) {
    IgnoreTests.runTestIfNotDisabledByFileDirective(
        testFile = Path.of(testPath),
        disableTestDirective = IgnoreTests.DIRECTIVES.IGNORE_K2
    ) {
        val parts = KotlinTestUtils.loadBeforeAfterAndDependenciesText(testPath)

        val firstFile = parts.first()
        val lastFile = parts.last()

        withCustomCompilerOptions(firstFile.content, fixture.project, fixture.module) {
            timeoutRunBlocking(timeout = 2.minutes) {
                for (index in 1 until (parts.size - 1)) {
                    val testFile = parts[index]
                    val fileType = FileTypeManager.getInstance().getFileTypeByExtension(testFile.name.substringAfterLast("."))
                    fixture.configureByText(fileType, testFile.content)
                }

                val firstFileType = FileTypeManager.getInstance().getFileTypeByExtension(firstFile.name.substringAfterLast("."))
                fixture.configureByText(firstFileType, firstFile.content)

                val (editor, currentEditor) = withContext(Dispatchers.EDT) {
                    beforeAction(fixture)
                    fixture.performEditorAction(actionName)
                    val fileEditorManager = FileEditorManager.getInstance(fixture.project) as FileEditorManagerEx
                    fixture.editor to (fileEditorManager.selectedTextEditor ?: fixture.editor)
                }

                if (currentEditor == editor) {
                    val afterText = readAction {
                        val text = fixture.getDocument(fixture.file).text
                        StringBuilder(text).insert(editor.caretModel.offset, "<caret>").toString().trim()
                    }
                    val expectedText = lastFile.content.trim()
                    if (expectedText != afterText) {
                        throw FileComparisonFailedError("The text with the caret is different", expectedText, afterText, testPath, null)
                    }
                }
                else {
                    val withCaret = readAction { lineWithCaret(currentEditor) }
                    assertEquals(lastFile.content, withCaret)
                }
            }
        }
    }
}

private fun lineWithCaret(editor: Editor): String {
    val fileOffset = editor.caretModel.offset
    val lineNumber = editor.document.getLineNumber(fileOffset)
    val lineStart = editor.document.getLineStartOffset(lineNumber)
    val lineEnd = editor.document.getLineEndOffset(lineNumber)
    val inLineOffset = fileOffset - lineStart

    val line = editor.document.getText(TextRange(lineStart, lineEnd))
    return with(StringBuilder()) {
        append(line)
        insert(inLineOffset, "<caret>")
        toString()
    }
}

/**
 * Runs the "Move to Next Method" test of [testPath] on [fixture], as [doGotoActionTest] does.
 *
 * Before the action, the `// NAVIGATE_TO_ELEMENT: <class>[#<member>]` directive of the file with the caret opens the class
 * and puts the caret on it, or on its member.
 */
@TestOnly
fun doMoveToNextMethodTest(fixture: JavaCodeInsightTestFixture, testPath: String) {
    doGotoActionTest(fixture, testPath, MOVE_TO_NEXT_METHOD_ACTION, ::moveToNavigateToElement)
}

private fun moveToNavigateToElement(fixture: JavaCodeInsightTestFixture) {
    val documentText = fixture.editor.document.text
    val navigateToElement = InTextDirectivesUtils.findLineWithPrefixRemoved(documentText, "// NAVIGATE_TO_ELEMENT: ") ?: return
    val className = navigateToElement.substringBefore("#")
    val navigationElement = fixture.findClass(className).navigationElement
    fixture.openFileInEditor(navigationElement.containingFile.virtualFile)
    fixture.editor.caretModel.moveToOffset(navigationElement.textOffset)
    navigateToElement.substringAfter("#", "").takeIf { it.isNotEmpty() }?.let { methodName ->
        val declaration = (navigationElement as? KtClassOrObject)?.declarations?.firstOrNull { it.name == methodName }
        if (declaration != null) {
            fixture.editor.caretModel.moveToOffset(declaration.textOffset)
        }
    }
}
