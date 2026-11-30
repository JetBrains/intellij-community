// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.actions

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileSet
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager

internal class FileRecursiveIterator(
  private val project: Project,
  private val roots: Collection<VirtualFile>,
) {
  constructor(project: Project, psiFiles: List<PsiFile>) : this(
    project,
    psiFiles.mapNotNull { it.virtualFile }
  )

  constructor(module: Module) : this(
    module.getProject(),
    getContentRoots(module).toList()
  )

  constructor(project: Project) : this(
    project,
    collectProjectContentRoots(project)
  )

  constructor(directory: PsiDirectory) : this(
    directory.getProject(),
    listOf(directory.virtualFile)
  )

  fun collectAll(): VirtualFileSet {
    val visited = VfsUtilCore.createCompactVirtualFileSet()
    for (root in roots) {
      ProjectRootManager.getInstance(project).getFileIndex()
        .iterateContentUnderDirectory(root) { fileOrDir ->
          if (!fileOrDir.isDirectory) {
            visited.add(fileOrDir)
          }
          true
        }
    }
    return visited
  }


  companion object {
    @JvmStatic
    fun collectProjectDirectories(project: Project): List<PsiDirectory> {
      val modules = ModuleManager.getInstance(project).modules
      return modules.flatMap { collectModuleDirectories(it) }
    }

    @JvmStatic
    fun collectModuleDirectories(module: Module): List<PsiDirectory> {
      val contentRoots = getContentRoots(module)
      return runReadActionBlocking {
        val psiManager = PsiManager.getInstance(module.project)
        contentRoots.mapNotNull { psiManager.findDirectory(it) }
      }
    }

    private fun getContentRoots(module: Module) = ModuleRootManager.getInstance(module).getContentRoots().asList()

    private fun collectProjectContentRoots(project: Project): List<VirtualFile> =
      ModuleManager.getInstance(project).modules.flatMap { getContentRoots(it) }
  }
}
