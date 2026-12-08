// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import com.intellij.codeInsight.daemon.CanChangeDocumentDuringHighlighting
import com.intellij.codeInsight.daemon.quickFix.ActionHint
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.runReadAction
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.psi.PsiFile
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.KotlinTestHelpers
import org.jetbrains.kotlin.idea.codeinsight.utils.findExistingEditor
import org.jetbrains.kotlin.idea.multiplatform.setupMppProjectFromDirStructure
import org.jetbrains.kotlin.idea.quickfix.KotlinQuickFixTester
import org.jetbrains.kotlin.idea.quickfix.QuickFixTest
import org.jetbrains.kotlin.idea.quickfix.doQuickFixAction
import org.jetbrains.kotlin.idea.search.ExpectActualUtils
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.jetbrains.kotlin.idea.test.allKotlinFiles
import org.jetbrains.kotlin.idea.test.findFileWithCaret
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.runSkippingUnsupportedTarget
import org.jetbrains.kotlin.idea.test.toTestDataIOFile
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.util.application.executeCommand
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import java.nio.file.Paths

/**
 * Runs a K2 quick fix test on a multiplatform project. The test data directory of a test holds a directory for each module.
 * The file with `<caret>` holds the action hint with the `K2_ACTION:` prefix. The test compares each changed Kotlin file
 * with its `.fir.after` or `.after` file, and the expect-actual log with the `log.log` file.
 * The tests of a class share one project.
 */
abstract class AbstractHighLevelQuickFixMultiModuleTest {
    private val fixture by kotlinMultiModuleTestFixture(
        projectFixture,
        File(TestMetadataUtil.getTestDataPath(javaClass)).slashedPath,
        testProjectJdk = { IdeaTestUtil.getMockJdk18() },
    )

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            runSkippingUnsupportedTarget { QuickFixMultiModuleTester(fixture).doTest(File(path)) }
        }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}

@CanChangeDocumentDuringHighlighting
abstract class AbstractHighLevelWithPostponedQuickFixMultiModuleTest : AbstractHighLevelQuickFixMultiModuleTest()

private class QuickFixMultiModuleTester(private val fixture: KotlinMultiModuleTestFixture) : QuickFixTest {
    override val additionalToolDirectives: Array<String>
        get() = arrayOf(KotlinQuickFixTester.K2_TOOL_DIRECTIVE)

    private val actionPrefix: String = "K2_ACTION:"

    fun doTest(dataFile: File) {
        val project = fixture.project
        runInEdtAndWait { fixture.setupMppProjectFromDirStructure(dataFile) }
        val actionFile = runReadAction { project.findFileWithCaret() }
        val virtualFilePath = actionFile.virtualFile!!.toNioPath()

        val ignoreDirective = IgnoreTests.DIRECTIVES.IGNORE_K2

        IgnoreTests.runTestIfNotDisabledByFileDirective(virtualFilePath, ignoreDirective) {
            val directiveFileText = runReadAction { actionFile.text }
            withCustomCompilerOptions(directiveFileText, project, fixture.module) {
                doQuickFixTest(dataFile.name)
            }
        }
    }

    private fun doQuickFixTest(dirPath: String) {
        val project = fixture.project
        KotlinTestHelpers.registerChooserInterceptor(fixture.testRootDisposable)

        val actionFile = runReadAction { project.findFileWithCaret() }
        val virtualFile = actionFile.virtualFile!!
        val mainFile = virtualFile.toTestDataIOFile()?.takeIf(File::exists) ?: error("unable to lookup source io file")
        fixture.configureByExistingFile(virtualFile)
        val actionFileText = runReadAction { actionFile.text }
        val actionFileName = actionFile.name
        val inspections = parseInspectionsToEnable(virtualFile.path, actionFileText).toTypedArray()
        fixture.enableInspectionTools(*inspections)

        runInEdtAndWait {
            project.executeCommand("") {
                var expectedErrorMessage = ""
                try {
                    val actionHint = ActionHint.parse(actionFile, actionFileText, ".*//(?: $actionPrefix)?", true)
                    val text = actionHint.expectedText

                    val actionShouldBeAvailable = actionHint.shouldPresent()

                    expectedErrorMessage = InTextDirectivesUtils.findListWithPrefixes(
                        actionFileText,
                        "// SHOULD_FAIL_WITH: "
                    ).joinToString(separator = "\n")

                    ExpectActualUtils.testLog = StringBuilder()
                    val log = try {

                        doQuickFixAction(
                            mainFile,
                            text,
                            fixture.file!!,
                            fixture.editor!!,
                            actionShouldBeAvailable,
                            actionFileName,
                            actionHint,
                            this::availableActions,
                            fixture::doHighlighting,
                            shouldBeAvailableAfterExecution = InTextDirectivesUtils.isDirectiveDefined(
                                actionFile.text,
                                "// SHOULD_BE_AVAILABLE_AFTER_EXECUTION"
                            )
                        )

                        ExpectActualUtils.testLog.toString()
                    } finally {
                        ExpectActualUtils.testLog = null
                    }

                    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

                    if (actionShouldBeAvailable) {
                        compareToExpected(dirPath)
                    }

                    assertTrue(expectedErrorMessage.isEmpty(), expectedErrorMessage)
                    val logFile = Paths.get(fixture.testDataPath, dirPath, "log.log").toFile()
                    if (log.isNotEmpty()) {
                        KotlinTestUtils.assertEqualsToFile(logFile, log)
                    } else {
                        assertFalse(logFile.exists())
                    }

                } catch (e: AssertionError) {
                    throw e
                } catch (e: Throwable) {
                    if (expectedErrorMessage.isEmpty()) {
                        e.printStackTrace()
                        fail<Unit>(fixture.getTestName(true))
                    } else {
                        assertEquals(expectedErrorMessage, e.message, "Wrong exception message")
                        compareToExpected(dirPath)
                    }
                }
            }
        }
    }

    private fun compareToExpected(directory: String) {
        val projectDirectory = File(fixture.testDataPath, directory)
        val afterFiles = projectDirectory.walkTopDown().filter { it.path.endsWith(".after") }.toList()

        for (editedFile in fixture.project.allKotlinFiles()) {
            val afterFileInTmpProject = findAfterFile(editedFile) ?: continue
            val afterFileInTestData = afterFiles.filter { it.name == afterFileInTmpProject.name }.single {
                it.readText() == File(afterFileInTmpProject.virtualFile.path).readText()
            }

            fixture.setActiveEditor(editedFile.findExistingEditor() ?: fixture.createEditor(editedFile.virtualFile))
            try {
                fixture.checkResultByFile(afterFileInTestData.relativeTo(File(fixture.testDataPath)).path)
            } catch (_: FileComparisonFailedError) {
                KotlinTestUtils.assertEqualsToFile(afterFileInTestData, fixture.editor!!)
            }
        }
    }

    private fun findAfterFile(editedFile: KtFile): PsiFile? {
        val firAfter = editedFile.containingDirectory?.findFile(editedFile.name + ".fir.after")
        if (firAfter != null) return firAfter
        return editedFile.containingDirectory?.findFile(editedFile.name + ".after")
    }

    private val availableActions: List<IntentionAction>
        get() {
            fixture.doHighlighting()
            return CodeInsightTestFixtureImpl.getAvailableIntentions(fixture.editor!!, fixture.file!!)
        }
}
