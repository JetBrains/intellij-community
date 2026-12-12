// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.quickfix

import com.intellij.codeInsight.daemon.quickFix.ActionHint
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.IntentionActionDelegate
import com.intellij.codeInsight.intention.impl.ShowIntentionActionsHandler
import com.intellij.codeInsight.intention.impl.config.IntentionManagerSettings
import com.intellij.codeInspection.SuppressableProblemGroup
import com.intellij.codeInspection.ex.QuickFixWrapper
import com.intellij.internal.statistic.eventLog.StatisticsEventLoggerProvider
import com.intellij.modcommand.ModCommandAction
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.util.Comparing
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.CharsetToolkit
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiUtilBase
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.KotlinTestHelpers
import org.jetbrains.kotlin.idea.base.test.registerDirectiveBasedChooserOptionInterceptor
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.idea.statistic.FilterableTestStatisticsEventLoggerProvider
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.TestFixtureExtension
import org.jetbrains.kotlin.idea.test.configureRegistryAndRun
import org.jetbrains.kotlin.idea.test.kotlinProjectDescriptorFromFileDirective
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.psi.KtFile
import org.junit.ComparisonFailure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import java.nio.file.Paths
import java.util.Locale

/**
 * Runs a quick fix test on [fixture].
 *
 * The main file of a test holds `<caret>` and an action hint: `// "<action text>" "true"` or `// "<action text>" "false"`.
 * The `TOOL:` and `K2_TOOL:` directives, or else the nearest `.inspection` file, name the inspections to enable.
 * The tester applies the action and compares the main file with the file of [afterFileName].
 * It also checks the `called` FUS event of the quick fix with the `// FUS_QUICKFIX_NAME:` directive.
 *
 * The parameters configure the checks:
 * - [actionPrefix] is the prefix of the action hint, for example `K2_ACTION:`. A hint without the prefix also matches.
 * - [disableTestDirective] marks a test that must fail.
 * - [checkForWarningsBefore], [checkForErrorsBefore], [checkForWarningsAfter] and [checkForErrorsAfter] check the main file. They run on the EDT.
 * - [checkAvailableActionsAreExpected] checks the actions at the caret when the hint names no action class.
 * - [afterFileName] returns the name of the expected file in the test data directory for the main file name.
 * - [configExtra] gets the main file text after the configuration of the main file.
 * - [loadScriptConfiguration] loads the configuration of a script main file on the EDT.
 *
 * The tester runs on a background thread. It moves to the EDT itself where it must.
 */
