// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.move

import com.google.gson.JsonObject
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesProcessor
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.util.getNullableString
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.core.util.toPsiDirectory
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveOperationDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveSourceDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveTargetDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.K2MoveFilesOrDirectoriesRefactoringProcessor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.name.FqName
import org.junit.jupiter.api.fail

/**
 * Runs the move test data with [K2MoveFileOrDirectoriesRefactoringAction]. See [doK2MoveTest] for the configuration.
 */
abstract class AbstractK2MoveFileOrDirectoriesTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doK2MoveTest(fixture, it, K2MoveFileOrDirectoriesRefactoringAction) }, javaClass, testDataFilePath)
    }

    companion object {
        private val DESCRIPTOR = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

internal object K2MoveFileOrDirectoriesRefactoringAction : KotlinMoveRefactoringAction {
    override fun runRefactoring(rootDir: VirtualFile, mainFile: PsiFile, elementsAtCaret: List<PsiElement>, config: JsonObject) {
        val project = mainFile.project
        val fileNames = config.getAsJsonArray("filesToMove")?.map { it.asString }
            ?: listOfNotNull(config.getString("mainFile"))
        val files = if (fileNames.isEmpty()) {
            listOf(mainFile)
        } else {
            runReadAction {
                fileNames.mapNotNull { path ->
                    val vFile = rootDir.findFileByRelativePath(path)
                    vFile?.toPsiFile(project) ?: vFile?.toPsiDirectory(project)
                }.toSet()
            }
        }
        if (mainFile.name.endsWith(".java")) {
            val targetPackage = config.getNullableString("targetPackage")
            val targetDirPath = targetPackage?.replace('.', '/') ?: config.getNullableString("targetDirectory") ?: return
            val newParent = runReadAction {
                if (targetPackage != null) {
                    JavaPsiFacade.getInstance(project).findPackage(targetPackage)!!.directories[0]
                } else {
                    rootDir.findFileByRelativePath(targetDirPath)!!.toPsiDirectory(project)!!
                }
            }
            runInEdtAndWait {
                MoveFilesOrDirectoriesProcessor(
                    project,
                    files.toTypedArray(),
                    newParent,
                    config.searchForText(),
                    config.searchForText(),
                    /* moveCallback = */ null,
                    /* prepareSuccessfulCallback = */ null
                ).run()
            }
        } else {
            val moveOperationDescriptor = runReadAction {
                val sourceDescriptor = K2MoveSourceDescriptor.FileSource(files)
                val targetPackage = config.getNullableString("targetPackage")
                val targetDir = config.getNullableString("targetDirectory")
                val explicitPackage = config.moveExplicitPackage()
                val targetDescriptor = when {
                    targetDir != null && targetPackage != null -> {
                        val targetDirectory = rootDir.findFileByRelativePath(targetDir)?.toPsiDirectory(project)!!
                        K2MoveTargetDescriptor.Directory(FqName(targetPackage), targetDirectory)
                    }
                    targetDir != null -> {
                        val targetDirectory = rootDir.findFileByRelativePath(targetDir)?.toPsiDirectory(project)!!
                        K2MoveTargetDescriptor.Directory(targetDirectory)
                    }
                    targetPackage != null -> {
                        K2MoveTargetDescriptor.Directory(FqName(targetPackage), rootDir.toPsiDirectory(project)!!)
                    }

                    else -> fail("No target specified")
                }
                val moveDescriptor = K2MoveDescriptor.Files(
                  project,
                  sourceDescriptor,
                  targetDescriptor
                )
                K2MoveOperationDescriptor.Files(
                    project = project,
                    moveDescriptors = listOf(moveDescriptor),
                    searchForText = shouldUpdateReferences(config, sourceDescriptor.elements.first(), targetDescriptor.baseDirectory),
                    searchInComments = config.searchInComments(),
                    searchReferences = config.searchReferences(),
                    dirStructureMatchesPkg = true,
                    isMoveToExplicitPackage = explicitPackage,
                )
            }
            runInEdtAndWait { K2MoveFilesOrDirectoriesRefactoringProcessor(moveOperationDescriptor).run() }
        }
    }
}