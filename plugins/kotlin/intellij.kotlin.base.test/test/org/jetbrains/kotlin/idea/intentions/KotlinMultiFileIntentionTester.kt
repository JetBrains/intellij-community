// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.intentions

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.psi.PsiDocumentManager
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.util.application.executeCommand
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File

/**
 * Runs an intention test with several files on [fixture].
 *
 * The main file of a test is a JSON file. Its `mainFile` names the file with the caret, and its [classId] key names the intention class.
 * The optional `isApplicable` and `intentionText` keys give the expected availability and text.
 * The `before` directory next to the main file holds the project files, and the `after` directory holds the expected files.
 * The `<mainFile>.conflicts` file in the `before` directory holds the expected conflict message.
 *
 * The tester runs the intention and the checks on the EDT.
 */
@TestOnly
class KotlinMultiFileIntentionTester(
    private val fixture: CodeInsightTestFixture,
    private val classId: String,
) {
    /**
     * Runs the test of the main file [path].
     */
    fun doTest(path: String) {
        val testFile = File(path)
        val config = JsonParser.parseString(FileUtil.loadFile(testFile, true)) as JsonObject
        val mainFilePath = config.getString("mainFile")
        val intentionAction = Class.forName(config.getString(classId)).getDeclaredConstructor().newInstance() as IntentionAction
        val isApplicableExpected = config["isApplicable"]?.asBoolean ?: true

        val testDataDirectory = File(fixture.testDataPath)
        val relativePath = FileUtil.getRelativePath(testDataDirectory, testFile) ?: error("$path is not under $testDataDirectory")
        val beforeDir = FileUtil.toSystemIndependentName(relativePath).substringBeforeLast('/') + "/before"
        val afterDir = beforeDir.substringBeforeLast("/") + "/after"
        val afterDirIOFile = File(testDataDirectory, afterDir)

        runInEdtAndWait {
            val project = fixture.project
            val beforeVFile = fixture.copyDirectoryToProject(beforeDir, "")
            PsiDocumentManager.getInstance(project).commitAllDocuments()

            val afterVFile = StandardFileSystems.local().findFileByPath(afterDirIOFile.absolutePath)!!
            refreshRecursively(afterVFile)

            VfsUtilCore.visitChildrenRecursively(beforeVFile, object : VirtualFileVisitor<Void?>() {
                override fun visitFile(file: VirtualFile): Boolean {
                    val relative = VfsUtil.getRelativePath(file, beforeVFile)
                    if (relative != null) {
                        file.putUserData(VfsTestUtil.TEST_DATA_FILE_PATH, File(afterDirIOFile, relative).toString())
                    }
                    return true
                }
            })

            val mainFile = fixture.configureFromTempProjectFile(mainFilePath)
            val conflictFile = beforeVFile.findFileByRelativePath("$mainFilePath.conflicts")
            val editor = fixture.editor

            try {
                assertTrue(
                    isApplicableExpected == intentionAction.isAvailable(project, editor, mainFile),
                    "isAvailable() for ${intentionAction::class.java} should return $isApplicableExpected"
                )
                config["intentionText"]?.asString?.let {
                    assertEquals(it, intentionAction.text, "Intention text mismatch")
                }

                if (isApplicableExpected) {
                    val action = { intentionAction.invoke(project, editor, mainFile) }
                    if (intentionAction.startInWriteAction())
                        project.executeWriteCommand(intentionAction.text, action)
                    else
                        project.executeCommand(intentionAction.text, null, action)
                }

                assert(conflictFile == null) { "Conflict file $conflictFile should not exist" }
            } catch (e: CommonRefactoringUtil.RefactoringErrorHintException) {
                val expectedConflicts = LoadTextUtil.loadText(conflictFile!!).toString().trim()
                assertEquals(expectedConflicts, e.message)
            }

            PsiDocumentManager.getInstance(project).commitAllDocuments()
            FileDocumentManager.getInstance().saveAllDocuments()
            PlatformTestUtil.assertDirectoriesEqual(afterVFile, beforeVFile)
        }
    }

    private fun refreshRecursively(file: VirtualFile) {
        VfsUtilCore.visitChildrenRecursively(file, object : VirtualFileVisitor<Void>() {
            override fun visitFile(file: VirtualFile): Boolean {
                file.children
                return true
            }
        })
        file.refresh(false, true)
    }

    companion object {
        /**
         * Returns the descriptor of the test of the JSON main file [mainFile]. The `withRuntime` key selects the Kotlin runtime.
         */
        fun projectDescriptor(mainFile: File): LightProjectDescriptor {
            val config = JsonParser.parseString(FileUtil.loadFile(mainFile, true)) as JsonObject
            val withRuntime = config["withRuntime"]?.asBoolean ?: false
            return if (withRuntime)
                KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
            else
                KotlinLightProjectDescriptor.INSTANCE
        }
    }
}
