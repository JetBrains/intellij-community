// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight

import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.ActionManagerEx
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.KotlinCopyPasteTestUtil
import org.jetbrains.kotlin.idea.base.codeInsight.copyPaste.KotlinCopyPasteActionInfo.declarationsSuggestedToBeImported
import org.jetbrains.kotlin.idea.base.codeInsight.copyPaste.KotlinCopyPasteActionInfo.importsToBeDeleted
import org.jetbrains.kotlin.idea.base.codeInsight.copyPaste.KotlinCopyPasteActionInfo.importsToBeReviewed
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.core.formatter.KotlinPackageEntry
import org.jetbrains.kotlin.idea.formatter.kotlinCustomSettings
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.test.util.trimTrailingWhitespacesAndRemoveRedundantEmptyLinesAtTheEnd
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

/**
 * Runs an "insert imports on paste" test on [fixture].
 *
 * The test cuts or copies the selection of the test file, pastes it into the `.to.kt` file, and waits for the imports.
 * Then it compares the suggested imports with the `.expected.names` file, and the result with the `.expected.kt` file.
 * A `.k2` file of a name, for example `<name>.k2.expected.kt`, has priority over the file without `.k2`.
 * The file directives of [doTestCut] and [doTestCopy] configure the test.
 * The tester turns on the imports on paste for the test.
 *
 * The tester runs on a background thread. The cut, the copy and the paste run on the EDT.
 */
@TestOnly
class KotlinInsertImportOnPasteTester(private val fixture: JavaCodeInsightTestFixture) {
    /**
     * Runs the cut test of the file [path]. The `// IGNORE_K2_CUT` directive turns the test off.
     */
    fun doTestCut(path: String) {
        val testFile = File(path)
        IgnoreTests.runTestIfNotDisabledByFileDirective(testFile.toPath(), "${IgnoreTests.DIRECTIVES.IGNORE_K2}_CUT") {
            doTestAction(IdeActions.ACTION_CUT, testFile)
        }
    }

    /**
     * Runs the copy test of the file [path]. The `// IGNORE_K2_COPY` directive turns the test off.
     */
    fun doTestCopy(path: String) {
        val testFile = File(path)
        IgnoreTests.runTestIfNotDisabledByFileDirective(testFile.toPath(), "${IgnoreTests.DIRECTIVES.IGNORE_K2}_COPY") {
            doTestAction(IdeActions.ACTION_COPY, testFile)
        }
    }