class KotlinQuickFixTester(
    private val fixture: JavaCodeInsightTestFixture,
    private val actionPrefix: String? = null,
    private val disableTestDirective: String = IgnoreTests.DIRECTIVES.IGNORE_K2,
    private val checkForWarningsBefore: (mainFile: File, ktFile: KtFile, fileText: String) -> Unit = { _, _, _ -> },
    private val checkForErrorsBefore: (mainFile: File, ktFile: KtFile, fileText: String) -> Unit = { _, _, _ -> },
    private val checkForWarningsAfter: (mainFile: File, ktFile: KtFile, fileText: String) -> Unit = { _, _, _ -> },
    private val checkForErrorsAfter: (mainFile: File, ktFile: KtFile, fileText: String) -> Unit = { _, _, _ -> },
    private val checkAvailableActionsAreExpected: (file: PsiFile, mainFile: File, actions: List<IntentionAction>) -> Unit =
        ::checkAvailableActionsAreExpectedByDefault,
    private val afterFileName: (beforeFileName: String) -> String = ::defaultAfterFileName,
    private val configExtra: (options: String) -> Unit = {},
    private val loadScriptConfiguration: (file: KtFile) -> Unit = {},
) : QuickFixTest {
    private var statisticsEventLoggerProvider: FilterableTestStatisticsEventLoggerProvider? = null
    private var actionHint: ActionHint? = null

    override val additionalToolDirectives: Array<String>
        get() = arrayOf(K2_TOOL_DIRECTIVE)

    /**
     * Runs the test of the main file [beforeFileName].
     */
    fun doTest(beforeFileName: String) {
        val statisticDisposable = Disposer.newDisposable(fixture.testRootDisposable, "statisticTestDisposable")
        try {
            val loggerProvider = FilterableTestStatisticsEventLoggerProvider("FUS") { it == "called" }
            statisticsEventLoggerProvider = loggerProvider
            StatisticsEventLoggerProvider.EP_NAME.point.registerExtension(
                loggerProvider,
                LoadingOrder.FIRST,
                statisticDisposable
            )
            (fixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

            doTestWithStatistics(beforeFileName)
        } finally {
            actionHint = null
            Disposer.dispose(statisticDisposable)
        }
    }

    private fun doTestWithStatistics(beforeFileName: String) {
        val project = fixture.project
        val beforeFile = File(beforeFileName)
        val beforeFileText = FileUtil.loadFile(beforeFile)
        InTextDirectivesUtils.checkIfMuted(beforeFileText)
        configureRegistryAndRun(project, beforeFileText) {
            withCustomCompilerOptions(beforeFileText, project, fixture.module) {
                IgnoreTests.runTestIfNotDisabledByFileDirective(Paths.get(beforeFileName), disableTestDirective) {
                    val inspections = parseInspectionsToEnable(beforeFileName, beforeFileText).toTypedArray()

                    try {
                        if (!registerDirectiveBasedChooserOptionInterceptor(beforeFileText, fixture.testRootDisposable)) {
                            KotlinTestHelpers.registerChooserInterceptor(fixture.testRootDisposable)
                        }
                        fixture.enableInspections(*inspections)

                        doKotlinQuickFixTest(beforeFileName)
                        runInEdtAndWait {
                            checkForWarningsAfter(beforeFile, fixture.file as KtFile, beforeFileText)
                            checkForErrorsAfter(beforeFile, fixture.file as KtFile, beforeFileText)
                        }
                    } finally {
                        fixture.disableInspections(*inspections)
                    }
                }

                // if `disableTestDirective` is present in the file and `runTestIfNotDisabledByFileDirective` doesn't throw an exception
                // (meaning that the test indeed doesn't pass), don't run other checks
                if (beforeFileText.lines().none { it.startsWith(disableTestDirective) }) {
                    runInEdtAndWait {
                        checkFusEvents(beforeFile, beforeFileText)
                        PsiTestUtil.checkPsiStructureWithCommit(fixture.file, PsiTestUtil::checkPsiMatchesTextIgnoringNonCode)
                    }
                }
            }
        }
    }

    private fun checkFusEvents(file: File, fileText: String) {
        val calledEventIds = statisticsEventLoggerProvider!!.getLoggedEvents()
            .map { it.event }
            .filter {
                it.id == "called"
            }
            .map {
                it.data["id"]
            }
        val applyQuickFix = applyQuickFix()
        if (actionHint?.shouldPresent() == false || !applyQuickFix) {
            assertTrue(calledEventIds.isEmpty(), "no `called` event should happen: $calledEventIds")
            return
        }
        //multiple, when chooser is provided
        val calledId = calledEventIds.firstOrNull() as? String ?: error("single `called` event is expected: $calledEventIds")

        val fusDirectiveName = "FUS_QUICKFIX_NAME"
        val quickFixName = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// $fusDirectiveName:")
        if (quickFixName.isNullOrEmpty()) {
            val expected = """
                |$fileText
                |// $fusDirectiveName: $calledId
            """.trimMargin()
            throw FileComparisonFailedError(
                "expected to find quickfix `called` id", fileText, expected, file.toString()
            )
        }

        if (calledId != quickFixName) {
            throw FileComparisonFailedError(
                "expected to find quickfix `called` $quickFixName",
                fileText,
                fileText.replace("// $fusDirectiveName: $quickFixName", "// $fusDirectiveName: $calledId"),
                file.toString()
            )
        }
    }

    private fun shouldBeAvailableAfterExecution(): Boolean = InTextDirectivesUtils.isDirectiveDefined(
        fixture.file.text,
        "// $SHOULD_BE_AVAILABLE_AFTER_EXECUTION_DIRECTIVE"
    )

    private fun getPathAccordingToPackage(name: String, text: String): String {
        val packagePath = text.lines().let { list -> list.find { it.trim().startsWith("package") } }
            ?.removePrefix("package")
            ?.trim()?.replace(".", "/") ?: ""
        return "$packagePath/$name"
    }

    private fun doKotlinQuickFixTest(beforeFileName: String) {
        val project = fixture.project
        val module = fixture.module
        val testFile = File(beforeFileName)

        var fileText = ""
        var expectedErrorMessage: String? = ""
        var fixtureClasses = emptyList<String>()
        try {
            fileText = FileUtil.loadFile(testFile, CharsetToolkit.UTF8)
            assertTrue(fileText.contains("<caret>"), "\"<caret>\" is missing in file \"${testFile.path}\"")

            fixtureClasses = InTextDirectivesUtils.findListWithPrefixes(fileText, "// $FIXTURE_CLASS_DIRECTIVE: ")
            runInEdtAndWait {
                for (fixtureClass in fixtureClasses) {
                    TestFixtureExtension.loadFixture(fixtureClass, module)
                }
            }

            expectedErrorMessage = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// $SHOULD_FAIL_WITH_DIRECTIVE: ")
            val contents = StringUtil.convertLineSeparators(fileText)
            var fileName = testFile.canonicalFile.name
            val putIntoPackageFolder =
                InTextDirectivesUtils.findStringWithPrefixes(fileText, "// $FORCE_PACKAGE_FOLDER_DIRECTIVE") != null

            val ktFile = runInEdtAndGet {
                if (putIntoPackageFolder) {
                    fileName = getPathAccordingToPackage(fileName, contents)
                    fixture.addFileToProject(fileName, contents)
                    fixture.configureByFile(fileName)
                } else {
                    fixture.configureByText(fileName, contents)
                }

                // The script configuration must not be loaded during highlighting. It should also be loaded as soon as possible, so we run
                // it together with the fixture's file configuration in the EDT.
                val ktFile = fixture.file as? KtFile
                if (ktFile != null) {
                    loadScriptConfiguration(ktFile)
                }
                ktFile
            }

            checkForUnexpectedActions(testFile)
            if (ktFile != null) {
                runInEdtAndWait {
                    checkForWarningsBefore(testFile, ktFile, fileText)
                    checkForErrorsBefore(testFile, ktFile, fileText)
                }
            }

            configExtra(fileText)

            val hint = fixture.file.actionHint(contents.replace("\${file}", fileName, ignoreCase = true))
            actionHint = hint

            val actionShouldBeAvailable = hint.shouldPresent()
            val intention = findActionWithText(hint.expectedText, acceptMatchByFamilyName = !actionShouldBeAvailable)

            if (actionShouldBeAvailable) {
                if (intention == null) {
                    fail<Unit>(
                        "Action with text '" + hint.expectedText + "' not found\n${fixture.availableIntentions.size} available actions:\n" +
                                fixture.availableIntentions.joinToString(separator = "\n") { "// \"${it.text}\" \"true\"" })
                    return
                }

                runReadActionBlocking {
                    if (intention.isAvailable(project, fixture.editor, fixture.file)) {
                        IntentionManagerSettings.getInstance().isShowLightBulb(intention)
                    }
                }

                applyAction(contents, hint, intention, fileName)
            } else {
                assertNull(intention, "Action with text ${hint.expectedText} is present, but should not")
            }

            val compilerArgumentsAfter = InTextDirectivesUtils.findStringWithPrefixes(fileText, "COMPILER_ARGUMENTS_AFTER: ")
            if (compilerArgumentsAfter != null) {
                val facetSettings = KotlinFacet.get(module)!!.configuration.settings
                val compilerSettings = facetSettings.compilerSettings
                assertEquals(compilerArgumentsAfter, compilerSettings?.additionalArguments)
            }

            assertTrue(StringUtil.isEmpty(expectedErrorMessage), expectedErrorMessage)
        } catch (e: AssertionError) {
            throw e
        } catch (e: Throwable) {
            if (expectedErrorMessage == null) {
                throw e
            } else {
                assertEquals(expectedErrorMessage, e.message, "Wrong exception message")
            }
        } finally {
            runInEdtAndWait {
                for (fixtureClass in fixtureClasses) {
                    TestFixtureExtension.unloadFixture(fixtureClass)
                }
                ConfigLibraryUtil.unconfigureLibrariesByDirective(fixture.module, fileText)
            }
        }
    }

    private fun PsiFile.actionHint(contents: String): ActionHint {
        return ActionHint.parse(
            this, contents,
            actionPrefix?.let { ".*//(?: $it)?" } ?: "//",
            true)
    }

    private fun applyAction(contents: String, hint: ActionHint, intention: IntentionAction, fileName: String) {
        val editor = fixture.editor
        val applyQuickFix = runInEdtAndGet {
            DirectiveBasedActionUtils.checkPriority(contents, unwrapIntention(intention))
            applyQuickFix()
        }
        val stubComparisonFailure: ComparisonFailure?
        if (applyQuickFix) {
            val (element, comparisonFailure) = runInEdtAndGet {
                val elementBeforeFix = PsiUtilBase.getElementAtCaret(editor)
                var failure: ComparisonFailure? = null
                CommandProcessor.getInstance().executeCommand(fixture.project, {
                    try {
                        val expectedPreviewText = InTextDirectivesUtils.findListWithPrefixes(fixture.file.text, TEST_PREVIEW).singleOrNull()
                        if (expectedPreviewText != null) {
                            val text = fixture.getIntentionPreviewText(intention)
                            assertEquals(expectedPreviewText, text, "Different preview found:")
                        }
                        fixture.launchAction(intention)
                    } catch (comparisonFailure: ComparisonFailure) {
                        failure = comparisonFailure
                    }

                    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

                    // Wait in case ModCommand actions have scheduled an additional execution step
                    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
                }, "", "")
                elementBeforeFix to failure
            }
            stubComparisonFailure = comparisonFailure

            if (!runInEdtAndGet { shouldBeAvailableAfterExecution() }) {
                val action = findActionWithText(hint.expectedText, acceptMatchByFamilyName = true)
                if (action != null) {
                    runInEdtAndWait {
                        if (!Comparing.equal(element, PsiUtilBase.getElementAtCaret(editor))) {
                            val original = IntentionActionDelegate.unwrap(action)
                            fail<Unit>("Action '${hint.expectedText}' (${original.javaClass}) is still available after its invocation in test " + fileName)
                        }
                    }
                }
            }
        } else {
            stubComparisonFailure = null
        }

        fixture.checkResultByFile(afterFileName(fileName))

        stubComparisonFailure?.let { throw it }
    }

    private fun applyQuickFix() = InTextDirectivesUtils.getPrefixedBoolean(fixture.file.text, "$APPLY_QUICKFIX_DIRECTIVE:") != false

    private fun checkForUnexpectedActions(mainFile: File) {
        val text = fixture.editor.document.text
        val actionDirective =
            arrayOf(
                DirectiveBasedActionUtils.K2_ACTIONS_LIST_DIRECTIVE,
                DirectiveBasedActionUtils.K1_ACTIONS_LIST_DIRECTIVE
            ).firstNotNullOfOrNull {
                if (!InTextDirectivesUtils.isDirectiveDefined(text, it)) it else null
            } ?: return
        val actionHint = runInEdtAndGet { fixture.file.actionHint(text) }

        fixture.doHighlighting()
        val actions = runInEdtAndGet {
            val cachedIntentions = ShowIntentionActionsHandler.calcCachedIntentions(fixture.project, fixture.editor, fixture.file)
            cachedIntentions.wrapAndUpdateGutters()
            cachedIntentions.allActions.map { it.action }.toMutableList()
        }

        val prefix = "class "
        if (actionHint.expectedText.startsWith(prefix)) {
            val className = actionHint.expectedText.substring(prefix.length)
            val aClass = Class.forName(className)
            assert(IntentionAction::class.java.isAssignableFrom(aClass) || ModCommandAction::class.java.isAssignableFrom(aClass)) {
                "$className should be inheritor of IntentionAction or ModCommandAction"
            }

            val validActions = HashSet(InTextDirectivesUtils.findLinesWithPrefixesRemoved(text, actionDirective))

            actions.removeAll { action -> !aClass.isAssignableFrom(action.javaClass) || validActions.contains(action.text) }

            if (actions.isNotEmpty()) {
                fail<Unit>(
                    "Unexpected intention actions present\n " + actions.map { action ->
                        action.javaClass.toString() + " " + action.toString() + "\n"
                    }
                )
            }
        } else {
            // Action shouldn't be found. Check that other actions are expected and thus tested action isn't there under another name.
            runInEdtAndWait { checkAvailableActionsAreExpected(fixture.file, mainFile, actions) }
        }
    }

    private fun findActionWithText(text: String, acceptMatchByFamilyName: Boolean): IntentionAction? {
        val pattern = IntentionActionNamePattern(text)
        val availableIntentions = fixture.availableIntentions
        val intention = runInEdtAndGet { pattern.findActionByPattern(availableIntentions, acceptMatchByFamilyName) }
        if (intention != null) return intention

        // Support warning suppression
        val highlightInfos = fixture.doHighlighting()
        return runInEdtAndGet {
            val caretOffset = fixture.caretOffset
            val file = fixture.file
            val editor = fixture.editor
            for (highlight in highlightInfos) {
                if (highlight.containsInclusive(caretOffset)) {
                    val group = highlight.problemGroup
                    if (group is SuppressableProblemGroup) {
                        val at = file.findElementAt(highlight.actualStartOffset) ?: continue
                        val action = highlight.findRegisteredQuickFix<IntentionAction?> { desc, _ ->
                            desc.getOptions(at, null).find { action ->
                                action.text == text && action.isAvailable(fixture.project, editor, file)
                            }
                        }
                        if (action != null) {
                            return@runInEdtAndGet action
                        }
                    }
                }
            }
            null
        }
    }

    companion object {
        const val APPLY_QUICKFIX_DIRECTIVE: String = "APPLY_QUICKFIX"
        const val ACTION_DIRECTIVE: String = "ACTION"
        const val SHOULD_BE_AVAILABLE_AFTER_EXECUTION_DIRECTIVE: String = "SHOULD_BE_AVAILABLE_AFTER_EXECUTION"
        const val FIXTURE_CLASS_DIRECTIVE: String = "FIXTURE_CLASS"
        const val SHOULD_FAIL_WITH_DIRECTIVE: String = "SHOULD_FAIL_WITH"
        const val FORCE_PACKAGE_FOLDER_DIRECTIVE: String = "FORCE_PACKAGE_FOLDER"
        const val K1_TOOL_DIRECTIVE: String = "K1_TOOL:"
        const val K2_TOOL_DIRECTIVE: String = "K2_TOOL:"
        const val TEST_PREVIEW: String = "TEST_PREVIEW:"

        private fun unwrapIntention(action: IntentionAction): Any {
            val original = IntentionActionDelegate.unwrap(action)
            return QuickFixWrapper.unwrap(original) ?: original
        }

        /**
         * Returns the descriptor of the quick fix test of [mainFile].
         * A test under a `createFromUsage` directory gets [KotlinWithJdkAndRuntimeLightProjectDescriptor].
         * Any other test gets the descriptor of the file directives, or [defaultDescriptor].
         * Give it to `descriptorForMainFile` of `kotlinLightCodeInsightFixture`.
         */
        fun quickFixProjectDescriptor(mainFile: File, defaultDescriptor: LightProjectDescriptor): LightProjectDescriptor =
            if ("createfromusage" in mainFile.parentFile.path.lowercase(Locale.getDefault())) {
                KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
            } else {
                kotlinProjectDescriptorFromFileDirective(mainFile, defaultDescriptor)
            }

        /** Returns the name of the `.after` file of [beforeFileName]. */
        fun defaultAfterFileName(beforeFileName: String): String = File(beforeFileName).name + ".after"

        /** Checks that the K1 and K2 action list directives of [mainFile] name all [actions]. */
        fun checkAvailableActionsAreExpectedByDefault(file: PsiFile, mainFile: File, actions: List<IntentionAction>) {
            DirectiveBasedActionUtils.checkAvailableActionsAreExpected(
                file, mainFile, actions, actionsListDirectives = arrayOf(
                    DirectiveBasedActionUtils.K2_ACTIONS_LIST_DIRECTIVE,
                    DirectiveBasedActionUtils.K1_ACTIONS_LIST_DIRECTIVE
                )
            )
        }
    }
}
