// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.intentions

import com.intellij.codeInsight.hints.InlayHintsProvider
import com.intellij.codeInsight.hints.InlayHintsProviderFactory
import com.intellij.codeInsight.hints.InlayHintsSettings
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.impl.ShowIntentionActionsHandler
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.ModCommandAction
import com.intellij.modcommand.ModCommandExecutor
import com.intellij.modcommand.ModCompositeCommand
import com.intellij.modcommand.ModDisplayMessage
import com.intellij.modcommand.ModShowConflicts
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiFile
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.KotlinTestHelpers
import org.jetbrains.kotlin.idea.base.test.configureCodeStyleAndRun
import org.jetbrains.kotlin.idea.base.test.formatter.FormatSettingsUtil
import org.jetbrains.kotlin.idea.base.test.intentions.computeOnBackground
import org.jetbrains.kotlin.idea.base.test.registerDirectiveBasedChooserOptionInterceptor
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils.KEEP_ACTIONS_LIST_ORDER_DIRECTIVE
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.configureRegistryAndRun
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.util.application.executeCommand
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File

/**
 * Runs an intention test on [fixture].
 *
 * The main file of a test holds `<caret>`. The nearest `.intention` file above the main file holds the class name of the intention.
 * The extra files of the test are `<name>.1.kt`, `<name>.2.java` and so on.
 * The tester applies the intention and compares each file with its `.after` file.
 * The `// IS_APPLICABLE: false` directive expects an intention that is not available.
 * The `// SHOULD_FAIL_WITH:` directive expects the conflict or error message of the intention.
 * The `// NEW_NAME:` directive renames the element of the template that the intention starts.
 *
 * The parameters configure the checks:
 * - [checkForErrorsBefore] and [checkForErrorsAfter] check the main file. They run on the EDT.
 * - A directive of [skipErrorsBeforeCheckDirectives] or [skipErrorsAfterCheckDirectives] in the main file skips the check.
 *
 * The tester runs on a background thread. It moves to the EDT itself where it must.
 * Call [resetInlayHints] after each test.
 */