    private fun doTestAction(cutOrCopy: String, testFile: File) {
        val testDataDirectory = testFile.parentFile
        fixture.testDataPath = testDataDirectory.path
        val testFileText = FileUtil.loadFile(testFile, true)
        val testFileName = testFile.name
        val project = fixture.project

        KotlinCopyPasteTestUtil.withImportsOnPaste {
            withCustomCompilerOptions(testFileText, project, fixture.module) {
                val dependencyPsiFile1 = KotlinCopyPasteTestUtil.configureByDependencyIfExists(
                    fixture, testDataDirectory, getTestFileNameWithExtension(testFile, ".dependency.kt")
                )
                val dependencyPsiFile2 = KotlinCopyPasteTestUtil.configureByDependencyIfExists(
                    fixture, testDataDirectory, getTestFileNameWithExtension(testFile, ".dependency.java")
                )

                val isCodeFragment = InTextDirectivesUtils.isDirectiveDefined(testFileText, BLOCK_CODE_FRAGMENT_DIRECTIVE)

                if (isCodeFragment) {
                    val contextFileName = getTestFileNameWithExtension(testFile, ".context.kt")
                    val contextKtFile = KotlinCopyPasteTestUtil.configureByDependencyIfExists(fixture, testDataDirectory, contextFileName) as KtFile

                    val selectedText = testFile.readText().substringAfter("<selection>").substringBefore("</selection>")
                    val codeFragment = runReadAction { KtPsiFactory(project).createBlockCodeFragment(selectedText, contextKtFile) }

                    fixture.configureFromExistingVirtualFile(codeFragment.virtualFile)
                } else {
                    fixture.configureByFile(testFileName)
                }

                runInEdtAndWait { fixture.performEditorAction(cutOrCopy) }

                if (InTextDirectivesUtils.isDirectiveDefined(testFileText, DELETE_DEPENDENCIES_BEFORE_PASTE_DIRECTIVE)) {
                    assert(dependencyPsiFile1 != null || dependencyPsiFile2 != null)
                    runInEdtAndWait {
                        runWriteAction {
                            dependencyPsiFile1?.virtualFile?.delete(null)
                            dependencyPsiFile2?.virtualFile?.delete(null)
                        }
                    }
                }

                if (InTextDirectivesUtils.isDirectiveDefined(testFileText, CLEAR_FILE_DIRECTIVE)) {
                    val fileDocument = runReadAction { fixture.file.fileDocument }
                    runInEdtAndWait {
                        project.executeWriteCommand("") {
                            fileDocument.deleteString(0, fileDocument.textLength)
                        }
                    }
                }

                runReadAction {
                    val file = fixture.file
                    val nameCountToUseStarImport = InTextDirectivesUtils.getPrefixedInt(testFileText, NAME_COUNT_TO_USE_STAR_IMPORT_DIRECTIVE)
                    nameCountToUseStarImport?.let { file.kotlinCustomSettings.NAME_COUNT_TO_USE_STAR_IMPORT = it }

                    InTextDirectivesUtils.findLinesWithPrefixesRemoved(testFileText, PACKAGES_TO_USE_STAR_IMPORTS_DIRECTIVE).forEach {
                        file.kotlinCustomSettings.PACKAGES_TO_USE_STAR_IMPORTS.addEntry(KotlinPackageEntry(it.trim(), false))
                    }
                }

                val targetFile = KotlinCopyPasteTestUtil.configureTargetFile(
                    fixture, testDataDirectory, getTestFileNameWithExtension(testFile, ".to.kt")
                )

                val importsToBeDeletedFile = File(testDataDirectory, getTestFileNameWithExtension(testFile, ".imports_to_delete"))
                targetFile.importsToBeDeleted = if (importsToBeDeletedFile.exists()) {
                    importsToBeDeletedFile.readLines()
                } else {
                    emptyList()
                }

                runInEdtAndWait { performNotWriteEditorAction(IdeActions.ACTION_PASTE) }
                KotlinCopyPasteTestUtil.waitForAsyncPasteCompletion(project)

                if (InTextDirectivesUtils.isDirectiveDefined(testFileText, TODO_INVESTIGATE_DIRECTIVE)) {
                    println("File $testFile has $TODO_INVESTIGATE_DIRECTIVE")
                    return@withCustomCompilerOptions
                }

                val namesToImportDump = targetFile.declarationsSuggestedToBeImported.joinToString("\n")
                KotlinTestUtils.assertEqualsToFile(
                    File(testDataDirectory, getTestFileNameWithExtension(testFile, ".expected.names")), namesToImportDump
                )

                assertEquals(namesToImportDump, targetFile.importsToBeReviewed.joinToString("\n"))

                val expectedResultFile = File(testDataDirectory, getTestFileNameWithExtension(testFile, ".expected.kt"))
                val resultText = runReadAction { fixture.file.text }
                assertEquals(
                    expectedResultFile.getTextWithoutErrorDirectives().trimTrailingWhitespacesAndRemoveRedundantEmptyLinesAtTheEnd(),
                    resultText.trimTrailingWhitespacesAndRemoveRedundantEmptyLinesAtTheEnd()
                )
            }
        }
    }

    private fun performNotWriteEditorAction(actionId: String): Boolean {
        val dataContext = (fixture.editor as EditorEx).dataContext

        val managerEx = ActionManagerEx.getInstanceEx()
        val action = managerEx.getAction(actionId)
        val event = AnActionEvent(null, dataContext, ActionPlaces.UNKNOWN, Presentation(), managerEx, 0)
        ActionUtil.updateAction(action, event)
        if (event.presentation.isEnabled) {
            ActionUtil.performAction(action, event)
            return true
        }
        return false
    }

    private fun File.getTextWithoutErrorDirectives(): String {
        val directives = setOf("// ERROR:")

        return readLines().filterNot { line -> directives.any { line.startsWith(it) } }.joinToString("\n")
    }

    private fun getTestFileNameWithExtension(testFile: File, extension: String): String {
        val testFileName = testFile.name.removeSuffix(".kt")

        val k2Extension = IgnoreTests.FileExtension.K2
        val k2FileNameWithExtension = "$testFileName.$k2Extension$extension"
        val k2File = File(testFile.parentFile, k2FileNameWithExtension)

        if (k2File.exists()) return k2FileNameWithExtension

        return "$testFileName$extension"
    }

    private companion object {
        const val CLEAR_FILE_DIRECTIVE = "// CLEAR_FILE"
        const val TODO_INVESTIGATE_DIRECTIVE = "// TODO: Investigation is required"
        const val DELETE_DEPENDENCIES_BEFORE_PASTE_DIRECTIVE = "// DELETE_DEPENDENCIES_BEFORE_PASTE"
        const val BLOCK_CODE_FRAGMENT_DIRECTIVE = "// BLOCK_CODE_FRAGMENT"
        const val NAME_COUNT_TO_USE_STAR_IMPORT_DIRECTIVE = "// NAME_COUNT_TO_USE_STAR_IMPORT:"
        const val PACKAGES_TO_USE_STAR_IMPORTS_DIRECTIVE = "// PACKAGE_TO_USE_STAR_IMPORTS:"
    }
}
