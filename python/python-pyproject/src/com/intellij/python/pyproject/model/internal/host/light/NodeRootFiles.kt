// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host.light

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.python.pyproject.model.internal.graph.PyProjectNode
import com.jetbrains.python.project.PyProjectRootFiles
import java.nio.file.Path

/**
 * The roots of [node] as files, see [PyProjectRootFiles]. A `null` node has no roots. The node has no test source roots.
 * [contains] tells whether a file is in the project.
 */
internal class NodeRootFiles(private val node: PyProjectNode?, private val contains: (VirtualFile) -> Boolean) : PyProjectRootFiles {
  override val contentRoots: List<VirtualFile> get() = filesOf(node?.contentRoots)

  override fun sourceRoots(includingTests: Boolean): List<VirtualFile> = filesOf(node?.sourceRoots)

  override val testSourceRoots: List<VirtualFile> get() = emptyList()

  override val excludeRoots: List<VirtualFile> get() = filesOf(node?.excludedRoots)

  override fun containsFile(file: VirtualFile): Boolean = node != null && contains(file)

  private fun filesOf(paths: Set<Path>?): List<VirtualFile> {
    val fileSystem = LocalFileSystem.getInstance()
    return paths.orEmpty().mapNotNull { path -> fileSystem.findFileByNioFile(path)?.takeIf { it.isValid } }
  }
}