@TestOnly
class KotlinIntentionTester(
    private val fixture: JavaCodeInsightTestFixture,
    private val checkForErrorsBefore: (mainFile: File, ktFile: KtFile, fileText: String) -> Unit,
    private val checkForErrorsAfter: (mainFile: File, ktFile: KtFile, fileText: String) -> Unit,
    private val skipErrorsBeforeCheckDirectives: List<String> = DEFAULT_SKIP_ERRORS_BEFORE_CHECK_DIRECTIVES,
    private val skipErrorsAfterCheckDirectives: List<String> = DEFAULT_SKIP_ERRORS_AFTER_CHECK_DIRECTIVES,
) {
    private val project get() = fixture.project

    /**
     * Runs the test of the main file [mainFilePath].
     */
    fun doTest(mainFilePath: String) {
        val mainFile = File(mainFilePath)
        val mainFileName = FileUtil.getNameWithoutExtension(mainFile)
        val intentionAction = createIntention(mainFile)
        val sourceFilePaths = ArrayList<String>()
        val parentDir = mainFile.parentFile
        var i = 1
        sourceFilePaths.add(mainFile.name)
        extraFileLoop@ while (true) {
            for (extension in EXTENSIONS) {
                val extraFile = File(parentDir, "$mainFileName.$i$extension")
                if (extraFile.exists()) {
                    sourceFilePaths.add(extraFile.name)
                    i++
                    continue@extraFileLoop
                }
            }
            break
        }

        val fileText = FileUtil.loadFile(mainFile, true)
        fixture.testDataPath = parentDir.path
        withCustomCompilerOptions(fileText, project, fixture.module) {
            val psiFiles = fixture.configureByFiles(*sourceFilePaths.toTypedArray())
            val pathToFiles = mapOf(*(sourceFilePaths zip psiFiles).toTypedArray())

            runInEdtAndWait { ConfigLibraryUtil.configureLibrariesByDirective(fixture.module, fileText) }
            val ktFile = fixture.file as KtFile

            configureCodeStyleAndRun(project, { FormatSettingsUtil.createConfigurator(fileText, it).configureSettings() }) {
                configureRegistryAndRun(project, fileText) {
                    try {
                        assertTrue(fileText.contains("<caret>"), "\"<caret>\" is missing in file \"$mainFile\"")

                        InTextDirectivesUtils.findStringWithPrefixes(fileText, "// MIN_JAVA_VERSION: ")?.let { minJavaVersion ->
                            if (Runtime.version().feature() < minJavaVersion.toInt()) return@configureRegistryAndRun
                        }

                        runInEdtAndWait {
                            checkForUnexpectedErrors(mainFile, ktFile, fileText, beforeCheck = true)

                            doTestFor(mainFile, pathToFiles, intentionAction, fileText)

                            checkForUnexpectedErrors(mainFile, ktFile, fileText, beforeCheck = false)

                            PsiTestUtil.checkPsiStructureWithCommit(fixture.file, PsiTestUtil::checkPsiMatchesTextIgnoringNonCode)
                        }
                    } finally {
                        runInEdtAndWait { ConfigLibraryUtil.unconfigureLibrariesByDirective(fixture.module, fileText) }
                    }
                }
            }
        }
    }

    private fun createIntention(testDataFile: File): IntentionAction {
        val candidateFiles = mutableListOf<File>()

        var current: File? = testDataFile.parentFile
        while (current != null) {
            val candidate = File(current, INTENTION_FILE_NAME)
            if (candidate.exists()) {
                candidateFiles.add(candidate)
            }
            current = current.parentFile
        }

        when (candidateFiles.size) {
            0 -> throw AssertionError(
                "$INTENTION_FILE_NAME file is not found for " + testDataFile +
                        "\nAdd it to base directory of test data. It should contain fully-qualified name of intention class."
            )

            1 -> {
                val className = FileUtil.loadFile(candidateFiles[0]).trim { it <= ' ' }
                val newInstance = Class.forName(className).getDeclaredConstructor().newInstance()
                return (newInstance as? ModCommandAction)?.asIntention() ?: newInstance as? IntentionAction
                ?: error("Class `$className` has to be IntentionAction or ModCommandAction")
            }

            else -> throw AssertionError(
                "Several $INTENTION_FILE_NAME files are available for $testDataFile\nPlease remove some of them\n$candidateFiles"
            )
        }
    }

    private fun isApplicableDirective(fileText: String): Boolean {
        val isApplicableString = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// $IS_APPLICABLE_DIRECTIVE: ")
        return isApplicableString == null || isApplicableString == "true"
    }

    private fun checkForUnexpectedErrors(mainFile: File, ktFile: KtFile, fileText: String, beforeCheck: Boolean) {
        if (beforeCheck) {
            val skipErrorsBeforeCheck = InTextDirectivesUtils.findLinesWithPrefixesRemoved(
                fileText,
                *skipErrorsBeforeCheckDirectives.toTypedArray()
            ).isNotEmpty()
            if (!skipErrorsBeforeCheck) {
                checkForErrorsBefore(mainFile, ktFile, fileText)
            }
        } else {
            val skipErrorsAfterCheck = InTextDirectivesUtils.findLinesWithPrefixesRemoved(
                fileText,
                *skipErrorsAfterCheckDirectives.toTypedArray()
            ).isNotEmpty()
            if (!skipErrorsAfterCheck && isApplicableDirective(fileText)) {
                checkForErrorsAfter(mainFile, ktFile, fileText)
            }
        }
    }

    private fun doTestFor(mainFile: File, pathToFiles: Map<String, PsiFile>, intentionAction: IntentionAction, fileText: String) {
        val editor = fixture.editor
        val file = fixture.file
        val mainFilePath = mainFile.name
        val isApplicableExpected: Boolean = isApplicableDirective(fileText)

        val isApplicableOnPooled: Boolean = project.computeOnBackground {
            runReadAction { intentionAction.isAvailable(project, editor, file) }
        }

        val modCommandAction: ModCommandAction? = intentionAction.asModCommandAction()
        assertTrue(
            isApplicableExpected == isApplicableOnPooled,
            "isAvailable() for " + (modCommandAction ?: intentionAction).javaClass + " should return " + isApplicableExpected
        )

        if (modCommandAction == null) {
            val isApplicableOnEdt = intentionAction.isAvailable(project, editor, file)

            assertTrue(
                isApplicableExpected == isApplicableOnEdt,
                "isAvailable() for " + intentionAction.javaClass + " should return " + isApplicableExpected
            )
        }

        DirectiveBasedActionUtils.checkPriority(fileText, intentionAction)
        // Action shouldn't be found. Check that other actions are expected and thus tested action isn't there under another name.
        checkAvailableActionsAreExpected(mainFile)

        val intentionTextString = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// $INTENTION_TEXT_DIRECTIVE: ")

        if (intentionTextString != null) {
            assertEquals(intentionTextString, intentionAction.text, "Intention text mismatch.")
        }

        val shouldFailString = StringUtil.join(InTextDirectivesUtils.findListWithPrefixes(fileText, "// SHOULD_FAIL_WITH: "), ", ")

        try {
            if (isApplicableExpected) {
                if (!registerDirectiveBasedChooserOptionInterceptor(fileText, fixture.testRootDisposable)) {
                    KotlinTestHelpers.registerChooserInterceptor(fixture.testRootDisposable) { options -> options.last() }
                }

                val newName = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// $TEMPLATE_RENAME_DIRECTIVE: ")
                val isTemplateTestingEnabled = !InTextDirectivesUtils.isDirectiveDefined(fileText, "// $NO_TEMPLATE_TESTING_DIRECTIVE")
                withTemplateRenameAfter(newName, isTemplateTestingEnabled) {
                    runIntentionCommand(intentionAction, modCommandAction, file, editor) {
                        intentionAction.invoke(project, editor, file)
                    }
                }

                UIUtil.dispatchAllInvocationEvents()
                NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

                // Don't bother checking if it should have failed.
                if (shouldFailString.isEmpty()) {
                    for ((filePath, value) in pathToFiles) {
                        val canonicalPathToExpectedFile = filePath + AFTER_FILE_NAME_SUFFIX
                        val afterFile = File(mainFile.parentFile, canonicalPathToExpectedFile)
                        if (filePath == mainFilePath) {
                            fixture.checkResultByFile(canonicalPathToExpectedFile)
                        } else {
                            KotlinTestUtils.assertEqualsToFile(afterFile, value.text)
                        }
                    }
                }
            }
            assertEquals(shouldFailString, "", "Expected test to fail.")
        } catch (e: BaseRefactoringProcessor.ConflictsInTestsException) {
            assertEquals(shouldFailString, StringUtil.join(e.messages.sorted(), ", "), "Failure message mismatch.")
        } catch (e: CommonRefactoringUtil.RefactoringErrorHintException) {
            assertEquals(shouldFailString, e.message?.replace('\n', ' '), "Failure message mismatch.")
        }
    }

    private fun runIntentionCommand(
        intentionAction: IntentionAction,
        modCommandAction: ModCommandAction?,
        file: PsiFile,
        editor: Editor,
        commandBlock: () -> Unit,
    ) {
        if (intentionAction.startInWriteAction()) {
            project.executeWriteCommand(intentionAction.text, commandBlock)
        } else {
            if (modCommandAction == null) {
                project.executeCommand(intentionAction.text, null, commandBlock)
            } else {
                val actionContext = ActionContext.from(editor, file)
                val command: ModCommand = project.computeOnBackground {
                    runReadAction {
                        modCommandAction.perform(actionContext)
                    }
                }

                if (command is ModDisplayMessage) {
                    throw CommonRefactoringUtil.RefactoringErrorHintException(command.messageText().replace('\n', ' '))
                } else if (command is ModCompositeCommand && command.commands().first() is ModShowConflicts) {
                    val showConflictsCommand = command.commands().first() as ModShowConflicts
                    val actualFailString = showConflictsCommand
                        .conflicts()
                        .values
                        .flatMap { it.messages }
                        .joinToString(separator = ", ") {
                            it.replace(Regex("<[^>]+>"), "")
                        }
                    throw BaseRefactoringProcessor.ConflictsInTestsException(listOf(actualFailString))
                } else {
                    project.executeCommand(intentionAction.text, null) {
                        ModCommandExecutor.getInstance().executeInteractively(actionContext, command, editor)
                    }
                }
            }
        }
    }

    private fun checkAvailableActionsAreExpected(mainFile: File) {
        val fileText = mainFile.readText()
        // We only explicitly enable checking that all actions are listed in the directives if the
        // KEEP_ACTIONS_LIST_ORDER_DIRECTIVE is present.
        // Most other tests do not list all possible actions and also not their order.
        if (!InTextDirectivesUtils.isDirectiveDefined(fileText, KEEP_ACTIONS_LIST_ORDER_DIRECTIVE)) {
            return
        }
        val cachedIntentions = ShowIntentionActionsHandler.calcCachedIntentions(project, fixture.editor, fixture.file)
        cachedIntentions.wrapAndUpdateGutters()
        val actions = cachedIntentions.allActions.map { it.action }.toMutableList()
        DirectiveBasedActionUtils.checkAvailableActionsAreExpected(
            fixture.file,
            mainFile, actions,
            actionsToExclude = emptyList(),
            actionsListDirectives = arrayOf(
                DirectiveBasedActionUtils.K2_ACTIONS_LIST_DIRECTIVE,
                DirectiveBasedActionUtils.K1_ACTIONS_LIST_DIRECTIVE
            )
        )
    }

    /**
     * Runs the intention action and possibly renames the active template after.
     *
     * Enables template testing if not disabled by the directive ([NO_TEMPLATE_TESTING_DIRECTIVE]).
     * Renames the element under the template after the intention if the name is provided ([TEMPLATE_RENAME_DIRECTIVE]).
     * The function dispatches UI events and waits for completion of async tasks to make sure the template is activated.
     * The presence of a template after the intention is mandatory if [newName] is not `null`.
     */
    private fun withTemplateRenameAfter(newName: String?, isTemplateTestingEnabled: Boolean, mainIntentionAction: () -> Unit) {
        if (!isTemplateTestingEnabled) {
            mainIntentionAction()
            return
        }

        TemplateManagerImpl.setTemplateTesting(fixture.testRootDisposable)

        mainIntentionAction()

        UIUtil.dispatchAllInvocationEvents()
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

        val editor = fixture.editor
        val templateStateAfterIntentionBeforeRename = TemplateManagerImpl.getTemplateState(editor)

        if (newName != null) {
            assert(templateStateAfterIntentionBeforeRename != null) {
                "The editor should have an active rename template after the intention"
            }
        }
        if (templateStateAfterIntentionBeforeRename == null) return

        WriteCommandAction.runWriteCommandAction(project) {
            val range = templateStateAfterIntentionBeforeRename.currentVariableRange
            check(range != null) { "Rename template is present, but current variable range is null" }

            val templateStateAfter = if (newName != null) {
                editor.document.replaceString(range.startOffset, range.endOffset, newName)
                TemplateManagerImpl.getTemplateState(editor).also { templateStateAfterReplacement ->
                    assert(templateStateAfterReplacement != null) { "Template disappeared unexpectedly after rename replacement" }
                }
            } else {
                templateStateAfterIntentionBeforeRename
            }
            templateStateAfter!!.gotoEnd(false)
        }
    }

    companion object {
        private val EXTENSIONS = arrayOf(".kt", ".kts", ".java", ".groovy")
        private const val INTENTION_FILE_NAME = ".intention"
        private const val AFTER_FILE_NAME_SUFFIX = ".after"
        private const val IS_APPLICABLE_DIRECTIVE = "IS_APPLICABLE"
        private const val INTENTION_TEXT_DIRECTIVE = "INTENTION_TEXT"
        private const val TEMPLATE_RENAME_DIRECTIVE = "NEW_NAME"
        private const val NO_TEMPLATE_TESTING_DIRECTIVE = "NO_TEMPLATE_TESTING"

        val DEFAULT_SKIP_ERRORS_BEFORE_CHECK_DIRECTIVES: List<String> =
            listOf(IgnoreTests.DIRECTIVES.IGNORE_K2, DirectiveBasedActionUtils.DISABLE_ERRORS_DIRECTIVE, "// SKIP_ERRORS_BEFORE")

        val DEFAULT_SKIP_ERRORS_AFTER_CHECK_DIRECTIVES: List<String> =
            listOf(IgnoreTests.DIRECTIVES.IGNORE_K2, DirectiveBasedActionUtils.DISABLE_ERRORS_DIRECTIVE, "// SKIP_ERRORS_AFTER")

        /**
         * Restores the default settings of the Kotlin inlay hints providers. An intention test can change them.
         */
        fun resetInlayHints() {
            val hintsSettings = InlayHintsSettings.instance()
            val language = KotlinLanguage.INSTANCE
            InlayHintsProviderFactory.EP.extensionList
                .flatMap { it.getProvidersInfo() }
                .filter { it.language == language }
                .forEach {
                    @Suppress("UNCHECKED_CAST")
                    val provider = it.provider as? InlayHintsProvider<InlayHintsSettings>
                    if (provider != null) {
                        hintsSettings.storeSettings(provider.key, language, provider.createSettings())
                    }
                }
        }
    }
}
