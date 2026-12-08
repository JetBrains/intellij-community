// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections.tests

import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeHighlighting.Pass
import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.intention.EmptyIntentionAction
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.ModCommandExecutor
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.profile.codeInspection.ProjectInspectionProfileManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ExceptionUtil
import com.intellij.util.currentJavaVersion
import com.intellij.util.io.write
import org.jdom.Element
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.registerDirectiveBasedChooserOptionInterceptor
import org.jetbrains.kotlin.idea.highlighter.AbstractHighlightingPassBase
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.configureRegistryAndRun
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.util.application.executeCommand
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createFile

/**
 * Runs a local inspection test on [fixture].
 *
 * The main file of a test holds `<caret>` and the directives `// PROBLEM:`, `// HIGHLIGHT:`, `// FIX:` and `// NO_FIX:`.
 * The nearest [inspectionFileName] file in the main file directory or a parent directory names the inspection class.
 * The fix result goes to the `<main file>.after` file.
 *
 * The parameters configure the checks:
 * - [skipErrorsBeforeCheckDirectives] and [skipErrorsAfterCheckDirectives] skip the error checks.
 * - [checkForErrorsBefore] and [checkForErrorsAfter] check the errors in the main file before and after the fix. They run in a read action.
 * - [passesToIgnore] are the highlighting passes that the test does not run.
 *
 * The tester runs on a background thread. It runs only the highlighting and the fix on the EDT.
 */
