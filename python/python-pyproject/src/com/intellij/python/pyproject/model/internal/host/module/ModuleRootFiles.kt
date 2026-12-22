// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host.module

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.jetbrains.python.project.PyProjectRootFiles

/** The roots of a [com.jetbrains.python.project.PyProject] that resides on [module]: the roots of the module. Empty when the module is gone. */
internal class ModuleRootFiles(private val module: Module) : PyProjectRootFiles {
  override val contentRoots: List<VirtualFile> get() = rootManager()?.contentRoots.validOnly()

  override fun sourceRoots(includingTests: Boolean): List<VirtualFile> = rootManager()?.getSourceRoots(includingTests).validOnly()

  override val testSourceRoots: List<VirtualFile>
    get() = rootManager()?.contentEntries.orEmpty().flatMap { it.sourceFolders.asList() }.filter { it.isTestSource }
      .mapNotNull { folder -> folder.file?.takeIf { it.isValid } }

  override val excludeRoots: List<VirtualFile> get() = rootManager()?.excludeRoots.validOnly()

  override fun containsFile(file: VirtualFile): Boolean = rootManager()?.fileIndex?.isInContent(file) == true

  /** The root manager of [module], or `null` when the module is gone. */
  private fun rootManager(): ModuleRootManager? = module.takeUnless { it.isDisposed }?.let(ModuleRootManager::getInstance)

  /** The valid files of these roots, see [com.jetbrains.python.project.PyProject.contentRoots]. */
  private fun Array<VirtualFile>?.validOnly(): List<VirtualFile> = this?.filter { it.isValid }.orEmpty()
}
