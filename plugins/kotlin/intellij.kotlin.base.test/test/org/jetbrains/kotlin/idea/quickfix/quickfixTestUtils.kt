// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.quickfix

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.quickFix.ActionHint
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.impl.ShowIntentionActionsHandler
import com.intellij.modcommand.ActionContext
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiFile
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.util.application.executeCommand
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.fail
import java.io.File

fun findInspectionFile(startDir: File): File? {
    return findInspectionFile(startDir, ".inspection")
}

fun findInspectionFile(startDir: File, inspectionFileName: String): File? {
    var currentDir: File? = startDir
    while (currentDir != null) {
        val inspectionFile = File(currentDir, inspectionFileName)
        if (inspectionFile.exists()) {
            return inspectionFile
        }
        currentDir = currentDir.parentFile
    }
    return null
}

/**
 * Finds the action of [text] at the caret of [editor] in [psiFile], checks its availability, and invokes it.
 *
 * When [actionHint] is set, it finds and checks the action. Otherwise, the action name pattern of [text] finds it.
 * When the action must not be available and no action matches, [checkAvailableActionsAreExpected] checks the available actions.
 * After the invocation, the action must not be available again, unless [shouldBeAvailableAfterExecution] is `true`.
 * [testFilePath] names the test in the failure messages. Call it on the EDT.
 */
fun doQuickFixAction(
    mainFile: File,
    text: String,
    psiFile: PsiFile,
    editor: Editor,
    actionShouldBeAvailable: Boolean,
    testFilePath: String,
    actionHint: ActionHint?,
    getAvailableActions: () -> List<IntentionAction>,
    doHighlighting: () -> List<HighlightInfo>,
    shouldBeAvailableAfterExecution: Boolean = false,
    checkAvailableActionsAreExpected: (File, Collection<IntentionAction>) -> Unit = { file, collection ->
        DirectiveBasedActionUtils.checkAvailableActionsAreExpected(
            psiFile, file, collection, actionsListDirectives = arrayOf(
                DirectiveBasedActionUtils.K2_ACTIONS_LIST_DIRECTIVE,
                DirectiveBasedActionUtils.K1_ACTIONS_LIST_DIRECTIVE
            )
        )
    }
) {
    val pattern = IntentionActionNamePattern(text)
    val availableActions = getAvailableActions()
    val project = psiFile.project
    val action = runInEdtAndGet {
        if (actionHint != null) {
            val actionContext = ActionContext.from(editor, psiFile)
            ActionUtil.underModalProgress(project, "") {
                runReadAction {
                    actionHint.findAndCheck(availableActions, actionContext) {
                        "Intention action with text '$text' is not ${if (actionShouldBeAvailable) "available" else "not available"}"
                    }
                }
            }
        } else {
            pattern.findActionByPattern(availableActions, acceptMatchByFamilyName = !actionShouldBeAvailable)
        }
    }

    if (action == null) {
        if (actionShouldBeAvailable) {
            val texts = runInEdtAndGet {
                availableActions.filter {
                    ShowIntentionActionsHandler.availableFor(psiFile, editor, editor.caretModel.offset, it)
                }.map(IntentionAction::getText)
            }
            val infos = doHighlighting()
            fail<Unit>(
                "Action with text '" + text + "' is not available in test " + testFilePath + "\n" +
                        "Available actions (" + texts.size + "): \n" +
                        StringUtil.join(texts, "\n") +
                        "\nActions:\n" +
                        StringUtil.join(availableActions, "\n") +
                        "\nInfos:\n" +
                        StringUtil.join(infos, "\n")
            )
        } else {
            runInEdtAndWait { checkAvailableActionsAreExpected(mainFile, availableActions) }
        }
    } else {
        if (!actionShouldBeAvailable) {
            fail<Unit>("Action '$text' is available (but must not) in test $testFilePath")
        }

        runInEdtAndWait {
            project.executeCommand("") { CodeInsightTestFixtureImpl.invokeIntention(action, psiFile, editor) }
        }

        if (!shouldBeAvailableAfterExecution) {
            val availableAfterExecution = getAvailableActions()
            runInEdtAndWait {
                val afterActions = pattern.findActionsByPattern(availableAfterExecution, acceptMatchByFamilyName = true)

                if (afterActions.isNotEmpty()) {
                    val plural = afterActions.size > 1
                    val afterActionsText = afterActions.joinToString { "'" + it.text + "'" }
                    assertFalse(
                        afterActionsText == "'$text'",
                        "Action" +
                                ("s".takeIf { plural } ?: "") +
                                " $afterActionsText " +
                                ("are".takeIf { plural } ?: "is") +
                                " still available after its invocation in test $testFilePath"
                    )
                }
            }
        }
    }
}
