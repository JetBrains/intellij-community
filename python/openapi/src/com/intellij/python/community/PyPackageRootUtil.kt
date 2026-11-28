// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.community

import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.Comparing
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDirectory
import com.jetbrains.python.PyNames
import com.jetbrains.python.psi.PyCustomPackageIdentifier
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
object PyPackageRootUtil {
  @JvmStatic
  fun isRoot(directory: VirtualFile, project: Project): Boolean {
    val fileIndex = ProjectFileIndex.getInstance(project)
    return Comparing.equal(fileIndex.getClassRootForFile(directory), directory) ||
           Comparing.equal(fileIndex.getContentRootForFile(directory), directory) ||
           Comparing.equal(fileIndex.getSourceRootForFile(directory), directory)
  }

  @JvmStatic
  fun isOrdinaryPackage(directory: PsiDirectory): Boolean {
    return directory.findFile(PyNames.INIT_DOT_PY) != null
  }

  @JvmStatic
  fun isCustomPackage(directory: PsiDirectory): Boolean {
    for (customPackageIdentifier in PyCustomPackageIdentifier.EP_NAME.extensions) {
      if (customPackageIdentifier.isPackage(directory)) {
        return true
      }
    }
    return false
  }

  @JvmStatic
  fun isExplicitPackage(directory: PsiDirectory): Boolean {
    return isOrdinaryPackage(directory) || isCustomPackage(directory)
  }
}
