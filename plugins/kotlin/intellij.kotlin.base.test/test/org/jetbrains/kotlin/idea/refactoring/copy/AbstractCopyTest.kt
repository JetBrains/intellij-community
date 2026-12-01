// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.copy

import com.google.gson.JsonObject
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
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.core.util.toPsiDirectory
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.refactoring.AbstractMultifileRefactoringTest
import org.jetbrains.kotlin.idea.refactoring.runRefactoringTest
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.utils.ifEmpty

private typealias CopyElements = (Array<PsiElement>, PsiDirectory?) -> Unit

private enum class CopyAction {
    COPY_FILES {
        override fun runRefactoring(
            rootDir: VirtualFile, mainFile: PsiFile, elementsAtCaret: List<PsiElement>, config: JsonObject, copyElements: CopyElements
        ) {
            val project = mainFile.project
            val elementsToCopy = config.getAsJsonArray("filesToMove").map {
                val virtualFile = rootDir.findFileByRelativePath(it.asString)!!
                if (virtualFile.isDirectory) virtualFile.toPsiDirectory(project)!! else virtualFile.toPsiFile(project)!!
            }

            val typesToCopy = if (config["extractClassOrObject"]?.asString == "true")
                elementsToCopy.flatMap { PsiTreeUtil.collectElementsOfType(it, KtClassOrObject::class.java) }
            else elementsToCopy

            DEFAULT.runRefactoring(rootDir, mainFile, typesToCopy, config, copyElements)
        }
    },

    DEFAULT {
        override fun runRefactoring(
            rootDir: VirtualFile, mainFile: PsiFile, elementsAtCaret: List<PsiElement>, config: JsonObject, copyElements: CopyElements
        ) {
            val project = mainFile.project

            val elementsToCopy = elementsAtCaret.ifEmpty { listOf(mainFile) }.toTypedArray()
            assert(CopyHandler.canCopy(elementsToCopy))

            val targetDirectory = config["targetDirectory"]?.asString?.let {
                rootDir.findFileByRelativePath(it)?.toPsiDirectory(project)
            }
                ?: run {
                    val packageWrapper = PackageWrapper(mainFile.manager, config.getString("targetPackage"))
                    runWriteAction { MultipleRootsMoveDestination(packageWrapper).getTargetDirectory(mainFile) }
                }

            project.copyNewName = config["newName"]?.asString

            copyElements(elementsToCopy, targetDirectory)
        }
    };

    abstract fun runRefactoring(
        rootDir: VirtualFile, mainFile: PsiFile, elementsAtCaret: List<PsiElement>, config: JsonObject, copyElements: CopyElements
    )
}

abstract class AbstractCopyTest : AbstractMultifileRefactoringTest() {
    companion object {
        fun runCopyRefactoring(
            path: String,
            config: JsonObject,
            rootDir: VirtualFile,
            project: Project,
            copyElements: (Array<PsiElement>, PsiDirectory?) -> Unit = CopyHandler::doCopy,
        ) {
            val copyAction = config["type"]?.asString?.let { CopyAction.valueOf(it) } ?: CopyAction.DEFAULT
            val action = object : AbstractMultifileRefactoringTest.RefactoringAction {
                override fun runRefactoring(
                    rootDir: VirtualFile, mainFile: PsiFile, elementsAtCaret: List<PsiElement>, config: JsonObject
                ) {
                    copyAction.runRefactoring(rootDir, mainFile, elementsAtCaret, config, copyElements)
                }
            }
            runRefactoringTest(path, config, rootDir, project, action)
        }
    }

    override fun isEnabled(config: JsonObject): Boolean = config.get("enabledInK1")?.asBoolean != false

    override fun runRefactoring(path: String, config: JsonObject, rootDir: VirtualFile, project: Project) {
        runCopyRefactoring(path, config, rootDir, project, ::copyElements)
    }

    protected open fun copyElements(elements: Array<PsiElement>, targetDirectory: PsiDirectory?) {
        CopyHandler.doCopy(elements, targetDirectory)
    }
}