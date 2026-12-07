// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.rename

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.psi.PsiFile
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.rename.inplace.VariableInplaceRenameHandler
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.testFramework.fixtures.CodeInsightTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.refactoring.rename.handlers.RenameKotlinImplicitLambdaParameter
import org.jetbrains.kotlin.idea.test.createTextEditorBasedDataContext
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import kotlin.io.path.Path

/**
 * Renames the element at the caret of the main file [path] in place, and compares the result with the `.after` file.
 *
 * First the test adds the Java interface `JavaInterface` and the Kotlin files `KotlinInterface.kt` and `KotlinPropertyHolder.kt`.
 * The `IGNORE_K2` directive on the last line of the main file disables the test.
 * The `// RENAME:` directive selects the handler, and the `// NEW_NAME:` directive gives the new name.
 * Without a new name, the handler must refuse the in-place rename.
 * The expected file is `<main file>.k2.after`, else `<main file>.after`. After the comparison, [checkAfterRename] checks the main file.
 * The `// SHOULD_FAIL_WITH:` directive gives the expected message of a conflict or of an error hint.
 *
 * The in-place rename is a template sequence on the editor, so the data context, the handler and the template steps run in one
 * EDT block. The analysis is allowed there, as in the JUnit 3 test. The comparisons run after that block.
 */
fun doInplaceRenameTest(fixture: JavaCodeInsightTestFixture, path: String, checkAfterRename: (file: PsiFile) -> Unit = {}) {
    fixture.addClass("interface JavaInterface { void foo(); } ")
    fixture.addFileToProject("KotlinInterface.kt", "interface KotlinInterface")
    fixture.addFileToProject(
        "KotlinPropertyHolder.kt",
        "class KotlinPropertyHolder { var someField: String? = null; @JvmName(\"jvmFoo\") fun foo() {} }"
    )

    IgnoreTests.runTestIfNotDisabledByFileDirective(
        Path(path),
        IgnoreTests.DIRECTIVES.IGNORE_K2,
        directivePosition = IgnoreTests.DirectivePosition.LAST_LINE_IN_FILE
    ) {
        doTestWithoutIgnoreDirective(fixture, path, checkAfterRename)
    }
}

private fun doTestWithoutIgnoreDirective(fixture: JavaCodeInsightTestFixture, path: String, checkAfterRename: (file: PsiFile) -> Unit) {
    val project = fixture.project
    val fileName = File(path).relativeTo(File(fixture.testDataPath)).invariantSeparatorsPath
    val fileText = File(path).readText()
    withCustomCompilerOptions(fileText, project, fixture.module) {
        val file = fixture.configureByFile(fileName)
        val text = runReadAction { file.text }
        val newName = InTextDirectivesUtils.findStringWithPrefixes(text, "// NEW_NAME: ")
        val renameDirective =
            InTextDirectivesUtils.findStringWithPrefixes(text, "// RENAME: ") ?: error("`RENAME` handler is not specified")

        if (renameDirective == "lambdaParameter") {
            doImplicitLambdaParameterTest(fixture, file, RenameKotlinImplicitLambdaParameter(), newName)
            fixture.checkResultByFile("$fileName.after")
            return@withCustomCompilerOptions
        }

        val handler = when (renameDirective) {
            "member" -> KotlinMemberInplaceRenameHandler()
            "variable" -> KotlinVariableInplaceRenameHandler()
            else -> error("unknown rename handler $renameDirective")
        }

        try {
            runInplaceRenameOnEdt {
                val editor = fixture.editor
                val dataContext = createTextEditorBasedDataContext(project, editor, editor.caretModel.currentCaret)
                val element = TargetElementUtil.findTargetElement(
                    editor,
                    TargetElementUtil.ELEMENT_NAME_ACCEPTED or TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED
                ) ?: file.findElementForRename<KtNameReferenceExpression>(editor.caretModel.offset)

                assertNotNull(element)

                if (newName == null) {
                    assertFalse(handler.isRenaming(dataContext), "In-place rename is allowed for $element")
                } else {
                    assertTrue(handler.isRenaming(dataContext), "In-place rename not allowed for $element")
                    var throwable: Throwable? = null
                    CommandProcessor.getInstance().executeCommand(project, {
                        try {
                            CodeInsightTestUtil.doInlineRename(handler, newName, editor, element)
                        } catch (t: Throwable) {
                            throwable = t
                        }
                    }, null, null)
                    if (throwable != null) {
                        throw throwable!!
                    }
                }
            }

            if (newName != null) {
                val nameSuffix = ".k2"
                var afterFileName = "$fileName$nameSuffix.after"
                if (!File(fixture.testDataPath, afterFileName).exists()) {
                    afterFileName = "$fileName.after"
                }
                fixture.checkResultByFile(afterFileName)
                runReadAction { checkAfterRename(file) }
            }
        } catch (e: BaseRefactoringProcessor.ConflictsInTestsException) {
            val expectedMessage = InTextDirectivesUtils.findStringWithPrefixes(runReadAction { file.text }, "// SHOULD_FAIL_WITH: ")
            assertEquals(expectedMessage, e.messages.joinToString())
        } catch (e: CommonRefactoringUtil.RefactoringErrorHintException) {
            val expectedMessage = InTextDirectivesUtils.findStringWithPrefixes(runReadAction { file.text }, "// SHOULD_FAIL_WITH: ")
            assertEquals(expectedMessage, e.message?.replace("\n", " "))
        }
    }
}

private fun doImplicitLambdaParameterTest(
    fixture: JavaCodeInsightTestFixture,
    file: PsiFile,
    handler: VariableInplaceRenameHandler,
    newName: String?
) {
    TemplateManagerImpl.setTemplateTesting(fixture.testRootDisposable)
    runInplaceRenameOnEdt {
        val editor = fixture.editor
        val dataContext = createTextEditorBasedDataContext(fixture.project, editor, editor.caretModel.currentCaret)
        val element = file.findElementForRename<KtNameReferenceExpression>(editor.caretModel.offset)!!
        assertNotNull(element)

        assertTrue(handler.isRenaming(dataContext), "In-place rename not allowed for $element")

        val project = editor.project!!

        project.executeWriteCommand("rename test") {
            handler.invoke(project, editor, file, dataContext)
        }

        var state = TemplateManagerImpl.getTemplateState(editor)
        assert(state != null)
        val range = state!!.currentVariableRange
        assert(range != null)
        project.executeWriteCommand("replace string") {
            editor.document.replaceString(range!!.startOffset, range.endOffset, newName!!)
        }

        state = TemplateManagerImpl.getTemplateState(editor)
        assert(state != null)
        state!!.gotoEnd(false)
    }
}

@OptIn(KaAllowAnalysisOnEdt::class)
private fun runInplaceRenameOnEdt(action: () -> Unit) {
    runInEdtAndWait { allowAnalysisOnEdt(action) }
}
