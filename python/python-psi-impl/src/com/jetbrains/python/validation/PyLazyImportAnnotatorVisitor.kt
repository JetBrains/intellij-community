// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.validation

import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.inspections.PyLazyImportInspection
import com.jetbrains.python.psi.PyElementVisitor
import com.jetbrains.python.psi.PyFromImportStatement
import com.jetbrains.python.psi.PyImportStatement
import com.jetbrains.python.psi.PyImportStatementBase

internal class PyLazyImportAnnotatorVisitor(private val holder: PyAnnotationHolder) : PyElementVisitor() {
  override fun visitPyImportStatement(node: PyImportStatement) {
    if (!node.isLazy) return
    checkPlacement(node)
  }

  override fun visitPyFromImportStatement(node: PyFromImportStatement) {
    if (!node.isLazy) return
    if (node.isStarImport) {
      holder.markError(node.firstChild, PyPsiBundle.message("INSP.lazy.import.cannot.be.star.import"))
      return
    }
    if (node.isFromFuture) {
      holder.markError(node.firstChild, PyPsiBundle.message("INSP.lazy.import.cannot.import.from.future"))
      return
    }
    checkPlacement(node)
  }

  private fun checkPlacement(node: PyImportStatementBase) {
    if (PsiTreeUtil.getParentOfType(node, *PyLazyImportInspection.FORBIDDEN_LAZY_IMPORT_CONTAINERS) != null) {
      holder.markError(node.firstChild, PyPsiBundle.message("INSP.lazy.import.must.appear.at.module.level"))
    }
  }
}
