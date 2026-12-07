// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.copy

import com.google.gson.JsonObject
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.PackageWrapper
import com.intellij.refactoring.copy.CopyHandler
import com.intellij.refactoring.move.moveClassesOrPackages.MultipleRootsMoveDestination
import com.intellij.testFramework.runInEdtAndGet
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.core.util.toPsiDirectory
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.refactoring.RefactoringAction
import org.jetbrains.kotlin.idea.refactoring.runRefactoringTest
import org.jetbrains.kotlin.psi.KtClassOrObject

private typealias CopyElements = (Array<PsiElement>, PsiDirectory?) -> Unit

private enum class CopyAction {
    COPY_FILES {
        override fun runRefactoring(
            rootDir: VirtualFile, mainFile: PsiFile, elementsAtCaret: List<PsiElement>, config: JsonObject, copyElements: CopyElements
        ) {
            val project = mainFile.project
            val typesToCopy = runReadAction {
                val elementsToCopy = config.getAsJsonArray("filesToMove").map {
                    val virtualFile = rootDir.findFileByRelativePath(it.asString)!!
                    if (virtualFile.isDirectory) virtualFile.toPsiDirectory(project)!! else virtualFile.toPsiFile(project)!!
                }

                if (config["extractClassOrObject"]?.asString == "true")
                    elementsToCopy.flatMap { PsiTreeUtil.collectElementsOfType(it, KtClassOrObject::class.java) }
                else elementsToCopy
            }

            DEFAULT.runRefactoring(rootDir, mainFile, typesToCopy, config, copyElements)
        }
    },

    DEFAULT {
        override fun runRefactoring(
            rootDir: VirtualFile, mainFile: PsiFile, elementsAtCaret: List<PsiElement>, config: JsonObject, copyElements: CopyElements
        ) {
            val project = mainFile.project

            val elementsToCopy = elementsAtCaret.ifEmpty { listOf(mainFile) }.toTypedArray()
            assert(runReadAction { CopyHandler.canCopy(elementsToCopy) })

            val targetDirectory = config["targetDirectory"]?.asString?.let {
                runReadAction { rootDir.findFileByRelativePath(it)?.toPsiDirectory(project) }
            }
                ?: run {
                    val packageWrapper = PackageWrapper(mainFile.manager, config.getString("targetPackage"))
                    runInEdtAndGet { runWriteAction { MultipleRootsMoveDestination(packageWrapper).getTargetDirectory(mainFile) } }
                }

            project.copyNewName = config["newName"]?.asString

            copyElements(elementsToCopy, targetDirectory)
        }
    };

    abstract fun runRefactoring(
        rootDir: VirtualFile, mainFile: PsiFile, elementsAtCaret: List<PsiElement>, config: JsonObject, copyElements: CopyElements
    )
}

/**
 * Runs the copy test of the JSON configuration file [path] with [runRefactoringTest].
 *
 * The `type` value of [config] selects the elements: `COPY_FILES` copies the files and directories of `filesToMove`,
 * or their classes and objects when `extractClassOrObject` is `true`. Without it, the test copies the elements at the carets,
 * or the main file.
 * The `targetDirectory` value gives the target directory. Without it, the `targetPackage` value gives the target package.
 * The `newName` value gives the new name of the copy.
 *
 * [copyElements] copies the elements to the target directory. It must run the copy on the EDT when the test is off the EDT.
 * The other steps work on the EDT and off it.
 */
fun runCopyRefactoring(
    path: String,
    config: JsonObject,
    rootDir: VirtualFile,
    project: Project,
    copyElements: (Array<PsiElement>, PsiDirectory?) -> Unit,
) {
    val copyAction = config["type"]?.asString?.let { CopyAction.valueOf(it) } ?: CopyAction.DEFAULT
    val action = object : RefactoringAction {
        override fun runRefactoring(
            rootDir: VirtualFile, mainFile: PsiFile, elementsAtCaret: List<PsiElement>, config: JsonObject
        ) {
            copyAction.runRefactoring(rootDir, mainFile, elementsAtCaret, config, copyElements)
        }
    }
    runRefactoringTest(path, config, rootDir, project, action)
}
