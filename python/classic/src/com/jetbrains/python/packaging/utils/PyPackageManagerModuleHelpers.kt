// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.utils

import com.intellij.openapi.module.Module
import com.intellij.psi.PsiDirectory
import com.jetbrains.python.project.asPyProjectWithoutJpsSync
import com.jetbrains.python.project.containsFile
import com.jetbrains.python.psi.PyExpression

object PyPackageManagerModuleHelpers {
  fun isLocalModule(packageReferenceExpression: PyExpression, module: Module): Boolean {
    val reference = packageReferenceExpression.reference ?: return false
    val element = reference.resolve() ?: return false

    if (element is PsiDirectory) {
      return module.asPyProjectWithoutJpsSync()?.containsFile(element.virtualFile) == true
    }

    val file = element.containingFile ?: return false
    val virtualFile = file.virtualFile ?: return false
    return module.asPyProjectWithoutJpsSync()?.containsFile(virtualFile) == true
  }
}