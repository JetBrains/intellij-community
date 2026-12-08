// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.quickfix

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.daemon.quickFix.ActionHint
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.impl.ShowIntentionActionsHandler
import com.intellij.codeInspection.InspectionEP
import com.intellij.codeInspection.LocalInspectionEP
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ArrayUtil
import com.intellij.util.PathUtil
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.test.Directives
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TestFiles
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.util.application.executeCommand
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Paths

/**
 * Runs a quick fix test with several files on [fixture].
 *
 * A `.test` main file holds all files of the test after `// FILE:` lines: the `.before` file, the other files and the `.after` file.
 * Any other main file is a `<name>.before.Main.<extension>` file. Its extra files start with `<name>.before.`.
 * The nearest `.inspection` file names the inspection to enable.
 *
 * The parameters configure the checks:
 * - [actionPrefix] is the prefix of the action hint, for example `K2_ACTION:`. A hint without the prefix also matches.
 * - [checkForUnexpectedErrors] checks the main Kotlin file before the action.
 * - [checkAvailableActionsAreExpected] checks the actions at the caret when the action must not be available.
 *
 * The tester runs the action and its checks on the EDT in a command.
 */
class KotlinQuickFixMultiFileTester(
    private val fixture: LightJavaCodeInsightTestFixture,
    private val actionPrefix: String? = null,
    private val checkForUnexpectedErrors: (file: KtFile) -> Unit = {},
    private val checkAvailableActionsAreExpected: (mainFile: File, actions: Collection<IntentionAction>) -> Unit = { _, _ -> },
) {
    /**
     * Runs the test of the main file [beforeFileName].
     */
    fun doTestWithExtraFile(beforeFileName: String) {
        CodeInsightSettings.getInstance().EXCLUDED_PACKAGES = arrayOf("excludedPackage", "somePackage.ExcludedClass")
        try {
            val disableTestDirective = IgnoreTests.DIRECTIVES.IGNORE_K2
            IgnoreTests.runTestIfNotDisabledByFileDirective(Paths.get(beforeFileName), disableTestDirective) {
                enableInspections(beforeFileName)

                if (beforeFileName.endsWith(".test")) {
                    doMultiFileTest(beforeFileName)
                } else {
                    doTest(beforeFileName)
                }
            }
        } finally {
            CodeInsightSettings.getInstance().EXCLUDED_PACKAGES = ArrayUtil.EMPTY_STRING_ARRAY
        }
    }

    private fun enableInspections(beforeFileName: String) {
        val inspectionFile = findInspectionFile(File(beforeFileName).parentFile)
        if (inspectionFile != null) {
            val className = FileUtil.loadFile(inspectionFile).trim { it <= ' ' }
            val inspectionClass = Class.forName(className)
            enableInspectionTools(inspectionClass)
        }
    }

    private fun enableInspectionTools(klass: Class<*>) {
        val eps = mutableListOf<InspectionEP>().apply {
            addAll(LocalInspectionEP.LOCAL_INSPECTION.extensions)
            addAll(InspectionEP.GLOBAL_INSPECTION.extensions)
        }

        val tool = eps.firstOrNull { it.implementationClass == klass.name }?.instantiateTool()
            ?: error("Could not find inspection tool for class: $klass")

        fixture.enableInspections(tool)
    }

    /**
     * @param subFiles   subFiles of multiFile test
     * *
     * @param beforeFile will be added last, as subFiles are dependencies of it
     */
    private fun configureMultiFileTest(subFiles: List<TestFile>, beforeFile: TestFile): List<VirtualFile> {
        val vFiles = subFiles.map(this::createTestFile).toMutableList()
        val beforeVFile = createTestFile(beforeFile)
        vFiles.add(beforeVFile)
        fixture.configureFromExistingVirtualFile(beforeVFile)
        assertEquals(guessFileType(beforeFile), fixture.file.virtualFile.fileType)

        assertTrue(fixture.editor.caretModel.offset != 0, "\"<caret>\" is probably missing in file \"" + beforeFile.path + "\"")
        return vFiles
    }

    private fun createTestFile(testFile: TestFile): VirtualFile {
        return runWriteAction {
            val vFile = fixture.tempDirFixture.createFile(testFile.path)
            vFile.charset = StandardCharsets.UTF_8
            VfsUtil.saveText(vFile, testFile.content)
            vFile
        }
    }

    private fun doMultiFileTest(beforeFileName: String) {
        val project = fixture.project
        val mainFile = File(beforeFileName)
        val multiFileText = FileUtil.loadFile(mainFile, true)

        val subFiles = TestFiles.createTestFiles(
            "single.kt",
            multiFileText,
            object : TestFiles.TestFileFactoryNoModules<TestFile>() {
                override fun create(fileName: String, text: String, directives: Directives): TestFile {
                    val linesWithoutDirectives = text.lines().filter {
                        !it.startsWith("// LANGUAGE_VERSION") && !it.startsWith("// FILE")
                    }
                    return TestFile(fileName, linesWithoutDirectives.joinToString(separator = "\n"))
                }
            }
        )

        fun firstFileWith(subStringInName: String) = subFiles.firstOrNull { file -> file.path.contains(subStringInName) }

        val afterFile = firstFileWith(".after.fir") ?: firstFileWith(".after")
        val beforeFile = firstFileWith(".before")!!

        subFiles.remove(beforeFile)
        if (afterFile != null) {
            subFiles.remove(afterFile)
        }

        runInEdtAndWait { configureMultiFileTest(subFiles, beforeFile) }
        withCustomCompilerOptions(multiFileText, project, fixture.module) {
            runInEdtAndWait {
                project.executeCommand("") {
                    try {
                        val psiFile = fixture.file
                        val editor = fixture.editor

                        val actionHint = ActionHint.parse(psiFile, beforeFile.content)
                        val text = actionHint.expectedText

                        val actionShouldBeAvailable = actionHint.shouldPresent()

                        if (psiFile is KtFile) {
                            checkForUnexpectedErrors(psiFile)
                        }

                        doQuickFixAction(
                            mainFile,
                            text,
                            psiFile,
                            editor,
                            actionShouldBeAvailable,
                            fixture.getTestName(false),
                            null,
                            this::availableActions,
                            fixture::doHighlighting,
                            checkAvailableActionsAreExpected = checkAvailableActionsAreExpected
                        )

                        val actualText = psiFile.text
                        val afterText = StringBuilder(actualText).insert(editor.caretModel.offset, "<caret>").toString()

                        if (actionShouldBeAvailable) {
                            assertNotNull(afterFile, ".after file should exist")
                            if (afterText != afterFile!!.content) {
                                val actualTestFile = StringBuilder()
                                if (multiFileText.startsWith("// LANGUAGE_VERSION")) {
                                    actualTestFile.append(multiFileText.lineSequence().first())
                                }

                                actualTestFile.append("// FILE: ").append(beforeFile.path).append("\n").append(beforeFile.content)
                                for (file in subFiles) {
                                    actualTestFile.append("// FILE: ").append(file.path).append("\n").append(file.content)
                                }
                                actualTestFile.append("// FILE: ").append(afterFile.path).append("\n").append(afterText)

                                KotlinTestUtils.assertEqualsToFile(mainFile, actualTestFile.toString())
                            }
                        } else {
                            assertNull(afterFile, ".after file should not exist")
                        }
                    } catch (e: AssertionError) {
                        throw e
                    } catch (e: Throwable) {
                        e.printStackTrace()
                        fail<Unit>(fixture.getTestName(true))
                    }
                }
            }
        }
    }

    private fun doTest(beforeFilePath: String) {
        val project = fixture.project
        val mainFile = File(beforeFilePath)
        val originalFileText = FileUtil.loadFile(mainFile, true)
        val mainFileDir = mainFile.parentFile!!

        val mainFileName = mainFile.name
        val extraFiles = mainFileDir.listFiles { _, name ->
            name.startsWith(extraFileNamePrefix(mainFileName))
                    && name != mainFileName
                    && PathUtil.getFileExtension(name).let { it == "kt" || it == "java" || it == "groovy" }
        }!!

        val testFiles = ArrayList<String>()
        testFiles.add(mainFile.name)
        extraFiles.mapTo(testFiles) { file -> file.name }

        fixture.configureByFiles(*testFiles.toTypedArray())

        withCustomCompilerOptions(originalFileText, project, fixture.module) {
            runInEdtAndWait {
                project.executeCommand("") {
                    try {
                        val psiFile = fixture.file
                        val editor = fixture.editor

                        val actionHint = ActionHint.parse(psiFile, originalFileText, actionPrefix?.let { ".*//(?: $it)?" } ?: "//", true)
                        val text = actionHint.expectedText

                        val actionShouldBeAvailable = actionHint.shouldPresent()

                        if (psiFile is KtFile) {
                            checkForUnexpectedErrors(psiFile)
                        }

                        doQuickFixAction(
                            mainFile,
                            text,
                            psiFile,
                            editor,
                            actionShouldBeAvailable,
                            beforeFilePath,
                            null,
                            this::availableActions,
                            fixture::doHighlighting,
                            checkAvailableActionsAreExpected = checkAvailableActionsAreExpected
                        )

                        if (actionShouldBeAvailable) {
                            val afterMain = findAfterFile(mainFile.path)
                            try {
                                fixture.checkResultByFile(afterMain.name)
                            } catch (_: FileComparisonFailedError) {
                                KotlinTestUtils.assertEqualsToFile(afterMain, editor)
                            }

                            for (file in fixture.file.containingDirectory.files) {
                                val fileName = file.name
                                if (fileName == fixture.file.name || !fileName.startsWith(extraFileNamePrefix(fixture.file.name))) continue

                                val extraFileFullPath = beforeFilePath.replace(fixture.file.name, fileName)
                                val afterFile = findAfterFile(extraFileFullPath)
                                KotlinTestUtils.assertEqualsToFile(afterFile, file.text)
                            }
                        }
                    } catch (e: AssertionError) {
                        throw e
                    } catch (e: Throwable) {
                        e.printStackTrace()
                        fail<Unit>(fixture.getTestName(true))
                    }
                }
            }
        }
    }

    private fun findAfterFile(fullPath: String): File {
        val path = fullPath.replace(".before.Main.", ".before.")
        val afterTokens = arrayOf(".after.k2.", ".after.")
        for (afterToken in afterTokens) {
            val file = File(path.replace(".before.", afterToken))
            if (file.exists()) return file
        }
        return File(path)
    }

    private val availableActions: List<IntentionAction>
        get() {
            fixture.doHighlighting()
            val cachedIntentions = ShowIntentionActionsHandler.calcCachedIntentions(fixture.project, fixture.editor, fixture.file)
            cachedIntentions.wrapAndUpdateGutters()
            return cachedIntentions.allActions.map { it.action }
        }

    private class TestFile(val path: String, val content: String)

    private companion object {
        private fun extraFileNamePrefix(mainFileName: String): String =
            mainFileName.replace(".Main.kt", ".").replace(".Main.java", ".")

        private fun guessFileType(file: TestFile): FileType = when {
            file.path.contains("." + KotlinFileType.EXTENSION) -> KotlinFileType.INSTANCE
            file.path.contains("." + JavaFileType.DEFAULT_EXTENSION) -> JavaFileType.INSTANCE
            else -> PlainTextFileType.INSTANCE
        }
    }
}
