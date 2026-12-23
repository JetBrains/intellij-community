// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.ruff

import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.jetbrains.python.project.findPyProjectCandidateForFile

/**
 * Whether [file] belongs to the project that Ruff is configured for.
 * JetBrains Focus has no project index before its upgrade. There the Python project that holds the file decides.
 */
@RequiresReadLock
internal fun isInRuffProject(project: Project, file: VirtualFile): Boolean =
  if (IdeProductMode.isLight) project.findPyProjectCandidateForFile(file) != null
  else ProjectFileIndex.getInstance(project).isInContent(file)