class LocalInspectionTester(
    private val fixture: JavaCodeInsightTestFixture,
    private val inspectionFileName: String = ".inspection",
    private val skipErrorsBeforeCheckDirectives: List<String> = DEFAULT_SKIP_ERRORS_BEFORE_CHECK_DIRECTIVES,
    private val skipErrorsAfterCheckDirectives: List<String> = DEFAULT_SKIP_ERRORS_AFTER_CHECK_DIRECTIVES,
    private val checkForErrorsBefore: (mainFile: File, ktFile: KtFile, fileText: String) -> Unit = { _, _, _ -> },
    private val checkForErrorsAfter: (mainFile: File, ktFile: KtFile, fileText: String) -> Unit = { _, _, _ -> },
    private val passesToIgnore: IntArray = DEFAULT_PASSES_TO_IGNORE,
) {
    private val testDataDirectory: File
        get() = File(fixture.testDataPath)

    /**
     * Runs the test of the main file [path].
     * Without an inspection file, a main file with the `IGNORE_K2` directive passes.
     */
    fun doTest(path: String) {
        val mainFile = File(path)

        val inspection: LocalInspectionTool = try {
            createInspection(mainFile)
        } catch (e: Throwable) {
            val shouldBeIgnored =
                InTextDirectivesUtils.isDirectiveDefined(FileUtil.loadFile(mainFile), IgnoreTests.DIRECTIVES.IGNORE_K2)
            if (shouldBeIgnored) {
                return
            } else {
                throw e
            }
        }

        val fileText = FileUtil.loadFile(mainFile, true)
        assertTrue(fileText.contains("<caret>"), "\"<caret>\" is missing in file \"$mainFile\"")

        val project = fixture.project
        configureRegistryAndRun(project, fileText) {
            withCustomCompilerOptions(fileText, project, fixture.module) {
                val minJavaVersion = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// MIN_JAVA_VERSION: ")?.toInt()
                if (minJavaVersion != null && !currentJavaVersion().isAtLeast(minJavaVersion)) {
                    return@withCustomCompilerOptions
                }

                val extraFileNames = findExtraFilesForTest(mainFile)

                fixture.configureByFiles(*(listOf(mainFile.name) + extraFileNames).toTypedArray()).first()

                registerDirectiveBasedChooserOptionInterceptor(fileText, fixture.testRootDisposable)

                val ktFile = fixture.file as KtFile
                checkForUnexpectedErrors(mainFile, ktFile, fileText, beforeCheck = true)

                IgnoreTests.runTestIfNotDisabledByFileDirective(mainFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2, "after") {
                    doTestFor(mainFile, inspection, fileText)
                }

                runInEdtAndWait {
                    PsiTestUtil.checkPsiStructureWithCommit(fixture.file, PsiTestUtil::checkPsiMatchesTextIgnoringNonCode)
                }
            }
        }
    }

    private fun createInspection(testDataFile: File): LocalInspectionTool {
        val candidateFiles = mutableListOf<File>()

        var current: File? = testDataFile.parentFile
        while (current != null) {
            val candidate = File(current, inspectionFileName)
            if (candidate.exists()) {
                candidateFiles.add(candidate)
            }
            current = current.parentFile
        }

        if (candidateFiles.isEmpty()) {
            throw AssertionError(
                "$inspectionFileName file is not found for " + testDataFile +
                        "\nAdd it to base directory of test data. It should contain fully-qualified name of inspection class."
            )
        }
        if (candidateFiles.size > 1) {
            throw AssertionError(
                "Several $inspectionFileName files are available for " + testDataFile +
                        "\nPlease remove some of them\n" + candidateFiles
            )
        }

        val className = FileUtil.loadFile(candidateFiles[0]).trim { it <= ' ' }
        return Class.forName(className).getDeclaredConstructor().newInstance() as LocalInspectionTool
    }

    private fun checkForUnexpectedErrors(mainFile: File, ktFile: KtFile, fileText: String, beforeCheck: Boolean) {
        if (beforeCheck) {
            val skipErrorsBeforeCheck = InTextDirectivesUtils.findLinesWithPrefixesRemoved(
                fileText,
                *skipErrorsBeforeCheckDirectives.toTypedArray()
            ).isNotEmpty()
            if (!skipErrorsBeforeCheck) {
                runReadAction { checkForErrorsBefore(mainFile, ktFile, fileText) }
            }
        } else {
            val skipErrorsAfterCheck = InTextDirectivesUtils.findLinesWithPrefixesRemoved(
                fileText,
                *skipErrorsAfterCheckDirectives.toTypedArray()
            ).isNotEmpty()
            if (!skipErrorsAfterCheck) {
                runReadAction { checkForErrorsAfter(mainFile, ktFile, fileText) }
            }
        }
    }

    /**
     * Runs [inspection] on the main file and applies the fix at the caret.
     * Returns `true` when the tester applied a fix.
     */
    fun runInspectionWithFixesAndCheck(
        inspection: LocalInspectionTool,
        expectedProblemString: String?,
        expectedHighlightString: String?,
        localFixTextString: String?,
        inspectionSettings: Element?,
        noLocalFixTextStrings: List<String> = emptyList(),
    ): Boolean {
        val project = fixture.project
        val problemExpected = expectedProblemString == null || expectedProblemString != "none"
        // use Class instead of `inspection` as an argument to correctly calculate LocalInspectionToolWrapper.getID()
        // (because "suppressID" can be hardcoded in plugin.xml the just created LocalInspectionTool knows nothing about)
        fixture.enableInspections(inspection::class.java)

        // Set default level to WARNING to make possible to test DO_NOT_SHOW
        val inspectionProfileManager = ProjectInspectionProfileManager.getInstance(project)
        val inspectionProfile = inspectionProfileManager.currentProfile
        val state = inspectionProfile.getToolDefaultState(inspection.shortName, project)
        state.level = HighlightDisplayLevel.WARNING

        if (inspectionSettings != null) {
            state.tool.tool.readSettings(inspectionSettings)
        }

        val highlightInfos = collectHighlightInfos()

        val message = if (problemExpected)
            "Expected at least one problem at caret, but got none"
        else
            "No problems should have been detected at caret, but got ${highlightInfos.size} problems:\n " +
                    "${highlightInfos.joinToString(separator = "\n")}"
        assertTrue(problemExpected == highlightInfos.isNotEmpty(), message)

        if (!problemExpected || highlightInfos.isEmpty()) return false

        if (expectedProblemString != null) {
            assertTrue(
                highlightInfos.any { it.description == expectedProblemString },
                "Expected the following problem at caret: $expectedProblemString\n" +
                        "Active problems: ${highlightInfos.joinToString(separator = "\n") { it.description }}"
            )
        }
        val expectedHighlightType = when (expectedHighlightString) {
            null -> null
            ProblemHighlightType.GENERIC_ERROR_OR_WARNING.name -> HighlightDisplayLevel.WARNING.name
            else -> expectedHighlightString
        }
        if (expectedHighlightType != null) {
            assertTrue(
                highlightInfos.all { expectedHighlightType in it.type.toString() },
                "Expected the following problem highlight type: $expectedHighlightType\n" +
                        "Actual type: ${highlightInfos.joinToString { it.type.toString() }}"
            )
        }

        val localFixAction = runReadAction {
            findLocalFixAction(highlightInfos, localFixTextString, noLocalFixTextStrings)
        } ?: return false

        runInEdtAndWait {
            val editor = fixture.editor
            val file = fixture.file
            val modCommandAction = localFixAction.asModCommandAction()
            if (modCommandAction != null) {
                val actionContext = ActionContext.from(editor, file)
                val command: ModCommand = ActionUtil.underModalProgress(project, "compute") {
                    runReadAction {
                        modCommandAction.perform(actionContext)
                    }
                }
                project.executeCommand(localFixAction.text, null) {
                    ModCommandExecutor.getInstance().executeInteractively(actionContext, command, editor)
                }
            } else {
                project.executeCommand(localFixAction.text, null) {
                    if (localFixAction.startInWriteAction()) {
                        runWriteAction { localFixAction.invoke(project, editor, file) }
                    } else {
                        localFixAction.invoke(project, editor, file)
                    }
                }
            }
        }
        return true
    }

    /**
     * Returns the fix at the caret that [localFixTextString] selects, or `null` when the test expects no fix.
     */
    private fun findLocalFixAction(
        highlightInfos: List<HighlightInfo>,
        localFixTextString: String?,
        noLocalFixTextStrings: List<String>,
    ): com.intellij.codeInsight.intention.IntentionAction? {
        val allLocalFixActions: MutableList<Pair<HighlightInfo.IntentionActionDescriptor, TextRange>> = mutableListOf()
        highlightInfos.forEach { info ->
            info.findRegisteredQuickFix<Any?> { desc, fixRange ->
                allLocalFixActions.add(desc to fixRange)
                null
            }
        }

        if (allLocalFixActions.isNotEmpty()) {
            val actions = allLocalFixActions.map { it.first.action.text }
            noLocalFixTextStrings.forEach {
                assertTrue(
                    it !in actions,
                    "Expected no `$it` fix action"
                )
            }
        }

        val localFixActions = if (localFixTextString == null || localFixTextString == "none") {
            allLocalFixActions
        } else {
            allLocalFixActions
                .filter { fix -> fix.first.action.text == localFixTextString }
                .selectActionsWithMostSpecificRanges()
        }

        val availableDescription = allLocalFixActions.joinToString { "'${it.first.action.text}'" }

        val fixDescription = localFixTextString?.let { "with specified text '$localFixTextString'" } ?: ""
        if (localFixTextString != "none") {
            assertTrue(
                localFixActions.isNotEmpty(),
                "Fix '$fixDescription' not found among ${allLocalFixActions.size} actions available:\n $availableDescription"
            )
        }

        val localFixAction = localFixActions.singleOrNull { it.first.action !is EmptyIntentionAction }?.first?.action
        if (localFixTextString == "none") {
            assertTrue(localFixAction == null, "Expected no fix action, actual: `${localFixAction?.text}`")
            return null
        }
        assertTrue(
            localFixAction != null,
            "More than one fix action $fixDescription\n" +
                    "Available actions: $availableDescription"
        )
        DirectiveBasedActionUtils.checkPriority(fixture.file.text, localFixAction!!)
        return localFixAction
    }

    private fun collectHighlightInfos(): List<HighlightInfo> = runInEdtAndGet {
        val file = fixture.file
        val caretOffset = fixture.caretOffset

        // exclude AbstractHighlightingPassBase-derived passes in tests
        AbstractHighlightingPassBase.ignoreThesePassesInTests {
            CodeInsightTestFixtureImpl.instantiateAndRun(
                file, fixture.editor, passesToIgnore, (file as? KtFile)?.isScript() == true
            ).filter { it.description != null && caretOffset in it.startOffset..it.endOffset }
        }
    }

    /**
     * Selects and returns a list of [HighlightInfo.IntentionActionDescriptor] with the most specific ranges.
     *
     * The method sorts the given actions by their start and end offsets, ensuring that within
     * equal start offsets, the smaller range is preferred.
     * It then iterates through the sorted list to remove any actions whose ranges are fully
     * contained within the ranges of other actions, effectively choosing the most specific
     * range for each set of overlapping ranges.
     */
    private fun List<Pair<HighlightInfo.IntentionActionDescriptor, TextRange>>.selectActionsWithMostSpecificRanges(): List<Pair<HighlightInfo.IntentionActionDescriptor, TextRange>> {
        val originalActions = this

        val sortedActions = originalActions
            .sortedWith(compareBy({ it.second.startOffset }, { it.second.endOffset })) // sort by ranges
            .distinctBy { it.second.startOffset } // if start offsets are equals, the first range is the best possible

        val mostSpecificActions = mutableListOf<Pair<HighlightInfo.IntentionActionDescriptor, TextRange>>()

        for (action in sortedActions) {
            val last = mostSpecificActions.lastOrNull()

            if (last == null) {
                mostSpecificActions += action
                continue
            }

            if (last.second.contains(action.second)) {
                // this range is more specific
                mostSpecificActions.removeLast()
                mostSpecificActions += action
            } else {
                require(last.second.startOffset < action.second.startOffset)
                require(last.second.endOffset < action.second.endOffset)

                // this range only intersects with the previous; it should be considered on its own
                mostSpecificActions += action
            }
        }

        return mostSpecificActions
    }

    private fun doTestFor(mainFile: File, inspection: LocalInspectionTool, fileText: String) {
        val mainFileName = mainFile.name
        val expectedProblemString = InTextDirectivesUtils.findStringWithPrefixes(
            fileText, "// $EXPECTED_PROBLEM_DIRECTIVE_NAME: "
        )
        val expectedHighlightString = InTextDirectivesUtils.findStringWithPrefixes(
            fileText, "// $EXPECTED_PROBLEM_HIGHLIGHT_TYPE: "
        )
        val localFixTextString = InTextDirectivesUtils.findStringWithPrefixes(
            fileText, "// $FIX_TEXT_DIRECTIVE_NAME: "
        )
        val noLocalFixTextStrings = InTextDirectivesUtils.findListWithPrefixes(
            fileText, "// $NO_FIX_TEXT_DIRECTIVE_NAME: "
        )

        val inspectionSettings = loadInspectionSettings(mainFile)
        val afterFileAbsolutePath = testDataDirectory.toPath().resolve(mainFileName + AFTER_FILE_NAME_SUFFIX)

        if (!runInspectionWithFixesAndCheck(
                inspection,
                expectedProblemString,
                expectedHighlightString,
                localFixTextString,
                inspectionSettings,
                noLocalFixTextStrings,
            )
        ) {
            assertFalse(
                Files.exists(afterFileAbsolutePath),
                "${afterFileAbsolutePath.fileName} should not exist as no action could be applied:\n$afterFileAbsolutePath"
            )
            return
        }

        createAfterFileIfItDoesNotExist(afterFileAbsolutePath)
        runInEdtAndWait {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        }
        try {
            fixture.checkResultByFile("${afterFileAbsolutePath.fileName}")
        } catch (e: Throwable) {
            // Off the EDT, the fixture wraps the comparison failure in a RuntimeException.
            ExceptionUtil.findCause(e, FileComparisonFailedError::class.java) ?: throw e
            KotlinTestUtils.assertEqualsToFile(
                File(testDataDirectory, "${afterFileAbsolutePath.fileName}"),
                runReadAction { fixture.editor.document.text }
            )
        }

        checkForUnexpectedErrors(mainFile, fixture.file as KtFile, fileText, beforeCheck = false)
    }

    private fun createAfterFileIfItDoesNotExist(path: Path) {
        if (!Files.exists(path)) {
            path.createFile().write(runReadAction { fixture.editor.document.text })
            error("File $path was not found and thus was generated")
        }
    }

    companion object {
        private const val AFTER_FILE_NAME_SUFFIX: String = ".after"
        private const val EXPECTED_PROBLEM_DIRECTIVE_NAME: String = "PROBLEM"
        const val EXPECTED_PROBLEM_HIGHLIGHT_TYPE: String = "HIGHLIGHT"
        private const val FIX_TEXT_DIRECTIVE_NAME: String = "FIX"
        private const val NO_FIX_TEXT_DIRECTIVE_NAME: String = "NO_FIX"

        val DEFAULT_SKIP_ERRORS_BEFORE_CHECK_DIRECTIVES: List<String> =
            listOf(IgnoreTests.DIRECTIVES.IGNORE_K2, DirectiveBasedActionUtils.DISABLE_ERRORS_DIRECTIVE, "// SKIP_ERRORS_BEFORE")

        val DEFAULT_SKIP_ERRORS_AFTER_CHECK_DIRECTIVES: List<String> =
            listOf(IgnoreTests.DIRECTIVES.IGNORE_K2, DirectiveBasedActionUtils.DISABLE_ERRORS_DIRECTIVE, "// SKIP_ERRORS_AFTER")

        val DEFAULT_PASSES_TO_IGNORE: IntArray = intArrayOf(
            Pass.LINE_MARKERS,
            Pass.SLOW_LINE_MARKERS,
            Pass.EXTERNAL_TOOLS,
            Pass.POPUP_HINTS,
            Pass.UPDATE_ALL,
            Pass.UPDATE_FOLDING,
            Pass.WOLF
        )

        /**
         * Returns the names of the extra files of [mainFile], which the test copies to the project with the main file.
         * An extra file of `xxx.foo` has the name `xxx.1.blah`, `xxx.2.foo`, `xxx.3.xml` and so on: the main file name without the extension,
         * a sequential number from 1, and any extension.
         * Each `*.lib.kt` file of the main file directory is an extra file too.
         */
        fun findExtraFilesForTest(mainFile: File): List<String> {
            var i = 1
            val extraFileNames = mutableListOf<String>()
            extraFileLoop@ while (true) {
                val extra = File(mainFile.parent).listFiles { _, name ->
                    name.startsWith(FileUtil.getNameWithoutExtension(mainFile) + "." + i + ".")
                            && !name.endsWith(".after")
                }
                if (extra != null && extra.size == 1) {
                    val extraFile = extra[0]
                    if (extraFile.exists()) {
                        extraFileNames += extraFile.name
                        i++
                        continue@extraFileLoop
                    }
                }
                break
            }
            val parentFile = mainFile.parentFile
            if (parentFile != null) {
                for (file in parentFile.walkTopDown().maxDepth(1)) {
                    if (file.name.endsWith(".lib.kt")) {
                        extraFileNames += file.name
                    }
                }
            }
            return extraFileNames
        }

        /**
         * Returns the inspection settings of [testFile]: the `<name>.settings.xml` file, or else the `settings.xml` file of its directory.
         */
        fun loadInspectionSettings(testFile: File): Element? {
            val customSettings = testFile.parentFile.resolve("${testFile.nameWithoutExtension}.settings.xml")
            val commonSettings = testFile.resolveSibling("settings.xml")

            return listOf(customSettings, commonSettings)
                .firstOrNull { it.exists() }
                ?.let { JDOMUtil.load(it) }
        }
    }
}
